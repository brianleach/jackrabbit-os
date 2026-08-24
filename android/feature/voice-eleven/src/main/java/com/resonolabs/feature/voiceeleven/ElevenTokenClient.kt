package com.resonolabs.feature.voiceeleven

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/** A single-use WebRTC conversation credential for a private ElevenLabs agent. */
internal data class ElevenConversationToken(val token: String, val conversationId: String)

/**
 * Mints the per-session conversation token for a private ElevenLabs agent.
 *
 * The ElevenLabs API key never leaves the device and is never handed to the SDK:
 * it is exchanged here for a short-lived conversation token, exactly as the
 * ElevenLabs "private agent" flow expects a backend to do.
 */
internal object ElevenTokenClient {
    private const val ENDPOINT = "https://api.elevenlabs.io/v1/convai/conversation/token"

    /** Blocking network call. Invoke from a background dispatcher. */
    fun fetch(apiKey: String, agentId: String): ElevenConversationToken {
        val address = ENDPOINT + "?agent_id=" + URLEncoder.encode(agentId, "UTF-8")
        val connection = URL(address).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = 5_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("xi-api-key", apiKey)
            connection.setRequestProperty("Accept", "application/json")
            val status = connection.responseCode
            val source = if (status >= 400) connection.errorStream else connection.inputStream
            val body = String(
                source?.readNBytes(65_536) ?: ByteArray(0),
                StandardCharsets.UTF_8
            )
            if (status != 200) {
                throw IllegalStateException("token-$status")
            }
            val payload = JSONObject(body)
            val token = payload.optString("token", "")
            if (token.isBlank()) throw IllegalStateException("token-missing")
            return ElevenConversationToken(token, payload.optString("conversation_id", ""))
        } finally {
            connection.disconnect()
        }
    }
}
