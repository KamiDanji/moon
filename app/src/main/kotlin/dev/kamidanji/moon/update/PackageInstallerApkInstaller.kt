package dev.kamidanji.moon.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import dev.kamidanji.moon.core.updater.ApkInstaller
import dev.kamidanji.moon.core.updater.InstallStart
import dev.kamidanji.moon.core.updater.Sha256
import dev.kamidanji.moon.core.updater.StagedUpdate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FileInputStream
import java.io.IOException
import java.security.DigestInputStream
import java.security.MessageDigest

/**
 * Hands a verified APK to Android's [PackageInstaller]. The system shows its own confirmation; Moon cannot
 * install without the user. The file is streamed into the session while being hashed again, and the session is
 * only committed if the hash still equals the one verified at download time.
 */
class PackageInstallerApkInstaller(
    context: Context,
    private val canRequest: (Context) -> Boolean = { it.packageManager.canRequestPackageInstalls() },
) : ApkInstaller {
    private val context = context.applicationContext

    fun canRequestInstalls(): Boolean = canRequest(context)

    /** The system screen where the user allows Moon to install updates. */
    fun unknownSourcesSettingsIntent(): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    override suspend fun install(update: StagedUpdate): InstallStart = withContext(Dispatchers.IO) {
        if (!canRequestInstalls()) return@withContext InstallStart.NeedsUnknownSourcesPermission
        val installer = context.packageManager.packageInstaller
        abandonStaleSessions(installer)

        val size = update.file.length()
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(size)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
        }
        val sessionId = try { installer.createSession(params) } catch (e: IOException) { return@withContext InstallStart.Failed }
        try {
            installer.openSession(sessionId).use { session ->
                val digest = MessageDigest.getInstance("SHA-256")
                DigestInputStream(FileInputStream(update.file), digest).use { input ->
                    session.openWrite(SESSION_FILE_NAME, 0, size).use { out ->
                        input.copyTo(out)
                        session.fsync(out)
                    }
                }
                if (!Sha256.matches(update.sha256, Sha256.hex(digest.digest()))) {
                    session.abandon()
                    return@withContext InstallStart.FileChanged
                }
                InstallEvents.clear()
                session.commit(resultIntentSender(sessionId))
            }
            InstallStart.Started
        } catch (e: IOException) {
            abandonQuietly(installer, sessionId)
            InstallStart.Failed
        } catch (e: SecurityException) {
            abandonQuietly(installer, sessionId)
            InstallStart.Failed
        }
    }

    private fun resultIntentSender(sessionId: Int) = PendingIntent.getBroadcast(
        context,
        sessionId,
        Intent(context, InstallResultReceiver::class.java).setPackage(context.packageName),
        // Must be mutable: the installer adds its status and confirmation intent as extras.
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
    ).intentSender

    private fun abandonStaleSessions(installer: PackageInstaller) {
        installer.mySessions.forEach { abandonQuietly(installer, it.sessionId) }
    }

    private fun abandonQuietly(installer: PackageInstaller, id: Int) {
        try { installer.abandonSession(id) } catch (e: RuntimeException) { /* already gone */ }
    }

    private companion object {
        const val SESSION_FILE_NAME = "moon-update.apk"
    }
}
