package dev.kamidanji.moon

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.platform.app.InstrumentationRegistry
import dev.kamidanji.moon.core.common.ReminderPrefs
import dev.kamidanji.moon.core.common.ReminderRecord
import dev.kamidanji.moon.core.notifications.AndroidReminderAlarms
import dev.kamidanji.moon.core.notifications.AndroidReminderNotifier
import dev.kamidanji.moon.core.notifications.MoonNotificationChannels
import dev.kamidanji.moon.core.notifications.ReminderAlarms
import dev.kamidanji.moon.core.notifications.ReminderKind
import dev.kamidanji.moon.core.security.ResetResult
import dev.kamidanji.moon.core.security.keystore.ReminderStore
import dev.kamidanji.moon.reminders.ReminderInputs
import dev.kamidanji.moon.reminders.ReminderReceiver
import dev.kamidanji.moon.reminders.ReminderRecordStore
import dev.kamidanji.moon.reminders.ReminderService
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Reminders against the real Android pieces: the encrypted record in a real Keystore-backed store, real alarms, real
 * notifications and the real manifest-declared receiver. Keys and files are isolated (see [TestContainer]).
 */
class ReminderAndroidTest {
    private val env = TestContainer()
    private val context = env.context
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private lateinit var store: ReminderStore
    private lateinit var service: ReminderService
    private val realAlarms by lazy { AndroidReminderAlarms(context, ReminderReceiver::class.java) }
    private var replaced: AppContainer? = null

    private fun adapter() = object : ReminderRecordStore {
        override fun read() = store.read()
        override fun write(record: ReminderRecord) = store.write(record)
    }

    @Before fun setUp() {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        env.provision() // creates the Keystore key the record is sealed under
        store = ReminderStore(context, env.config)
        // The container's own service, exactly as the app wires it. Its watcher starts as soon as the database opens.
        service = env.container.reminders
        waitFor(what = "the database to open") { env.container.database.value != null }
        Thread.sleep(1500) // let the watcher's first pass finish so it cannot overwrite an alarm a test arms by hand
        manager.cancelAll()
    }

    @After fun tearDown() {
        ReminderKind.entries.forEach { realAlarms.arm(it, null) }
        manager.cancelAll()
        replaced?.let { (context.applicationContext as MoonApplication).replaceContainerForTest(it) }
        env.cleanUp()
    }

    private fun armed(kind: ReminderKind): Boolean = PendingIntent.getBroadcast(
        context, kind.requestCode, Intent(context, ReminderReceiver::class.java).setAction(kind.action),
        PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
    ) != null

    private fun shown(kind: ReminderKind) = manager.activeNotifications.firstOrNull { it.id == kind.notificationId }

    private fun waitFor(timeoutMs: Long = 20_000, what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!condition()) { check(System.currentTimeMillis() < end) { "timed out waiting for $what" }; Thread.sleep(100) }
    }

    private val daily = ReminderPrefs(dailyEnabled = true, dailyMinuteOfDay = 20 * 60)
    private val today = LocalDate.now()
    private val noData get() = ReminderInputs(LocalDate.now(), false, null)

    // ------------------------------------------------------------------ storage and alarms

    @Test fun settingsAreStoredEncryptedAndSurviveARestart() = runBlocking {
        service.refresh(noData)
        service.updatePrefs { daily.copy(headsUpEnabled = true, headsUpLeadDays = 3) }
        val reopened = ReminderStore(context, env.config).read()
        assertEquals(daily.copy(headsUpEnabled = true, headsUpLeadDays = 3), reopened!!.prefs)
        assertEquals(reopened.prefs, service.prefs())
    }

    @Test fun turningADailyReminderOnArmsARealAlarmAndOffCancelsIt() = runBlocking {
        assertFalse(armed(ReminderKind.Daily))
        service.refresh(noData)
        service.updatePrefs { daily }
        assertTrue("alarm armed", armed(ReminderKind.Daily))
        assertFalse(armed(ReminderKind.HeadsUp))
        service.updatePrefs { it.copy(dailyEnabled = false) }
        assertFalse("alarm cancelled", armed(ReminderKind.Daily))
    }

    @Test fun eraseAndResetRemovesTheRecord() = runBlocking {
        service.updatePrefs { daily }
        assertNotNull(store.read())
        assertEquals(ResetResult.Success, env.container.keyManager.eraseAndReset())
        assertNull(ReminderStore(context, env.config).read())
    }

    // ------------------------------------------------------------------ notifications

    @Test fun theNotificationIsGenericAndHiddenOnTheLockScreen() = runBlocking {
        service.updatePrefs { daily }
        service.onAlarm(ReminderKind.Daily)
        val n = shown(ReminderKind.Daily)
        assertNotNull("the notification was posted", n)
        assertEquals(MoonNotificationChannels.REMINDERS, n!!.notification.channelId)
        assertEquals(Notification.VISIBILITY_SECRET, n.notification.visibility)
        assertEquals("Moon reminder", n.notification.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("Time to log your day.", n.notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertNotNull("tapping it opens Moon", n.notification.contentIntent)
        val channel = manager.getNotificationChannel(MoonNotificationChannels.REMINDERS)
        // The channel is created asking for SECRET. Android may report it as "no override" (defer to the notification),
        // which is still secret because every notification sets SECRET itself (asserted above).
        assertTrue(channel.lockscreenVisibility == Notification.VISIBILITY_SECRET || channel.lockscreenVisibility == -1000 /* Notification.VISIBILITY_NO_OVERRIDE */)
        assertFalse(channel.canShowBadge())
    }

    @Test fun nothingIsPostedWhenTheDayIsAlreadyLogged() = runBlocking {
        service.refresh(ReminderInputs(LocalDate.now(), true, null))
        service.updatePrefs { daily }
        service.onAlarm(ReminderKind.Daily)
        assertNull(shown(ReminderKind.Daily))
        assertTrue("tomorrow's alarm is armed", armed(ReminderKind.Daily))
    }

    // ------------------------------------------------------------------ the real receiver

    private fun installContainerWithMyService() {
        replaced = (context.applicationContext as MoonApplication).replaceContainerForTest(env.container)
    }

    @Test fun theDeclaredReceiverIsNotExportedAndListensForTheRightBroadcasts() {
        val info = context.packageManager.getReceiverInfo(
            android.content.ComponentName(context, ReminderReceiver::class.java), PackageManager.GET_META_DATA,
        )
        assertFalse("must not be exported", info.exported)
        for (action in listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_TIME_CHANGED)) {
            val found = context.packageManager.queryBroadcastReceivers(Intent(action).setPackage(context.packageName), 0)
            assertTrue("$action is delivered to the receiver", found.any { it.activityInfo.name == ReminderReceiver::class.java.name })
        }
    }

    @Test fun theManifestDeclaresOnlyTheTwoNewPermissionsAndNoExactAlarmOne() {
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        val declared = info.requestedPermissions!!.toSet()
        assertTrue(Manifest.permission.POST_NOTIFICATIONS in declared)
        assertTrue(Manifest.permission.RECEIVE_BOOT_COMPLETED in declared)
        assertTrue(declared.none { it.contains("EXACT_ALARM") })
    }

    @Test fun anExplicitBroadcastReachesTheReceiverWhichPostsAndArmsTomorrow() = runBlocking {
        service.updatePrefs { daily }
        installContainerWithMyService()
        context.sendBroadcast(Intent(context, ReminderReceiver::class.java).setAction(ReminderKind.Daily.action))
        waitFor(what = "the notification") { shown(ReminderKind.Daily) != null }
        assertTrue(armed(ReminderKind.Daily))
    }

    @Test fun aRealAlarmWakesTheReceiverAndPostsTheNotification() = runBlocking {
        service.updatePrefs { daily }
        installContainerWithMyService()
        realAlarms.arm(ReminderKind.Daily, Instant.now().plusSeconds(3))
        waitFor(timeoutMs = 90_000, what = "the alarm to fire") { shown(ReminderKind.Daily) != null }
        waitFor(what = "tomorrow's alarm") { armed(ReminderKind.Daily) }
    }

    @Test fun aBroadcastWithNoStoredRecordArmsNothing() {
        installContainerWithMyService()
        shell("am broadcast -a android.intent.action.BOOT_COMPLETED -p ${context.packageName}")
        Thread.sleep(1500)
        assertFalse(armed(ReminderKind.Daily)); assertFalse(armed(ReminderKind.HeadsUp))
    }

    @Test fun anUnknownActionIsIgnored() = runBlocking {
        service.updatePrefs { daily }
        installContainerWithMyService()
        ReminderKind.entries.forEach { realAlarms.arm(it, null) }
        context.sendBroadcast(Intent(context, ReminderReceiver::class.java).setAction("dev.kamidanji.moon.action.SOMETHING_ELSE"))
        Thread.sleep(1500)
        assertFalse(armed(ReminderKind.Daily)); assertNull(shown(ReminderKind.Daily))
    }

    private fun shell(command: String) {
        val pfd = instrumentation.uiAutomation.executeShellCommand(command)
        java.io.FileInputStream(pfd.fileDescriptor).use { it.readBytes() }
        pfd.close()
    }
}
