plugins {
    alias(libs.plugins.curetto.android.application)
    alias(libs.plugins.curetto.android.compose)
    alias(libs.plugins.curetto.android.hilt)
    alias(libs.plugins.kotlin.serialization)
}

android {
    defaultConfig {
        applicationId = "app.curetto.player"
        versionCode = 1
        versionName = "1.0.0"
    }

    testOptions {
        // Instrumented Compose tests are timing sensitive; window animations make them flaky.
        animationsDisabled = true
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

    implementation(libs.androidx.activity.compose)
    // MainActivity extends ComponentActivity and calls enableEdgeToEdge() directly;
    // activity-compose only exposes androidx.activity transitively.
    implementation(libs.androidx.activity)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.datastore)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    // WindowSizeClass is read directly by the adaptive navigation scaffold.
    implementation(libs.androidx.window.core)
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

    ksp(libs.androidx.hilt.compiler)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)

    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit)
}
