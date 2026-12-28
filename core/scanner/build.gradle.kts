plugins {
    alias(libs.plugins.curetto.android.library)
    alias(libs.plugins.curetto.android.hilt)
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:database"))
    implementation(project(":core:datastore"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.room3.runtime)
    // work-runtime-ktx has been empty since WorkManager 2.9; CoroutineWorker now ships in
    // work-runtime.
    implementation(libs.androidx.work.runtime)
    implementation(libs.androidx.hilt.work)
    // Pager, PagingConfig, PagingData and PagingData.map come from paging-common, which
    // :core:database and :core:model both expose as api.
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    ksp(libs.androidx.hilt.compiler)

    testImplementation(libs.junit)
    testImplementation(libs.kxml2)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
}
