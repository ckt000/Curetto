import app.curetto.player.buildlogic.CurettoBuildMetadata

plugins {
    alias(libs.plugins.curetto.android.application)
    alias(libs.plugins.curetto.android.compose)
    alias(libs.plugins.curetto.android.hilt)
    alias(libs.plugins.curetto.android.buildmetadata)
    alias(libs.plugins.androidx.baselineprofile)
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
val hasReleaseSigning = releaseKeystoreFile?.isFile == true &&
    !releaseKeystorePassword.isNullOrBlank() &&
    !releaseKeyAlias.isNullOrBlank() &&
    !releaseKeyPassword.isNullOrBlank()

android {
    defaultConfig {
        applicationId = "app.curetto.player"
        versionCode = 1
        versionName = "1.0.0"
        buildConfigField("String", "GIT_SHORT_HASH", stringLiteral(buildMetadata.gitShortHash))
        buildConfigField("String", "GIT_COMMIT_TIME", stringLiteral(buildMetadata.gitCommitTime))
        buildConfigField("String", "BUILD_TIME", stringLiteral(buildMetadata.buildTime))
    }

    testOptions {
        // Instrumented Compose tests are timing sensitive; window animations make them flaky.
        animationsDisabled = true
    }

    signingConfigs {
        create("debugConfig") {
            storeFile = file("$rootDir/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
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
        debug {
            signingConfig = signingConfigs.getByName("debugConfig")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = if (hasReleaseSigning) {
                signingConfigs.getByName("release")
            } else {
                // Personal sideload builds share the debug keystore with :bridge-app so the
                // signature-protected sort-key provider stays accessible.
                signingConfigs.getByName("debugConfig")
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
}

androidComponents {
    onVariants { variant ->
        variant.outputs.forEach { output ->
            output.outputFileName.set("Curetto-${variant.name}.apk")
        }
    }
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:addon-api"))
    implementation(project(":core:database"))
    implementation(project(":core:datastore"))
    implementation(project(":core:scanner"))
    implementation(project(":core:playback"))
    implementation(project(":core:stats"))
    implementation(project(":core:designsystem"))
    implementation(project(":feature:library"))
    implementation(project(":feature:player"))
    implementation(project(":feature:stats"))
    implementation(project(":feature:settings"))

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material3.navigation.suite)
    implementation(libs.androidx.compose.material3.adaptive)
    implementation(libs.androidx.compose.material3.adaptive.layout)
    implementation(libs.androidx.compose.material3.adaptive.navigation3)
    implementation(libs.androidx.compose.ui.tooling.preview)

    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    // NavigationBackHandler is used directly by the Now Playing overlay scene; navigation3-ui
    // only exposes it transitively.
    implementation(libs.androidx.navigationevent.compose)
    implementation(libs.androidx.hilt.work)
    // work-runtime-ktx has been empty since WorkManager 2.9; CoroutineWorker and Configuration
    // now ship in work-runtime.
    implementation(libs.androidx.work.runtime)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    // Installs the baseline profile that :baselineprofile generates on a device.
    implementation(libs.androidx.profileinstaller)

    ksp(libs.androidx.hilt.compiler)

    // Baseline profiles are produced by the :baselineprofile test module and copied into
    // app/src/main/generated/baselineProfiles by the androidx.baselineprofile plugin.
    baselineProfile(project(":baselineprofile"))

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit)
}
