package com.shamim.remotemonitor.viewer

import kotlin.test.Test
import kotlin.test.assertEquals

class ViewerNavigationStateTest {
    @Test
    fun nestedBackReturnsToTheScreenThatOpenedIt() {
        val state = ViewerNavigationState()
            .open(ViewerDestination.TELEMETRY)
            .open(ViewerDestination.HOST_DETAILS)
            .open(ViewerDestination.FORENSIC_RECORDINGS)
        assertEquals(ViewerDestination.HOST_DETAILS, state.back().current)
        assertEquals(ViewerDestination.TELEMETRY, state.back().back().current)
    }

    @Test
    fun topLevelSwitchResetsNestedHistoryAndDoesNotDuplicateCurrentScreen() {
        val state = ViewerNavigationState()
            .open(ViewerDestination.HOST_DETAILS)
            .selectTopLevel(ViewerDestination.SETTINGS)
            .open(ViewerDestination.TRANSCRIPTION_SETTINGS)
            .open(ViewerDestination.TRANSCRIPTION_SETTINGS)
        assertEquals(ViewerDestination.SETTINGS, state.back().current)
        assertEquals(ViewerDestination.HOST_DASHBOARD, state.back().back().current)
        assertEquals(ViewerDestination.HOST_DASHBOARD, state.back().back().back().current)
    }

    @Test
    fun revisitingATopLevelTabPreservesItsNestedHistory() {
        val state = ViewerNavigationState()
            .selectTopLevel(ViewerDestination.SETTINGS)
            .open(ViewerDestination.TRANSCRIPTION_SETTINGS)
            .selectTopLevel(ViewerDestination.SETTINGS)
        assertEquals(ViewerDestination.TRANSCRIPTION_SETTINGS, state.current)
        assertEquals(ViewerDestination.SETTINGS, state.back().current)
    }

    @Test
    fun invalidRestoredDestinationsAreIgnored() {
        val state = ViewerNavigationState.restore(listOf("INVALID", "SETTINGS", "HOST_DETAILS"))
        assertEquals(ViewerDestination.HOST_DETAILS, state.current)
        assertEquals(ViewerDestination.SETTINGS, state.back().current)
        assertEquals(ViewerDestination.HOST_DASHBOARD, state.back().back().current)
    }
}
