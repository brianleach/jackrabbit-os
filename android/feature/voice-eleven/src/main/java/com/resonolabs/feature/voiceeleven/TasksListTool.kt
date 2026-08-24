package com.resonolabs.feature.voiceeleven

import android.content.Context
import com.resonolabs.runtime.host.RuntimeVoiceClient
import io.elevenlabs.ClientTool
import io.elevenlabs.ClientToolResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Bridges the ElevenLabs agent's `tasks_list` client tool onto the existing
 * on-device MCP endpoint that the OpenAI Realtime page already uses.
 *
 * The runtime keys tool calls by voice session, so the ElevenLabs
 * `conversation_id` is passed through as the voice session id.
 */
internal class TasksListTool(
    private val context: Context,
    private val runtimeClient: () -> RuntimeVoiceClient?,
    private val conversationId: () -> String
) : ClientTool {

    override suspend fun execute(parameters: Map<String, Any>): ClientToolResult? {
        val conversation = conversationId()
        VoiceLatencyLog.event("tool_start", conversation, "tool=$TOOL_NAME")
        val client = runtimeClient()
        if (client == null) {
            VoiceLatencyLog.event("tool_end", conversation, "tool=$TOOL_NAME status=unavailable")
            return ClientToolResult.failure("The on-device runtime is unavailable.")
        }
        val arguments = JSONObject()
        for ((key, value) in parameters) arguments.put(key, value)
        return try {
            val output = suspendCancellableCoroutine { continuation ->
                client.callTool(
                    context,
                    conversation,
                    "eleven-" + UUID.randomUUID(),
                    "",
                    0L,
                    TOOL_NAME,
                    arguments,
                    object : RuntimeVoiceClient.ToolCallback {
                        override fun onResult(output: String, sessionUpdate: JSONObject?) {
                            if (continuation.isActive) continuation.resume(output)
                        }

                        override fun onFailure(reason: String) {
                            if (continuation.isActive) {
                                continuation.resumeWithException(IllegalStateException(reason))
                            }
                        }
                    }
                )
            }
            VoiceLatencyLog.event("tool_end", conversation, "tool=$TOOL_NAME status=ok")
            ClientToolResult.success(output)
        } catch (cancellation: CancellationException) {
            VoiceLatencyLog.event("tool_end", conversation, "tool=$TOOL_NAME status=cancelled")
            throw cancellation
        } catch (error: Exception) {
            VoiceLatencyLog.event("tool_end", conversation, "tool=$TOOL_NAME status=error")
            ClientToolResult.failure(error.message ?: "tool-failed")
        }
    }

    companion object {
        const val TOOL_NAME = "tasks_list"
    }
}
