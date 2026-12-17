package dev.kamidanji.moon.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import dev.kamidanji.moon.core.updater.PackageFacts
import dev.kamidanji.moon.core.updater.PackageInspector
import dev.kamidanji.moon.core.updater.Sha256
import java.io.File
import java.security.MessageDigest

/**
 * Reads package identity, version and signing certificates through [PackageManager]. It only gathers facts; the
 * decision whether an update is acceptable is made by the pure, unit-tested `PackageVerifier`.
 */
class AndroidPackageInspector(context: Context) : PackageInspector {
    private val context = context.applicationContext
    private val packageManager get() = context.packageManager

    override fun installed(): PackageFacts? = try {
        installedInfo()?.toFacts()
    } catch (e: PackageManager.NameNotFoundException) {
        null
    }

    override fun archive(file: File): PackageFacts? = try {
        archiveInfo(file.path)?.toFacts()
    } catch (e: RuntimeException) {
        null // a corrupt archive must read as "unreadable", never crash the updater
    }

    @Suppress("DEPRECATION")
    private fun installedInfo(): PackageInfo? = when {
        Build.VERSION.SDK_INT >= 33 -> packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(FLAGS.toLong()))
        else -> packageManager.getPackageInfo(context.packageName, FLAGS)
    }

    @Suppress("DEPRECATION")
    private fun archiveInfo(path: String): PackageInfo? = when {
        Build.VERSION.SDK_INT >= 33 -> packageManager.getPackageArchiveInfo(path, PackageManager.PackageInfoFlags.of(FLAGS.toLong()))
        else -> packageManager.getPackageArchiveInfo(path, FLAGS)
    }

    @Suppress("DEPRECATION")
    private fun PackageInfo.toFacts(): PackageFacts {
        val signatures = if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners else signatures
        return PackageFacts(
            packageName = packageName ?: "",
            versionName = versionName ?: "",
            versionCode = if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong(),
            signerSha256 = signatures.orEmpty().map { Sha256.hex(MessageDigest.getInstance("SHA-256").digest(it.toByteArray())) }.toSet(),
        )
    }

    private companion object {
        @Suppress("DEPRECATION")
        val FLAGS = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
    }
}
