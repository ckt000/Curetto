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

    @Test
    fun stoppedGenerationCannotBeResurrectedByStartActivityCountdownOrError() {
        val gen = BridgeRuntime.acquireGeneration()
        val nextGen = BridgeRuntime.acquireGeneration()

        BridgeRuntime.onStarted(
            generation = gen,
            port = 42000,
            remainingMs = 60_000L,
            idleTimeoutMinutes = 30,
            nowElapsedMs = 1_000L
        )
        assertEquals(30, BridgeRuntime.state.value.idleTimeoutMinutes)
        assertEquals(45_000L, BridgeRuntime.remainingMsAt(16_000L))

        BridgeRuntime.onActivity(generation = gen, remainingMs = 60_000L, nowElapsedMs = 20_000L)
        assertEquals(55_000L, BridgeRuntime.remainingMsAt(25_000L))

        BridgeRuntime.onStopped(gen)
        assertFalse(BridgeRuntime.state.value.isRunning)
        assertEquals(0L, BridgeRuntime.remainingMsAt(25_000L))

        BridgeRuntime.onStarted(gen, port = 42000, remainingMs = 60_000L)
        BridgeRuntime.onActivity(gen, remainingMs = 60_000L, nowElapsedMs = 30_000L)
        BridgeRuntime.onCountdown(gen, remainingMs = 50_000L)
        BridgeRuntime.onError(gen, message = "late failure")

        assertFalse(BridgeRuntime.state.value.isRunning)
        assertEquals(0L, BridgeRuntime.state.value.remainingMs)
        assertNull(BridgeRuntime.state.value.error)

        BridgeRuntime.onStarted(nextGen, port = 42001, remainingMs = 90_000L)
        assertTrue(BridgeRuntime.state.value.isRunning)
        assertEquals(42001, BridgeRuntime.state.value.port)
        BridgeRuntime.onStopped(nextGen)
    }

    @Test
    fun stoppedBeforeStartPreventsDelayedStart() {
        val gen = BridgeRuntime.acquireGeneration()
        BridgeRuntime.onStopped(gen)
        BridgeRuntime.onStarted(gen, port = 43000, remainingMs = 60_000L)
        assertFalse(BridgeRuntime.state.value.isRunning)
    }

    @Test
    fun isGenerationClosedTracksErrorAndStopAndAllowsFreshGeneration() {
        val errorGen = BridgeRuntime.acquireGeneration()
        assertFalse(BridgeRuntime.isGenerationClosed(errorGen))
        BridgeRuntime.onError(errorGen, message = "failed")
        assertTrue(BridgeRuntime.isGenerationClosed(errorGen))

        val stopGen = BridgeRuntime.acquireGeneration()
        assertFalse(BridgeRuntime.isGenerationClosed(stopGen))
        BridgeRuntime.onStopped(stopGen)
        assertTrue(BridgeRuntime.isGenerationClosed(stopGen))

        val reopenedGen = BridgeRuntime.acquireGeneration()
        assertFalse(BridgeRuntime.isGenerationClosed(reopenedGen))
        BridgeRuntime.onStarted(reopenedGen, port = 44000, remainingMs = 30_000L)
        assertTrue(BridgeRuntime.state.value.isRunning)
        assertNull(BridgeRuntime.state.value.error)
        assertEquals(44000, BridgeRuntime.state.value.port)
        BridgeRuntime.onStopped(reopenedGen)
    }
}
