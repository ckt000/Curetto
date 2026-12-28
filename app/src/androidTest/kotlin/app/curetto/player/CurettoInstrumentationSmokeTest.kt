package app.curetto.player

import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Minimal instrumented smoke test. It proves that the `androidTest` source set, the Compose test
 * artifacts and the instrumentation runner are wired correctly, without depending on app state
 * such as the media permission grant.
 *
 * The UI already ships `Modifier.testTag` values, so real screen tests can be added next; the
 * `onNodeWithTag` assertion below exercises the same finder they will use.
 */
@RunWith(AndroidJUnit4::class)
class CurettoInstrumentationSmokeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun instrumentationTargetsTheCurettoApplication() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("app.curetto.player", context.packageName)
    }

    @Test
    fun composeTestRuleFindsATestTag() {
        composeRule.setContent {
            Text(text = "Curetto", modifier = Modifier.testTag(SMOKE_TEST_TAG))
        }
        composeRule.onNodeWithTag(SMOKE_TEST_TAG).assertIsDisplayed()
    }

    private companion object {
        const val SMOKE_TEST_TAG = "curetto_instrumentation_smoke"
    }
}
