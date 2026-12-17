package dev.kamidanji.moon.core.backup

import dev.kamidanji.moon.domain.cycle.CycleDay
import dev.kamidanji.moon.domain.cycle.FlowIntensity
import dev.kamidanji.moon.domain.cycle.Mood
import dev.kamidanji.moon.domain.cycle.Symptom
import java.nio.ByteBuffer
import java.time.LocalDate
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BackupCodecTest {
    private val fast = BackupCodec(iterations = BackupFormat.MIN_ITERATIONS)
    private val password = "correct horse battery".toCharArray()

    private val sample = listOf(
        CycleDay(LocalDate.of(2026, 12, 1), FlowIntensity.HEAVY, setOf(Symptom.CRAMPS, Symptom.BACK_PAIN), setOf(Mood.LOW), "Rested.\nSecond line, with \"quotes\" and 😀 and ünïcode."),
        CycleDay(LocalDate.of(2026, 12, 2), FlowIntensity.NONE),
        CycleDay(LocalDate.of(2026, 11, 20), FlowIntensity.SPOTTING, moods = setOf(Mood.CALM, Mood.HAPPY)),
    )
    private val oneDay = listOf(CycleDay(LocalDate.of(2026, 1, 2), FlowIntensity.LIGHT, setOf(Symptom.ACNE), setOf(Mood.SAD), "n"))

    private fun open(file: ByteArray, pw: CharArray = password) = fast.open(file, pw)
    private fun opened(r: BackupOpenResult): List<CycleDay> = (r as? BackupOpenResult.Opened ?: fail("expected Opened but got $r")).let { (r as BackupOpenResult.Opened).days }

    /** A syntactically valid file with a chosen header and arbitrary body, for header-guard tests. */
    private fun craft(version: Int = 1, kdf: Int = 1, iterations: Int = BackupFormat.MIN_ITERATIONS, body: Int = 64): ByteArray {
        val header = ByteBuffer.allocate(BackupFormat.HEADER_BYTES)
            .put(BackupFormat.MAGIC).putShort(version.toShort()).put(kdf.toByte()).putInt(iterations)
            .put(ByteArray(BackupFormat.SALT_BYTES) { 1 }).put(ByteArray(BackupFormat.NONCE_BYTES) { 2 }).array()
        return header + ByteArray(body) { 3 }
    }

    // ---------------------------------------------------------------- round trip

    @Test fun everythingRoundTripsIncludingAwkwardText() {
        val back = opened(open(fast.encrypt(sample, password)))
        assertEquals(sample.sortedBy { it.date }, back)
    }

    @Test fun anEmptyBackupRoundTrips() {
        assertEquals(emptyList<CycleDay>(), opened(open(fast.encrypt(emptyList(), password))))
    }

    @Test fun everySymptomMoodAndFlowValueAndAMaximumNoteRoundTrip() {
        val days = FlowIntensity.entries.mapIndexed { i, f ->
            CycleDay(LocalDate.of(2026, 3, 1 + i), f, Symptom.entries.toSet(), Mood.entries.toSet(), "x".repeat(CycleDay.MAX_NOTE_LENGTH))
        }
        assertEquals(days, opened(open(fast.encrypt(days, password))))
    }

    @Test fun theDefaultIterationCountRoundTripsToo() {
        val codec = BackupCodec()
        assertEquals(oneDay, opened(codec.open(codec.encrypt(oneDay, password), password)))
    }

    @Test fun twoBackupsOfTheSameDataDiffEverywhereThatMatters() {
        val a = fast.encrypt(oneDay, password); val b = fast.encrypt(oneDay, password)
        assertEquals(a.size, b.size)
        assertFalse("salt must be fresh", a.copyOfRange(15, 31).contentEquals(b.copyOfRange(15, 31)))
        assertFalse("nonce must be fresh", a.copyOfRange(31, 43).contentEquals(b.copyOfRange(31, 43)))
        assertFalse(a.copyOfRange(43, a.size).contentEquals(b.copyOfRange(43, b.size)))
    }

    @Test fun theFileHasTheDocumentedLayoutAndDoesNotContainThePlaintext() {
        val file = fast.encrypt(oneDay, password)
        assertArrayEquals("MOONBKUP".toByteArray(), file.copyOfRange(0, 8))
        assertEquals(1, ByteBuffer.wrap(file, 8, 2).short.toInt())
        assertEquals(1, file[10].toInt())
        assertEquals(BackupFormat.MIN_ITERATIONS, ByteBuffer.wrap(file, 11, 4).int)
        val text = String(file, Charsets.ISO_8859_1)
        assertFalse(text.contains("2026-01-02")); assertFalse(text.contains("acne")); assertFalse(text.contains("light"))
    }

    @Test fun theOrderTagsWereChosenInDoesNotChangeTheEncoding() {
        val d = LocalDate.of(2026, 5, 5)
        val a = CycleDay(d, FlowIntensity.LIGHT, linkedSetOf(Symptom.CRAMPS, Symptom.ACNE, Symptom.NAUSEA), linkedSetOf(Mood.SAD, Mood.CALM))
        val b = CycleDay(d, FlowIntensity.LIGHT, linkedSetOf(Symptom.NAUSEA, Symptom.CRAMPS, Symptom.ACNE), linkedSetOf(Mood.CALM, Mood.SAD))
        assertArrayEquals(BackupPayload.encode(listOf(a)), BackupPayload.encode(listOf(b)))
    }

    @Test fun theAuthenticationTagIsTheFullSixteenBytes() {
        val plain = BackupPayload.encode(oneDay)
        assertEquals(BackupFormat.HEADER_BYTES + plain.size + 16, fast.encrypt(oneDay, password).size)
    }

    @Test fun theCallersPasswordArrayIsNeverChanged() {
        val pw = "correct horse battery".toCharArray()
        val file = fast.encrypt(oneDay, pw)
        assertArrayEquals("correct horse battery".toCharArray(), pw)
        open(file, pw)
        assertArrayEquals("correct horse battery".toCharArray(), pw)
    }

    @Test fun theSameDataAlwaysEncodesToTheSameSortedPlaintext() {
        val a = BackupPayload.encode(sample); val b = BackupPayload.encode(sample.reversed())
        assertArrayEquals(a, b)
        val text = String(a, Charsets.UTF_8)
        assertTrue(text.indexOf("2026-11-20") < text.indexOf("2026-12-01"))
    }

    // ---------------------------------------------------------------- password handling

    @Test fun aWrongPasswordIsRefusedWithoutHints() {
        val file = fast.encrypt(sample, password)
        for (wrong in listOf("correct horse batterY", "correct horse battery ", "Correct horse battery", "wrong password here", "x")) {
            assertEquals("for '$wrong'", BackupOpenResult.WrongPasswordOrDamaged, open(file, wrong.toCharArray()))
        }
    }

    @Test fun anEmptyPasswordCannotEncryptAndOpensNothing() {
        try { fast.encrypt(oneDay, CharArray(0)); fail("must refuse") } catch (_: IllegalArgumentException) { }
        assertEquals(BackupOpenResult.WrongPasswordOrDamaged, open(fast.encrypt(oneDay, password), CharArray(0)))
    }

    @Test fun theSamePasswordTypedWithComposedOrDecomposedAccentsOpensTheFile() {
        val composed = "pässwörd-ünïcode-ok".toCharArray()
        val decomposed = "pa\u0308sswo\u0308rd-u\u0308ni\u0308code-ok".toCharArray()
        assertFalse(composed.contentEquals(decomposed))
        val file = fast.encrypt(oneDay, composed)
        assertEquals(oneDay, opened(open(file, decomposed)))
    }

    @Test fun theKeyDerivationMatchesAnIndependentImplementation() {
        // Expected values computed with Python's hashlib.pbkdf2_hmac('sha256', NFKC(password), salt, iterations, 32).
        val salt = ByteArray(16) { it.toByte() }
        fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
        assertEquals("c8d122ecdb9477cd48a6b1750c5985c0b8b05158d040d20517ccdb49865de436", hex(BackupCodec.deriveKey("correct horse battery".toCharArray(), salt, 100_000)))
        assertEquals("bb06c8c0b1dd5bfd4e40f4e297a2d0e64da7ef94b4b8ec20989021c8b41536ad", hex(BackupCodec.deriveKey("correct horse battery".toCharArray(), salt, 600_000)))
        assertEquals("a5cdee6c4e63426c785164f7ca37a8c8ac9e5cf0eef41a630e0452b84967b270", hex(BackupCodec.deriveKey("pässwörd-ünïcode-ok".toCharArray(), salt, 100_000)))
    }

    // ---------------------------------------------------------------- tampering, truncation, junk

    @Test fun flippingAnySingleBitAnywhereInTheFileNeverOpensIt() {
        val file = fast.encrypt(oneDay, password)
        for (i in file.indices) {
            val copy = file.copyOf(); copy[i] = (copy[i].toInt() xor 0x01).toByte()
            val r = open(copy)
            assertFalse("byte $i must not open (got $r)", r is BackupOpenResult.Opened)
        }
    }

    @Test fun tamperingWithTheHeaderIsReportedAsTheRightKindOfProblem() {
        val file = fast.encrypt(oneDay, password)
        fun with(i: Int, v: Int) = file.copyOf().also { it[i] = v.toByte() }
        fun flip(i: Int) = file.copyOf().also { it[i] = (it[i].toInt() xor 0xFF).toByte() }
        assertEquals(BackupOpenResult.NotABackup, open(with(0, 'X'.code)))
        assertEquals(BackupOpenResult.UnsupportedVersion(2), open(with(9, 2)))
        assertEquals(BackupOpenResult.Damaged, open(with(10, 2)))
        assertEquals(BackupOpenResult.WrongPasswordOrDamaged, open(flip(20))) // salt
        assertEquals(BackupOpenResult.WrongPasswordOrDamaged, open(flip(35))) // nonce
    }

    @Test fun everyTruncationIsRefused() {
        val file = fast.encrypt(oneDay, password)
        for (len in 0 until file.size) {
            val r = open(file.copyOf(len))
            assertFalse("length $len must not open (got $r)", r is BackupOpenResult.Opened)
        }
    }

    @Test fun extraBytesAtTheEndAreRefused() {
        val file = fast.encrypt(oneDay, password)
        assertFalse(open(file + byteArrayOf(0)) is BackupOpenResult.Opened)
        assertFalse(open(file + file) is BackupOpenResult.Opened)
    }

    @Test fun thingsThatAreNotBackupsAreSaidToBeNotBackups() {
        assertEquals(BackupOpenResult.NotABackup, open(ByteArray(0)))
        assertEquals(BackupOpenResult.NotABackup, open("hello world, this is not a backup".toByteArray()))
        assertEquals(BackupOpenResult.NotABackup, open(ByteArray(500) { 7 }))
        assertEquals(BackupOpenResult.NotABackup, open("MOONBKU".toByteArray()))
        assertEquals(BackupOpenResult.Damaged, open(BackupFormat.MAGIC + byteArrayOf(0, 1)))
    }

    @Test fun anOversizeFileIsRefusedUnread() {
        assertEquals(BackupOpenResult.TooLarge, open(ByteArray(BackupFormat.MAX_FILE_BYTES + 1)))
    }

    // ---------------------------------------------------------------- hostile headers

    @Test(timeout = 5_000) fun anIterationCountOutsideTheAcceptedRangeIsRefusedBeforeAnyKeyIsDerived() {
        val started = System.nanoTime()
        for (it in listOf(0, 1, 50, BackupFormat.MIN_ITERATIONS - 1, BackupFormat.MAX_ITERATIONS + 1, Int.MAX_VALUE, -1, Int.MIN_VALUE)) {
            assertEquals("iterations $it", BackupOpenResult.Damaged, open(craft(iterations = it)))
        }
        assertTrue("must not compute anything", (System.nanoTime() - started) / 1_000_000 < 1_000)
    }

    @Test fun theBoundariesOfTheAcceptedRangeAreInclusive() {
        // Reaches the decryption step (and fails there), so it must not be Damaged.
        assertEquals(BackupOpenResult.WrongPasswordOrDamaged, open(craft(iterations = BackupFormat.MIN_ITERATIONS)))
    }

    @Test fun unknownVersionsAndKeyDerivationsAreRefused() {
        assertEquals(BackupOpenResult.UnsupportedVersion(0), open(craft(version = 0)))
        assertEquals(BackupOpenResult.UnsupportedVersion(2), open(craft(version = 2)))
        assertEquals(BackupOpenResult.UnsupportedVersion(65535), open(craft(version = 65535)))
        assertEquals(BackupOpenResult.Damaged, open(craft(kdf = 0)))
        assertEquals(BackupOpenResult.Damaged, open(craft(kdf = 2)))
        assertEquals(BackupOpenResult.Damaged, open(craft(kdf = 255)))
    }

    @Test fun theCodecRefusesToBeBuiltWithAnUnsafeIterationCount() {
        for (bad in listOf(0, 1, BackupFormat.MIN_ITERATIONS - 1, BackupFormat.MAX_ITERATIONS + 1)) {
            try { BackupCodec(iterations = bad); fail("$bad accepted") } catch (_: IllegalArgumentException) { }
        }
    }

    // ---------------------------------------------------------------- contents that decrypt but are not acceptable

    private fun sealed(json: String) = fast.encryptPlaintext(json.toByteArray(Charsets.UTF_8), password)
    private fun invalid(json: String): InvalidReason =
        (open(sealed(json)) as? BackupOpenResult.InvalidContent ?: fail("expected InvalidContent for $json")).let { (open(sealed(json)) as BackupOpenResult.InvalidContent).reason }
    private fun day(date: String = "2026-01-02", flow: String = "light", extra: String = "") =
        """{"date":"$date","flow":"$flow"$extra}"""

    @Test fun aWellFormedHandWrittenPayloadIsAccepted() {
        val r = open(sealed("""{"schema":1,"days":[{"date":"2026-01-02","flow":"light","symptoms":["cramps"],"moods":["calm"],"note":"hi"}]}"""))
        assertEquals(listOf(CycleDay(LocalDate.of(2026, 1, 2), FlowIntensity.LIGHT, setOf(Symptom.CRAMPS), setOf(Mood.CALM), "hi")), opened(r))
    }

    @Test fun malformedJsonUnknownFieldsAndMissingFieldsAreRefused() {
        for (bad in listOf("", "not json", "{", "[]", "null", """{"schema":1}""", """{"days":[]}""", """{"schema":1,"days":[],"extra":1}""",
            """{"schema":1,"days":[{"flow":"light"}]}""", """{"schema":1,"days":[{"date":"2026-01-02"}]}""",
            """{"schema":1,"days":[{"date":"2026-01-02","flow":"light","surprise":true}]}""", """{"schema":"1","days":[]}""")) {
            assertEquals("for '$bad'", InvalidReason.Malformed, invalid(bad))
        }
    }

    @Test fun invalidUtf8IsRefused() {
        val r = open(fast.encryptPlaintext(byteArrayOf(0x7B, 0xC3.toByte(), 0x28, 0x7D), password))
        assertEquals(BackupOpenResult.InvalidContent(InvalidReason.Malformed), r)
    }

    @Test fun anUnknownSchemaIsRefused() {
        assertEquals(InvalidReason.UnsupportedSchema, invalid("""{"schema":2,"days":[]}"""))
        assertEquals(InvalidReason.UnsupportedSchema, invalid("""{"schema":0,"days":[]}"""))
    }

    @Test fun badDatesAreRefused() {
        for (d in listOf("2026-1-5", "2026-02-30", "26-01-02", "+2026-01-02", "2026-01-02T00:00", "2026/01/02", "", "yesterday",
            "1899-12-31", "2201-01-01", "2026-13-01", "2026-00-10", " 2026-01-02")) {
            assertEquals("date '$d'", InvalidReason.BadDate, invalid("""{"schema":1,"days":[${day(date = d)}]}"""))
        }
    }

    @Test fun theEdgeDatesAreAccepted() {
        val r = open(sealed("""{"schema":1,"days":[${day("1900-01-01")},${day("2200-12-31")}]}"""))
        assertEquals(2, opened(r).size)
    }

    @Test fun twoEntriesForOneDayAreRefused() {
        assertEquals(InvalidReason.DuplicateDate, invalid("""{"schema":1,"days":[${day()},${day(flow = "heavy")}]}"""))
    }

    @Test fun unknownFlowSymptomAndMoodValuesAreRefusedNotDropped() {
        assertEquals(InvalidReason.UnknownValue, invalid("""{"schema":1,"days":[${day(flow = "extreme")}]}"""))
        assertEquals(InvalidReason.UnknownValue, invalid("""{"schema":1,"days":[${day(extra = ""","symptoms":["telepathy"]""")}]}"""))
        assertEquals(InvalidReason.UnknownValue, invalid("""{"schema":1,"days":[${day(extra = ""","moods":["smug"]""")}]}"""))
        assertEquals(InvalidReason.UnknownValue, invalid("""{"schema":1,"days":[${day(extra = ""","symptoms":["cramps","cramps"]""")}]}"""))
        assertEquals(InvalidReason.UnknownValue, invalid("""{"schema":1,"days":[${day(flow = "LIGHT")}]}"""))
    }

    @Test fun aNoteOverTheLimitIsRefusedAndOneAtTheLimitIsKept() {
        val atLimit = "n".repeat(CycleDay.MAX_NOTE_LENGTH)
        assertEquals(atLimit, opened(open(sealed("""{"schema":1,"days":[${day(extra = ""","note":"$atLimit"""")}]}"""))).single().note)
        assertEquals(InvalidReason.NoteTooLong, invalid("""{"schema":1,"days":[${day(extra = ""","note":"${atLimit}n"""")}]}"""))
    }

    @Test fun moreThanTheMaximumNumberOfDaysIsRefused() {
        val start = LocalDate.of(1950, 1, 1)
        fun json(n: Int) = """{"schema":1,"days":[""" + (0 until n).joinToString(",") { """{"date":"${start.plusDays(it.toLong())}","flow":"none"}""" } + "]}"
        assertEquals(BackupPayload.MAX_DAYS, opened(open(sealed(json(BackupPayload.MAX_DAYS)))).size)
        assertEquals(InvalidReason.TooManyDays, invalid(json(BackupPayload.MAX_DAYS + 1)))
    }

    @Test fun exportingMoreThanTheMaximumIsAProgrammerError() {
        val days = (0..BackupPayload.MAX_DAYS).map { CycleDay(LocalDate.of(1950, 1, 1).plusDays(it.toLong()), FlowIntensity.NONE) }
        try { fast.encrypt(days, password); fail("must refuse") } catch (_: IllegalArgumentException) { }
    }

    @Test fun nothingPartialIsEverReturnedForAFileWithOneBadDayAmongGoodOnes() {
        val r = open(sealed("""{"schema":1,"days":[${day("2026-01-01")},${day("2026-01-02")},${day("2026-01-03", flow = "bogus")}]}"""))
        assertTrue(r is BackupOpenResult.InvalidContent)
    }

    @Test fun aSmallFileIsNotMistakenForOneWithADifferentPassword() {
        // Guards the "tag failure" path from being confused with content validation.
        val file = fast.encrypt(oneDay, password)
        assertNotEquals(BackupOpenResult.NotABackup, open(file, "other password!".toCharArray()))
    }
}
