package com.resonolabs.feature.voiceeleven

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.util.Log
import android.view.MotionEvent
import android.view.View
import com.resonolabs.runtime.host.RuntimeVoiceClient
import com.resonolabs.ui.design.ReSonoTheme
import com.resonolabs.ui.input.UiInputIntent
import io.elevenlabs.ConversationClient
import io.elevenlabs.ConversationConfig
import io.elevenlabs.ConversationSession
import io.elevenlabs.models.ConversationMode
import io.elevenlabs.models.ConversationStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Alternative Voice page backed by ElevenLabs Agents.
 *
 * ElevenLabs hosts the whole voice loop (STT, turn taking, TTS) and calls out to
 * the configured LLM, so this page owns far less than [com.resonolabs.feature.voice]'s
 * WebRTC page: it mints a conversation token, starts the SDK session, mirrors the
 * session state onto the R1's 480x640 canvas, and bridges the runtime's `tasks_list`
 * MCP tool back to the agent.
 *
 * Verified against the ElevenLabs Android SDK 0.12.1 published sources
 * (https://github.com/elevenlabs/elevenlabs-android).
 */
class ElevenVoicePageView(
    private val activity: Activity,
    private val apiKey: String,
    private val agentId: String
) : View(activity), AutoCloseable {

    private enum class State { IDLE, CONNECTING, LIVE, RESPONDING, ERROR }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val teardown = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private var state = State.IDLE
    private var detail = "Tap to start a conversation"
    private var lastUserUtterance = ""
    private var assistantText = ""
    @Volatile private var conversationId = ""
    private var sessionJob: Job? = null
    private var session: ConversationSession? = null
    private var runtimeClient: RuntimeVoiceClient? = null

    // Turn instrumentation. Read from SDK callback threads, so keep them volatile.
    @Volatile private var awaitingAgentTurn = false
    @Volatile private var firstTextLogged = false
    @Volatile private var firstAudioLogged = false

    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var previousAudioMode = AudioManager.MODE_NORMAL
    private var previousSpeakerphoneOn = false

    init {
        contentDescription =
            "ElevenLabs Voice. Tap the center or press the side button to talk."
        isFocusable = true
        isFocusableInTouchMode = true
    }

    // ---------------------------------------------------------------- input

    /** Mirrors VoicePageView.onInput: ACTIVATE toggles, BACK stops a non-idle session. */
    fun onInput(intent: UiInputIntent): Boolean {
        if (intent == UiInputIntent.ACTIVATE) toggle()
        else if (intent == UiInputIntent.BACK && state != State.IDLE) stopSession()
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked != MotionEvent.ACTION_UP) return true
        val y = event.y * HEIGHT / maxOf(1f, height.toFloat())
        if (y in 150f..480f) toggle()
        return true
    }

    private fun toggle() {
        if (state == State.CONNECTING || state == State.LIVE || state == State.RESPONDING) {
            stopSession()
        } else {
            startSession()
        }
    }

    // -------------------------------------------------------------- session

    private fun startSession() {
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            activity.requestPermissions(
                arrayOf(Manifest.permission.RECORD_AUDIO), PERMISSION_REQUEST
            )
            fail("microphone-required")
            return
        }
        releaseTransports()
        conversationId = ""
        lastUserUtterance = ""
        assistantText = ""
        awaitingAgentTurn = false
        firstTextLogged = false
        firstAudioLogged = false
        state = State.CONNECTING
        detail = "Connecting to ElevenLabs…"
        invalidate()
        VoiceLatencyLog.event("session_start", "", "agent=$agentId")
        acquireAudioFocus()
        val client = RuntimeVoiceClient()
        runtimeClient = client
        sessionJob = scope.launch {
            try {
                val credential = withContext(Dispatchers.IO) {
                    ElevenTokenClient.fetch(apiKey, agentId)
                }
                conversationId = credential.conversationId
                val started = ConversationClient.startSession(
                    configFor(credential.token), activity
                )
                if (state == State.CONNECTING || state == State.LIVE || state == State.RESPONDING) {
                    session = started
                } else {
                    // The user stopped while the handshake was in flight.
                    teardown.launch { runCatching { started.endSession() } }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                Log.w(LOG_TAG, "ElevenLabs session start failed", error)
                fail(
                    if (error.message?.startsWith("token-") == true) "token-unavailable"
                    else "session-failed"
                )
            }
        }
    }

    private fun configFor(conversationToken: String) = ConversationConfig(
        conversationToken = conversationToken,
        clientTools = mapOf(
            TasksListTool.TOOL_NAME to TasksListTool(
                activity.applicationContext,
                { runtimeClient },
                { conversationId }
            )
        ),
        onConnect = { conversation -> ui { onConnected(conversation) } },
        onDisconnect = { details ->
            ui {
                Log.i(LOG_TAG, "ElevenLabs session disconnected: ${details.reason}")
                if (state != State.IDLE && state != State.ERROR) {
                    if (details.reason == "error") fail("provider-error") else stopSession()
                }
            }
        },
        onStatusChange = { status ->
            ui {
                Log.i(LOG_TAG, "ElevenLabs status=$status")
                if (status == ConversationStatus.ERROR) fail("provider-error")
            }
        },
        onModeChange = { mode -> ui { onModeChanged(mode) } },
        onUserTranscriptEvent = { text, _ -> ui { onUserTranscript(text) } },
        onAgentResponseEvent = { text, _ -> ui { onAgentResponse(text) } },
        onAgentResponsePartEvent = { _, _, _ -> onAgentFirstText() },
        onAudioLevelChanged = { level ->
            if (level > 0f && awaitingAgentTurn && !firstAudioLogged) onAgentFirstAudio()
        },
        onInterruption = { eventId ->
            VoiceLatencyLog.event("interrupted", conversationId, "eventId=$eventId")
        },
        onUnhandledClientToolCall = { call ->
            Log.w(LOG_TAG, "unhandled client tool: ${call.toolName}")
            session?.sendToolResult(
                call.toolCallId,
                "{\"isError\":true,\"message\":\"Tool is not available on this device.\"}",
                true
            )
        },
        onError = { code, message ->
            ui {
                Log.w(LOG_TAG, "ElevenLabs error code=$code message=$message")
                fail("provider-error")
            }
        }
    )

    private fun onConnected(conversation: String) {
        if (conversation.isNotBlank()) conversationId = conversation
        VoiceLatencyLog.event("connected", conversationId)
        state = State.LIVE
        detail = "I’m listening"
        invalidate()
        // The SDK's AudioSessionManager switches to MODE_IN_COMMUNICATION, which is the
        // quieter voice-call curve on the R1. NativeVoicePeer deliberately uses
        // MODE_NORMAL + speakerphone instead; re-assert that once the SDK has settled.
        applyR1AudioRouting("connect")
        postDelayed({ applyR1AudioRouting("connect+750ms") }, 750L)
    }

    private fun onModeChanged(mode: ConversationMode) {
        if (state != State.LIVE && state != State.RESPONDING) return
        if (mode == ConversationMode.SPEAKING) {
            // Fallback marker: a LISTENING -> SPEAKING flip without a final user
            // transcript still means the user's turn ended.
            markUserSpeechEnd("mode", force = false)
            state = State.RESPONDING
        } else {
            state = State.LIVE
            if (assistantText.isBlank()) detail = "I’m listening"
        }
        invalidate()
    }

    private fun onUserTranscript(text: String) {
        // Primary marker: the SDK's finalized per-turn user transcript. This is the
        // earliest point at which ElevenLabs has committed the user's turn.
        markUserSpeechEnd("transcript", force = true)
        if (text.isNotBlank()) {
            lastUserUtterance = text
            detail = "Generating reply…"
            invalidate()
        }
    }

    private fun onAgentResponse(text: String) {
        onAgentFirstText()
        if (text.isNotBlank()) {
            assistantText = text
            detail = text
            invalidate()
        }
    }

    private fun markUserSpeechEnd(source: String, force: Boolean) {
        if (awaitingAgentTurn && !force) return
        awaitingAgentTurn = true
        firstTextLogged = false
        firstAudioLogged = false
        VoiceLatencyLog.event("user_speech_end", conversationId, "src=$source")
    }

    private fun onAgentFirstText() {
        if (!awaitingAgentTurn || firstTextLogged) return
        firstTextLogged = true
        VoiceLatencyLog.event("agent_first_text", conversationId)
        closeTurnIfComplete()
    }

    private fun onAgentFirstAudio() {
        if (!awaitingAgentTurn || firstAudioLogged) return
        firstAudioLogged = true
        VoiceLatencyLog.event("agent_first_audio", conversationId)
        closeTurnIfComplete()
    }

    private fun closeTurnIfComplete() {
        if (firstTextLogged && firstAudioLogged) awaitingAgentTurn = false
    }

    private fun stopSession() {
        val active = session
        if (active != null || state != State.IDLE) {
            VoiceLatencyLog.event("session_end", conversationId)
        }
        releaseTransports()
        state = State.IDLE
        detail = "Tap to start a conversation"
        lastUserUtterance = ""
        assistantText = ""
        conversationId = ""
        awaitingAgentTurn = false
        invalidate()
    }

    private fun fail(reason: String) {
        if (state != State.IDLE) VoiceLatencyLog.event("session_end", conversationId, "reason=$reason")
        releaseTransports()
        state = State.ERROR
        detail = messageFor(reason)
        invalidate()
    }

    private fun releaseTransports() {
        sessionJob?.cancel()
        sessionJob = null
        val active = session
        session = null
        if (active != null) teardown.launch { runCatching { active.endSession() } }
        runtimeClient?.close()
        runtimeClient = null
        awaitingAgentTurn = false
        releaseAudioFocus()
    }

    override fun close() {
        releaseTransports()
        scope.cancel()
    }

    // ---------------------------------------------------------------- audio

    // setSpeakerphoneOn/isSpeakerphoneOn are deprecated in favour of
    // setCommunicationDevice, but NativeVoicePeer uses the legacy path on purpose:
    // it is what routes the R1 to its full-range media speaker.
    @Suppress("DEPRECATION")
    private fun acquireAudioFocus() {
        val manager = activity.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        audioManager = manager
        previousAudioMode = manager.mode
        previousSpeakerphoneOn = manager.isSpeakerphoneOn
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attributes)
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener { }
            .build()
        audioFocusRequest = request
        manager.requestAudioFocus(request)
    }

    private fun releaseAudioFocus() {
        val manager = audioManager ?: return
        audioFocusRequest?.let { manager.abandonAudioFocusRequest(it) }
        audioFocusRequest = null
        runCatching {
            manager.mode = previousAudioMode
            @Suppress("DEPRECATION")
            manager.isSpeakerphoneOn = previousSpeakerphoneOn
        }
        audioManager = null
    }

    private fun applyR1AudioRouting(stage: String) {
        val manager = audioManager ?: return
        val mode = manager.mode
        @Suppress("DEPRECATION")
        val speakerphone = manager.isSpeakerphoneOn
        Log.i(LOG_TAG, "audio[$stage] mode=$mode speakerphone=$speakerphone")
        if (mode == AudioManager.MODE_NORMAL && speakerphone) return
        runCatching {
            manager.mode = AudioManager.MODE_NORMAL
            @Suppress("DEPRECATION")
            manager.isSpeakerphoneOn = true
        }
        val appliedMode = manager.mode
        @Suppress("DEPRECATION")
        val appliedSpeakerphone = manager.isSpeakerphoneOn
        Log.i(
            LOG_TAG,
            "audio[$stage] forced MODE_NORMAL: mode=$appliedMode speakerphone=$appliedSpeakerphone"
        )
    }

    // -------------------------------------------------------------- drawing

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(ReSonoTheme.BACKGROUND)
        canvas.save()
        canvas.scale(width / WIDTH, height / HEIGHT)
        val accent = when (state) {
            State.ERROR -> ReSonoTheme.RED
            State.CONNECTING -> ReSonoTheme.AMBER
            State.LIVE, State.RESPONDING -> ReSonoTheme.MINT
            State.IDLE -> ReSonoTheme.CYAN
        }
        ReSonoTheme.text(
            canvas, paint, "ELEVENLABS AGENT", 240f, 70f, 12f,
            ReSonoTheme.MUTED, Paint.Align.CENTER, true
        )
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.5f
        paint.color = accent
        canvas.drawCircle(240f, 280f, 72f, paint)
        drawMicrophone(canvas, 240f, 280f, accent)

        val headline = when (state) {
            State.IDLE -> "Touch to Start"
            State.CONNECTING -> "Opening voice session"
            State.LIVE -> "Listening"
            State.RESPONDING -> "Responding"
            State.ERROR -> "Voice unavailable"
        }
        ReSonoTheme.text(
            canvas, paint, headline, 240f, 390f, 29f,
            ReSonoTheme.INK, Paint.Align.CENTER, false
        )
        val label = when (state) {
            State.IDLE -> "SESSION: IDLE"
            State.CONNECTING -> "STATE: CONNECTING"
            State.LIVE -> "STATE: LIVE"
            State.RESPONDING -> "STATE: RESPONDING"
            State.ERROR -> "STATE: ERROR"
        }
        ReSonoTheme.text(
            canvas, paint, label, 240f, 418f, 12f,
            if (state == State.ERROR) ReSonoTheme.RED else ReSonoTheme.MINT,
            Paint.Align.CENTER, true
        )

        if (lastUserUtterance.isNotBlank()) {
            ReSonoTheme.text(
                canvas, paint, "YOU", 52f, 452f, 11f,
                ReSonoTheme.MUTED, Paint.Align.LEFT, true
            )
            drawWrapped(canvas, lastUserUtterance, 52f, 474f, 376f, 15f, ReSonoTheme.INK, 2)
        }
        val body = if (state == State.IDLE) "Press to start a voice session" else detail
        drawWrapped(
            canvas, body, 52f, 536f, 376f, 17f,
            if (state == State.ERROR) ReSonoTheme.RED else ReSonoTheme.MUTED, 3
        )
        canvas.restore()
    }

    private fun drawMicrophone(canvas: Canvas, centerX: Float, centerY: Float, color: Int) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 4f
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = color
        val body = RectF(centerX - 14f, centerY - 30f, centerX + 14f, centerY + 17f)
        canvas.drawRoundRect(body, 14f, 14f, paint)
        val arc = RectF(centerX - 28f, centerY - 6f, centerX + 28f, centerY + 34f)
        canvas.drawArc(arc, 0f, 180f, false, paint)
        canvas.drawLine(centerX, centerY + 34f, centerX, centerY + 45f, paint)
        canvas.drawLine(centerX - 9f, centerY + 45f, centerX + 9f, centerY + 45f, paint)
        paint.strokeCap = Paint.Cap.BUTT
        paint.style = Paint.Style.FILL
    }

    private fun drawWrapped(
        canvas: Canvas,
        value: String,
        x: Float,
        y: Float,
        maxWidth: Float,
        size: Float,
        color: Int,
        maxLines: Int
    ) {
        paint.textSize = size
        var remaining = value.trim()
        var line = 0
        while (line < maxLines && remaining.isNotEmpty()) {
            var count = paint.breakText(remaining, true, maxWidth, null)
            if (count < remaining.length) {
                val space = remaining.lastIndexOf(' ', maxOf(0, count - 1))
                if (space > 0) count = space
            }
            var text = remaining.substring(0, maxOf(1, count)).trim()
            if (line == maxLines - 1 && count < remaining.length) text += "…"
            ReSonoTheme.text(
                canvas, paint, text, x, y + line * (size + 7f), size, color, Paint.Align.LEFT, false
            )
            remaining = remaining.substring(minOf(remaining.length, maxOf(1, count))).trim()
            line++
        }
    }

    private fun ui(block: () -> Unit) {
        post(block)
    }

    private companion object {
        const val LOG_TAG = "ElevenVoicePageView"
        const val WIDTH = 480f
        const val HEIGHT = 640f
        const val PERMISSION_REQUEST = 42

        fun messageFor(reason: String) = when (reason) {
            "microphone-required" -> "Allow microphone access, then tap to try again."
            "token-unavailable" -> "ElevenLabs rejected this API key or agent."
            "provider-error" -> "ElevenLabs reported an error. Tap to try again."
            else -> "Voice could not start. Tap to try again."
        }
    }
}
