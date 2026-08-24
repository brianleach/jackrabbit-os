# Spike: ElevenLabs Agents + Claude as a JackRabbit voice provider

Throwaway. Answers one question on hardware: does ElevenLabs Agents (hosted
STT + turn-taking + TTS) with Claude as the LLM feel good enough on the R1 to
sit next to OpenAI Realtime? Nothing here is production shape. Delete when done.

## Start here (resuming this work)

Status as of 2026-08-24: all code is written and compiles. It has **not** been
run on a device. What's left needs an ElevenLabs account and a physical R1.

### Step 1 — Set up the ElevenLabs side (browser, ~20 min)

1. Sign up at elevenlabs.io (free tier gives 15 min of talk time).
2. Open **Agents** → **Create agent**.
3. In the agent settings:
   - **LLM** → **Claude Sonnet 5**
   - **Voice** → any
   - **System prompt** → paste:
     `You are ReSono Voice. Be concise, natural, and helpful. Handle Mail, Calendar, Tasks, and Memory requests directly using your tools.`
   - **First message** → `Ready.`
4. **Tools** → **Add tool** → type **Client**:
   - Name: `tasks_list` (exactly)
   - Description: `List the user's tasks.`
   - No parameters
   - **Wait for response**: on
5. Copy the **Agent ID** (`agent_…`).
6. Profile → **API keys** → create one, copy it (`sk_…`).

### Step 2 — Give the app the two values (1 min)

Add to `android/local.properties` (git-ignored; never commit it):

```
voice.eleven.enabled=true
eleven.apiKey=sk_PASTE_YOUR_KEY
eleven.agentId=agent_PASTE_YOUR_ID
```

### Step 3 — Build and install on the R1

Build the APK the usual way (`android/scripts/build_debug.sh`, see BUILDING.md)
and install it. The spike page replaces the Voice page when the flag is on.

### Step 4 — Try it

Tap the Voice page and talk. Ask "What time is it?" and "What's on my task
list?". Interrupt it mid-sentence once. Notice the pause before it answers and
whether it's loud enough. That answers most of the question by feel.

### Step 5 (optional) — Get numbers

Follow sections 3–5 below to run the same script against the OpenAI build
(`voice.eleven.enabled=false`) and compare.

### To abandon the spike

`git rm -r android/feature/voice-eleven`, revert the five modified files listed
below, delete this file. Nothing else references it.

---

## What is in the tree

| Piece | Where |
|---|---|
| Kotlin module with the alternative Voice page | `android/feature/voice-eleven/` |
| Build flag + spike-only credentials | `android/app/build.gradle.kts` (`VOICE_ELEVEN`, `ELEVEN_API_KEY`, `ELEVEN_AGENT_ID`) |
| Page switch | `android/app/.../ProductRootView.java` |
| Latency logs on the existing OpenAI path | `android/feature/voice/.../VoicePageView.java` (tag `VoiceLatency`) |
| Report script | `android/scripts/voice_latency_report.py` |

The OpenAI path is untouched when the flag is off.

## 1. ElevenLabs dashboard (manual, ~30 min)

1. Create an agent.
   - LLM: **Claude Sonnet 5** (Opus 5 is not in their list yet).
   - Voice: any; note which one so tests are repeatable.
   - Turn-taking / interruption: leave defaults for the first run.
   - First message: something short, e.g. "Ready."
2. System prompt: paste `PRIMARY_VOICE_INSTRUCTION` from
   `runtime/resono_runtime/realtime/modes.py`, minus the `voice_mode_switch`
   and `load_agent_skill` sentences (those tools are not registered in the spike).
3. Add a **client tool**:
   - Name: `tasks_list` (must match exactly; the Kotlin side registers this name)
   - Description: copy from the runtime's `tasks_list` tool definition
   - Parameters: none
   - **Wait for response: ON**
4. Create an API key. Note the `agent_…` id.

## 2. Build

In `android/local.properties` (gitignored — never commit):

```
voice.eleven.enabled=true
eleven.apiKey=sk_...
eleven.agentId=agent_...
```

Then build and install the APK as usual (see BUILDING.md). Flip
`voice.eleven.enabled=false` to rebuild the OpenAI variant for the comparison run.
The properties are also accepted as `-P` flags or env vars `ELEVEN_VOICE`,
`ELEVEN_API_KEY`, `ELEVEN_AGENT_ID`.

Build notes:

- SDK `io.elevenlabs:elevenlabs-android:0.12.1` (LiveKit-based). Its transitive
  `com.github.davidliu:audioswitch` lives only on JitPack, so
  `settings.gradle.kts` gained a JitPack repo scoped to that one group.
- The SDK manifest merges in `ACCESS_WIFI_STATE` and `CHANGE_WIFI_STATE` on top
  of the app's existing permissions. Remove with the module when the spike ends.
- Kotlin compiles via AGP 9's built-in Kotlin; no plugin was added to the root
  build. ProGuard consumer rules ship inside the AAR; the extra keep lines in
  `app/proguard-rules.pro` are redundant but harmless.
- Verified: `:app:compileDebugJavaWithJavac` and `:feature:voice-eleven:assembleDebug`
  build clean with the flag on (Gradle 9.5, JDK 17, SDK 36; Chaquopy's Python
  step skipped on the dev box). Not yet run on a device.

## 3. Test protocol (on the R1)

Same room, same volume setting, same phrasing, both builds. Ten utterances per
build:

| # | Utterance | Measures |
|---|---|---|
| 1–3 | "What time is it?" | pure turn latency |
| 4–6 | "What's on my task list?" | tool round-trip (`tasks_list` through the runtime MCP endpoint) |
| 7–8 | Ask a long question, then interrupt mid-answer | barge-in |
| 9–10 | Speak from arm's length in a normal voice | AEC/NS pickup and loudness |

Loudness note: `NativeVoicePeer` deliberately uses `AudioManager.MODE_NORMAL`
because `MODE_IN_COMMUNICATION` is quieter on the R1. The ElevenLabs SDK is
LiveKit-based and may set `MODE_IN_COMMUNICATION`; the spike page logs the mode
after connect and tries to restore `MODE_NORMAL` + speakerphone. Listen for it.

## 4. Collect numbers

```
adb logcat -c
# run the protocol
adb logcat -d -s VoiceLatency | python3 android/scripts/voice_latency_report.py
```

Both paths log the same event names (`user_speech_end`, `agent_first_text`,
`agent_first_audio`, `tool_start`, `tool_end`, `interrupted`), so the script
prints one table per path.

Reading the numbers honestly:

- **Compare `speech_end → first_text` across paths.** On the OpenAI WebRTC
  transport, assistant audio rides the media track and no audio-delta event is
  delivered, so the OpenAI `agent_first_audio` falls back to the first
  transcript delta (tagged `source=transcript_delta`). ElevenLabs'
  `agent_first_audio` is a real first-audio-level signal. `first_audio` is
  therefore a lower bound on the OpenAI side, not apples to apples.
- ElevenLabs has no explicit speech-stop event. `user_speech_end` fires on the
  finalized user transcript (`src=transcript`) with a LISTENING→SPEAKING mode
  change as fallback (`src=mode`). Prefer `src=transcript` lines when eyeballing.
- OpenAI's `interrupted` marks barge-in only; the session runs with
  `interrupt_response: false`, so the agent keeps talking. ElevenLabs'
  `interrupted` comes from the SDK's own interruption event.

## 5. Pass / fail

| Metric | Pass | Fail |
|---|---|---|
| speech_end → first_audio, p50 | ≤ 1.2 s (Realtime is ~0.5 s) | > 1.8 s |
| `tasks_list` tool turn, end to end | ≤ 3 s | > 5 s |
| Barge-in | agent stops within ~300 ms and hears the interruption | talks over you, or drops the interruption |
| Loudness | comparable to Realtime at the same volume | noticeably quieter with no `AudioManager` fix |
| Subjective | you'd hand it to someone | you wouldn't |

## Known spike gaps (not blockers, note for the production plan)

- Tools must be pre-registered on the ElevenLabs agent. JackRabbit's voice
  catalog is dynamic (MCP, Skills, `goal_intake` mode switching), so production
  needs a runtime → ElevenLabs agent-sync via their tools/agents API.
- No camera → voice image handoff (ElevenLabs' contextual channel is text).
- No `goal_intake` mode switching; no Background Agent completion push
  (`/v1/voice/completions/next`). Both map onto `sendContextualUpdate` /
  dynamic variables later.
- No `/v1/voice/sessions/finalize` → memory. The transcript callbacks provide
  the entries when wanted.
- Credentials via `local.properties` → `BuildConfig`. Production shape is a
  runtime route that mints the conversation token from a Keystore-sealed key,
  exactly like `/v1/voice/calls` today.
- ElevenLabs' "custom LLM" path needs a publicly reachable endpoint, so routing
  Claude through the on-device runtime is out; Claude is selected natively on
  the agent instead. Tools still execute on the R1.

## Cost reminder

ElevenLabs Agents ≈ $0.08–0.10 per conversation minute, plus Claude tokens
billed separately. No subscription path. Free tier is 15 min/month.
