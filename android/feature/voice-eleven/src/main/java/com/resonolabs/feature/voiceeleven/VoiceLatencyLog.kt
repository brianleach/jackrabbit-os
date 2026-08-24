package com.resonolabs.feature.voiceeleven

import android.util.Log

/**
 * Machine-parseable latency instrumentation for the Voice provider spike.
 *
 * Every line has the shape:
 *
 * ```text
 * VoiceLatency: path=eleven event=<name> t=<millis> conv=<conversation-id> [key=value ...]
 * ```
 *
 * `t` is a monotonic millisecond reading (`System.nanoTime() / 1_000_000`) so
 * two lines from the same boot can be subtracted directly. The OpenAI Realtime
 * page emits the same event names under `path=openai`.
 */
internal object VoiceLatencyLog {
    private const val TAG = "VoiceLatency"

    fun event(name: String, conversationId: String?, extra: String = "") {
        val millis = System.nanoTime() / 1_000_000L
        val conversation = if (conversationId.isNullOrBlank()) "-" else conversationId
        val suffix = if (extra.isBlank()) "" else " $extra"
        Log.i(TAG, "path=eleven event=$name t=$millis conv=$conversation$suffix")
    }
}
