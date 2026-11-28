package com.shamim.remotemonitor.host

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HostKeepAlivePolicyTest {

    private val pkg = "com.shamim.remotemonitor"
    private val cls = "com.shamim.remotemonitor.host.KonnectedKeepAliveAccessibilityService"

    @Test
    fun detectsEnabledAccessibilityServiceInFullAndShortenedForms() {
        val fullList = "com.sand.airdroidkids/com.sand.airdroidkids.services.AccessibilityLimitService:$pkg/$cls"
        val shortList = "com.anydesk.adcontrol.ad1/com.anydesk.adcontrol.AccService:$pkg/.host.KonnectedKeepAliveAccessibilityService"

        assertTrue(HostKeepAlivePolicy.isAccessibilityServiceEnabledInSetting(fullList, pkg, cls))
        assertTrue(HostKeepAlivePolicy.isAccessibilityServiceEnabledInSetting(shortList, pkg, cls))
    }

    @Test
    fun rejectsUnrelatedPackagesOrBlankSettings() {
        assertFalse(HostKeepAlivePolicy.isAccessibilityServiceEnabledInSetting(null, pkg, cls))
        assertFalse(HostKeepAlivePolicy.isAccessibilityServiceEnabledInSetting("", pkg, cls))
        assertFalse(
            HostKeepAlivePolicy.isAccessibilityServiceEnabledInSetting(
                "com.shamim.remotemonitor.viewer/com.shamim.remotemonitor.host.KonnectedKeepAliveAccessibilityService",
                pkg,
                cls,
            ),
        )
    }

    @Test
    fun appendsAccessibilityServiceWithoutClobberingOrDuplicatingExistingEntries() {
        val existing = "com.sand.airdroidkids/com.sand.airdroidkids.services.AccessibilityLimitService:com.anydesk.adcontrol.ad1/com.anydesk.adcontrol.AccService"
        val merged = HostKeepAlivePolicy.appendAccessibilityService(existing, pkg, cls)

        assertEquals("$existing:$pkg/$cls", merged)
        // Idempotent when already present in full or short form.
        assertEquals(merged, HostKeepAlivePolicy.appendAccessibilityService(merged, pkg, cls))
        val shortExisting = "$existing:$pkg/.host.KonnectedKeepAliveAccessibilityService"
        assertEquals(shortExisting, HostKeepAlivePolicy.appendAccessibilityService(shortExisting, pkg, cls))
        assertEquals("$pkg/$cls", HostKeepAlivePolicy.appendAccessibilityService("null", pkg, cls))
    }

    @Test
    fun shouldAutoReviveRespectsExplicitStopCooldownAndServerState() {
        assertEquals(
            HostKeepAlivePolicy.ReviveAction.NONE,
            HostKeepAlivePolicy.shouldAutoRevive(
                serviceRunning = false,
                serverRunning = false,
                userExplicitlyStopped = true,
                nowMs = 50_000L,
                lastReviveAttemptMs = 0L,
            ),
        )

        assertEquals(
            HostKeepAlivePolicy.ReviveAction.START_SERVICE,
            HostKeepAlivePolicy.shouldAutoRevive(
                serviceRunning = false,
                serverRunning = false,
                userExplicitlyStopped = false,
                nowMs = 50_000L,
                lastReviveAttemptMs = 0L,
            ),
        )

        assertEquals(
            HostKeepAlivePolicy.ReviveAction.NONE,
            HostKeepAlivePolicy.shouldAutoRevive(
                serviceRunning = false,
                serverRunning = false,
                userExplicitlyStopped = false,
                nowMs = 55_000L,
                lastReviveAttemptMs = 50_000L,
                minCooldownMs = 15_000L,
            ),
        )

        assertEquals(
            HostKeepAlivePolicy.ReviveAction.RESTART_SERVER,
            HostKeepAlivePolicy.shouldAutoRevive(
                serviceRunning = true,
                serverRunning = false,
                userExplicitlyStopped = false,
                nowMs = 70_000L,
                lastReviveAttemptMs = 50_000L,
                minCooldownMs = 15_000L,
            ),
        )

        assertEquals(
            HostKeepAlivePolicy.ReviveAction.NONE,
            HostKeepAlivePolicy.shouldAutoRevive(
                serviceRunning = true,
                serverRunning = true,
                userExplicitlyStopped = false,
                nowMs = 70_000L,
                lastReviveAttemptMs = 0L,
            ),
        )
    }
}
