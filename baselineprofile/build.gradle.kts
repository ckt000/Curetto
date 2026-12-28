plugins {
    alias(libs.plugins.android.test)
    alias(libs.plugins.androidx.baselineprofile)
}

android {
    namespace = "app.curetto.player.baselineprofile"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        minSdk = 37
    }

    // The module that the baseline profile is generated for.
    targetProjectPath = ":app"
}

dependencies {
    implementation(libs.androidx.test.ext.junit)
    implementation(libs.androidx.test.runner)
    implementation(libs.androidx.benchmark.macro.junit4)
}

baselineProfile {
    // A rooted device, an emulator or an API 33+ device is required; set
    // `managedDevices += "<name>"` and `useConnectedDevices = false` to use a Gradle managed
    // device instead.
    useConnectedDevices = true
}
