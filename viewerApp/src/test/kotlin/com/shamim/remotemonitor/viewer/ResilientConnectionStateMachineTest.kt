package com.shamim.remotemonitor.viewer

import com.shamim.remotemonitor.network.ConnectionState
import com.shamim.remotemonitor.network.EndpointTier
import com.shamim.remotemonitor.network.NetworkChangeEvent
import com.shamim.remotemonitor.network.PeerEndpoint
import com.shamim.remotemonitor.network.PeerTransportAdapter
import com.shamim.remotemonitor.network.ResilientConnectionStateMachine
import com.shamim.remotemonitor.network.TransportDisplayMode
import com.shamim.remotemonitor.network.TransportSnapshot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalCoroutinesApi::class)
class ResilientConnectionStateMachineTest {

    private class FakeTransportAdapter(
        private val connectHandler: (PeerEndpoint) -> Long,
        private val pingHandler: () -> Long = { 12L },
    ) : PeerTransportAdapter {
        val connectAttempts = mutableListOf<PeerEndpoint>()
        var closeCount = 0

        override suspend fun connect(endpoint: PeerEndpoint): Long {
            connectAttempts.add(endpoint)
            return connectHandler(endpoint)
        }

        override suspend fun ping(): Long = pingHandler()

        override suspend fun close() {
            closeCount++
        }
    }

    @Test
    fun backoffRespectsExponentialBoundsUpTo30Seconds() {
        val adapter = FakeTransportAdapter(connectHandler = { throw IOException("offline") })
        val sm = ResilientConnectionStateMachine(
            transportAdapter = adapter,
            endpointsProvider = { ResilientConnectionStateMachine.DEFAULT_ENDPOINTS },
            networkEvents = MutableSharedFlow(),
            transportSnapshotProvider = { TransportSnapshot(hasActiveVpn = true, tailscaleIpv4 = "192.0.2.20") },
            jitterFraction = 0.0,
            random = Random(42)
        )

        assertEquals(1_000L, sm.computeBackoffMs(1))
        assertEquals(2_000L, sm.computeBackoffMs(2))
        assertEquals(4_000L, sm.computeBackoffMs(3))
        assertEquals(8_000L, sm.computeBackoffMs(4))
        assertEquals(16_000L, sm.computeBackoffMs(5))
        assertEquals(30_000L, sm.computeBackoffMs(6))
        assertEquals(30_000L, sm.computeBackoffMs(12))
    }

    @Test
    fun ordersTailscaleFirstWhenVpnReadyAndLanFirstWhenVpnDown() {
        val vpnReady = TransportSnapshot(hasActiveVpn = true, tailscaleIpv4 = "192.0.2.10")
        val vpnDown = TransportSnapshot(hasActiveVpn = false, tailscaleIpv4 = null)

        val primaryOrder = ResilientConnectionStateMachine.buildOrderedEndpoints(
            TEST_FLEET_ENDPOINTS,
            vpnReady
        )
        assertEquals(EndpointTier.TAILSCALE_PRIMARY, primaryOrder.first().tier)
        assertEquals("192.0.2.20", primaryOrder[0].host)
        assertEquals("192.0.2.10", primaryOrder[1].host)

        val fallbackOrder = ResilientConnectionStateMachine.buildOrderedEndpoints(
            TEST_FLEET_ENDPOINTS,
            vpnDown
        )
        assertEquals(EndpointTier.LAN_FALLBACK, fallbackOrder.first().tier)
    }

    @Test
    fun defaultEndpointsCarryNoDeviceAddresses() {
        val defaults = ResilientConnectionStateMachine.buildOrderedEndpoints(
            emptyList(),
            TransportSnapshot(hasActiveVpn = true, tailscaleIpv4 = "192.0.2.10")
        )
        assertTrue(defaults.isNotEmpty())
        assertTrue(defaults.all { it.tier == EndpointTier.EMULATOR_BRIDGE })
    }

    @Test
    fun fastPathNetworkRecoveryResetsBackoffAndConnectsImmediately() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val events = MutableSharedFlow<NetworkChangeEvent>(extraBufferCapacity = 4)
        var allowConnect = false

        val adapter = FakeTransportAdapter(
            connectHandler = { ep ->
                if (!allowConnect) throw IOException("network unreachable")
                if (ep.tier == EndpointTier.TAILSCALE_PRIMARY) 18L else throw IOException("not primary")
            }
        )

        val sm = ResilientConnectionStateMachine(
            transportAdapter = adapter,
            endpointsProvider = {
                listOf(PeerEndpoint("192.0.2.20", 8765, EndpointTier.TAILSCALE_PRIMARY))
            },
            networkEvents = events,
            transportSnapshotProvider = { TransportSnapshot(hasActiveVpn = true, tailscaleIpv4 = "192.0.2.10") },
            jitterFraction = 0.0,
            dispatcher = dispatcher
        )

        sm.start(this)
        runCurrent()

        assertTrue(sm.telemetry.value.state is ConnectionState.Reconnecting)

        // Simulate Tailscale tunnel coming back while waiting in backoff
        allowConnect = true
        events.tryEmit(
            NetworkChangeEvent(
                reason = "vpn_available",
                snapshot = TransportSnapshot(hasActiveVpn = true, tailscaleIpv4 = "192.0.2.10")
            )
        )
        runCurrent()

        val state = sm.telemetry.value.state
        assertTrue("Expected ConnectedTailscale, got $state", state is ConnectionState.ConnectedTailscale)
        assertEquals(TransportDisplayMode.TAILSCALE_DIRECT, sm.telemetry.value.mode)
        assertEquals(18L, sm.telemetry.value.rttMs)

        sm.stop()
        runCurrent()
    }

    @Test
    fun heartbeatFailureTransitionsToReconnecting() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var failPing = false
        val adapter = FakeTransportAdapter(
            connectHandler = { 22L },
            pingHandler = {
                if (failPing) throw IOException("half-open socket")
                20L
            }
        )

        val sm = ResilientConnectionStateMachine(
            transportAdapter = adapter,
            endpointsProvider = {
                listOf(PeerEndpoint("192.0.2.10", 8765, EndpointTier.TAILSCALE_PRIMARY))
            },
            networkEvents = MutableSharedFlow(),
            transportSnapshotProvider = { TransportSnapshot(hasActiveVpn = true, tailscaleIpv4 = "192.0.2.20") },
            heartbeatIntervalMs = 15_000L,
            jitterFraction = 0.0,
            dispatcher = dispatcher
        )

        sm.start(this)
        runCurrent()
        assertTrue(sm.telemetry.value.state is ConnectionState.ConnectedTailscale)

        failPing = true
        advanceTimeBy(15_100.milliseconds)
        runCurrent()

        // Adapter closed and state machine re-probed
        assertTrue(adapter.closeCount >= 1)

        sm.stop()
        runCurrent()
    }

    private companion object {
        // Documentation addresses (RFC 5737), never real devices.
        val TEST_FLEET_ENDPOINTS = listOf(
            PeerEndpoint(host = "192.0.2.20", port = 8765, tier = EndpointTier.TAILSCALE_PRIMARY),
            PeerEndpoint(host = "192.0.2.10", port = 8765, tier = EndpointTier.TAILSCALE_PRIMARY),
            PeerEndpoint(host = "198.51.100.42", port = 8765, tier = EndpointTier.LAN_FALLBACK),
            PeerEndpoint(host = "10.0.2.2", port = 8765, tier = EndpointTier.EMULATOR_BRIDGE),
        )
    }
}
