package com.shamim.remotemonitor.analysis

/**
 * DERP-aware link quality classification for the Host->Viewer streaming path.
 *
 * Tailscale connects peers over one of three transports, and RemoteMonitor must
 * behave differently on each:
 *
 * - [DirectLAN]: same-subnet UDP, sub-millisecond RTT. Everything runs wide open.
 * - [DirectTailscale]: true WireGuard P2P over the WAN. Good throughput, moderate RTT.
 * - [DerpRelay]: no direct UDP path was established, so packets hop through a
 *   region DERP relay. High RTT, low throughput, and each byte competes with the
 *   live video stream on the same relay tunnel.
 *
 * The profile is intentionally separate from [TransportKind] (which describes the
 * *local NIC* carrying the VPN) and [AbrTier] (which describes *encoder targets*):
 * this describes the *effective peer path*, which is what determines whether
 * background bulk transfers such as forensic chunk uploads are safe to run.
 */
enum class LinkQualityProfile(
    val label: String,
    /** Hard ceiling applied to the live H.264 bitrate; `Int.MAX_VALUE` == uncapped. */
    val maxBitrateBps: Int,
    /** Hard ceiling applied to capture pacing; `Int.MAX_VALUE` == uncapped. */
    val maxCaptureFps: Int,
    /** True when non-critical bulk uploads must be held back until the link recovers. */
    val pauseBulkUploads: Boolean,
) {
    DIRECT_LAN("Direct LAN", Int.MAX_VALUE, Int.MAX_VALUE, false),
    DIRECT_TAILSCALE("Direct Tailscale P2P", Int.MAX_VALUE, Int.MAX_VALUE, false),
    DERP_RELAY("DERP Relay", 450_000, 12, true);

    /** Requests strictly less than this many bytes should be held back while profile is degraded. */
    val isDegraded: Boolean
        get() = this == DERP_RELAY

    companion object {
        /**
         * Resolves the effective peer path from observed RTT and topology hints.
         *
         * Pure/stateless: use [LinkQualityEstimator] when hysteresis is needed to
         * stop a jittery relay from flapping between profiles.
         */
        fun resolve(rttMs: Long?, isTailscale: Boolean, isLocalAreaNetwork: Boolean): LinkQualityProfile = when {
            isLocalAreaNetwork -> DIRECT_LAN
            (rttMs ?: 0L) > DEFAULT_DERP_RTT_MS -> DERP_RELAY
            isTailscale -> DIRECT_TAILSCALE
            else -> DIRECT_LAN
        }

        /** RTT above which a Tailscale peer is assumed to be riding a DERP relay. */
        const val DEFAULT_DERP_RTT_MS: Long = 150L
    }
}

/**
 * Stateful, allocation-light estimator that converts a stream of RTT samples into a
 * stable [LinkQualityProfile].
 *
 * A single latency spike must not thrash the encoder (reconfiguring MediaCodec is
 * expensive and visibly stutters the stream), so escalation into
 * [LinkQualityProfile.DERP_RELAY] is immediate while recovery requires the RTT to
 * fall below `enterRttMs - hysteresisMarginMs` and stay there for [holdDownMs].
 * This mirrors the asymmetric attack/release used by [AdaptiveStreamController].
 */
class LinkQualityEstimator(
    private val enterRttMs: Long = LinkQualityProfile.DEFAULT_DERP_RTT_MS,
    private val hysteresisMarginMs: Long = 40L,
    private val holdDownMs: Long = 10_000L,
) {
    init {
        require(enterRttMs > 0 && hysteresisMarginMs in 0 until enterRttMs && holdDownMs >= 0) {
            "Invalid link hysteresis thresholds"
        }
    }
    private val exitRttMs: Long = (enterRttMs - hysteresisMarginMs).coerceAtLeast(1L)

    private var current: LinkQualityProfile = LinkQualityProfile.DIRECT_LAN
    private var lastPressureMs: Long = Long.MIN_VALUE / 4
    private var goodSinceMs: Long? = null
    private var transitionCount: Int = 0

    @Synchronized
    fun current(): LinkQualityProfile = current

    @Synchronized
    fun transitionCount(): Int = transitionCount

    @Synchronized
    fun reset() {
        current = LinkQualityProfile.DIRECT_LAN
        lastPressureMs = Long.MIN_VALUE / 4
        goodSinceMs = null
        transitionCount = 0
    }

    /**
     * Feeds one observation and returns the (possibly unchanged) active profile.
     *
     * @param rttMs last measured peer RTT, or null when no sample exists yet.
     * @param isTailscale true when the socket is bound to a Tailscale/VPN interface.
     * @param isLocalAreaNetwork true when the peer address is on the same LAN subnet.
     * @param nowMs monotonic clock reading for this observation.
     */
    @Synchronized
    fun observe(
        rttMs: Long?,
        isTailscale: Boolean,
        isLocalAreaNetwork: Boolean = false,
        nowMs: Long,
    ): LinkQualityProfile {
        val next = when {
            // A LAN peer never traverses a relay, regardless of a momentary scheduling spike.
            isLocalAreaNetwork -> {
                goodSinceMs = null
                LinkQualityProfile.DIRECT_LAN
            }

            // Unknown latency: fall back to topology so a cold session is not throttled.
            rttMs == null || rttMs < 0L -> {
                goodSinceMs = null
                if (current == LinkQualityProfile.DERP_RELAY) current
                else if (isTailscale) LinkQualityProfile.DIRECT_TAILSCALE else LinkQualityProfile.DIRECT_LAN
            }

            // Escalate immediately on any sample past the enter threshold.
            (current == LinkQualityProfile.DERP_RELAY) -> {
                if (rttMs <= exitRttMs) {
                    val since = goodSinceMs?.takeIf { it <= nowMs } ?: nowMs.also { goodSinceMs = it }
                    if (nowMs - since >= holdDownMs) {
                        goodSinceMs = null
                        if (isTailscale) LinkQualityProfile.DIRECT_TAILSCALE else LinkQualityProfile.DIRECT_LAN
                    } else {
                        LinkQualityProfile.DERP_RELAY
                    }
                } else {
                    goodSinceMs = null
                    LinkQualityProfile.DERP_RELAY
                }
            }

            rttMs > enterRttMs -> LinkQualityProfile.DERP_RELAY

            else -> if (isTailscale) LinkQualityProfile.DIRECT_TAILSCALE else LinkQualityProfile.DIRECT_LAN
        }

        if (next != current) {
            transitionCount++
            if (next == LinkQualityProfile.DERP_RELAY) lastPressureMs = nowMs
            current = next
        } else if (next == LinkQualityProfile.DERP_RELAY) {
            lastPressureMs = nowMs
        }
        return current
    }

    /** Milliseconds since the estimator last saw degraded-link pressure. */
    @Synchronized
    fun msSinceLastPressure(nowMs: Long): Long =
        if (lastPressureMs == Long.MIN_VALUE / 4) Long.MAX_VALUE else (nowMs - lastPressureMs).coerceAtLeast(0L)
}
