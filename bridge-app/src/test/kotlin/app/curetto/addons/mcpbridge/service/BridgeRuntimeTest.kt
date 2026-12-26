package app.curetto.addons.mcpbridge.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeRuntimeTest {
    @Test
    fun staleGenerationCannotOverwriteNewerStartedState() {
        val oldGen = BridgeRuntime.acquireGeneration()
        val newGen = BridgeRuntime.acquireGeneration()

        BridgeRuntime.onStarted(oldGen, port = 38420, remainingMs = 60_000L)
        BridgeRuntime.onStarted(newGen, port = 40000, remainingMs = 120_000L)

        BridgeRuntime.onCountdown(oldGen, remainingMs = 1_000L)
        assertEquals(120_000L, BridgeRuntime.state.value.remainingMs)

        BridgeRuntime.onStopped(oldGen)
        assertTrue(BridgeRuntime.state.value.isRunning)
        assertEquals(40000, BridgeRuntime.state.value.port)

        BridgeRuntime.onError(oldGen, message = "stale error")
        assertTrue(BridgeRuntime.state.value.isRunning)
        assertNull(BridgeRuntime.state.value.error)

        BridgeRuntime.onStopped(newGen)
        assertFalse(BridgeRuntime.state.value.isRunning)
        assertEquals(0L, BridgeRuntime.state.value.remainingMs)
    }

    @Test
    fun currentGenerationTransitionsThroughCountdownErrorAndRestart() {
        val firstGen = BridgeRuntime.acquireGeneration()
        val secondGen = BridgeRuntime.acquireGeneration()

        BridgeRuntime.onStarted(firstGen, port = 38421, remainingMs = 30_000L)
        assertEquals(firstGen, BridgeRuntime.currentGeneration())

        BridgeRuntime.onCountdown(firstGen, remainingMs = 15_000L)
        assertEquals(15_000L, BridgeRuntime.state.value.remainingMs)

        BridgeRuntime.onError(firstGen, message = "timeout")
        assertFalse(BridgeRuntime.state.value.isRunning)
        assertEquals("timeout", BridgeRuntime.state.value.error)

        BridgeRuntime.onCountdown(firstGen, remainingMs = 5_000L)
        assertEquals(0L, BridgeRuntime.state.value.remainingMs)

        BridgeRuntime.onStarted(secondGen, port = 38422, remainingMs = 45_000L)
        assertTrue(BridgeRuntime.state.value.isRunning)
        assertEquals(38422, BridgeRuntime.state.value.port)
        assertNull(BridgeRuntime.state.value.error)
        assertEquals(secondGen, BridgeRuntime.currentGeneration())

        BridgeRuntime.onStopped(secondGen)
        assertFalse(BridgeRuntime.state.value.isRunning)
    }

    @Test
    fun staleStartDoesNotRevertNewerGeneration() {
        val oldGen = BridgeRuntime.acquireGeneration()
        val newGen = BridgeRuntime.acquireGeneration()

        BridgeRuntime.onStarted(newGen, port = 41000, remainingMs = 20_000L)
        BridgeRuntime.onStarted(oldGen, port = 39000, remainingMs = 10_000L)

        assertEquals(newGen, BridgeRuntime.currentGeneration())
        assertEquals(41000, BridgeRuntime.state.value.port)
        assertEquals(20_000L, BridgeRuntime.state.value.remainingMs)

        BridgeRuntime.onStopped(newGen)
        assertFalse(BridgeRuntime.state.value.isRunning)
    }
}
