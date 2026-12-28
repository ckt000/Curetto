import app.curetto.player.buildlogic.CurettoBuildMetadata

plugins {
    alias(libs.plugins.curetto.android.application)
    alias(libs.plugins.curetto.android.buildmetadata)
    alias(libs.plugins.kotlin.serialization)
}

// Read through ProviderFactory (exposed by the build-metadata convention plugin) so the
// configuration cache records every value as a build input and the git lookup stays in this
// module instead of travelling through rootProject.extra.
val buildMetadata = extensions.getByType<CurettoBuildMetadata>()

fun stringLiteral(value: String): String = buildString {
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

val releaseKeystorePath =
    buildMetadata.env("CURETTO_KEYSTORE_PATH") ?: buildMetadata.env("APK_SIGN_KEYSTORE_PATH")
val releaseKeystoreFile = releaseKeystorePath?.let { file(it) }
val releaseKeystorePassword =
    buildMetadata.env("CURETTO_KEYSTORE_PASSWORD")
        ?: buildMetadata.env("APK_SIGN_KEYSTORE_PASSWORD")
val releaseKeyAlias =
    buildMetadata.env("CURETTO_KEYSTORE_KEY_ALIAS")
        ?: buildMetadata.env("CURETTO_KEYSTORE_ALIAS")
        ?: buildMetadata.env("CURETTO_KEY_ALIAS")
        ?: buildMetadata.env("APK_SIGN_KEY_ALIAS")
val releaseKeyPassword =
    buildMetadata.env("CURETTO_KEYSTORE_KEY_PASSWORD")
        ?: buildMetadata.env("CURETTO_KEY_PASSWORD")
        ?: buildMetadata.env("APK_SIGN_KEY_PASSWORD")
val anyReleaseSigningEnvSet = releaseKeystorePath != null ||
    releaseKeystorePassword != null ||
    releaseKeyAlias != null ||
    releaseKeyPassword != null
val hasReleaseSigning = if (anyReleaseSigningEnvSet) {
    val missing = buildList {
        when {
            releaseKeystorePath == null -> add("CURETTO_KEYSTORE_PATH/APK_SIGN_KEYSTORE_PATH")
            releaseKeystoreFile?.isFile != true -> {
                add("existing keystore file at $releaseKeystorePath")
            }
        }
        if (releaseKeystorePassword.isNullOrBlank()) {
            add("CURETTO_KEYSTORE_PASSWORD/APK_SIGN_KEYSTORE_PASSWORD")
        }
        if (releaseKeyAlias.isNullOrBlank()) {
            add("CURETTO_KEYSTORE_ALIAS/APK_SIGN_KEY_ALIAS")
        }
        if (releaseKeyPassword.isNullOrBlank()) {
            add("CURETTO_KEYSTORE_KEY_PASSWORD/CURETTO_KEY_PASSWORD/APK_SIGN_KEY_PASSWORD")
        }
    }
    if (missing.isNotEmpty()) {
        throw GradleException(
            "Incomplete release signing configuration; missing: ${missing.joinToString(", ")}"
        )
    }
    true
} else {
    false
}

android {
    namespace = "app.curetto.addons"

    defaultConfig {
        applicationId = "app.curetto.addons"
        versionCode = 1
        versionName = "1.0.0"
        buildConfigField("String", "GIT_SHORT_HASH", stringLiteral(buildMetadata.gitShortHash))
        buildConfigField("String", "GIT_COMMIT_TIME", stringLiteral(buildMetadata.gitCommitTime))
        buildConfigField("String", "BUILD_TIME", stringLiteral(buildMetadata.buildTime))
    }

    @Suppress("UnstableApiUsage")
    androidResources {
        generateLocaleConfig = true
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = releaseKeystoreFile
                storePassword = releaseKeystorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = if (hasReleaseSigning) {
                signingConfigs.getByName("release")
            } else {
                // Personal sideload builds fall back to AGP's default debug keystore
                // (~/.android/debug.keystore), shared with :app so the signature-protected
                // provider keeps working between both APKs.
                signingConfigs.getByName("debug")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
}

androidComponents {
    onVariants { variant ->
        variant.outputs.forEach { output ->
            output.outputFileName.set("Curetto-Addons-${variant.name}.apk")
        }
    }
}

dependencies {
    implementation(project(":core:addon-api"))
    implementation(libs.androidx.activity)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
}

tasks.register("spotlessCheck") {
    group = "verification"
    description = "Runs the root Spotless check, which also scans :bridge-app sources."
    dependsOn(rootProject.tasks.named("spotlessCheck"))
}
