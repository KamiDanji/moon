package dev.kamidanji.moon

import android.view.WindowManager
import androidx.test.core.app.ActivityScenario
import org.junit.Assert.assertEquals
import org.junit.Test

class WindowSecurityTest {
    @Test fun mainWindowIsFlaggedSecureSoItIsNotCapturedOrShownInRecents() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            var flags = 0
            scenario.onActivity { flags = it.window.attributes.flags }
            assertEquals(WindowManager.LayoutParams.FLAG_SECURE, flags and WindowManager.LayoutParams.FLAG_SECURE)
        }
    }
}
