package com.shamim.remotemonitor.protocol

object WireCodec {
    private const val TAG_TELEMETRY: Byte = 1
    private const val TAG_COMMAND: Byte = 2
    private const val TAG_ACK: Byte = 3
    private const val TAG_STATUS: Byte = 4
    private const val TAG_EVENT: Byte = 5
    private const val TAG_AUTH_CHALLENGE: Byte = 6
    private const val TAG_AUTH_RESPONSE: Byte = 7
    private const val TAG_AUTH_RESULT: Byte = 8
    private const val TAG_APP_LIST: Byte = 9
    private const val TAG_FORENSIC_SEGMENT_LIST: Byte = 10
    private const val TAG_FACE_OBSERVATION: Byte = 11
    private const val TAG_SYNC_REQUEST: Byte = 12
    private const val TAG_SYNC_BATCH: Byte = 13
    private const val TAG_DIAGNOSTIC_REPORT: Byte = 14
    private const val TAG_HOST_HEALTH_TELEMETRY: Byte = 15
    private const val TAG_TEACH_HUD_OBJECT: Byte = 16
    private const val TAG_FORGET_HUD_OBJECT: Byte = 17
    private const val TAG_UPDATE_VISION_PROXY_CONFIG: Byte = 18
    private const val TAG_FACE_RECOGNITION_CONFIG: Byte = 19

    fun encodeMessage(message: WireMessage): ByteArray {
        val out = ByteWriter()
        when (message) {
            is WireMessage.TelemetrySnapshot -> {
                out.writeByte(TAG_TELEMETRY)
                out.writeString(message.deviceName)
                out.writeString(message.manufacturer)
                out.writeString(message.model)
                out.writeString(message.androidVersion)
                out.writeInt(message.sdkInt)
                out.writeInt(message.batteryPercent)
                out.writeBoolean(message.isCharging)
                out.writeFloat(message.batteryTempC)
                out.writeLong(message.ramUsedMb)
                out.writeLong(message.ramTotalMb)
                out.writeFloat(message.storageUsedGb)
                out.writeFloat(message.storageTotalGb)
                out.writeString(message.networkType)
                out.writeString(message.ipAddress)
                out.writeBoolean(message.cameraStreaming)
                out.writeString(message.cameraLens.name)
                out.writeBoolean(message.screenStreaming)
                out.writeBoolean(message.flashlightOn)
                out.writeLong(message.timestampMs)
                out.writeString(message.streamQuality.name)
                out.writeLong(message.uptimeMinutes)
                out.writeBoolean(message.screenOn)
                out.writeString(message.allAddresses)
                out.writeBoolean(message.audioStreaming)
                out.writeFloat(message.audioLevelDb)
                out.writeBoolean(message.audioActive)
                out.writeBoolean(message.motionTrackingEnabled)
                out.writeBoolean(message.motionDetected)
                out.writeFloat(message.motionScore)
                out.writeString(message.activeCameraKey)
                out.writeString(message.activeCameraLabel)
                out.writeFloat(message.cameraZoomRatio)
                out.writeString(message.availableCamerasEncoded)
                out.writeString(message.cameraBrightnessMode.name)
                out.writeInt(message.sceneBrightnessPercent)
                out.writeInt(message.motionSensitivity)
                out.writeString(message.motionSummaryEncoded)
                out.writeString(message.videoCodecMode.name)
            }

            is WireMessage.RemoteCommand -> {
                out.writeByte(TAG_COMMAND)
                out.writeString(message.id)
                out.writeString(message.action.name)
                out.writeString(message.message)
            }

            is WireMessage.CommandAck -> {
                out.writeByte(TAG_ACK)
                out.writeString(message.commandId)
                out.writeString(message.action.name)
                out.writeBoolean(message.success)
                out.writeString(message.detail)
                out.writeLong(message.timestampMs)
            }

            is WireMessage.HostStatusEvent -> {
                out.writeByte(TAG_STATUS)
                out.writeString(message.message)
                out.writeLong(message.timestampMs)
            }

            is WireMessage.MonitorEvent -> {
                out.writeByte(TAG_EVENT)
                out.writeString(message.type.name)
                out.writeString(message.title)
                out.writeString(message.detail)
                out.writeFloat(message.motionScore)
                out.writeFloat(message.audioLevelDb)
                out.writeString(message.location)
                out.writeLong(message.timestampMs)
            }

            is WireMessage.AuthChallenge -> {
                out.writeByte(TAG_AUTH_CHALLENGE)
                out.writeString(message.nonce)
            }

            is WireMessage.AuthResponse -> {
                out.writeByte(TAG_AUTH_RESPONSE)
                out.writeString(message.hmacHex)
            }

            is WireMessage.AuthResult -> {
                out.writeByte(TAG_AUTH_RESULT)
                out.writeBoolean(message.authenticated)
                out.writeString(message.detail)
            }

            is WireMessage.AppListSnapshot -> {
                out.writeByte(TAG_APP_LIST)
                out.writeInt(message.apps.size)
                message.apps.forEach { app ->
                    out.writeString(app.name)
                    out.writeString(app.packageName)
                    out.writeString(app.versionName)
                    out.writeBoolean(app.isSystemApp)
                }
            }

            is WireMessage.ForensicSegmentListSnapshot -> {
                out.writeByte(TAG_FORENSIC_SEGMENT_LIST)
                out.writeInt(message.segments.size)
                message.segments.forEach { seg ->
                    out.writeString(seg.segmentId)
                    out.writeLong(seg.startUtcMs)
                    out.writeLong(seg.endUtcMs)
                    out.writeString(seg.sha256)
                    out.writeLong(seg.sizeBytes)
                    out.writeInt(seg.audioSampleRate)
                    out.writeString(seg.cameraId)
                    out.writeFloat(seg.fps)
                }
            }

            is WireMessage.FaceObservationReport -> {
                out.writeByte(TAG_FACE_OBSERVATION)
                out.writeInt(message.trackId)
                out.writeString(message.memberId)
                out.writeString(message.displayName)
                out.writeFloat(message.similarity)
                out.writeFloat(message.qualityScore)
                out.writeFloat(message.boxLeft)
                out.writeFloat(message.boxTop)
                out.writeFloat(message.boxRight)
                out.writeFloat(message.boxBottom)
                out.writeLong(message.timestampMs)
            }

            is WireMessage.SyncRequest -> {
                out.writeByte(TAG_SYNC_REQUEST)
                out.writeString(message.nodeId)
                out.writeString(message.watermarksJson)
            }

            is WireMessage.SyncBatch -> {
                out.writeByte(TAG_SYNC_BATCH)
                out.writeString(message.nodeId)
                out.writeString(message.rowsJson)
            }

            is WireMessage.DiagnosticReport -> {
                out.writeByte(TAG_DIAGNOSTIC_REPORT)
                out.writeString(message.role)
                out.writeString(message.snapshotJson)
                out.writeLong(message.timestampMs)
            }
            is WireMessage.TeachHudObject -> {
                out.writeByte(TAG_TEACH_HUD_OBJECT)
                out.writeInt(message.trackId)
                out.writeString(message.label)
                out.writeString(message.category)
                out.writeInt(message.attributes.size.coerceAtMost(32))
                message.attributes.take(32).forEach(out::writeString)
            }

            is WireMessage.ForgetHudObject -> {
                out.writeByte(TAG_FORGET_HUD_OBJECT)
                out.writeInt(message.trackId)
                out.writeString(message.label)
            }

            is WireMessage.UpdateVisionProxyConfig -> {
                out.writeByte(TAG_UPDATE_VISION_PROXY_CONFIG)
                out.writeString(message.baseUrl)
                out.writeString(message.model)
                out.writeBoolean(message.enabled)
            }
            is WireMessage.HostHealthTelemetry -> {
                out.writeByte(TAG_HOST_HEALTH_TELEMETRY)
                fun appendJsonStr(sb: StringBuilder, key: String, value: String) {
                    sb.append('"').append(key).append("\":\"")
                    for (ch in value) {
                        when (ch) {
                            '"' -> sb.append("\\\"")
                            '\\' -> sb.append("\\\\")
                            '\n' -> sb.append("\\n")
                            '\r' -> sb.append("\\r")
                            '\t' -> sb.append("\\t")
                            else -> if (ch.code >= 0x20) sb.append(ch)
                        }
                    }
                    sb.append("\",")
                }
                val b = StringBuilder(256)
                b.append('{')
                message.deviceModel?.let { appendJsonStr(b, "deviceModel", it) }
                message.batteryPercent?.let {
                    b.append("\"batteryPercent\":").append(it).append(',')
                }
                message.isCharging?.let { b.append("\"isCharging\":").append(it).append(',') }
                message.chargeSource?.let { appendJsonStr(b, "chargeSource", it) }
                message.batteryTempC?.takeIf { it.isFinite() }?.let {
                    b.append("\"batteryTempC\":").append(it).append(',')
                }
                message.thermalStatus?.let { appendJsonStr(b, "thermalStatus", it) }
                message.thermalHeadroom?.takeIf { it.isFinite() }?.let {
                    b.append("\"thermalHeadroom\":").append(it).append(',')
                }
                message.hostServiceUptimeSec?.let {
                    b.append("\"hostServiceUptimeSec\":").append(it).append(',')
                }
                message.deviceBootUptimeSec?.let {
                    b.append("\"deviceBootUptimeSec\":").append(it).append(',')
                }
                message.motionState?.let { appendJsonStr(b, "motionState", it) }
                message.accelPeakG?.takeIf { it.isFinite() }?.let {
                    b.append("\"accelPeakG\":").append(it).append(',')
                }
                message.proximityNear?.let {
                    b.append("\"proximityNear\":").append(it).append(',')
                }
                message.proximityCm?.takeIf { it.isFinite() }?.let {
                    b.append("\"proximityCm\":").append(it).append(',')
                }
                b.append("\"timestampMs\":").append(message.timestampMs)
                b.append('}')
                out.writeString(b.toString())
            }

            is WireMessage.FaceRecognitionConfig -> {
                out.writeByte(TAG_FACE_RECOGNITION_CONFIG)
                out.writeFloat(message.similarityThreshold)
                out.writeInt(message.minFaceSizePx)
                out.writeFloat(message.maxPitchDeg)
                out.writeFloat(message.maxYawDeg)
                out.writeFloat(message.minBlurVariance)
            }
        }
        return out.toByteArray()
    }

    fun encodeForensicChunk(chunk: ForensicChunkFrame): ByteArray {
        val out = ByteWriter(64 + chunk.data.size)
        out.writeString(chunk.segmentId)
        out.writeLong(chunk.offsetBytes)
        out.writeLong(chunk.totalBytes)
        out.writeBytes(chunk.data)
        return out.toByteArray()
    }

    fun decodeForensicChunk(bytes: ByteArray): ForensicChunkFrame? {
        if (bytes.isEmpty()) return null
        return runCatching {
            val reader = ByteReader(bytes)
            val segmentId = reader.readString()
            require(ForensicSyncProtocol.isValidSegmentId(segmentId)) { "Invalid forensic segmentId" }
            val offsetBytes = reader.readLong()
            val totalBytes = reader.readLong()
            val data = reader.readBytes()
            require((offsetBytes >= 0L) && (totalBytes >= 0L)) { "Negative forensic chunk bounds" }
            require(offsetBytes <= totalBytes) { "Forensic chunk offset exceeds totalBytes" }
            // NB: compare via subtraction — `offsetBytes + data.size` can overflow Long near MAX_VALUE.
            require(data.size <= totalBytes - offsetBytes) {
                "Forensic chunk exceeds totalBytes ($offsetBytes + ${data.size} > $totalBytes)"
            }
            ForensicChunkFrame(
                segmentId = segmentId,
                offsetBytes = offsetBytes,
                totalBytes = totalBytes,
                data = data,
            )
        }.getOrNull()
    }

    fun encodeH264AccessUnit(unit: H264AccessUnit): ByteArray {
        val out = ByteWriter(24 + unit.data.size)
        out.writeInt(unit.width)
        out.writeInt(unit.height)
        out.writeByte((unit.flags and 0xFF).toByte())
        out.writeLong(unit.ptsUs)
        out.writeBytes(unit.data)
        return out.toByteArray()
    }

    fun decodeH264AccessUnit(bytes: ByteArray): H264AccessUnit? {
        if (bytes.isEmpty()) return null
        return runCatching {
            val reader = ByteReader(bytes)
            val width = reader.readInt()
            val height = reader.readInt()
            val flags = reader.readByte().toInt() and 0xFF
            val ptsUs = reader.readLong()
            val data = reader.readBytes()
            require(width in 16..4096 && height in 16..4096) { "Invalid H.264 dimensions ${width}x$height" }
            require(data.isNotEmpty()) { "Empty H.264 access unit" }
            H264AccessUnit(
                width = width,
                height = height,
                flags = flags,
                ptsUs = ptsUs,
                data = data,
            )
        }.getOrNull()
    }

    fun decodeMessage(bytes: ByteArray): WireMessage? {
        if (bytes.isEmpty()) return null
        return runCatching { decodeMessageStrict(bytes) }.getOrNull()
    }

    private fun decodeMessageStrict(bytes: ByteArray): WireMessage {
        val reader = ByteReader(bytes)
        return when (val tag = reader.readByte()) {
            TAG_TELEMETRY -> {
                val deviceName = reader.readString()
                val manufacturer = reader.readString()
                val model = reader.readString()
                val androidVersion = reader.readString()
                val sdkInt = reader.readInt()
                val batteryPercent = reader.readInt()
                val isCharging = reader.readBoolean()
                val batteryTempC = reader.readFloat()
                val ramUsedMb = reader.readLong()
                val ramTotalMb = reader.readLong()
                val storageUsedGb = reader.readFloat()
                val storageTotalGb = reader.readFloat()
                val networkType = reader.readString()
                val ipAddress = reader.readString()
                val cameraStreaming = reader.readBoolean()
                val cameraLens = CameraLens.fromNameOrDefault(reader.readString())
                val screenStreaming = reader.readBoolean()
                val flashlightOn = reader.readBoolean()
                val timestampMs = reader.readLong()
                val streamQuality = if (reader.hasRemaining()) {
                    StreamQuality.fromNameOrDefault(reader.readString())
                } else {
                    StreamQuality.MEDIUM
                }
                val uptimeMinutes = if (reader.hasRemaining()) reader.readLong() else 0L
                val screenOn = !reader.hasRemaining() || reader.readBoolean()
                val allAddresses = if (reader.hasRemaining()) reader.readString() else ipAddress
                val audioStreaming = reader.hasRemaining() && reader.readBoolean()
                val audioLevelDb = if (reader.hasRemaining()) reader.readFloat() else -96f
                val audioActive = reader.hasRemaining() && reader.readBoolean()
                val motionTrackingEnabled = reader.hasRemaining() && reader.readBoolean()
                val motionDetected = reader.hasRemaining() && reader.readBoolean()
                val motionScore = if (reader.hasRemaining()) reader.readFloat() else 0f
                val activeCameraKey = if (reader.hasRemaining()) reader.readString() else ""
                val activeCameraLabel = if (reader.hasRemaining()) reader.readString() else ""
                val cameraZoomRatio = if (reader.hasRemaining()) reader.readFloat() else 1f
                val availableCamerasEncoded = if (reader.hasRemaining()) reader.readString() else ""
                val cameraBrightnessMode = if (reader.hasRemaining()) {
                    CameraBrightnessMode.fromNameOrDefault(reader.readString())
                } else {
                    CameraBrightnessMode.AUTO
                }
                val sceneBrightnessPercent = if (reader.hasRemaining()) reader.readInt() else 0
                val motionSensitivity = if (reader.hasRemaining()) reader.readInt() else 60
                val motionSummaryEncoded = if (reader.hasRemaining()) reader.readString() else ""
                val videoCodecMode = if (reader.hasRemaining()) {
                    VideoCodecMode.fromNameOrDefault(reader.readString())
                } else {
                    VideoCodecMode.JPEG
                }

                WireMessage.TelemetrySnapshot(
                    deviceName = deviceName,
                    manufacturer = manufacturer,
                    model = model,
                    androidVersion = androidVersion,
                    sdkInt = sdkInt,
                    batteryPercent = batteryPercent,
                    isCharging = isCharging,
                    batteryTempC = batteryTempC,
                    ramUsedMb = ramUsedMb,
                    ramTotalMb = ramTotalMb,
                    storageUsedGb = storageUsedGb,
                    storageTotalGb = storageTotalGb,
                    networkType = networkType,
                    ipAddress = ipAddress,
                    cameraStreaming = cameraStreaming,
                    cameraLens = cameraLens,
                    screenStreaming = screenStreaming,
                    flashlightOn = flashlightOn,
                    timestampMs = timestampMs,
                    streamQuality = streamQuality,
                    uptimeMinutes = uptimeMinutes,
                    screenOn = screenOn,
                    allAddresses = allAddresses,
                    audioStreaming = audioStreaming,
                    audioLevelDb = audioLevelDb,
                    audioActive = audioActive,
                    motionTrackingEnabled = motionTrackingEnabled,
                    motionDetected = motionDetected,
                    motionScore = motionScore,
                    activeCameraKey = activeCameraKey,
                    activeCameraLabel = activeCameraLabel,
                    cameraZoomRatio = cameraZoomRatio,
                    availableCamerasEncoded = availableCamerasEncoded,
                    cameraBrightnessMode = cameraBrightnessMode,
                    sceneBrightnessPercent = sceneBrightnessPercent,
                    motionSensitivity = motionSensitivity,
                    motionSummaryEncoded = motionSummaryEncoded,
                    videoCodecMode = videoCodecMode,
                )
            }

            TAG_COMMAND -> {
                val id = reader.readString()
                val actionName = reader.readString()
                val action = CommandAction.fromNameOrNull(actionName)
                    ?: throw IllegalArgumentException("Unknown command action: $actionName")
                val message = reader.readString()
                WireMessage.RemoteCommand(id = id, action = action, message = message)
            }

            TAG_ACK -> {
                val commandId = reader.readString()
                val actionName = reader.readString()
                val action = CommandAction.fromNameOrNull(actionName)
                    ?: throw IllegalArgumentException("Unknown ack action: $actionName")
                val success = reader.readBoolean()
                val detail = reader.readString()
                val timestampMs = reader.readLong()
                WireMessage.CommandAck(
                    commandId = commandId,
                    action = action,
                    success = success,
                    detail = detail,
                    timestampMs = timestampMs,
                )
            }

            TAG_STATUS -> WireMessage.HostStatusEvent(
                message = reader.readString(),
                timestampMs = reader.readLong(),
            )

            TAG_EVENT -> WireMessage.MonitorEvent(
                type = MonitorEventType.fromNameOrDefault(reader.readString()),
                title = reader.readString(),
                detail = reader.readString(),
                motionScore = reader.readFloat(),
                audioLevelDb = reader.readFloat(),
                location = reader.readString(),
                timestampMs = reader.readLong(),
            )

            TAG_AUTH_CHALLENGE -> WireMessage.AuthChallenge(
                nonce = reader.readString(),
            )

            TAG_AUTH_RESPONSE -> WireMessage.AuthResponse(
                hmacHex = reader.readString(),
            )

            TAG_AUTH_RESULT -> WireMessage.AuthResult(
                authenticated = reader.readBoolean(),
                detail = reader.readString(),
            )

            TAG_APP_LIST -> {
                val size = reader.readInt()
                require(size in 0..10_000) { "Invalid app list size: $size" }
                val apps = buildList {
                    repeat(size) {
                        add(
                            AppInfo(
                                name = reader.readString(),
                                packageName = reader.readString(),
                                versionName = reader.readString(),
                                isSystemApp = reader.readBoolean(),
                            )
                        )
                    }
                }
                WireMessage.AppListSnapshot(apps)
            }

            TAG_FORENSIC_SEGMENT_LIST -> {
                val size = reader.readInt()
                require(size in 0..5_000) { "Invalid forensic segment list size: $size" }
                val segments = buildList(size) {
                    repeat(size) {
                        add(
                            ForensicSegmentInfo(
                                segmentId = reader.readString(),
                                startUtcMs = reader.readLong(),
                                endUtcMs = reader.readLong(),
                                sha256 = reader.readString(),
                                sizeBytes = reader.readLong(),
                                audioSampleRate = reader.readInt(),
                                cameraId = reader.readString(),
                                fps = reader.readFloat(),
                            )
                        )
                    }
                }
                WireMessage.ForensicSegmentListSnapshot(segments)
            }

            TAG_FACE_OBSERVATION -> WireMessage.FaceObservationReport(
                trackId = reader.readInt(),
                memberId = reader.readString(),
                displayName = reader.readString(),
                similarity = reader.readFloat(),
                qualityScore = reader.readFloat(),
                boxLeft = reader.readFloat(),
                boxTop = reader.readFloat(),
                boxRight = reader.readFloat(),
                boxBottom = reader.readFloat(),
                timestampMs = reader.readLong(),
            )

            TAG_SYNC_REQUEST -> WireMessage.SyncRequest(
                nodeId = reader.readString(),
                watermarksJson = reader.readString(),
            )

            TAG_SYNC_BATCH -> WireMessage.SyncBatch(
                nodeId = reader.readString(),
                rowsJson = reader.readString(),
            )

            TAG_DIAGNOSTIC_REPORT -> WireMessage.DiagnosticReport(
                role = reader.readString(),
                snapshotJson = reader.readString(),
                timestampMs = reader.readLong(),
            )

            TAG_TEACH_HUD_OBJECT -> {
                val trackId = reader.readInt()
                val label = reader.readString()
                val category = reader.readString()
                val size = reader.readInt().also { require(it in 0..32) }
                WireMessage.TeachHudObject(
                    trackId,
                    label,
                    category,
                    List(size) { reader.readString() })
            }

            TAG_FORGET_HUD_OBJECT -> WireMessage.ForgetHudObject(
                reader.readInt(),
                reader.readString()
            )

            TAG_UPDATE_VISION_PROXY_CONFIG -> WireMessage.UpdateVisionProxyConfig(
                baseUrl = reader.readString(),
                model = reader.readString(),
                enabled = reader.readBoolean(),
            )
            TAG_HOST_HEALTH_TELEMETRY -> {
                val jsonStr = reader.readString()
                @Suppress("UNCHECKED_CAST")
                val map = runCatching { 
                    com.shamim.remotemonitor.analysis.SimpleJsonParser(jsonStr).parseValue() as? Map<String, Any?> 
                }.getOrNull() ?: emptyMap()
                
                fun Any?.asFloat(): Float? = (this as? Number)?.toFloat()
                fun Any?.asLong(): Long? = (this as? Number)?.toLong()
                fun Any?.asInt(): Int? = (this as? Number)?.toInt()
                fun Any?.asBoolean(): Boolean? = this as? Boolean
                fun Any?.asString(): String? = this as? String

                WireMessage.HostHealthTelemetry(
                    deviceModel = map["deviceModel"].asString(),
                    batteryPercent = map["batteryPercent"].asInt(),
                    isCharging = map["isCharging"].asBoolean(),
                    chargeSource = map["chargeSource"].asString(),
                    batteryTempC = map["batteryTempC"].asFloat(),
                    thermalStatus = map["thermalStatus"].asString(),
                    thermalHeadroom = map["thermalHeadroom"].asFloat(),
                    hostServiceUptimeSec = map["hostServiceUptimeSec"].asLong(),
                    deviceBootUptimeSec = map["deviceBootUptimeSec"].asLong(),
                    motionState = map["motionState"].asString(),
                    accelPeakG = map["accelPeakG"].asFloat(),
                    proximityNear = map["proximityNear"].asBoolean(),
                    proximityCm = map["proximityCm"].asFloat(),
                    timestampMs = map["timestampMs"].asLong() ?: System.currentTimeMillis()
                )
            }

            TAG_FACE_RECOGNITION_CONFIG -> WireMessage.FaceRecognitionConfig(
                similarityThreshold = reader.readFloat(),
                minFaceSizePx = reader.readInt(),
                maxPitchDeg = reader.readFloat(),
                maxYawDeg = reader.readFloat(),
                minBlurVariance = reader.readFloat(),
            )

            else -> throw IllegalArgumentException("Unknown wire message tag: $tag")
        }
    }

    private class ByteWriter(initialCapacity: Int = 256) {
        private var buf = ByteArray(initialCapacity)
        private var size = 0

        private fun ensure(extra: Int) {
            if (size + extra <= buf.size) return
            var next = buf.size * 2
            while (next < size + extra) next *= 2
            buf = buf.copyOf(next)
        }

        fun writeByte(value: Byte) {
            ensure(1)
            buf[size++] = value
        }

        fun writeBoolean(value: Boolean) {
            writeByte(if (value) 1 else 0)
        }

        fun writeInt(value: Int) {
            ensure(4)
            buf[size++] = ((value ushr 24) and 0xFF).toByte()
            buf[size++] = ((value ushr 16) and 0xFF).toByte()
            buf[size++] = ((value ushr 8) and 0xFF).toByte()
            buf[size++] = (value and 0xFF).toByte()
        }

        fun writeLong(value: Long) {
            writeInt((value ushr 32).toInt())
            writeInt((value and 0xFFFFFFFFL).toInt())
        }

        fun writeFloat(value: Float) {
            writeInt(value.toBits())
        }

        fun writeString(value: String) {
            val encoded = value.encodeToByteArray()
            writeInt(encoded.size)
            ensure(encoded.size)
            encoded.copyInto(buf, destinationOffset = size)
            size += encoded.size
        }

        fun writeBytes(value: ByteArray) {
            writeInt(value.size)
            ensure(value.size)
            value.copyInto(buf, destinationOffset = size)
            size += value.size
        }

        fun toByteArray(): ByteArray = buf.copyOf(size)
    }

    private class ByteReader(private val data: ByteArray) {
        private var offset = 0

        fun hasRemaining(): Boolean = offset < data.size

        private fun requireRemaining(count: Int) {
            require(count >= 0 && offset + count <= data.size) {
                "Unexpected end of frame (need $count bytes at offset $offset of ${data.size})"
            }
        }

        fun readByte(): Byte {
            requireRemaining(1)
            return data[offset++]
        }

        fun readBoolean(): Boolean = readByte() != 0.toByte()

        fun readInt(): Int {
            requireRemaining(4)
            val b0 = data[offset++].toInt() and 0xFF
            val b1 = data[offset++].toInt() and 0xFF
            val b2 = data[offset++].toInt() and 0xFF
            val b3 = data[offset++].toInt() and 0xFF
            return (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
        }

        fun readLong(): Long {
            val high = readInt().toLong() and 0xFFFFFFFFL
            val low = readInt().toLong() and 0xFFFFFFFFL
            return (high shl 32) or low
        }

        fun readFloat(): Float = Float.fromBits(readInt())

        fun readString(): String {
            val len = readInt()
            require(len in 0..MonitorProtocol.MAX_FRAME_BYTES) { "Invalid string length: $len" }
            requireRemaining(len)
            val str = data.decodeToString(startIndex = offset, endIndex = offset + len)
            offset += len
            return str
        }

        fun readBytes(): ByteArray {
            val len = readInt()
            require(len in 0..MonitorProtocol.MAX_FRAME_BYTES) { "Invalid byte array length: $len" }
            requireRemaining(len)
            val copy = data.copyOfRange(offset, offset + len)
            offset += len
            return copy
        }
    }
}
