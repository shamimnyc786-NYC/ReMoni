package com.shamim.remotemonitor.host

data class CloudHudIdentification(
    val label: String,
    val category: String = "",
    val attributes: List<String> = emptyList(),
    val confidence: Float = 0f,
    val box2d: List<Int> = emptyList(),
)

enum class CloudHudCircuitState { CLOSED, OPEN, HALF_OPEN }

class CloudHudRequestBudget(private val minIntervalMs: Long = 2_500L) {
    private var lastGrantedMs = Long.MIN_VALUE
    @Synchronized fun tryAcquire(nowMs: Long, severeThermal: Boolean): Boolean {
        if (severeThermal || (lastGrantedMs != Long.MIN_VALUE && nowMs - lastGrantedMs < minIntervalMs)) return false
        lastGrantedMs = nowMs
        return true
    }
}

class CloudHudCircuitBreaker(
    private val failureThreshold: Int = 2,
    private val initialCooldownMs: Long = 1_000L,
    private val maxCooldownMs: Long = 30_000L,
) {
    private var failures = 0
    private var openedAt = 0L
    private var cooldownMs = initialCooldownMs
    private var probeInFlight = false
    private var retryAfterUntilMs = 0L
    @Synchronized fun currentState(nowMs: Long): CloudHudCircuitState = when {
        failures < failureThreshold && nowMs >= retryAfterUntilMs -> CloudHudCircuitState.CLOSED
        nowMs < retryAfterUntilMs || nowMs - openedAt < cooldownMs -> CloudHudCircuitState.OPEN
        else -> CloudHudCircuitState.HALF_OPEN
    }
    @Synchronized fun allowRequest(nowMs: Long): Boolean {
        if (nowMs < retryAfterUntilMs) return false
        if (failures < failureThreshold) return true
        if (nowMs - openedAt < cooldownMs || probeInFlight) return false
        probeInFlight = true
        return true
    }
    @Synchronized fun recordFailure(statusCode: Int, nowMs: Long, retryAfterMs: Long = 0L) {
        val transientFailure = statusCode == 429 || statusCode in 500..599 || statusCode == 0
        if (!transientFailure) {
            if (probeInFlight) {
                failures = 0
                openedAt = nowMs
                cooldownMs = initialCooldownMs
                retryAfterUntilMs = 0L
            }
            probeInFlight = false
            return
        }
        val wasOpen = failures >= failureThreshold
        failures++
        probeInFlight = false
        if (retryAfterMs > 0L) {
            failures = maxOf(failures, failureThreshold)
            retryAfterUntilMs = maxOf(
                retryAfterUntilMs,
                nowMs + retryAfterMs.coerceAtMost(MAX_SERVER_RETRY_AFTER_MS),
            )
        }
        if (failures >= failureThreshold) {
            openedAt = nowMs
            if (wasOpen) cooldownMs = (cooldownMs * 2).coerceAtMost(maxCooldownMs)
        }
    }
    @Synchronized fun recordSuccess(nowMs: Long) {
        failures = 0
        openedAt = nowMs
        cooldownMs = initialCooldownMs
        probeInFlight = false
        retryAfterUntilMs = 0L
    }

    private companion object {
        const val MAX_SERVER_RETRY_AFTER_MS = 24L * 60L * 60L * 1_000L
    }
}

class ActiveHudTrackMemory(
    maxEntries: Int = 16,
    private val maxAgeMs: Long = 10_000L,
) {
    private data class Entry(val fingerprint: Long, val timestampMs: Long)
    private val capacity = maxEntries.coerceAtLeast(1)

    private val entries = object : LinkedHashMap<Int, Entry>(capacity, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Entry>?): Boolean {
            return size > capacity
        }
    }

    @Synchronized
    fun remember(trackId: Int, fingerprint: Long, nowMs: Long) {
        if (trackId <= 0) return
        entries[trackId] = Entry(fingerprint, nowMs)
    }

    @Synchronized
    fun fingerprintForTeaching(trackId: Int, nowMs: Long): Long? {
        val entry = entries[trackId] ?: return null
        if (nowMs < entry.timestampMs || nowMs - entry.timestampMs > maxAgeMs) {
            entries.remove(trackId)
            return null
        }
        return entry.fingerprint
    }

    @Synchronized
    fun matches(trackId: Int, fingerprint: Long, nowMs: Long): Boolean =
        fingerprintForTeaching(trackId, nowMs) == fingerprint

    @Synchronized
    fun remove(trackId: Int) {
        entries.remove(trackId)
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }
}

object CloudHudEnrichmentPolicy {
    const val MIN_CONFIDENCE = 0.75f
    private val genericLabels = setOf(
        "object", "unknown", "thing", "item", "something", "unidentified object", "unknown object",
    )

    fun isSpecificLabel(label: String): Boolean {
        val normalized = buildString {
            var separatorPending = false
            for (character in label.trim().lowercase()) {
                if (character.isLetterOrDigit()) {
                    if (separatorPending && isNotEmpty()) append(' ')
                    append(character)
                    separatorPending = false
                } else {
                    separatorPending = true
                }
            }
        }
        return normalized.isNotBlank() && normalized !in genericLabels
    }

    fun canApply(identification: CloudHudIdentification): Boolean =
        isSpecificLabel(identification.label) && identification.category.isNotBlank() &&
            identification.confidence.isFinite() && identification.confidence in MIN_CONFIDENCE..1f &&
            identification.attributes.size <= 12 && identification.attributes.all { it.length <= 80 }
}

object CloudHudResponseParser {
    private const val MAX_JSON_CHARS = 64 * 1024
    private const val MAX_DEPTH = 32
    private val allowedIdentificationFields = setOf("label", "category", "attributes", "confidence", "box_2d")

    fun parseOpenAiChatCompletion(json: String): CloudHudIdentification? {
        val root = JsonReader(json).parse() as? JsonObject ?: return null
        val choices = root.values["choices"] as? JsonArray ?: return parseDirectObject(root, json)
        val first = choices.values.firstOrNull() as? JsonObject ?: return null
        val message = first.values["message"] as? JsonObject ?: return null
        val content = message.values["content"] ?: return null
        return extractText(content)?.let(::parseIdentification)
    }

    fun parseGeminiInteraction(json: String): CloudHudIdentification? {
        val root = JsonReader(json).parse() as? JsonObject ?: return null
        val outputText = (root.values["output_text"] as? JsonString)?.value
            ?: (root.values["text"] as? JsonString)?.value
            ?: extractInteractionOutput(root)
        if (outputText != null) return parseIdentification(outputText)
        return parseDirectObject(root, json)
    }

    private fun parseDirectObject(root: JsonObject, raw: String): CloudHudIdentification? =
        if (root.values.containsKey("label")) parseIdentification(raw) else null

    private fun extractInteractionOutput(root: JsonObject): String? {
        val output = root.values["output"] as? JsonArray ?: return null
        return output.values.mapNotNull { item ->
            val message = item as? JsonObject ?: return@mapNotNull null
            val content = message.values["content"] as? JsonArray ?: return@mapNotNull null
            content.values.mapNotNull { part ->
                val textPart = part as? JsonObject ?: return@mapNotNull null
                (textPart.values["text"] as? JsonString)?.value
            }.joinToString("").takeIf { it.isNotBlank() }
        }.joinToString("\n").takeIf { it.isNotBlank() }
    }

    private fun extractText(value: JsonValue): String? = when (value) {
        is JsonString -> value.value
        is JsonArray -> value.values.mapNotNull { part ->
            val partObject = part as? JsonObject ?: return@mapNotNull null
            (partObject.values["text"] as? JsonString)?.value
        }.joinToString("").takeIf { it.isNotBlank() }
        else -> null
    }

    private fun parseIdentification(raw: String): CloudHudIdentification? {
        val cleaned = stripOptionalFence(raw) ?: return null
        val root = JsonReader(cleaned).parse() as? JsonObject ?: return null
        if (root.values.keys.any { it !in allowedIdentificationFields }) return null

        val label = (root.values["label"] as? JsonString)?.value?.trim().orEmpty()
        val category = (root.values["category"] as? JsonString)?.value?.trim().orEmpty()
        val rawAttributes = root.values["attributes"] as? JsonArray ?: return null
        if (rawAttributes.values.size > 12) return null
        val attributes = rawAttributes.values.map { (it as? JsonString)?.value?.trim() ?: return null }
        val confidence = (root.values["confidence"] as? JsonNumber)?.value?.toFloat() ?: return null
        if (!confidence.isFinite() || confidence !in 0f..1f) return null
        if (label.isBlank() || category.isBlank() || !CloudHudEnrichmentPolicy.isSpecificLabel(label)) return null

        val box = when (val value = root.values["box_2d"]) {
            null, JsonNull -> emptyList()
            is JsonArray -> {
                if (value.values.size != 4) return null
                val coordinates = value.values.map { coordinate ->
                    val number = (coordinate as? JsonNumber)?.value ?: return null
                    if (!number.isFinite() || number % 1.0 != 0.0 || number !in 0.0..1000.0) return null
                    number.toInt()
                }
                if (coordinates[0] >= coordinates[2] || coordinates[1] >= coordinates[3]) return null
                coordinates
            }
            else -> return null
        }
        return CloudHudIdentification(
            label = label.take(100),
            category = category.take(80),
            attributes = attributes.map { it.take(80) },
            confidence = confidence,
            box2d = box,
        )
    }

    private fun stripOptionalFence(raw: String): String? {
        val value = raw.trim()
        if (value.length > MAX_JSON_CHARS) return null
        if (!value.startsWith("```")) return value
        if (!value.endsWith("```")) return null
        val firstNewline = value.indexOf(10.toChar())
        val lastFence = value.lastIndexOf("```")
        if (firstNewline < 0 || lastFence <= firstNewline) return null
        return value.substring(firstNewline + 1, lastFence).trim().takeIf { it.isNotEmpty() }
    }

    private sealed class JsonValue
    private data class JsonObject(val values: Map<String, JsonValue>) : JsonValue()
    private data class JsonArray(val values: List<JsonValue>) : JsonValue()
    private data class JsonString(val value: String) : JsonValue()
    private data class JsonNumber(val value: Double) : JsonValue()
    private data class JsonBoolean(val value: Boolean) : JsonValue()
    private object JsonNull : JsonValue()

    private class JsonReader(private val source: String) {
        private var position = 0

        fun parse(): JsonValue? {
            if (source.length > MAX_JSON_CHARS) return null
            skipWhitespace()
            val value = readValue(0) ?: return null
            skipWhitespace()
            return value.takeIf { position == source.length }
        }

        private fun readValue(depth: Int): JsonValue? {
            if (depth > MAX_DEPTH || position >= source.length) return null
            return when (source[position]) {
                '{' -> readObject(depth + 1)
                '[' -> readArray(depth + 1)
                '"' -> readString()?.let(::JsonString)
                't' -> readLiteral("true", JsonBoolean(true))
                'f' -> readLiteral("false", JsonBoolean(false))
                'n' -> readLiteral("null", JsonNull)
                '-', in '0'..'9' -> readNumber()
                else -> null
            }
        }

        private fun readObject(depth: Int): JsonObject? {
            position++
            skipWhitespace()
            if (consume('}')) return JsonObject(emptyMap())
            val values = LinkedHashMap<String, JsonValue>()
            while (position < source.length) {
                val key = readString() ?: return null
                skipWhitespace()
                if (!consume(':')) return null
                skipWhitespace()
                val value = readValue(depth) ?: return null
                if (values.containsKey(key) || values.size >= 64) return null
                values[key] = value
                skipWhitespace()
                if (consume('}')) return JsonObject(values)
                if (!consume(',')) return null
                skipWhitespace()
            }
            return null
        }

        private fun readArray(depth: Int): JsonArray? {
            position++
            skipWhitespace()
            if (consume(']')) return JsonArray(emptyList())
            val values = ArrayList<JsonValue>()
            while (position < source.length) {
                values += readValue(depth) ?: return null
                if (values.size > 512) return null
                skipWhitespace()
                if (consume(']')) return JsonArray(values)
                if (!consume(',')) return null
                skipWhitespace()
            }
            return null
        }

        private fun readString(): String? {
            if (!consume('"')) return null
            val output = StringBuilder()
            while (position < source.length) {
                val current = source[position++]
                when {
                    current == '"' -> return output.toString()
                    current.code == 92 -> {
                        if (position >= source.length) return null
                        when (val escaped = source[position++]) {
                            '"' -> output.append('"')
                            '/' -> output.append('/')
                            'b' -> output.append(8.toChar())
                            'f' -> output.append(12.toChar())
                            'n' -> output.append(10.toChar())
                            'r' -> output.append(13.toChar())
                            't' -> output.append(9.toChar())
                            'u' -> {
                                if (position + 4 > source.length) return null
                                val codeUnit = source.substring(position, position + 4).toIntOrNull(16) ?: return null
                                output.append(codeUnit.toChar())
                                position += 4
                            }
                            else -> if (escaped.code == 92) output.append(92.toChar()) else return null
                        }
                    }
                    current.code < 0x20 -> return null
                    else -> output.append(current)
                }
            }
            return null
        }

        private fun readNumber(): JsonNumber? {
            val start = position
            if (consume('-') && position >= source.length) return null
            if (consume('0')) {
                if (position < source.length && source[position].isDigit()) return null
            } else {
                if (position >= source.length || source[position] !in '1'..'9') return null
                while (position < source.length && source[position].isDigit()) position++
            }
            if (consume('.')) {
                val fractionStart = position
                while (position < source.length && source[position].isDigit()) position++
                if (position == fractionStart) return null
            }
            if (position < source.length && (source[position] == 'e' || source[position] == 'E')) {
                position++
                if (position < source.length && (source[position] == '+' || source[position] == '-')) position++
                val exponentStart = position
                while (position < source.length && source[position].isDigit()) position++
                if (position == exponentStart) return null
            }
            val value = source.substring(start, position).toDoubleOrNull() ?: return null
            return if (value.isFinite()) JsonNumber(value) else null
        }

        private fun <T : JsonValue> readLiteral(literal: String, value: T): T? {
            if (!source.regionMatches(position, literal, 0, literal.length)) return null
            position += literal.length
            return value
        }

        private fun skipWhitespace() {
            while (position < source.length && source[position] in setOf(' ', 9.toChar(), 10.toChar(), 13.toChar())) position++
        }

        private fun consume(character: Char): Boolean {
            if (position >= source.length || source[position] != character) return false
            position++
            return true
        }
    }
}
