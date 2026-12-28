package app.curetto.player.buildlogic

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.kotlin.dsl.dependencies
import org.gradle.kotlin.dsl.getByType

/**
 * Applies Hilt + KSP and the core Hilt artifacts using versions from the root catalog.
 * Modules only add feature-specific processors (for example androidx.hilt:hilt-compiler
 * for @HiltWorker).
 */
class CurettoHiltConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            plugins.apply("com.google.devtools.ksp")
            plugins.apply("com.google.dagger.hilt.android")

            val libs = extensions.getByType<VersionCatalogsExtension>().named("libs")

            dependencies {
                add("implementation", libs.findLibrary("hilt-android").get().get())
                add("ksp", libs.findLibrary("hilt-compiler").get().get())
                // Hilt's processor bundles an older kotlin-metadata-jvm that lags behind
                // the project Kotlin version. Keep it aligned with the catalog Kotlin version.
                add("ksp", libs.findLibrary("kotlin-metadata-jvm").get().get())
            }
        }
    }
}
