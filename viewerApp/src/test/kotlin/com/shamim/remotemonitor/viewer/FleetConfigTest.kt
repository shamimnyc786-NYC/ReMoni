package com.shamim.remotemonitor.viewer

import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fleet addresses come from local config. These tests use documentation
 * addresses (RFC 5737) and never real devices.
 */
class FleetConfigTest {

    private val fleet = FleetAddresses(
        hostIp = "192.0.2.10",
        viewerIp = "192.0.2.20",
        emulatorIp = "192.0.2.30",
    )

    private fun transport(addresses: FleetAddresses) = ViewerFailoverTransport(
        scope = TestScope(),
        lanDiscovery = object : LanDiscovery {
            override fun currentEndpoints(): List<DiscoveredEndpoint> = emptyList()
        },
        fleet = addresses,
    )

    @Test
    fun primaryHostMatchesMagicDnsNameAndConfiguredIp() {
        assertTrue(fleet.isPrimaryHost("android-device"))
        assertTrue(fleet.isPrimaryHost("Android-Device.tailscale.net"))
        assertTrue(fleet.isPrimaryHost(" 192.0.2.10 "))
        assertFalse(fleet.isPrimaryHost("192.0.2.20"))
        assertFalse(fleet.isPrimaryHost(null))
        assertFalse(FleetAddresses.EMPTY.isPrimaryHost(""))
    }

    @Test
    fun unconfiguredFleetOnlyMatchesMagicDnsName() {
        assertTrue(FleetAddresses.EMPTY.isPrimaryHost("android-device"))
        assertFalse(FleetAddresses.EMPTY.isPrimaryHost("192.0.2.10"))
    }

    @Test
    fun aliasesExpandMagicDnsToConfiguredHostIp() {
        val t = transport(fleet)
        assertEquals(listOf("192.0.2.10", "android-device"), t.resolveHostAliases("android-device"))
        assertEquals(listOf("192.0.2.10", "android-device"), t.resolveHostAliases("192.0.2.10"))
        assertTrue(t.isSameHostAlias("android-device", "192.0.2.10"))
        assertEquals(
            listOf("192.0.2.30", "10.0.2.2", "127.0.0.1"),
            t.resolveHostAliases("192.0.2.30"),
        )
    }

    @Test
    fun aliasesWithoutConfigHaveNoBlankOrDeviceEntries() {
        val t = transport(FleetAddresses.EMPTY)
        assertEquals(listOf("android-device"), t.resolveHostAliases("android-device"))
        assertEquals(listOf("10.0.2.2", "127.0.0.1"), t.resolveHostAliases("10.0.2.2"))
        assertEquals(listOf("198.51.100.7"), t.resolveHostAliases(" 198.51.100.7 "))
        assertFalse(t.isSameHostAlias("android-device", "192.0.2.10"))
    }

    @Test
    fun savedHostDefaultsFollowConfig() {
        assertEquals(emptyList<SavedHost>(), defaultSavedHosts(FleetAddresses.EMPTY, 1L))
        val seeded = defaultSavedHosts(fleet, 1L)
        assertEquals(1, seeded.size)
        assertEquals("192.0.2.10", seeded[0].host)
        assertEquals(8765, seeded[0].port)
    }

    @Test
    fun legacyDefaultsKeepMagicDnsEntryUntilAHostIpIsConfigured() {
        assertEquals(setOf("127.0.0.1"), legacyDefaultHosts(FleetAddresses.EMPTY))
        assertEquals(
            setOf("127.0.0.1", "192.0.2.30", "android-device"),
            legacyDefaultHosts(fleet),
        )
    }
}
