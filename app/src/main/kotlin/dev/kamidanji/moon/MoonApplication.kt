package dev.kamidanji.moon

import android.app.Application
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class MoonApplication : Application() {
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    lateinit var container: AppContainer
        private set

    /**
     * For instrumented tests only: lets a test put its own container behind the manifest-declared receiver, so a real
     * alarm or broadcast reaches test objects instead of Moon's real keys and files. Returns the one it replaced.
     */
    fun replaceContainerForTest(replacement: AppContainer): AppContainer = container.also { container = replacement }

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this, scope = applicationScope)
        applicationScope.launch { container.initialize() }
        // Process-wide foreground/background (not per-Activity): auto-lock must ignore rotations and screen changes.
        ProcessLifecycleOwner.get().lifecycle.addObserver(
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_STOP -> container.onAppBackgrounded()
                    Lifecycle.Event.ON_START -> container.onAppForegrounded()
                    else -> Unit
                }
            },
        )
    }
}
