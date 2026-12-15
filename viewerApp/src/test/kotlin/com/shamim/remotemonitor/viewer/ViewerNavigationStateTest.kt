package com.shamim.remotemonitor.viewer

import kotlin.test.Test
import kotlin.test.assertEquals

class ViewerNavigationStateTest {
    @Test
    fun nestedBackReturnsToTheScreenThatOpenedIt() {
        val state = ViewerNavigationState()
            .open(ViewerDestination.LIVE_MONITOR)
            .open(ViewerDestination.ACTIVITY_FORENSICS)
            .open(ViewerDestination.UNIFIED_SETTINGS)
        assertEquals(ViewerDestination.ACTIVITY_FORENSICS, state.back().current)
        assertEquals(ViewerDestination.LIVE_MONITOR, state.back().back().current)
    }

    @Test
    fun topLevelSwitchResetsNestedHistoryAndDoesNotDuplicateCurrentScreen() {
        val state = ViewerNavigationState()
            .open(ViewerDestination.ACTIVITY_FORENSICS)
            .selectTopLevel(ViewerDestination.UNIFIED_SETTINGS)
            .open(ViewerDestination.UNIFIED_SETTINGS)
        assertEquals(ViewerDestination.DASHBOARD_HUB, state.back().current)
        assertEquals(ViewerDestination.DASHBOARD_HUB, state.back().back().current)
    }

    @Test
    fun revisitingATopLevelTabPreservesItsNestedHistory() {
        val state = ViewerNavigationState()
            .selectTopLevel(ViewerDestination.UNIFIED_SETTINGS)
            .open(ViewerDestination.UNIFIED_SETTINGS)
            .selectTopLevel(ViewerDestination.UNIFIED_SETTINGS)
        assertEquals(ViewerDestination.UNIFIED_SETTINGS, state.current)
    }

    @Test
    fun invalidRestoredDestinationsAreIgnored() {
        val state = ViewerNavigationState.restore(listOf("INVALID", "SETTINGS", "HOST_DETAILS"))
        assertEquals(ViewerDestination.ACTIVITY_FORENSICS, state.current)
        assertEquals(ViewerDestination.UNIFIED_SETTINGS, state.back().current)
        assertEquals(ViewerDestination.DASHBOARD_HUB, state.back().back().current)
    }

    @Test
    fun fullscreenAndSplitViewDestinationsAreNotShadowed() {
        val state = ViewerNavigationState()
            .open(ViewerDestination.LIVE_MONITOR)
            .open(ViewerDestination.ADVANCED_TOOLS)
        assertEquals(ViewerDestination.ADVANCED_TOOLS, state.current)
        assertEquals(ViewerDestination.LIVE_MONITOR, state.back().current)

        val splitState = ViewerNavigationState()
            .open(ViewerDestination.LANDSCAPE_SPLIT_VIEW)
        assertEquals(ViewerDestination.LANDSCAPE_SPLIT_VIEW, splitState.current)
        assertEquals(ViewerDestination.DASHBOARD_HUB, splitState.back().current)
    }
}
