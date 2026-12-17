package dev.kamidanji.moon.core.security.keystore

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import dev.kamidanji.moon.core.security.pure.ThrottleClock

/** Monotonic clock and boot counter for PIN throttling. Wall-clock time is deliberately not used. */
internal class AndroidThrottleClock(context: Context) : ThrottleClock {
    private val resolver = context.applicationContext.contentResolver

    override fun elapsedRealtimeMs(): Long = SystemClock.elapsedRealtime()

    override fun bootCount(): Int = Settings.Global.getInt(resolver, Settings.Global.BOOT_COUNT, 0)
}
