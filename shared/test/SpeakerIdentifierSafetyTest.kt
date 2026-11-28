package com.shamim.remotemonitor.analysis

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SpeakerIdentifierSafetyTest {
    @Test
    fun silentAudioDoesNotCreateAConfidentSpeakerCluster() {
        val identifier = SpeakerIdentifier()
        val result = identifier.identify(ShortArray(16_000))
        assertEquals("UNKNOWN", result.speakerId)
        assertEquals(0f, result.similarity)
        assertTrue(identifier.sessionClusterNames().isEmpty())
    }

    @Test
    fun tooShortAudioDoesNotInventAFirstSpeakerOrCreateACluster() {
        val identifier = SpeakerIdentifier()
        val result = identifier.identify(ShortArray(128))
        assertEquals("UNKNOWN", result.speakerId)
        assertEquals(0f, result.similarity)
        assertFalse(result.isEnrolledProfile)
        assertTrue(identifier.sessionClusterNames().isEmpty())
    }
}
