import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Pure Kotlin/JVM on purpose: the backup file format and its encryption are the security-critical part of
// export/import and are unit-tested without a device. Android-specific pieces (the file picker, the database
// transaction) live in :app and :data behind the interfaces defined elsewhere.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    api(project(":domain"))
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
}
