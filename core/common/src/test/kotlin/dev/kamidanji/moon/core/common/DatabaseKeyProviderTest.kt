package dev.kamidanji.moon.core.common

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertThrows
import org.junit.Test

class DatabaseKeyProviderTest {
    private class FakeProvider(private val key: ByteArray?) : DatabaseKeyProvider {
        override fun getDatabaseKey(): ByteArray = key?.copyOf() ?: throw DatabaseLockedException()
    }

    @Test
    fun lockedProviderThrows() {
        assertThrows(DatabaseLockedException::class.java) { FakeProvider(null).getDatabaseKey() }
    }

    @Test
    fun providerReturnsIndependentCopies() {
        val provider = FakeProvider(byteArrayOf(1, 2, 3))
        val first = provider.getDatabaseKey()
        val second = provider.getDatabaseKey()
        assertNotSame(first, second)
        first.fill(0)
        assertArrayEquals(byteArrayOf(1, 2, 3), second)
    }
}
