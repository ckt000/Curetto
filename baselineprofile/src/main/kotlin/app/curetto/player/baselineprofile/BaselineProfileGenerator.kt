package app.curetto.player.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Generates the baseline profile for `:app` startup.
 *
 * Run `./gradlew :app:generateReleaseBaselineProfile` on a rooted device, an emulator or an
 * API 33+ device. The androidx.baselineprofile plugin copies the result into
 * `app/src/main/generated/baselineProfiles/baseline-prof.txt`; that file must be committed
 * before a release build can ship it.
 *
 * Add further critical user journeys to [startup] or to additional `@Test` functions so the
 * profile also covers list scrolling and navigation.
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {

    @get:Rule
    val baselineProfileRule = BaselineProfileRule()

    @Test
    fun startup() = baselineProfileRule.collect(packageName = PACKAGE_NAME) {
        startActivityAndWait()
    }

    private companion object {
        const val PACKAGE_NAME = "app.curetto.player"
    }
}
