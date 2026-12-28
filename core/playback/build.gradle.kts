plugins {
    alias(libs.plugins.curetto.android.library)
    alias(libs.plugins.curetto.android.hilt)
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:database"))
    implementation(project(":core:datastore"))

    implementation(libs.androidx.core.ktx)

    // CurettoPlaybackService is an @AndroidEntryPoint MediaSessionService, so Hilt aggregates its
    // generated injector into the :app component; Media3 stays on the compile classpath of
    // consumers until that generated reference can be verified by a build.
    api(libs.androidx.media3.exoplayer)
    api(libs.androidx.media3.session)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.guava)
    // ArtworkBitmapLoader builds Media3's ListenableFuture with MoreExecutors.
    implementation(libs.guava)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
