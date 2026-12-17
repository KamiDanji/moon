package dev.kamidanji.moon.core.security.keystore

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyHolderTest {
    @Test fun startsEmpty() {
        val h = KeyHolder()
        assertFalse(h.isHolding)
        assertNull(h.copy())
    }

    @Test fun returnsIndependentCopies() {
        val h = KeyHolder()
        h.set(byteArrayOf(1, 2, 3))
        val a = h.copy()!!
        a.fill(9)
        assertArrayEquals(byteArrayOf(1, 2, 3), h.copy())
        assertNotSame(h.copy(), h.copy())
    }

    @Test fun clearOverwritesTheHeldArrayWithZeros() {
        val h = KeyHolder()
        val original = byteArrayOf(5, 6, 7, 8)
        h.set(original)
        h.clear()
        assertEquals("held array must be zeroed, not just dereferenced", listOf<Byte>(0, 0, 0, 0), original.toList())
        assertFalse(h.isHolding)
        assertNull(h.copy())
    }

    @Test fun replacingAKeyZeroesTheOldOne() {
        val h = KeyHolder()
        val first = byteArrayOf(1, 1, 1)
        h.set(first)
        h.set(byteArrayOf(2, 2, 2))
        assertEquals(listOf<Byte>(0, 0, 0), first.toList())
        assertArrayEquals(byteArrayOf(2, 2, 2), h.copy())
    }

    @Test fun clearOnEmptyIsHarmless() {
        KeyHolder().clear()
        assertTrue(true)
    }
}
