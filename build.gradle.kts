// Root build: declares plugin versions once (from libs.versions.toml) and hosts architecture checks.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
}

// ---------------------------------------------------------------------------------------------
// Architecture guard rails. Run automatically as part of `./gradlew check`.
// ---------------------------------------------------------------------------------------------

/** Allowed project dependencies per module. Anything not listed here fails the build. */
val allowedDependencies: Map<String, Set<String>> = mapOf(
    ":core:common" to emptySet(),
    ":core:designsystem" to emptySet(),
    ":core:database" to setOf(":core:common"),
    ":core:security" to setOf(":core:common"),
    ":core:notifications" to setOf(":core:common"),
    ":core:updater" to emptySet(),
    ":core:backup" to setOf(":domain"),
    ":domain" to setOf(":core:common"),
    ":data" to setOf(":domain", ":core:common", ":core:database"),
    ":feature:home" to setOf(":domain", ":core:common", ":core:designsystem"),
    ":feature:calendar" to setOf(":domain", ":core:common", ":core:designsystem"),
    ":feature:logging" to setOf(":domain", ":core:common", ":core:designsystem"),
    ":feature:insights" to setOf(":domain", ":core:common", ":core:designsystem"),
    ":feature:settings" to setOf(":domain", ":core:common", ":core:designsystem"),
    ":app" to setOf(
        ":core:common", ":core:designsystem", ":core:database", ":core:security", ":core:notifications", ":core:updater", ":core:backup",
        ":domain", ":data",
        ":feature:home", ":feature:calendar", ":feature:logging", ":feature:insights", ":feature:settings",
    ),
)

/** Modules that must stay pure Kotlin/JVM (no Android plugin, no android.* imports). */
val pureJvmModules = setOf(":core:common", ":domain", ":core:updater", ":core:backup")

val projectDependencyRegex = Regex("""project\(\s*"(:[^"]+)"\s*\)""")

fun declaredProjectDependencies(moduleDir: File): Set<String> =
    File(moduleDir, "build.gradle.kts").readText()
        .lineSequence()
        .filterNot { it.trimStart().startsWith("//") }
        .flatMap { projectDependencyRegex.findAll(it).map { m -> m.groupValues[1] } }
        .toSet()

tasks.register("verifyModuleBoundaries") {
    group = "verification"
    description = "Fails if a module depends on something its architecture rules forbid, or if a cycle exists."
    val moduleDirs = allowedDependencies.keys.associateWith { path -> file(path.removePrefix(":").replace(':', '/')) }
    val registered = rootProject.subprojects.map { it.path }.toSet()
    doLast {
        val problems = mutableListOf<String>()

        // Every real module must be covered by the rule table, and vice versa.
        val ruleModules = allowedDependencies.keys
        val leafModules = registered.filter { path -> registered.none { it.startsWith("$path:") } }.toSet()
        (leafModules - ruleModules).forEach { problems += "$it has no entry in allowedDependencies" }
        (ruleModules - registered).forEach { problems += "$it is in allowedDependencies but not in settings.gradle.kts" }

        val graph = mutableMapOf<String, Set<String>>()
        moduleDirs.forEach { (path, dir) ->
            val declared = declaredProjectDependencies(dir)
            graph[path] = declared
            (declared - allowedDependencies.getValue(path)).forEach {
                problems += "$path must not depend on $it"
            }
        }

        // Cycle detection (depth-first).
        val state = mutableMapOf<String, Int>() // 1 = visiting, 2 = done
        fun visit(node: String, trail: List<String>) {
            when (state[node]) {
                2 -> return
                1 -> { problems += "dependency cycle: ${(trail + node).joinToString(" -> ")}"; return }
            }
            state[node] = 1
            graph[node].orEmpty().forEach { visit(it, trail + node) }
            state[node] = 2
        }
        graph.keys.forEach { visit(it, emptyList()) }

        // Pure Kotlin/JVM modules: no Android plugin and no android imports.
        pureJvmModules.forEach { path ->
            val dir = moduleDirs.getValue(path)
            val script = File(dir, "build.gradle.kts").readText()
            if (Regex("""com\.android|libs\.plugins\.android|android\s*\{""").containsMatchIn(script)) {
                problems += "$path applies an Android plugin but must be pure Kotlin/JVM"
            }
            File(dir, "src").walkTopDown().filter { it.extension == "kt" }.forEach { f ->
                if (f.readLines().any { it.trimStart().startsWith("import android.") || it.trimStart().startsWith("import androidx.") }) {
                    problems += "${f.relativeTo(rootDir)} imports android/androidx in a pure Kotlin/JVM module"
                }
            }
        }

        // Pure logic in core:security must not touch Android (keeps it unit-testable on the JVM).
        file("core/security/src/main/kotlin").walkTopDown()
            .filter { it.extension == "kt" && it.parentFile.name == "pure" }
            .forEach { f ->
                if (f.readLines().any { it.trimStart().startsWith("import android.") || it.trimStart().startsWith("import androidx.") }) {
                    problems += "${f.relativeTo(rootDir)} imports android/androidx but lives in a pure package"
                }
            }

        // Feature modules must never reference database/security code, even without a project() dependency.
        moduleDirs.filterKeys { it.startsWith(":feature:") }.forEach { (path, dir) ->
            File(dir, "src").walkTopDown().filter { it.extension == "kt" }.forEach { f ->
                val text = f.readText()
                if ("dev.kamidanji.moon.core.database" in text || "dev.kamidanji.moon.core.security" in text || "androidx.room" in text) {
                    problems += "$path (${f.name}) references database/security internals"
                }
            }
        }

        if (problems.isNotEmpty()) {
            throw GradleException("Module boundary violations:\n" + problems.joinToString("\n") { " - $it" })
        }
        println("Module boundaries OK: ${graph.size} modules, no cycles.")
    }
}

tasks.register("verifyNoPlaintextDatabase") {
    group = "verification"
    description = "Fails if production code can open a Room database without SQLCipher."
    val mainSources = rootProject.fileTree(rootDir) {
        include("**/src/main/**/*.kt")
        exclude("**/build/**")
    }
    doLast {
        val problems = mutableListOf<String>()
        var factoryFound = false
        mainSources.forEach { f ->
            val text = f.readText()
            val creates = Regex("""Room\s*\.\s*(databaseBuilder|inMemoryDatabaseBuilder)""").containsMatchIn(text)
            val isFactory = f.name == "MoonDatabaseFactory.kt"
            if (creates && !isFactory) problems += "${f.relativeTo(rootDir)} builds a Room database outside MoonDatabaseFactory"
            if (isFactory) {
                factoryFound = true
                if (!text.contains("openHelperFactory(")) problems += "MoonDatabaseFactory does not set an openHelperFactory"
                if (!text.contains("SupportOpenHelperFactory")) problems += "MoonDatabaseFactory does not use SQLCipher's SupportOpenHelperFactory"
            }
            if (Regex("""android\.database\.sqlite\.SQLiteOpenHelper|SQLiteDatabase\.openOrCreateDatabase""").containsMatchIn(text)) {
                problems += "${f.relativeTo(rootDir)} uses the platform SQLite API directly"
            }
        }
        if (!factoryFound) problems += "MoonDatabaseFactory.kt not found"
        if (problems.isNotEmpty()) {
            throw GradleException("Plaintext database risk:\n" + problems.joinToString("\n") { " - $it" })
        }
        println("No plaintext database fallback found in production sources.")
    }
}

tasks.register("verifyNoSensitiveLogging") {
    group = "verification"
    description = "Fails if security/database/updater production code logs or prints anything."
    val sources = fileTree(rootDir) {
        include("core/security/src/main/**/*.kt", "core/database/src/main/**/*.kt", "core/updater/src/main/**/*.kt", "core/backup/src/main/**/*.kt", "app/src/main/kotlin/**/update/*.kt", "app/src/main/kotlin/**/backup/*.kt", "core/notifications/src/main/**/*.kt", "app/src/main/kotlin/**/reminders/*.kt")
    }
    doLast {
        val banned = Regex("""android\.util\.Log|\bLog\.[a-z]+\(|\bprintln\(|\bprint\(|printStackTrace|\bTimber\b|System\.(out|err)""")
        val problems = sources.flatMap { f ->
            f.readLines().withIndex()
                .filter { (_, line) -> !line.trimStart().startsWith("//") && !line.trimStart().startsWith("*") && banned.containsMatchIn(line) }
                .map { (i, _) -> "${f.relativeTo(rootDir)}:${i + 1} logs or prints" }
        }
        if (problems.isNotEmpty()) {
            throw GradleException("Logging in sensitive modules:\n" + problems.joinToString("\n") { " - $it" })
        }
        println("No logging in core:security, core:database or update production code.")
    }
}

/** Permissions the app may declare. Anything else fails the build; adding one is a deliberate, reviewed change. */
val allowedPermissions = setOf(
    "android.permission.USE_BIOMETRIC",
    "android.permission.USE_FINGERPRINT",
    "android.permission.INTERNET", // opt-in update check only (core:updater)
    "android.permission.REQUEST_INSTALL_PACKAGES", // hand a verified update to the system installer
    "android.permission.POST_NOTIFICATIONS", // opt-in reminders only (core:notifications)
    "android.permission.RECEIVE_BOOT_COMPLETED", // re-arm reminders after a reboot
)

tasks.register("verifyNetworkConfinement") {
    group = "verification"
    description = "Fails if anything other than :core:updater can use the network, or if the manifest/network config is loosened."
    val sources = fileTree(rootDir) {
        include("**/src/main/**/*.kt", "**/src/main/**/*.java")
        exclude("**/build/**", "core/updater/src/main/**")
    }
    val updaterSources = fileTree(rootDir) { include("core/updater/src/main/**/*.kt"); exclude("**/build/**") }
    val manifests = fileTree(rootDir) { include("**/src/main/AndroidManifest.xml"); exclude("**/build/**") }
    doLast {
        val problems = mutableListOf<String>()
        val networkApis = Regex("""\bjava\.net\.|\bjavax\.net\.|HttpURLConnection|URLConnection|okhttp3?|android\.net\.http|\bServerSocket\b|\bSocket\b|\bWebView\b|\bDownloadManager\b|\bConnectivityManager\b""")
        sources.forEach { f ->
            f.readLines().withIndex()
                .filter { (_, l) -> !l.trimStart().startsWith("//") && !l.trimStart().startsWith("*") && networkApis.containsMatchIn(l) }
                .forEach { (i, _) -> problems += "${f.relativeTo(rootDir)}:${i + 1} uses a network API outside :core:updater" }
        }
        (sources + updaterSources).forEach { f ->
            if (f.readLines().any { !it.trimStart().startsWith("//") && !it.trimStart().startsWith("*") && it.contains("\"http://") }) {
                problems += "${f.relativeTo(rootDir)} contains a cleartext http:// URL"
            }
        }
        manifests.forEach { m ->
            val isApp = m.relativeTo(rootDir).invariantSeparatorsPath == "app/src/main/AndroidManifest.xml"
            val declared = Regex("""<uses-permission[^>]*android:name="([^"]+)"""").findAll(m.readText()).map { it.groupValues[1] }.toList()
            if (!isApp && declared.isNotEmpty()) problems += "${m.relativeTo(rootDir)} declares permissions: library modules must not"
            if (isApp) {
                (declared - allowedPermissions).forEach { problems += "app manifest declares non-allow-listed permission $it" }
                if ("android:networkSecurityConfig" !in m.readText()) problems += "app manifest does not set a networkSecurityConfig"
                if (Regex("""usesCleartextTraffic\s*=\s*"true"""").containsMatchIn(m.readText())) problems += "app manifest enables cleartext traffic"
            }
        }
        val config = file("app/src/main/res/xml/network_security_config.xml")
        if (!config.isFile) problems += "network_security_config.xml is missing" else {
            val text = config.readText()
            if (Regex("""cleartextTrafficPermitted\s*=\s*"true"""").containsMatchIn(text)) problems += "network_security_config allows cleartext traffic"
            if (Regex("""src\s*=\s*"user"""").containsMatchIn(text)) problems += "network_security_config trusts user-installed CAs"
            if (Regex("""<domain-config""").containsMatchIn(text)) problems += "network_security_config adds domain overrides (review required)"
        }
        if (problems.isNotEmpty()) throw GradleException("Network confinement violations:\n" + problems.joinToString("\n") { " - $it" })
        println("Network confined to :core:updater; permissions match the allow-list.")
    }
}

tasks.register("verifyReminderConfinement") {
    group = "verification"
    description = "Fails if exact alarms are used, or if alarms are set anywhere other than the reminder alarm class."
    val sources = fileTree(rootDir) { include("**/src/main/**/*.kt", "**/src/main/**/*.java"); exclude("**/build/**") }
    val manifests = fileTree(rootDir) { include("**/src/main/AndroidManifest.xml"); exclude("**/build/**") }
    doLast {
        val exact = Regex("""\bsetExact\w*\(|\bsetAlarmClock\(|\bsetRepeating\(|\bsetInexactRepeating\(|SCHEDULE_EXACT_ALARM|USE_EXACT_ALARM""")
        val alarmManager = Regex("""\bAlarmManager\b""")
        val problems = mutableListOf<String>()
        sources.forEach { f ->
            val rel = f.relativeTo(rootDir).invariantSeparatorsPath
            f.readLines().withIndex().filter { (_, l) -> !l.trimStart().startsWith("//") && !l.trimStart().startsWith("*") }.forEach { (i, l) ->
                if (exact.containsMatchIn(l)) problems += "$rel:${i + 1} uses an exact or repeating alarm"
                if (alarmManager.containsMatchIn(l) && !rel.endsWith("core/notifications/src/main/kotlin/dev/kamidanji/moon/core/notifications/ReminderAlarms.kt")) {
                    problems += "$rel:${i + 1} uses AlarmManager outside ReminderAlarms.kt"
                }
            }
        }
        manifests.forEach { m ->
            if (Regex("""EXACT_ALARM""").containsMatchIn(m.readText())) problems += "${m.relativeTo(rootDir)} declares an exact-alarm permission"
        }
        if (problems.isNotEmpty()) throw GradleException("Reminder confinement violations:\n" + problems.joinToString("\n") { " - $it" })
        println("Reminders use inexact alarms only, set in one place.")
    }
}

tasks.register("check") {
    group = "verification"
    dependsOn("verifyModuleBoundaries", "verifyNoPlaintextDatabase", "verifyNoSensitiveLogging", "verifyNetworkConfinement", "verifyReminderConfinement")
}
