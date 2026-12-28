package app.curetto.player.core.playback

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SleepTimerCoordinatorTest {
    @Test
    fun `expiry event is not replayed to late collectors`() = runTest {
        var nowMs = 1_000L
        val coordinator = SleepTimerCoordinator(
            elapsedRealtimeMs = { nowMs },
            scope = TestScope(StandardTestDispatcher(testScheduler))
        )
        coordinator.setTimerMinutes(1)
        assertEquals(61_000L, coordinator.countdownDeadlineElapsedMs.value)

        nowMs = 61_000L
        assertTrue(coordinator.onAlarmWakeup())
        assertNull(coordinator.countdownDeadlineElapsedMs.value)
        assertFalse(coordinator.state.value.isActive)

        var lateEvents = 0
        val collector = launch {
            coordinator.expiryEvents.collect { lateEvents += 1 }
        }
        runCurrent()
        assertEquals(0, lateEvents)
        collector.cancel()
    }

    @Test
    fun `onAlarmWakeup ignores early wakeups and fires once deadline passes`() = runTest {
        var nowMs = 10_000L
        val coordinator = SleepTimerCoordinator(
            elapsedRealtimeMs = { nowMs },
            scope = TestScope(StandardTestDispatcher(testScheduler))
        )
        var expiryCount = 0
        val collector = launch {
            coordinator.expiryEvents.collect { expiryCount += 1 }
        }
        runCurrent()

        coordinator.setTimerMinutes(2)
        assertEquals(130_000L, coordinator.countdownDeadlineElapsedMs.value)

        nowMs = 129_999L
        assertFalse(coordinator.onAlarmWakeup())
        assertEquals(0, expiryCount)
        assertTrue(coordinator.state.value.isActive)

        nowMs = 130_000L
        assertTrue(coordinator.onAlarmWakeup())
        runCurrent()
        assertEquals(1, expiryCount)
        assertFalse(coordinator.state.value.isActive)
        assertNull(coordinator.countdownDeadlineElapsedMs.value)

        assertFalse(coordinator.onAlarmWakeup())
        runCurrent()
        assertEquals(1, expiryCount)
        collector.cancel()
    }

    @Test
    fun `setStopAfterCurrentTrack clears countdown deadline and consumes once`() = runTest {
        val nowMs = 0L
        val timerScope = TestScope(StandardTestDispatcher(testScheduler))
        val coordinator = SleepTimerCoordinator(
            elapsedRealtimeMs = { nowMs },
            scope = timerScope
        )
        coordinator.setTimerMinutes(5)
        assertEquals(300_000L, coordinator.countdownDeadlineElapsedMs.value)

        coordinator.setStopAfterCurrentTrack()
        assertNull(coordinator.countdownDeadlineElapsedMs.value)
        assertTrue(coordinator.state.value.isActive)
        assertTrue(coordinator.state.value.stopAfterCurrentTrack)

        assertTrue(coordinator.consumeStopAfterCurrentTrack())
        assertFalse(coordinator.consumeStopAfterCurrentTrack())
        assertFalse(coordinator.state.value.isActive)
        timerScope.advanceTimeBy(300_000L)
        assertFalse(coordinator.state.value.isActive)
    }

    @Test
    fun `cancel clears active countdown state and deadline`() = runTest {
        val coordinator = SleepTimerCoordinator(
            elapsedRealtimeMs = { 5_000L },
            scope = TestScope(StandardTestDispatcher(testScheduler))
        )
        coordinator.setTimerMinutes(1)
        assertEquals(65_000L, coordinator.countdownDeadlineElapsedMs.value)

        coordinator.cancel()
        assertNull(coordinator.countdownDeadlineElapsedMs.value)
        assertFalse(coordinator.state.value.isActive)
    }
}
