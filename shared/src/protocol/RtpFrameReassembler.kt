package com.shamim.remotemonitor.protocol

import java.util.concurrent.ConcurrentHashMap

/**
 * Reassembles RTP-packetized H.264/HEVC access units from UDP datagrams with sequence
 * tracking, out-of-order buffering, and bounded 50-80ms jitter deadline recovery.
 */
class RtpFrameReassembler(
    private val jitterDeadlineMs: Long = 60L,
    private val onMissingPacketRequestSyncFrame: () -> Unit = {},
    private val onFrameReassembled: (EncodedAccessUnit) -> Unit = {}
) {
    private data class RtpPacketInfo(
        val header: RtpProtocol.RtpHeader,
        val payload: ByteArray,
        val arrivalTimeMs: Long
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is RtpPacketInfo) return false
            return header == other.header && payload.contentEquals(other.payload) && arrivalTimeMs == other.arrivalTimeMs
        }

        override fun hashCode(): Int {
            var result = header.hashCode()
            result = 31 * result + payload.contentHashCode()
            result = 31 * result + arrivalTimeMs.hashCode()
            return result
        }
    }

    private class FrameAssembler(
        val timestamp: Long,
        val arrivalTimeMs: Long
    ) {
        val packets = mutableMapOf<Int, RtpPacketInfo>()
        var markerSeen: Boolean = false

        fun addPacket(info: RtpPacketInfo) {
            packets[info.header.sequenceNumber] = info
            if (info.header.marker) {
                markerSeen = true
            }
        }

        fun isComplete(): Boolean {
            if (!markerSeen || packets.isEmpty()) return false
            val sortedSeqs = packets.keys.sorted()
            if (sortedSeqs.isEmpty()) return false
            val startSeq = sortedSeqs.first()
            val endSeq = sortedSeqs.last()
            val count = (endSeq - startSeq + 1) and 0xFFFF
            if (count != packets.size) return false
            if (packets[endSeq]?.header?.marker != true) return false

            val firstPkt = packets[startSeq] ?: return false
            val payload = firstPkt.payload
            if (payload.isEmpty()) return false
            val pt = firstPkt.header.payloadType
            if (pt == RtpProtocol.PT_AVC) {
                val nalType = payload[0].toInt() and 0x1F
                if (nalType == 28) {
                    if (payload.size < 2) return false
                    val isStart = (payload[1].toInt() and 0x80) != 0
                    if (!isStart) return false
                }
            } else if (pt == RtpProtocol.PT_HEVC) {
                val nalType = (payload[0].toInt() ushr 1) and 0x3F
                if (nalType == 49) {
                    if (payload.size < 3) return false
                    val isStart = (payload[2].toInt() and 0x80) != 0
                    if (!isStart) return false
                }
            }
            return true
        }

        fun assembleUnit(): EncodedAccessUnit? {
            if (!isComplete()) return null
            val sorted = packets.values.sortedBy { it.header.sequenceNumber }
            if (sorted.isEmpty()) return null

            val pt = sorted.first().header.payloadType
            val codec = if (pt == RtpProtocol.PT_HEVC) VideoCodec.HEVC else VideoCodec.AVC
            val ptsUs = (sorted.first().header.timestamp * 1000L / 90L)

            val nalBytes = mutableListOf<Byte>()
            val width = 1280
            val height = 720
            var flags = 0

            var i = 0
            while (i < sorted.size) {
                val pkt = sorted[i]
                val payload = pkt.payload
                if (payload.isEmpty()) {
                    i++
                    continue
                }

                if (codec == VideoCodec.AVC) {
                    val nalType = payload[0].toInt() and 0x1F
                    if (nalType == 28 && payload.size >= 2) { // FU-A
                        val fuHeader = payload[1].toInt()
                        val isStart = (fuHeader and 0x80) != 0
                        val origNalType = fuHeader and 0x1F
                        val forbiddenAndNri = payload[0].toInt() and 0xE0
                        val reconstructedHeader = (forbiddenAndNri or origNalType).toByte()

                        if (isStart) {
                            nalBytes.addAll(listOf(0, 0, 0, 1))
                            nalBytes.add(reconstructedHeader)
                        }
                        for (b in 2 until payload.size) {
                            nalBytes.add(payload[b])
                        }
                        if (origNalType == 5 || origNalType == 7 || origNalType == 8) {
                            if (origNalType == 5) flags = flags or H264AccessUnit.FLAG_KEY_FRAME
                            if (origNalType == 7 || origNalType == 8) flags = flags or H264AccessUnit.FLAG_CODEC_CONFIG
                        }
                    } else { // Single NAL
                        nalBytes.addAll(listOf(0, 0, 0, 1))
                        for (b in payload.indices) {
                            nalBytes.add(payload[b])
                        }
                        if (nalType == 5) flags = flags or H264AccessUnit.FLAG_KEY_FRAME
                        if (nalType == 7 || nalType == 8) flags = flags or H264AccessUnit.FLAG_CODEC_CONFIG
                    }
                } else { // HEVC
                    val nalType = (payload[0].toInt() ushr 1) and 0x3F
                    if (nalType == 49 && payload.size >= 3) { // FU
                        val fuHeader = payload[2].toInt()
                        val isStart = (fuHeader and 0x80) != 0
                        val origNalType = fuHeader and 0x3F
                        val f = payload[0].toInt() and 0x80
                        val layerId = ((payload[0].toInt() and 1) shl 5) or ((payload[1].toInt() ushr 3) and 0x1F)
                        val tid = payload[1].toInt() and 0x07

                        val hdr1 = (f or (origNalType shl 1) or (layerId ushr 5)).toByte()
                        val hdr2 = (((layerId and 0x1F) shl 3) or tid).toByte()

                        if (isStart) {
                            nalBytes.addAll(listOf(0, 0, 0, 1))
                            nalBytes.add(hdr1)
                            nalBytes.add(hdr2)
                        }
                        for (b in 3 until payload.size) {
                            nalBytes.add(payload[b])
                        }
                        if (origNalType in 16..21) flags = flags or H264AccessUnit.FLAG_KEY_FRAME
                        if (origNalType in 32..34) flags = flags or H264AccessUnit.FLAG_CODEC_CONFIG
                    } else {
                        nalBytes.addAll(listOf(0, 0, 0, 1))
                        for (b in payload.indices) {
                            nalBytes.add(payload[b])
                        }
                        if (nalType in 16..21) flags = flags or H264AccessUnit.FLAG_KEY_FRAME
                        if (nalType in 32..34) flags = flags or H264AccessUnit.FLAG_CODEC_CONFIG
                    }
                }
                i++
            }

            val data = nalBytes.toByteArray()
            if (data.isEmpty()) return null

            return EncodedAccessUnit(
                codec = codec,
                width = width,
                height = height,
                flags = flags,
                ptsUs = ptsUs,
                data = data
            )
        }
    }

    private val pendingFrames = ConcurrentHashMap<Long, FrameAssembler>()
    private var lastReceivedSeq = -1

    @Synchronized
    fun submitRtpPacket(datagram: ByteArray, length: Int = datagram.size, nowMs: Long = System.currentTimeMillis()) {
        pruneExpiredFrames(nowMs)
        val header = RtpProtocol.RtpHeader.decode(datagram, 0) ?: return
        val payloadOffset = RtpProtocol.RTP_HEADER_SIZE
        if (length < payloadOffset) return

        val payload = datagram.copyOfRange(payloadOffset, length)
        val ts = header.timestamp

        val currentSeq = header.sequenceNumber
        lastReceivedSeq = currentSeq

        val assembler = pendingFrames.getOrPut(ts) { FrameAssembler(ts, nowMs) }
        assembler.addPacket(RtpPacketInfo(header, payload, nowMs))

        if (assembler.isComplete()) {
            val unit = assembler.assembleUnit()
            pendingFrames.remove(ts)
            if (unit != null) {
                onFrameReassembled(unit)
            }
        }

        pruneExpiredFrames(nowMs)
    }

    @Synchronized
    private fun pruneExpiredFrames(nowMs: Long) {
        val expiredKeys = mutableListOf<Long>()
        for ((ts, asm) in pendingFrames) {
            if (nowMs - asm.arrivalTimeMs > jitterDeadlineMs) {
                expiredKeys.add(ts)
            }
        }
        if (expiredKeys.isNotEmpty()) {
            for (ts in expiredKeys) {
                pendingFrames.remove(ts)
            }
            onMissingPacketRequestSyncFrame()
        }
    }

    @Synchronized
    fun reset() {
        pendingFrames.clear()
        lastReceivedSeq = -1
    }
}
