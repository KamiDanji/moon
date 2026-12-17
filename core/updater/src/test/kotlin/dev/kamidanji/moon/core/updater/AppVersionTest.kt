package dev.kamidanji.moon.core.updater

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppVersionTest {
    @Test fun parsesPlainAndPrefixedVersions() {
        assertEquals(AppVersion(1, 2, 3), AppVersion.parse("1.2.3"))
        assertEquals(AppVersion(1, 2, 3), AppVersion.parse("v1.2.3"))
        assertEquals(AppVersion(0, 1, 0), AppVersion.parse("0.1.0"))
    }

    @Test fun rejectsEverythingThatIsNotStrictThreePartVersions() {
        listOf(
            "", "v", "1", "1.2", "1.2.3.4", "1.2.3-beta", "1.2.3+5", "V1.2.3", " 1.2.3", "1.2.3 ", "1.2.x",
            "01.2.3", "1.02.3", "1.2.03", "-1.2.3", "1.2.3\n", "1..3", "9999999.0.0", "1.2.3-debug",
        ).forEach { assertNull("'$it' must be rejected", AppVersion.parse(it)) }
    }

    @Test fun ordersNumericallyNotLexically() {
        assertTrue(AppVersion(1, 10, 0) > AppVersion(1, 9, 9))
        assertTrue(AppVersion(2, 0, 0) > AppVersion(1, 99, 99))
        assertTrue(AppVersion(1, 2, 10) > AppVersion(1, 2, 9))
        assertEquals(0, AppVersion(1, 2, 3).compareTo(AppVersion(1, 2, 3)))
    }

    @Test fun printsWithoutPrefix() = assertEquals("1.2.3", AppVersion(1, 2, 3).toString())
}
