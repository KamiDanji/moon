package dev.kamidanji.moon.core.updater

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Sha256Test {
    private val abc = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private val name = "moon-1.2.0.apk"

    @Test fun digestMatchesKnownVectors() {
        assertEquals(abc, Sha256.digestHex("abc".toByteArray()))
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", Sha256.digestHex(ByteArray(0)))
        assertEquals(abc, Sha256.digestHex("abc".byteInputStream()))
    }

    @Test fun streamingDigestHandlesInputLargerThanTheBuffer() {
        val data = ByteArray(300_000) { (it % 251).toByte() }
        assertEquals(Sha256.digestHex(data), Sha256.digestHex(data.inputStream()))
    }

    @Test fun parsesBareAndSha256sumFormats() {
        assertEquals(abc, Sha256.parseChecksumFile(abc, name))
        assertEquals(abc, Sha256.parseChecksumFile("$abc\n", name))
        assertEquals(abc, Sha256.parseChecksumFile("$abc  $name\n", name))
        assertEquals(abc, Sha256.parseChecksumFile("$abc *$name", name))
        assertEquals(abc, Sha256.parseChecksumFile(abc.uppercase(), name))
    }

    @Test fun rejectsUntrustworthyChecksumFiles() {
        listOf(
            "", "   ", "abc", abc.dropLast(1), abc + "0", "$abc  other.apk", "$abc  $name  extra",
            "$abc\n$abc", "$abc\n${"0".repeat(64)}", "zz" + abc.drop(2), "<html>$abc</html>", "$abc $name\n$abc $name",
        ).forEach { assertNull("'$it'", Sha256.parseChecksumFile(it, name)) }
    }

    @Test fun matchesIsExactAndCaseInsensitive() {
        assertTrue(Sha256.matches(abc, abc))
        assertTrue(Sha256.matches(abc, abc.uppercase()))
        assertFalse(Sha256.matches(abc, abc.dropLast(1) + "0"))
        assertFalse(Sha256.matches(abc, ""))
        assertFalse(Sha256.matches(abc, abc.dropLast(1)))
    }
}
