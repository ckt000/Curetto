package app.curetto.player.buildlogic

import java.time.DateTimeException
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import org.gradle.api.provider.ProviderFactory

/**
 * Build metadata for the application modules.
 *
 * Every value is read through [ProviderFactory] so the Gradle configuration cache records it
 * as a build input, and the git lookup runs in the module that consumes the value instead of
 * being published through `rootProject.extra` (cross-project configuration).
 */
class CurettoBuildMetadata internal constructor(private val providers: ProviderFactory) {

    private val buildTimeFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'").withZone(ZoneOffset.UTC)

    /** Returns a non-blank environment variable, or null. */
    fun env(name: String): String? =
        providers.environmentVariable(name).orNull?.takeIf { it.isNotBlank() }

    private fun envOrProperty(name: String): String? =
        providers.environmentVariable(name).orNull?.trim()?.takeIf { it.isNotEmpty() }
            ?: providers.gradleProperty(name).orNull?.trim()?.takeIf { it.isNotEmpty() }

    private fun gitOutput(vararg args: String): String? = runCatching {
        val output = providers.exec {
            commandLine("git", *args)
            isIgnoreExitValue = true
        }
        val exitValue = output.result.get().exitValue
        output.standardOutput.asText.get().trim().takeIf { exitValue == 0 && it.isNotEmpty() }
    }.getOrNull()

    private fun formatEpochSeconds(raw: String?): String? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) } ?: return null
        val epochSeconds = value.toLongOrNull() ?: return null
        return try {
            buildTimeFormatter.format(Instant.ofEpochSecond(epochSeconds))
        } catch (_: DateTimeException) {
            null
        }
    }

    private fun resolveCommitTime(raw: String?): String? {
        if (raw == null) return null
        return if (raw.all(Char::isDigit)) formatEpochSeconds(raw) ?: "unknown" else raw
    }

    val gitShortHash: String =
        envOrProperty("CURETTO_GIT_SHORT_HASH")
            ?: gitOutput("rev-parse", "--short=7", "HEAD")
            ?: "unknown"

    val gitCommitTime: String =
        resolveCommitTime(envOrProperty("CURETTO_GIT_COMMIT_TIME"))
            ?: formatEpochSeconds(gitOutput("show", "-s", "--format=%ct", "HEAD"))
            ?: "unknown"

    val buildTime: String =
        envOrProperty("CURETTO_BUILD_TIME")
            ?: buildTimeFormatter.format(Instant.now())
}
