package dev.kamidanji.moon.core.security.keystore

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.rules.ExternalResource

/** Gives each test its own isolated Keystore aliases and storage directory, and removes them afterwards. */
internal class KeystoreTestRule : ExternalResource() {
    val context: Context = ApplicationProvider.getApplicationContext()
    private val id = "test.${System.nanoTime()}"
    val aliases = KeyAliases(prefix = id)
    val otherAliases = KeyAliases(prefix = "$id.other")
    val keys = KeystoreKeys(aliases)
    val otherKeys = KeystoreKeys(otherAliases)
    val storeDir = File(context.noBackupFilesDir, "moon-security-test-$id")
    fun newStore() = SecureFileStore(storeDir)

    override fun after() {
        keys.deleteAll()
        otherKeys.deleteAll()
        newStore().deleteAll()
        storeDir.deleteRecursively()
    }
}

internal const val REPORT_TAG = "MoonKeystoreReport"
