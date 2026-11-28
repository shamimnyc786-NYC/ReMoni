package com.shamim.remotemonitor.neural

import com.shamim.remotemonitor.analysis.AudioSourceType
import kotlin.math.abs

sealed interface FusionEvent {
    data class AudioVisualCorroborated(
        val memberId: String,
        val voiceStartMs: Long,
        val voiceEndMs: Long,
        val faceTimestampMs: Long,
        val voiceSimilarity: Float,
        val faceSimilarity: Float,
    ) : FusionEvent

    data class ConversationDetected(
        val memberIds: List<String>,
        val windowStartMs: Long,
        val windowEndMs: Long,
        val turnCount: Int,
    ) : FusionEvent
}

/**
 * Named cross-modal fusion over a 5 s window:
 * - same member's FACE + LIVE_PERSON VOICE within [windowMs] →
 *   [FusionEvent.AudioVisualCorroborated] (deduped per member per window).
 * - ≥2 enrolled members with turns inside [conversationWindowMs] with the last
 *   two turns from different members → [FusionEvent.ConversationDetected].
 *
 * TV_MEDIA voice never fuses. Pure logic, no I/O; the logger persists events.
 */
class IdentityFusionEngine(
    private val windowMs: Long = 5_000L,
    private val conversationWindowMs: Long = 30_000L,
    private val conversationCooldownMs: Long = 60_000L,
) {
    private data class VoiceTurn(
        val memberId: String,
        val startMs: Long,
        val endMs: Long,
        val similarity: Float,
    )

    private data class FaceSight(
        val memberId: String,
        val timestampMs: Long,
        val similarity: Float,
    )

    private val recentVoices = ArrayDeque<VoiceTurn>()
    private val recentFaces = ArrayDeque<FaceSight>()
    private val turnHistory = ArrayDeque<VoiceTurn>()
    private val avEmittedAt = HashMap<String, Long>()
    private var lastConversationMs = 0L
    private var lastConversationMembers: Set<String> = emptySet()

    @Synchronized
    fun observeVoice(obs: VoiceObservation): List<FusionEvent> {
        val events = ArrayList<FusionEvent>(2)
        prune(obs.endMs)
        val memberId = obs.memberId
        if (memberId != null && obs.sourceType == AudioSourceType.LIVE_PERSON) {
            val turn = VoiceTurn(memberId, obs.startMs, obs.endMs, obs.similarity)
            recentVoices.addLast(turn)
            turnHistory.addLast(turn)
            val face = recentFaces.lastOrNull {
                it.memberId == memberId && abs(it.timestampMs - obs.endMs) <= windowMs
            }
            if (face != null && dueForAv(memberId, obs.endMs)) {
                avEmittedAt[memberId] = obs.endMs
                events.add(
                    FusionEvent.AudioVisualCorroborated(
                        memberId = memberId,
                        voiceStartMs = obs.startMs,
                        voiceEndMs = obs.endMs,
                        faceTimestampMs = face.timestampMs,
                        voiceSimilarity = obs.similarity,
                        faceSimilarity = face.similarity,
                    ),
                )
            }
            checkConversation(obs.endMs)?.let { events.add(it) }
        }
        return events
    }

    @Synchronized
    fun observeFace(memberId: String?, timestampMs: Long, similarity: Float): List<FusionEvent> {
        prune(timestampMs)
        if (memberId == null) return emptyList()
        recentFaces.addLast(FaceSight(memberId, timestampMs, similarity))
        val voice = recentVoices.lastOrNull {
            it.memberId == memberId && abs(timestampMs - it.endMs) <= windowMs
        } ?: return emptyList()
        if (!dueForAv(memberId, timestampMs)) return emptyList()
        avEmittedAt[memberId] = timestampMs
        return listOf(
            FusionEvent.AudioVisualCorroborated(
                memberId = memberId,
                voiceStartMs = voice.startMs,
                voiceEndMs = voice.endMs,
                faceTimestampMs = timestampMs,
                voiceSimilarity = voice.similarity,
                faceSimilarity = similarity,
            ),
        )
    }

    @Synchronized
    fun isRecentlyCorroborated(memberId: String, nowMs: Long): Boolean {
        val last = avEmittedAt[memberId] ?: return false
        return nowMs - last <= windowMs
    }

    @Synchronized
    fun reset() {
        recentVoices.clear()
        recentFaces.clear()
        turnHistory.clear()
        avEmittedAt.clear()
        lastConversationMs = 0L
        lastConversationMembers = emptySet()
    }

    private fun dueForAv(memberId: String, nowMs: Long): Boolean {
        val last = avEmittedAt[memberId] ?: return true
        return nowMs - last >= windowMs
    }

    private fun checkConversation(nowMs: Long): FusionEvent.ConversationDetected? {
        if (turnHistory.size < 2) return null
        val members = turnHistory.map { it.memberId }.toSet()
        if (members.size < 2) return null
        val lastTwo = turnHistory.takeLast(2)
        if (lastTwo[0].memberId == lastTwo[1].memberId) return null
        if (members == lastConversationMembers && nowMs - lastConversationMs < conversationCooldownMs) {
            return null
        }
        lastConversationMs = nowMs
        lastConversationMembers = members
        return FusionEvent.ConversationDetected(
            memberIds = members.toList(),
            windowStartMs = turnHistory.first().startMs,
            windowEndMs = nowMs,
            turnCount = turnHistory.size,
        )
    }

    private fun prune(nowMs: Long) {
        val horizon = maxOf(windowMs, conversationWindowMs)
        while (recentVoices.isNotEmpty() && nowMs - recentVoices.first().endMs > horizon) {
            recentVoices.removeFirst()
        }
        while (recentFaces.isNotEmpty() && nowMs - recentFaces.first().timestampMs > horizon) {
            recentFaces.removeFirst()
        }
        while (turnHistory.isNotEmpty() && nowMs - turnHistory.first().endMs > conversationWindowMs) {
            turnHistory.removeFirst()
        }
    }
}
