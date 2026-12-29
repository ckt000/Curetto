plugins {
    alias(libs.plugins.curetto.android.library)
    alias(libs.plugins.curetto.android.hilt)
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    implementation(project(":core:model"))

    // Typed DataStore<T> types appear in the public Hilt providers of this module.
    api(libs.androidx.datastore)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
