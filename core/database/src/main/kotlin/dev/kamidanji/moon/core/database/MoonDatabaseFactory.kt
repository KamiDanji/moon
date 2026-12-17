package dev.kamidanji.moon.core.database

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteOpenHelper
import dev.kamidanji.moon.core.common.DatabaseKeyProvider
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

/**
 * The only place in production code that creates a [MoonDatabase].
 *
 * Every database is opened through SQLCipher with a key from a [DatabaseKeyProvider]. There is no
 * overload, default or fallback that opens an unencrypted database. The Gradle task
 * `verifyNoPlaintextDatabase` enforces this.
 *
 * Key lifetime: SQLCipher keeps the passphrase array referenced for as long as the database is open
 * (every new pooled connection re-keys from it), so it cannot be wiped earlier. It is zeroed as soon as
 * the database is closed. A closed database therefore cannot be reopened with its old key.
 */
object MoonDatabaseFactory {

    fun create(
        context: Context,
        keyProvider: DatabaseKeyProvider,
        name: String = MoonDatabase.NAME,
    ): MoonDatabase {
        System.loadLibrary("sqlcipher")
        val key = keyProvider.getDatabaseKey() // throws DatabaseLockedException when locked
        return Room.databaseBuilder(context.applicationContext, MoonDatabase::class.java, name)
            .openHelperFactory(KeyWipingOpenHelperFactory(SupportOpenHelperFactory(key), key))
            .addMigrations(*MoonMigrations.ALL)
            .build()
    }
}

/** Delegates to SQLCipher and zeroes [key] after the helper (and so every connection) has been closed. */
private class KeyWipingOpenHelperFactory(
    private val delegate: SupportSQLiteOpenHelper.Factory,
    private val key: ByteArray,
) : SupportSQLiteOpenHelper.Factory {
    override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper {
        val helper = delegate.create(configuration)
        return object : SupportSQLiteOpenHelper by helper {
            override fun close() {
                try {
                    helper.close()
                } finally {
                    key.fill(0)
                }
            }
        }
    }
}
