package app.curetto.addons.runtime

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AddonPermissionFlowTest {
    @Test
    fun startsBridgeServiceWhenGrantedAndNotYetStarted() {
        assertTrue(
            shouldStartServiceAfterPermission(
                requestedServiceClassName = BRIDGE_SERVICE_CLASS_NAME,
                bridgeServiceClassName = BRIDGE_SERVICE_CLASS_NAME,
                localNetworkGranted = true,
                alreadyStarted = false
            )
        )
    }

    @Test
    fun doesNotStartBridgeServiceWhenLocalNetworkPermissionNotGranted() {
        assertFalse(
            shouldStartServiceAfterPermission(
                requestedServiceClassName = BRIDGE_SERVICE_CLASS_NAME,
                bridgeServiceClassName = BRIDGE_SERVICE_CLASS_NAME,
                localNetworkGranted = false,
                alreadyStarted = false
            )
        )
    }

    @Test
    fun doesNotStartBridgeServiceForNullOrBlankRequestedClass() {
        for (candidate in listOf(null, "", "   ")) {
            assertFalse(
                shouldStartServiceAfterPermission(
                    requestedServiceClassName = candidate,
                    bridgeServiceClassName = BRIDGE_SERVICE_CLASS_NAME,
                    localNetworkGranted = true,
                    alreadyStarted = false
                )
            )
        }
    }

    @Test
    fun doesNotStartBridgeServiceForOtherOrNonExactServiceClass() {
        val rejectedNames = listOf(
            "com.example.OtherService",
            "app.curetto.addons.mcpbridge.service.OtherService",
            BRIDGE_SERVICE_CLASS_NAME + ".Inner",
            BRIDGE_SERVICE_CLASS_NAME.lowercase(),
            " $BRIDGE_SERVICE_CLASS_NAME"
        )
        for (candidate in rejectedNames) {
            assertFalse(
                shouldStartServiceAfterPermission(
                    requestedServiceClassName = candidate,
                    bridgeServiceClassName = BRIDGE_SERVICE_CLASS_NAME,
                    localNetworkGranted = true,
                    alreadyStarted = false
                )
            )
        }
    }

    @Test
    fun doesNotStartBridgeServiceWhenAlreadyStarted() {
        assertFalse(
            shouldStartServiceAfterPermission(
                requestedServiceClassName = BRIDGE_SERVICE_CLASS_NAME,
                bridgeServiceClassName = BRIDGE_SERVICE_CLASS_NAME,
                localNetworkGranted = true,
                alreadyStarted = true
            )
        )
    }

    private companion object {
        const val BRIDGE_SERVICE_CLASS_NAME =
            "app.curetto.addons.mcpbridge.service.BridgeMcpService"
    }
}
