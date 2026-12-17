package dev.kamidanji.moon

import android.content.Context
import dev.kamidanji.moon.core.database.MoonDatabase
import dev.kamidanji.moon.core.database.MoonDatabaseFactory
import dev.kamidanji.moon.data.RoomCycleRepository
import dev.kamidanji.moon.domain.cycle.CycleRepository
import dev.kamidanji.moon.domain.cycle.CycleUseCases
import dev.kamidanji.moon.core.security.AppLockState
import dev.kamidanji.moon.core.security.AutoLockController
import dev.kamidanji.moon.core.security.AutoLockSettings
import dev.kamidanji.moon.backup.BackupManager
import dev.kamidanji.moon.backup.ContentResolverBackupFiles
import dev.kamidanji.moon.core.common.AppUpdates
import dev.kamidanji.moon.core.common.DataBackup
import dev.kamidanji.moon.core.common.SecuritySettings
import dev.kamidanji.moon.core.security.BiometricAuthorizer
import dev.kamidanji.moon.core.security.DatabaseKeyManager
import dev.kamidanji.moon.core.security.KeyManagerSecuritySettings
import dev.kamidanji.moon.core.security.InMemoryAppLockState
import dev.kamidanji.moon.core.security.SecurityConfig
import dev.kamidanji.moon.core.security.SecurityState
import dev.kamidanji.moon.core.security.createDatabaseKeyManager
import dev.kamidanji.moon.core.updater.UpdateHttpClient
import dev.kamidanji.moon.core.updater.UpdateManager
import dev.kamidanji.moon.core.updater.UpdateSource
import dev.kamidanji.moon.update.AndroidPackageInspector
import dev.kamidanji.moon.update.InstallEvents
import dev.kamidanji.moon.update.ManagerAppUpdates
import dev.kamidanji.moon.update.PackageInstallerApkInstaller
import java.io.File
import dev.kamidanji.moon.core.security.elapsedRealtimeMillis
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import dev.kamidanji.moon.core.common.ReminderRecord
import dev.kamidanji.moon.core.notifications.AndroidReminderAlarms
import dev.kamidanji.moon.core.notifications.AndroidReminderNotifier
import dev.kamidanji.moon.core.security.keystore.ReminderStore
import dev.kamidanji.moon.reminders.ReminderReceiver
import dev.kamidanji.moon.reminders.ReminderRecordStore
import dev.kamidanji.moon.reminders.ReminderService
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Lightweight manual dependency container (composition root).
 *
 * It owns the security wiring: the [DatabaseKeyManager], the auto-lock controller, and the coordinator
 * that keeps the encrypted database open exactly while the app is unlocked:
 *
 *  - [SecurityState.Unlocked]    -> open the SQLCipher database with the manager's key, fully, at once;
 *  - any other state (lock, recovery, reset) -> close it.
 *
 * If the database cannot be opened with a correct key (corrupt file, wrong key), the container fails
 * closed: it locks again and sets [databaseOpenFailed]. It never falls back to an unencrypted database
 * and never deletes the file by itself.
 *
 * [securityConfig] and [databaseName] default to production values; tests override them.
 */
class AppContainer(
    private val context: Context,
    private val securityConfig: SecurityConfig = SecurityConfig(),
    private val databaseName: String = MoonDatabase.NAME,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val appUpdatesOverride: AppUpdates? = null,
    private val dataBackupOverride: DataBackup? = null,
    private val remindersOverride: ReminderService? = null,
) {
    val lockState: AppLockState = InMemoryAppLockState()
    val autoLockSettings = AutoLockSettings(context, securityConfig)

    private val _database = MutableStateFlow<MoonDatabase?>(null)

    /** The open database, or null whenever the app is locked. Never exposes a closed database. */
    val database: StateFlow<MoonDatabase?> = _database.asStateFlow()

    private val _databaseOpenFailed = MutableStateFlow(false)
    val databaseOpenFailed: StateFlow<Boolean> = _databaseOpenFailed.asStateFlow()

    /** Completes when [keyManager] is ready. UI waits for this before deciding which screen to show. */
    val initialization = CompletableDeferred<Unit>()

    private val initializeMutex = Mutex()
    private val openMutex = Mutex()

    @Volatile private var manager: DatabaseKeyManager? = null
    @Volatile private var autoLock: AutoLockController? = null

    /**
     * Supplies the biometric prompt for the screen currently shown, or null if there is none. Set by the UI only
     * while it is on screen (so no Activity is retained).
     */
    @Volatile var settingsAuthorizer: BiometricAuthorizer? = null

    /** Update check/download. Independent of the lock state and of the database: it never touches cycle data. */
    val updateManager: UpdateManager by lazy {
        UpdateManager(UpdateHttpClient(), UpdateSource.Moon, AndroidPackageInspector(context), File(context.cacheDir, "updates"))
    }

    val apkInstaller: PackageInstallerApkInstaller by lazy { PackageInstallerApkInstaller(context) }

    /** What Settings uses for updates. Tests may supply their own through [appUpdatesOverride]. */
    val appUpdates: AppUpdates by lazy {
        appUpdatesOverride ?: ManagerAppUpdates(updateManager, apkInstaller, AndroidPackageInspector(context), InstallEvents.last, scope)
    }

    /** The security preferences Settings may use. Available once [initialize] has completed. */
    val securitySettings: SecuritySettings by lazy {
        KeyManagerSecuritySettings(
            manager = keyManager,
            readAutoLock = autoLockSettings::get,
            writeAutoLock = autoLockSettings::set,
            authorizer = { settingsAuthorizer },
        )
    }

    /** The cycle data store. Follows the database as the app locks and unlocks. */
    val cycleRepository: CycleRepository by lazy { LiveCycleRepository(database) { RoomCycleRepository(it.cycleDayDao()) } }

    /** What the cycle screens use. */
    val cycleUseCases: CycleUseCases by lazy { CycleUseCases(cycleRepository) }

    /** Encrypted export and import for Settings. Works only while unlocked. Tests may supply their own. */
    val dataBackup: DataBackup by lazy { dataBackupOverride ?: BackupManager(
            cycleRepository, ContentResolverBackupFiles(context),
            pickerOpened = { autoLock?.systemPickerOpened() }, pickerClosed = { autoLock?.systemPickerClosed() },
        )
    }

    /**
     * Reminder alarms and notifications. Alarms can fire while the app is locked, so this works from an encrypted
     * record and never from the database; it only reads the database (through [cycleRepository]) while unlocked.
     */
    val reminders: ReminderService by lazy {
        remindersOverride ?: run {
            val store = ReminderStore(context, securityConfig)
            val notifier = AndroidReminderNotifier(context).also { it.ensureChannel() }
            ReminderService(
                store = object : ReminderRecordStore {
                    override fun read() = store.read()
                    override fun write(record: ReminderRecord) = store.write(record)
                },
                alarms = AndroidReminderAlarms(context, ReminderReceiver::class.java),
                notifier = notifier,
            )
        }
    }

    val keyManager: DatabaseKeyManager get() = checkNotNull(manager) { "AppContainer.initialize() has not completed" }

    suspend fun initialize() {
        initializeMutex.withLock { initializeLocked() }
    }

    private suspend fun initializeLocked() {
        if (manager != null) return
        val created = createDatabaseKeyManager(
            context = context,
            lockState = lockState,
            config = securityConfig,
            existingData = { context.getDatabasePath(databaseName).exists() },
            eraseData = {
                closeDatabase()
                withContext(Dispatchers.IO) { context.deleteDatabase(databaseName) } // main file, -wal, -shm and -journal
            },
        )
        autoLock = AutoLockController(created, autoLockSettings::get, ::elapsedRealtimeMillis, scope)
        manager = created
        scope.launch { created.state.collect { onSecurityState(it) } }
        // Reminders follow the data while it can be read, and stop when the app locks.
        scope.launch { database.collectLatest { db -> if (db != null) reminders.watch(cycleRepository) } }
        initialization.complete(Unit)
    }

    /** Called by the process lifecycle observer when the whole app leaves the screen. */
    fun onAppBackgrounded() { autoLock?.onBackgrounded() }

    fun onAppForegrounded() { autoLock?.onForegrounded() }

    private suspend fun onSecurityState(state: SecurityState) {
        when (state) {
            SecurityState.Unlocked -> openDatabase()
            else -> closeDatabase()
        }
    }

    private suspend fun openDatabase() {
        openMutex.withLock { openDatabaseLocked() }
    }

    private suspend fun openDatabaseLocked() {
        if (_database.value != null) return
        val opened = withContext(Dispatchers.IO) {
            try {
                MoonDatabaseFactory.create(context, keyManager, databaseName).also {
                    it.openHelper.writableDatabase // open now, so the key copy is consumed immediately
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }
        when {
            opened == null -> {
                _databaseOpenFailed.value = true
                keyManager.lock() // fail closed
            }
            keyManager.state.value != SecurityState.Unlocked -> opened.close() // locked while we were opening
            else -> {
                _databaseOpenFailed.value = false
                _database.value = opened
            }
        }
    }

    private suspend fun closeDatabase() {
        openMutex.withLock { closeDatabaseLocked() }
    }

    private suspend fun closeDatabaseLocked() {
        val db = _database.value ?: return
        _database.value = null
        withContext(Dispatchers.IO) { db.close() }
    }
}
