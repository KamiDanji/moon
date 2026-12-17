package dev.kamidanji.moon

import android.content.Context
import android.net.Uri
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import dev.kamidanji.moon.core.security.ProvisionResult
import dev.kamidanji.moon.core.security.SecurityConfig
import java.io.File
import java.security.KeyStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals

/** A real [AppContainer] over an isolated key set and files, so UI tests never touch Moon's real keys. */
class TestContainer(private val appUpdates: dev.kamidanji.moon.core.common.AppUpdates? = null) {
    val context: Context = ApplicationProvider.getApplicationContext()
    val id = "uitest.${System.nanoTime()}"
    private val storeDir = File(context.noBackupFilesDir, "moon-security-$id")
    private val dbName = "moon-$id.db"
    private val config = SecurityConfig(keyPrefix = id, storeDirectory = storeDir)
    private val scopes = mutableListOf<CoroutineScope>()

    var container: AppContainer = start()
        private set

    private fun start(): AppContainer = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also(scopes::add)
        AppContainer(context, config, dbName, scope, appUpdates).also { it.initialize() }
    }

    /** A new "process" over the same files. */
    fun restart() { container = start() }

    fun provision(pin: String = GOOD_PIN) = runBlocking {
        assertEquals(ProvisionResult.Success, container.keyManager.provision(pin.toCharArray()))
    }

    fun deleteKeystoreEntry(name: String) {
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry("$id.$name.v1")
    }

    fun cleanUp() {
        scopes.forEach { it.cancel() }
        context.deleteDatabase(dbName)
        storeDir.deleteRecursively()
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        listOf("pin.wrap", "pin.pepper", "bio.wrap").forEach { ks.deleteEntry("$id.$it.v1") }
    }

    companion object {
        const val GOOD_PIN = "481516"
        const val WRONG_PIN = "135792"
    }
}

fun ComposeTestRule.waitForText(text: String, timeoutMillis: Long = 20_000) =
    waitUntil(timeoutMillis) { onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

fun ComposeTestRule.waitForTag(tag: String, timeoutMillis: Long = 20_000) =
    waitUntil(timeoutMillis) { onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }

fun ComposeTestRule.enterPin(pin: String) = pin.forEach { onNodeWithContentDescription("Digit $it").performClick() }

    /** Answers every picker request with [answer] and remembers what was asked. */
    class FakeFilePicker : ActivityResultRegistry() {
        var answer: Uri? = null
        val requests = mutableListOf<Any?>()

        /** Runs on the main thread at the moment the picker would appear. */
        var whilePickerIsOnTop: () -> Unit = {}
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
            requests += input
            whilePickerIsOnTop()
            dispatchResult(requestCode, answer)
        }
    }
