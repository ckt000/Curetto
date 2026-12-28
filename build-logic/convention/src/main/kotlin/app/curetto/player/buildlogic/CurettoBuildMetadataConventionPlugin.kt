package app.curetto.player.buildlogic

import org.gradle.api.Plugin
import org.gradle.api.Project

/**
 * Registers the `curettoBuildMetadata` extension that exposes the git hash, commit time and
 * build time of the current build. Application modules read it instead of reaching into
 * `rootProject.extra`, which keeps the build free of cross-project configuration and keeps
 * every value readable by the configuration cache.
 */
class CurettoBuildMetadataConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        target.extensions.add("curettoBuildMetadata", CurettoBuildMetadata(target.providers))
    }
}
