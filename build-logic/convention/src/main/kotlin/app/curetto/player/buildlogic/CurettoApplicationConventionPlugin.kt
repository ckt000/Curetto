package app.curetto.player.buildlogic

import com.android.build.api.dsl.ApplicationExtension
import java.io.File
import org.gradle.api.GradleException
import org.gradle.api.JavaVersion
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.getByType

/**
 * Application-module convention. AGP 9 provides Kotlin compilation itself, so the
 * legacy Kotlin Android Gradle plugin is not applied here (or anywhere else in the build).
 */
class CurettoApplicationConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            plugins.apply("com.android.application")
            plugins.apply("curetto.android.buildmetadata")

            val buildMetadata = extensions.getByType<CurettoBuildMetadata>()
            val releaseSigning = resolveReleaseSigning(buildMetadata)

            extensions.configure<ApplicationExtension> {
                namespace = "app.curetto.player"
                // Compose 1.13 (BOM 2026.12.00) publishes AAR metadata that requires
                // platform 37.2; the base API level stays 37.
                compileSdk = 37
                compileSdkMinor = 2

                defaultConfig {
                    minSdk = 37
                    targetSdk = 37
                    buildConfigField(
                        "String",
                        "GIT_SHORT_HASH",
                        stringLiteral(buildMetadata.gitShortHash)
                    )
                    buildConfigField(
                        "String",
                        "GIT_COMMIT_TIME",
                        stringLiteral(buildMetadata.gitCommitTime)
                    )
                    buildConfigField(
                        "String",
                        "BUILD_TIME",
                        stringLiteral(buildMetadata.buildTime)
                    )
                    // Package only 64-bit ARM native libraries (from AndroidX AARs) to keep
                    // release APKs smaller; no x86/x86_64 or 32-bit ARM variants.
                    ndk {
                        abiFilters += "arm64-v8a"
                    }
                }

                signingConfigs {
                    if (releaseSigning != null) {
                        create("release") {
                            storeFile = releaseSigning.storeFile
                            storePassword = releaseSigning.storePassword
                            keyAlias = releaseSigning.keyAlias
                            keyPassword = releaseSigning.keyPassword
                        }
                    }
                }

                buildTypes {
                    getByName("release") {
                        isMinifyEnabled = true
                        isShrinkResources = true
                        signingConfig = if (releaseSigning != null) {
                            signingConfigs.getByName("release")
                        } else {
                            // Personal sideload builds fall back to AGP's default debug keystore
                            // (~/.android/debug.keystore), shared between :app and :bridge-app so
                            // the signature-protected provider stays accessible.
                            signingConfigs.getByName("debug")
                        }
                        proguardFiles(
                            getDefaultProguardFile("proguard-android-optimize.txt"),
                            "proguard-rules.pro"
                        )
                    }
                }

                @Suppress("UnstableApiUsage")
                androidResources {
                    generateLocaleConfig = true
                }

                compileOptions {
                    sourceCompatibility = JavaVersion.VERSION_21
                    targetCompatibility = JavaVersion.VERSION_21
                }

                buildFeatures {
                    buildConfig = true
                }

                lint {
                    lintConfig = file("$rootDir/lint.xml")
                    abortOnError = true
                    checkReleaseBuilds = true
                    // An application module owns the whole dependency graph, so lint checks
                    // Android library modules as well; pure-JVM modules (:core:addon-api,
                    // :core:model) are treated as external dependencies and not analyzed.
                    checkDependencies = true
                }

                packaging {
                    resources {
                        excludes += "/META-INF/{AL2.0,LGPL2.1}"
                    }
                }
            }
        }
    }
}

private data class ReleaseSigningConfig(
    val storeFile: File,
    val storePassword: String,
    val keyAlias: String,
    val keyPassword: String
)

private fun Project.resolveReleaseSigning(
    buildMetadata: CurettoBuildMetadata
): ReleaseSigningConfig? {
    val keystorePath =
        buildMetadata.env("CURETTO_KEYSTORE_PATH") ?: buildMetadata.env("APK_SIGN_KEYSTORE_PATH")
    val keystoreFile = keystorePath?.trim()?.let { rawPath ->
        val candidate = File(rawPath)
        if (candidate.isAbsolute) candidate else rootDir.resolve(candidate)
    }
    val keystorePassword =
        buildMetadata.env("CURETTO_KEYSTORE_PASSWORD")
            ?: buildMetadata.env("APK_SIGN_KEYSTORE_PASSWORD")
    val keyAlias =
        buildMetadata.env("CURETTO_KEYSTORE_KEY_ALIAS")
            ?: buildMetadata.env("CURETTO_KEYSTORE_ALIAS")
            ?: buildMetadata.env("CURETTO_KEY_ALIAS")
            ?: buildMetadata.env("APK_SIGN_KEY_ALIAS")
    val keyPassword =
        buildMetadata.env("CURETTO_KEYSTORE_KEY_PASSWORD")
            ?: buildMetadata.env("CURETTO_KEY_PASSWORD")
            ?: buildMetadata.env("APK_SIGN_KEY_PASSWORD")
    val anySet = keystorePath != null ||
        keystorePassword != null ||
        keyAlias != null ||
        keyPassword != null
    if (!anySet) return null

    val missing = buildList {
        when {
            keystorePath == null -> add("CURETTO_KEYSTORE_PATH/APK_SIGN_KEYSTORE_PATH")
            keystoreFile?.isFile != true -> add("existing keystore file at $keystorePath")
        }
        if (keystorePassword.isNullOrBlank()) {
            add("CURETTO_KEYSTORE_PASSWORD/APK_SIGN_KEYSTORE_PASSWORD")
        }
        if (keyAlias.isNullOrBlank()) {
            add("CURETTO_KEYSTORE_ALIAS/APK_SIGN_KEY_ALIAS")
        }
        if (keyPassword.isNullOrBlank()) {
            add("CURETTO_KEYSTORE_KEY_PASSWORD/CURETTO_KEY_PASSWORD/APK_SIGN_KEY_PASSWORD")
        }
    }
    if (missing.isNotEmpty()) {
        throw GradleException(
            "Incomplete release signing configuration; missing: ${missing.joinToString(", ")}"
        )
    }

    return ReleaseSigningConfig(
        storeFile = checkNotNull(keystoreFile),
        storePassword = checkNotNull(keystorePassword),
        keyAlias = checkNotNull(keyAlias),
        keyPassword = checkNotNull(keyPassword)
    )
}

private fun stringLiteral(value: String): String = buildString {
    append('"')
    value.forEach { char ->
        when (char) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (char < ' ') append("\\u%04x".format(char.code)) else append(char)
        }
    }
    append('"')
}
