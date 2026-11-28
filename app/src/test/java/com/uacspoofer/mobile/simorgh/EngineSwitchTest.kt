package com.uacspoofer.mobile.simorgh

import com.uacspoofer.mobile.core.ConnectionState
import com.uacspoofer.mobile.vpn.EngineTeardownGate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class EngineSwitchMachineTest {
    private var now = 0L
    private fun machine() = EngineSwitchMachine(debounceMs = 900L, clock = { now })

    @Test fun idleStartsAndLiveSwitches() {
        val m = machine()
        assertEquals(SwitchDecision.START, m.offer("tor", ConnectionState.DISCONNECTED).first)
        val m2 = machine()
        assertEquals(SwitchDecision.SWITCH, m2.offer("tor", ConnectionState.CONNECTED, liveKey = "psiphon").first)
        val m3 = machine()
        assertEquals(SwitchDecision.SWITCH, m3.offer("tor", ConnectionState.CONNECTING, liveKey = "psiphon").first)
        val m4 = machine()
        assertEquals(SwitchDecision.SWITCH, m4.offer("tor", ConnectionState.DISCONNECTING).first)
    }

    @Test fun sameAsLiveIsIgnored() {
        val m = machine()
        assertEquals(SwitchDecision.IGNORE_ACTIVE, m.offer("tor", ConnectionState.CONNECTED, liveKey = "tor").first)
        assertEquals(SwitchDecision.IGNORE_ACTIVE, m.offer("tor", ConnectionState.CONNECTING, liveKey = "tor").first)
        // Same row after an error: a real retry.
        assertEquals(SwitchDecision.START, m.offer("tor", ConnectionState.ERROR, liveKey = null).first)
    }

    @Test fun doubleTapIsOneRequest() {
        val m = machine()
        val (first, seq) = m.offer("warp", ConnectionState.CONNECTED, liveKey = "tor")
        assertEquals(SwitchDecision.SWITCH, first)
        now += 200
        assertEquals(SwitchDecision.IGNORE_DUPLICATE, m.offer("warp", ConnectionState.DISCONNECTING).first)
        m.finished(seq)
        now += 300
        // Still inside the debounce window after the switch finished.
        assertEquals(SwitchDecision.IGNORE_DUPLICATE, m.offer("warp", ConnectionState.CONNECTING, liveKey = "warp").first)
        now += 2_000
        assertEquals(SwitchDecision.IGNORE_ACTIVE, m.offer("warp", ConnectionState.CONNECTING, liveKey = "warp").first)
    }

    @Test fun latestRequestWins() {
        val m = machine()
        val (_, a) = m.offer("tor", ConnectionState.CONNECTED, liveKey = "psiphon")
        now += 100
        val (d, b) = m.offer("warp", ConnectionState.DISCONNECTING)
        assertEquals(SwitchDecision.SUPERSEDE, d)
        assertFalse(m.isCurrent(a))
        assertTrue(m.isCurrent(b))
        m.finished(a) // the superseded one finishing does not end the newer switch
        assertEquals("warp", m.inFlight())
        m.finished(b)
        assertEquals(null, m.inFlight())
    }

    @Test fun cancelDropsPending() {
        val m = machine()
        val (_, a) = m.offer("tor", ConnectionState.CONNECTED, liveKey = "psiphon")
        m.cancelAll()
        assertFalse(m.isCurrent(a))
        assertEquals(null, m.inFlight())
        // A new tap on the same row right after a stop is accepted.
        assertEquals(SwitchDecision.START, m.offer("tor", ConnectionState.DISCONNECTED).first)
    }
}

/**
 * The runner against a fake service: engines take time to stop, and the test checks that a
 * new engine never starts while another is running or still tearing down.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class EngineSwitchRunnerTest {
    private class FakeService(val scope: TestScope) : SwitchEffects {
        var state = ConnectionState.DISCONNECTED
        var running: String? = null
        var tearingDown = false
        var autoCancels = 0
        val started = mutableListOf<String>()
        var overlap = false
        var stopMs = 1_500L

        override fun connection() = state
        override fun liveKey() = if (state == ConnectionState.CONNECTED || state == ConnectionState.CONNECTING) running else null
        override suspend fun cancelAuto() { autoCancels++ }
        override suspend fun stopAndAwaitTeardown(timeoutMs: Long): Boolean {
            if (running != null) {
                state = ConnectionState.DISCONNECTING
                tearingDown = true
                delay(stopMs)
                running = null
                state = ConnectionState.DISCONNECTED
                tearingDown = false
            }
            return true
        }

        fun start(key: String) {
            if (running != null || tearingDown) overlap = true
            running = key
            started += key
            state = ConnectionState.CONNECTING
            scope.launch {
                delay(800)
                if (running == key) state = ConnectionState.CONNECTED
            }
        }
    }

    private fun req(svc: FakeService, key: String, selected: MutableList<String>) =
        SwitchRequest(key, apply = { selected += key }, connect = { svc.start(key) })

    @Before fun reset() = EngineTeardownGate.resetForTest()
    @After fun after() = EngineTeardownGate.resetForTest()

    @Test fun switchStopsBeforeStarting() = runTest(StandardTestDispatcher()) {
        val svc = FakeService(this)
        val runner = EngineSwitchRunner(this, svc)
        val selected = mutableListOf<String>()
        runner.request(req(svc, "psiphon", selected))
        advanceUntilIdle()
        assertEquals(ConnectionState.CONNECTED, svc.state)
        runner.request(req(svc, "tor", selected))
        advanceUntilIdle()
        assertEquals(listOf("psiphon", "tor"), svc.started)
        assertEquals("tor", svc.running)
        assertFalse(svc.overlap)
        assertEquals(2, svc.autoCancels)
    }

    @Test fun rapidTapsOnDifferentEnginesStartOnlyTheLast() = runTest(StandardTestDispatcher()) {
        val svc = FakeService(this)
        val runner = EngineSwitchRunner(this, svc)
        val selected = mutableListOf<String>()
        runner.request(req(svc, "warp", selected))
        advanceUntilIdle()
        runner.request(req(svc, "tor", selected))
        testScheduler.advanceTimeBy(100)
        runner.request(req(svc, "psiphon", selected))
        testScheduler.advanceTimeBy(100)
        runner.request(req(svc, "firefox", selected))
        advanceUntilIdle()
        assertEquals(listOf("warp", "firefox"), svc.started)
        assertEquals(listOf("warp", "firefox"), selected)
        assertFalse(svc.overlap)
        assertEquals("firefox", svc.running)
    }

    @Test fun duplicateTapWhileStartingDoesNothing() = runTest(StandardTestDispatcher()) {
        val svc = FakeService(this)
        // The debounce window must follow virtual time, not the wall clock.
        val runner = EngineSwitchRunner(this, svc, EngineSwitchMachine(clock = { testScheduler.currentTime }))
        val selected = mutableListOf<String>()
        runner.request(req(svc, "psiphon", selected))
        advanceUntilIdle()
        assertEquals(SwitchDecision.SWITCH, runner.request(req(svc, "tor", selected)))
        testScheduler.advanceTimeBy(300)
        assertEquals(SwitchDecision.IGNORE_DUPLICATE, runner.request(req(svc, "tor", selected)))
        advanceUntilIdle()
        // Later tap on the row that is already live.
        testScheduler.advanceTimeBy(5_000)
        assertEquals(SwitchDecision.IGNORE_ACTIVE, runner.request(req(svc, "tor", selected)))
        advanceUntilIdle()
        assertEquals(listOf("psiphon", "tor"), svc.started)
    }

    @Test fun stopWinsOverPendingSwitch() = runTest(StandardTestDispatcher()) {
        val svc = FakeService(this)
        val runner = EngineSwitchRunner(this, svc)
        val selected = mutableListOf<String>()
        runner.request(req(svc, "psiphon", selected))
        advanceUntilIdle()
        runner.request(req(svc, "tor", selected))
        testScheduler.advanceTimeBy(500) // still stopping psiphon
        runner.cancelPending()
        advanceUntilIdle()
        assertEquals(listOf("psiphon"), svc.started)
        assertEquals(null, svc.running)
        assertFalse(runner.busy())
    }

    @Test fun waitsForTeardownBarrier() = runTest(StandardTestDispatcher()) {
        // A destroyed service instance is still cleaning up after DISCONNECTED.
        val ticket = EngineTeardownGate.begin("old instance")
        val svc = object : SwitchEffects {
            var startedAt = -1L
            override fun connection() = ConnectionState.DISCONNECTED
            override suspend fun cancelAuto() {}
            override suspend fun stopAndAwaitTeardown(timeoutMs: Long) = EngineTeardownGate.awaitIdle(timeoutMs)
        }
        val runner = EngineSwitchRunner(this, svc)
        launch { delay(3_000); ticket.end() }
        var startedAt = -1L
        runner.request(SwitchRequest("tor", apply = {}, connect = { startedAt = testScheduler.currentTime }))
        advanceUntilIdle()
        assertEquals(3_000L, startedAt)
    }

    @Test fun gateTicketsAreIdempotent() = runTest {
        val a = EngineTeardownGate.begin("a")
        val b = EngineTeardownGate.begin("b")
        a.end(); a.end()
        assertFalse(EngineTeardownGate.isIdle())
        b.end()
        assertTrue(EngineTeardownGate.isIdle())
        assertTrue(EngineTeardownGate.awaitIdle(10))
    }
}
