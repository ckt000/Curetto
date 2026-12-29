plugins {
    alias(libs.plugins.curetto.android.application)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "app.curetto.addons"

    defaultConfig {
        applicationId = "app.curetto.addons"
        versionCode = 1
        versionName = "1.0.0"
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
