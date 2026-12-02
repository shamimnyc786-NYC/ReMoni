package com.shamim.remotemonitor.protocol

import java.nio.ByteBuffer

object RtpProtocol {
    const val RTP_HEADER_SIZE: Int = 12
    const val MAX_UDP_PAYLOAD_BYTES: Int = RtpAeadCipher.MAX_TAILSCALE_UDP_DATAGRAM_BYTES // 1150B Tailscale WireGuard safe MTU
    const val PT_AVC: Int = 96
    const val PT_HEVC: Int = 97

    data class RtpHeader(
        val marker: Boolean,
        val payloadType: Int,
        val sequenceNumber: Int, // 0..65535
        val timestamp: Long,     // 90 kHz clock
        val ssrc: Long,          // 32-bit SSRC
    ) {
        fun encode(): ByteArray {
            val buf = ByteBuffer.allocate(RTP_HEADER_SIZE)
            buf.put(0x80.toByte()) // V=2, P=0, X=0, CC=0
            val mAndPt = ((if (marker) 0x80 else 0) or (payloadType and 0x7F)).toByte()
            buf.put(mAndPt)
            buf.putShort(sequenceNumber.toShort())
            buf.putInt(timestamp.toInt())
            buf.putInt(ssrc.toInt())
            return buf.array()
        }

        companion object {
            fun decode(bytes: ByteArray, offset: Int = 0): RtpHeader? {
                if (bytes.size - offset < RTP_HEADER_SIZE) return null
                val b0 = bytes[offset].toInt() and 0xFF
                if ((b0 ushr 6) != 2) return null // V != 2
                val b1 = bytes[offset + 1].toInt() and 0xFF
                val marker = (b1 and 0x80) != 0
                val pt = b1 and 0x7F
                val seq = ((bytes[offset + 2].toInt() and 0xFF) shl 8) or (bytes[offset + 3].toInt() and 0xFF)
                val ts = ((bytes[offset + 4].toLong() and 0xFF) shl 24) or
                    ((bytes[offset + 5].toLong() and 0xFF) shl 16) or
                    ((bytes[offset + 6].toLong() and 0xFF) shl 8) or
                    (bytes[offset + 7].toLong() and 0xFF)
                val ssrc = ((bytes[offset + 8].toLong() and 0xFF) shl 24) or
                    ((bytes[offset + 9].toLong() and 0xFF) shl 16) or
                    ((bytes[offset + 10].toLong() and 0xFF) shl 8) or
                    (bytes[offset + 11].toLong() and 0xFF)
                return RtpHeader(marker, pt, seq, ts, ssrc)
            }
        }
    }

    fun sequenceGreaterThan(s1: Int, s2: Int): Boolean {
        // 16-bit wrap-safe comparison
        val diff = (s1 - s2) and 0xFFFF
        return diff > 0 && diff < 32768
    }

    fun stripAnnexBStartCode(data: ByteArray): ByteArray {
        var start = 0
        if (data.size >= 4 && data[0] == 0.toByte() && data[1] == 0.toByte() && data[2] == 0.toByte() && data[3] == 1.toByte()) {
            start = 4
        } else if (data.size >= 3 && data[0] == 0.toByte() && data[1] == 0.toByte() && data[2] == 1.toByte()) {
            start = 3
        }
        if (start == 0) return data
        return data.copyOfRange(start, data.size)
    }

    /**
     * Fragment an access unit into RTP packets whose plaintext size stays within [maxPacketBytes]
     * (default 1134B = 1150B Tailscale-safe datagram cap minus 16B AES-GCM authentication tag).
     */
    fun packetize(
        unit: EncodedAccessUnit,
        ssrc: Long,
        startSeq: Int,
        maxPacketBytes: Int = MAX_UDP_PAYLOAD_BYTES - RtpAeadCipher.GCM_TAG_BYTES,
    ): List<ByteArray> {
        val effectiveMaxPacket = maxPacketBytes.coerceAtLeast(RTP_HEADER_SIZE + 16)
        val packets = ArrayList<ByteArray>()
        val nalUs = extractNalUnits(unit.data)
        var seq = startSeq and 0xFFFF
        val ts = (unit.ptsUs * 90L / 1000L) and 0xFFFFFFFFL
        val pt = if (unit.codec == VideoCodec.HEVC) PT_HEVC else PT_AVC
        val maxSingleNalPayload = effectiveMaxPacket - RTP_HEADER_SIZE
        val fragHeaderBytes = if (unit.codec == VideoCodec.HEVC) 3 else 2
        val maxFragPayload = effectiveMaxPacket - RTP_HEADER_SIZE - fragHeaderBytes

        for ((index, nal) in nalUs.withIndex()) {
            val isLastNal = index == nalUs.size - 1
            val cleanNal = stripAnnexBStartCode(nal)
            if (cleanNal.isEmpty()) continue

            if (cleanNal.size <= maxSingleNalPayload) {
                // Single NAL unit packet
                val header = RtpHeader(marker = isLastNal, payloadType = pt, sequenceNumber = seq, timestamp = ts, ssrc = ssrc)
                val pkt = ByteBuffer.allocate(RTP_HEADER_SIZE + cleanNal.size)
                    .put(header.encode())
                    .put(cleanNal)
                    .array()
                packets.add(pkt)
                seq = (seq + 1) and 0xFFFF
            } else {
                // Fragmented NAL unit (FU-A for AVC, FU for HEVC)
                if (unit.codec == VideoCodec.HEVC) {
                    // RFC 7798 HEVC FU fragmentation (2B PayloadHdr + 1B FU header)
                    if (cleanNal.size < 3) continue
                    val header0 = cleanNal[0]
                    val header1 = cleanNal[1]
                    val nalType = (header0.toInt() ushr 1) and 0x3F
                    val layerId = ((header0.toInt() and 1) shl 5) or ((header1.toInt() ushr 3) and 0x1F)
                    val tid = header1.toInt() and 0x07

                    val f = header0.toInt() and 0x80
                    val payloadHdrByte1 = (f or (49 shl 1) or (layerId ushr 5)).toByte()
                    val payloadHdrByte2 = (((layerId and 0x1F) shl 3) or tid).toByte()

                    var offset = 2
                    var bytesRemaining = cleanNal.size - 2

                    while (bytesRemaining > 0) {
                        val chunkSize = minOf(bytesRemaining, maxFragPayload)
                        val isStart = offset == 2
                        val isEnd = bytesRemaining == chunkSize
                        val marker = isLastNal && isEnd

                        val fuHeaderByte = ((if (isStart) 0x80 else 0) or (if (isEnd) 0x40 else 0) or nalType).toByte()

                        val header = RtpHeader(marker = marker, payloadType = pt, sequenceNumber = seq, timestamp = ts, ssrc = ssrc)
                        val pkt = ByteBuffer.allocate(RTP_HEADER_SIZE + 2 + 1 + chunkSize)
                            .put(header.encode())
                            .put(payloadHdrByte1)
                            .put(payloadHdrByte2)
                            .put(fuHeaderByte)
                            .put(cleanNal, offset, chunkSize)
                            .array()
                        packets.add(pkt)
                        seq = (seq + 1) and 0xFFFF
                        offset += chunkSize
                        bytesRemaining -= chunkSize
                    }
                } else {
                    // RFC 6184 H.264 FU-A fragmentation (1B FU indicator + 1B FU header)
                    if (cleanNal.size < 2) continue
                    val forbiddenAndNri = (cleanNal[0].toInt() and 0xE0).toByte()
                    val nalType = (cleanNal[0].toInt() and 0x1F).toByte()
                    val fuIndicator = (forbiddenAndNri.toInt() or 28).toByte() // type 28 = FU-A

                    var offset = 1
                    var bytesRemaining = cleanNal.size - 1

                    while (bytesRemaining > 0) {
                        val chunkSize = minOf(bytesRemaining, maxFragPayload)
                        val isStart = offset == 1
                        val isEnd = bytesRemaining == chunkSize
                        val marker = isLastNal && isEnd

                        val fuHeader = ((if (isStart) 0x80 else 0) or (if (isEnd) 0x40 else 0) or nalType.toInt()).toByte()

                        val header = RtpHeader(marker = marker, payloadType = pt, sequenceNumber = seq, timestamp = ts, ssrc = ssrc)
                        val pkt = ByteBuffer.allocate(RTP_HEADER_SIZE + 1 + 1 + chunkSize)
                            .put(header.encode())
                            .put(fuIndicator)
                            .put(fuHeader)
                            .put(cleanNal, offset, chunkSize)
                            .array()
                        packets.add(pkt)
                        seq = (seq + 1) and 0xFFFF
                        offset += chunkSize
                        bytesRemaining -= chunkSize
                    }
                }
            }
        }
        return packets
    }

    private fun extractNalUnits(annexB: ByteArray): List<ByteArray> {
        val list = ArrayList<ByteArray>()
        var i = 0
        while (i < annexB.size) {
            var startCodeLen = 0
            if (i + 3 < annexB.size && annexB[i] == 0.toByte() && annexB[i+1] == 0.toByte() && annexB[i+2] == 0.toByte() && annexB[i+3] == 1.toByte()) {
                startCodeLen = 4
            } else if (i + 2 < annexB.size && annexB[i] == 0.toByte() && annexB[i+1] == 0.toByte() && annexB[i+2] == 1.toByte()) {
                startCodeLen = 3
            }
            if (startCodeLen > 0) {
                i += startCodeLen
                val nextStart = findNextStartCode(annexB, i)
                val end = if (nextStart == -1) annexB.size else nextStart
                if (end > i) {
                    val nal = ByteArray(end - i + startCodeLen)
                    // prepend start code for clean reassembly if needed, or raw
                    annexB.copyInto(nal, destinationOffset = startCodeLen, startIndex = i, endIndex = end)
                    if (startCodeLen == 4) {
                        nal[0] = 0; nal[1] = 0; nal[2] = 0; nal[3] = 1
                    } else {
                        nal[0] = 0; nal[1] = 0; nal[2] = 1
                    }
                    list.add(nal)
                }
                i = end
            } else {
                i++
            }
        }
        if (list.isEmpty() && annexB.isNotEmpty()) {
            // wrap whole payload with start code
            val nal = ByteArray(annexB.size + 4)
            nal[0] = 0; nal[1] = 0; nal[2] = 0; nal[3] = 1
            annexB.copyInto(nal, destinationOffset = 4)
            list.add(nal)
        }
        return list
    }

    private fun findNextStartCode(data: ByteArray, fromIndex: Int): Int {
        for (i in fromIndex until data.size - 2) {
            if (data[i] == 0.toByte() && data[i+1] == 0.toByte() && (data[i+2] == 1.toByte() || (i + 3 < data.size && data[i+2] == 0.toByte() && data[i+3] == 1.toByte()))) {
                return i
            }
        }
        return -1
    }
}
