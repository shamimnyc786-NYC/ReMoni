package com.shamim.remotemonitor.network

import com.shamim.remotemonitor.protocol.FrameType
import com.shamim.remotemonitor.protocol.MonitorProtocol
import com.shamim.remotemonitor.protocol.WireCodec
import com.shamim.remotemonitor.protocol.WireMessage
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException

data class WireFrame(
    val type: FrameType,
    val payload: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        return this === other || (other is WireFrame) && (type == other.type) && payload.contentEquals(
            other.payload
        )
    }

    override fun hashCode(): Int = 31 * type.hashCode() + payload.contentHashCode()
}

data class LocalInterfaceIp(
    val interfaceName: String,
    val ipAddress: String,
    val broadcastAddress: InetAddress?,
)

object FrameSocket {
    fun writeMessage(out: DataOutputStream, message: WireMessage) {
        writeFrame(out, FrameType.MESSAGE, WireCodec.encodeMessage(message))
    }

    fun writeFrame(out: DataOutputStream, type: FrameType, payload: ByteArray) {
        if (payload.size > MonitorProtocol.MAX_FRAME_BYTES) {
            throw IOException("Frame exceeds max allowed size: ${payload.size}")
        }
        out.writeByte(type.code.toInt())
        out.writeInt(payload.size)
        out.write(payload)
        out.flush()
    }

    fun readFrame(input: DataInputStream): WireFrame? {
        while (true) {
            val rawType = try {
                input.readByte()
            } catch (_: EOFException) {
                return null
            } catch (e: SocketTimeoutException) {
                // Socket read timeout: treat as a liveness probe. Returning null lets the
                // caller's read loop break cleanly and trigger recovery (reconnect / rebind)
                // instead of surfacing an unhandled exception.
                return null
            } catch (_: IOException) {
                // Stream closed or interrupted; treat as EOF for robustness
                return null
            }
            val length = try {
                input.readInt()
            } catch (e: EOFException) {
                throw IOException("Truncated frame header", e)
            }
            if ((length < 0) || (length > MonitorProtocol.MAX_FRAME_BYTES)) {
                throw IOException("Invalid frame length: $length")
            }
            val frameType = FrameType.fromCode(rawType)
            if (frameType == null) {
                // Unknown frame type from a newer peer: consume the payload first so the
                // stream stays aligned, then continue with the next frame instead of
                // killing the connection.
                try {
                    input.readFully(ByteArray(length))
                } catch (e: EOFException) {
                    throw IOException("Truncated payload: expected $length bytes", e)
                }
                continue
            }
            if (length == 0) {
                return WireFrame(frameType, ByteArray(0))
            }
            val payload = ByteArray(length)
            try {
                input.readFully(payload)
            } catch (e: EOFException) {
                throw IOException("Truncated payload: expected $length bytes", e)
            }
            return WireFrame(frameType, payload)
        }
    }

    fun getLocalInterfaceIps(): List<LocalInterfaceIp> {
        val result = mutableListOf<LocalInterfaceIp>()
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces() }.getOrNull()
            ?: return emptyList()
        while (interfaces.hasMoreElements()) {
            val iface = runCatching { interfaces.nextElement() }.getOrNull() ?: continue
            // Any single interface may throw (SocketException on isUp/interfaceAddresses
            // during airplane-mode toggles); skip it instead of failing the whole scan.
            runCatching {
                if (!iface.isUp || iface.isLoopback) return@runCatching
                for (ifaceAddr in iface.interfaceAddresses) {
                    val addr = ifaceAddr.address
                    if ((addr is Inet4Address) && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        val hostAddr = addr.hostAddress ?: continue
                        result.add(
                            LocalInterfaceIp(
                                interfaceName = iface.name.orEmpty(),
                                ipAddress = hostAddr,
                                broadcastAddress = ifaceAddr.broadcast,
                            ),
                        )
                    }
                }
            }
        }
        return result
            .asSequence()
            .distinctBy(LocalInterfaceIp::ipAddress)
            .sortedBy { (interfaceName, ipAddress) -> interfacePriority(interfaceName, ipAddress) }
            .toList()
    }

    fun getLocalIpv4Addresses(): List<String> = getLocalInterfaceIps().map(LocalInterfaceIp::ipAddress)

    private fun interfacePriority(name: String, ip: String): Int {
        val lower = name.lowercase()
        return when {
            lower.startsWith("wlan") || lower.startsWith("eth") || lower.startsWith("en") -> 0
            ip.startsWith("192.168.") || ip.startsWith("10.") -> 1
            lower.startsWith("tun") || ip.startsWith("100.") -> 2
            else -> 3
        }
    }
}
