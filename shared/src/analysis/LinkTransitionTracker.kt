package com.shamim.remotemonitor.analysis

/**
 * Coarse active link state observed across Wi-Fi, Cellular, Ethernet, and Tailscale VPN mesh.
 */
enum class LinkState(val label: String) {
    STABLE("Stable"),
    HANDOFF_IN_PROGRESS("Network Handoff"),
    RECOVERED("Handoff Recovered"),
    TRUE_DISCONNECT("Disconnected"),
}

/**
 * Record of a single transport or socket link transition for diagnostics and alert gating.
 */
data class LinkTransitionEvent(
    val fromTransport: TransportKind,
    val toTransport: TransportKind,
    val state: LinkState,
    val detail: String,
    val timestampMs: Long,
)

/**
 * Tracks network transport transitions across Wi-Fi, Cellular, and Tailscale VPN so
 * brief socket drops caused by an interface handoff are classified as [LinkState.HANDOFF_IN_PROGRESS]
 * rather than triggering false "Host offline" alerts.
 *
 * If the peer does not reconnect within [handoffGraceMs], [evaluate] escalates the state
 * to [LinkState.TRUE_DISCONNECT].
 */
class LinkTransitionTracker(
    private val handoffGraceMs: Long = 12_000L,
    private val recentNetworkChangeWindowMs: Long = 6_000L,
) {
    private var currentTransport: TransportKind = TransportKind.UNKNOWN
    private var lastNetworkChangeMs: Long = Long.MIN_VALUE / 4
    private var disconnectedSinceMs: Long? = null
    private var currentState: LinkState = LinkState.STABLE
    private var handoffCount: Int = 0
    private var trueDisconnectCount: Int = 0
    private val recentTransitions = ArrayDeque<LinkTransitionEvent>(24)

    @Synchronized
    fun currentState(): LinkState = currentState

    @Synchronized
    fun currentTransport(): TransportKind = currentTransport

    @Synchronized
    fun handoffCount(): Int = handoffCount

    @Synchronized
    fun trueDisconnectCount(): Int = trueDisconnectCount

    @Synchronized
    fun recentHistory(): List<LinkTransitionEvent> = recentTransitions.toList()

    @Synchronized
    fun reset() {
        currentTransport = TransportKind.UNKNOWN
        lastNetworkChangeMs = Long.MIN_VALUE / 4
        disconnectedSinceMs = null
        currentState = LinkState.STABLE
        handoffCount = 0
        trueDisconnectCount = 0
        recentTransitions.clear()
    }

    /**
     * Called when OS ConnectivityManager / Host telemetry reports a transport change
     * (e.g., Wi-Fi -> Tailscale Cellular, or Wi-Fi -> Offline -> Wi-Fi).
     */
    @Synchronized
    fun onTransportChanged(newTransport: TransportKind, nowMs: Long, detail: String = ""): LinkTransitionEvent? {
        if (newTransport == currentTransport) return null
        val prev = currentTransport
        currentTransport = newTransport
        lastNetworkChangeMs = nowMs

        val nextState = when {
            currentState == LinkState.TRUE_DISCONNECT && disconnectedSinceMs != null -> LinkState.TRUE_DISCONNECT
            disconnectedSinceMs != null && newTransport != TransportKind.OFFLINE -> LinkState.HANDOFF_IN_PROGRESS
            prev != TransportKind.UNKNOWN && newTransport != prev -> LinkState.HANDOFF_IN_PROGRESS
            else -> currentState
        }
        if (nextState == LinkState.HANDOFF_IN_PROGRESS && currentState != LinkState.HANDOFF_IN_PROGRESS) {
            handoffCount++
        }
        currentState = nextState
        val ev = LinkTransitionEvent(
            fromTransport = prev,
            toTransport = newTransport,
            state = currentState,
            detail = detail.ifBlank { "${prev.label} -> ${newTransport.label}" },
            timestampMs = nowMs,
        )
        record(ev)
        return ev
    }

    /**
     * Called when a socket disconnects unexpectedly.
     * Returns `true` if this drop should be treated as a transient network handoff
     * (suppressing immediate "Host offline" alerts), or `false` if it looks like a true disconnect.
     */
    @Synchronized
    fun onSocketDisconnected(
        reason: String,
        nowMs: Long,
        observedTransport: TransportKind? = null,
    ): Boolean {
        if (disconnectedSinceMs != null) {
            evaluateGraceTimeout(nowMs)
            return currentState == LinkState.HANDOFF_IN_PROGRESS
        }
        val prev = currentTransport
        if (observedTransport != null && observedTransport != currentTransport) {
            currentTransport = observedTransport
            lastNetworkChangeMs = nowMs
        }
        if (disconnectedSinceMs == null) {
            disconnectedSinceMs = nowMs
        }

        val recentSwitch = nowMs >= lastNetworkChangeMs &&
            (nowMs - lastNetworkChangeMs) <= recentNetworkChangeWindowMs
        val isTailscaleLink = currentTransport == TransportKind.TAILSCALE_WIFI ||
            currentTransport == TransportKind.TAILSCALE_CELLULAR ||
            prev == TransportKind.TAILSCALE_WIFI ||
            prev == TransportKind.TAILSCALE_CELLULAR
        val isHandoffReason = reason.contains("Network is unreachable", ignoreCase = true) ||
            reason.contains("Software caused connection abort", ignoreCase = true) ||
            reason.contains("Connection reset", ignoreCase = true) ||
            reason.contains("handoff", ignoreCase = true)

        val classifyAsHandoff = recentSwitch || (isTailscaleLink && isHandoffReason)
        if (classifyAsHandoff) {
            if (currentState != LinkState.HANDOFF_IN_PROGRESS) {
                handoffCount++
            }
            currentState = LinkState.HANDOFF_IN_PROGRESS
            record(
                LinkTransitionEvent(
                    fromTransport = prev,
                    toTransport = currentTransport,
                    state = LinkState.HANDOFF_IN_PROGRESS,
                    detail = "Transient handoff ($reason)",
                    timestampMs = nowMs,
                ),
            )
            return true
        }

        currentState = LinkState.TRUE_DISCONNECT
        trueDisconnectCount++
        record(
            LinkTransitionEvent(
                fromTransport = prev,
                toTransport = currentTransport,
                state = LinkState.TRUE_DISCONNECT,
                detail = "True disconnect ($reason)",
                timestampMs = nowMs,
            ),
        )
        return false
    }

    /**
     * Called when the socket successfully connects or reconnects.
     */
    @Synchronized
    fun onSocketConnected(transport: TransportKind, nowMs: Long): LinkTransitionEvent {
        val prev = currentTransport
        val wasHandoff = currentState == LinkState.HANDOFF_IN_PROGRESS
        currentTransport = transport
        disconnectedSinceMs = null
        currentState = if (wasHandoff) LinkState.RECOVERED else LinkState.STABLE
        val ev = LinkTransitionEvent(
            fromTransport = prev,
            toTransport = transport,
            state = currentState,
            detail = if (wasHandoff) {
                "Recovered on ${transport.label}"
            } else {
                "Connected on ${transport.label}"
            },
            timestampMs = nowMs,
        )
        record(ev)
        return ev
    }

    /**
     * Periodic tick to escalate an unfinished [LinkState.HANDOFF_IN_PROGRESS] to
     * [LinkState.TRUE_DISCONNECT] once [handoffGraceMs] expires.
     *
     * Returns `true` on the exact transition into [LinkState.TRUE_DISCONNECT] so the caller
     * can fire the deferred "Host offline" alert exactly once.
     */
    @Synchronized
    fun evaluateGraceTimeout(nowMs: Long): Boolean {
        val droppedAt = disconnectedSinceMs ?: return false
        if (currentState != LinkState.HANDOFF_IN_PROGRESS) return false
        if (nowMs - droppedAt < handoffGraceMs) return false

        currentState = LinkState.TRUE_DISCONNECT
        trueDisconnectCount++
        record(
            LinkTransitionEvent(
                fromTransport = currentTransport,
                toTransport = currentTransport,
                state = LinkState.TRUE_DISCONNECT,
                detail = "Handoff grace (${handoffGraceMs}ms) expired without reconnect",
                timestampMs = nowMs,
            ),
        )
        return true
    }

    private fun record(ev: LinkTransitionEvent) {
        recentTransitions.addLast(ev)
        while (recentTransitions.size > 24) {
            recentTransitions.removeFirst()
        }
    }
}
