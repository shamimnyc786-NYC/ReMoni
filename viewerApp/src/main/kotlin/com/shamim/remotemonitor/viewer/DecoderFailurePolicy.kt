package com.shamim.remotemonitor.viewer

import android.media.MediaCodec

/**
 * Decides how [H264HardwareDecoder] reacts to a runtime decode failure.
 *
 * A recoverable/transient [MediaCodec.CodecException] (or a plain [IllegalStateException] from a
 * codec that was flushed/stopped under us) must NOT permanently demote the viewer to the CPU
 * software decoder: we soft-reset the *same* hardware path, ask the host for a fresh IDR and keep
 * the control session untouched. Only repeated or fatal failures degrade the path.
 *
 * Pure and socket-free so it is trivially unit-testable.
 */
internal object DecoderFailurePolicy {
    enum class Action { SOFT_RESET, DEGRADE_PATH }

    const val MAX_CONSECUTIVE_SOFT_RESETS = 3

    fun classify(
        isCodecException: Boolean,
        isTransient: Boolean,
        isRecoverable: Boolean,
        isIllegalState: Boolean,
        consecutiveSoftResets: Int,
    ): Action {
        if (consecutiveSoftResets >= MAX_CONSECUTIVE_SOFT_RESETS) return Action.DEGRADE_PATH
        val softCandidate = if (isCodecException) (isTransient || isRecoverable) else isIllegalState
        return if (softCandidate) Action.SOFT_RESET else Action.DEGRADE_PATH
    }

    fun classify(error: Throwable, consecutiveSoftResets: Int): Action {
        val codec = error as? MediaCodec.CodecException
        return classify(
            isCodecException = codec != null,
            isTransient = codec?.isTransient == true,
            isRecoverable = codec?.isRecoverable == true,
            isIllegalState = error is IllegalStateException,
            consecutiveSoftResets = consecutiveSoftResets,
        )
    }
}
