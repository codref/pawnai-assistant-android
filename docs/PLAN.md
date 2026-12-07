# Pawn Assistant for Android: native app, two modes, extensible skills

## Context
The Linux assistant (`pawnai-assistant`, Python) proved the concept:
- Wake word ("hey pawn"), local speech-to-text, intents, a local LLM and Piper TTS.
- Skills: clock, timer, radio, and pawn conversations with pawn-server.
- A Phaser HUD.

The Android version is a **new native app in a new repository**. It is designed for maximum
usability and performance, not to recycle Linux code. It keeps the HUD's **look and feel**
(presence animation, palette, card/widget style). The backend (on-device engines + pawn-server
usage) is also free to be redesigned for performance.

Decisions:
- **New repo:** `/home/operatore/git-codref/r-n-d/pawnai-assistant-android` (git init, own README).
  Copy the Gradle/NDK/CMake setup from `pawnai-recorder/android/` (AGP 9, Kotlin 2.2, SDK 37).
  minSdk **33**.
- **Target:** recent flagship, 8 GB+ RAM.
- **Compute:** local first, with pawn-server as a full alternative route.
- **Hands-free:** a manual toggle. The battery cost is accepted.
- **Two operating modes:** Speaker and Headphones (below).
- Initial skills: core, clock, timer, pawn conversation. Radio was first out of scope; it is now
  part of the upstream port (section 8).
- **First-class priority:** a skill/tool SDK so the ecosystem grows progressively and reliably.

---

## 1. Operating modes

| | **Speaker mode** (phone on a table / stand) | **Headphones mode** (long-running session) |
|---|---|---|
| Use | Short commands, quick questions | Mostly conversational, interactive, minutes to hours |
| Trigger | Assistant gesture, Quick Settings tile, or hands-free "hey pawn" (manual toggle, foreground service) | Start once (tile, gesture, headset button). After that, **no wake word between turns** |
| Turn taking | Wake → one turn → short follow-up window → idle | Continuous: VAD-driven turns, follow-ups always open. Headset button = push-to-talk / interrupt / end |
| Echo | Speaker output leaks into the mic. Use the `VOICE_COMMUNICATION` source (hardware AEC + NS) so barge-in works. Otherwise mute wake/VAD while speaking (Linux behaviour) | Minimal echo, so **barge-in** (interrupt TTS by speaking) works reliably |
| Brain | Fast path + on-device LLM for commands | Conversation routed to pawn-server (streaming), commands still handled locally |
| Output | Loud, short replies. Rephrasing optional | Natural, streamed sentence by sentence, low first-word latency |
| Mode switch | Automatic from the audio route (`AudioDeviceCallback`: wired/USB/BT headset connected → Headphones), with a manual override |

**Headphones limits to plan for:**
- **Bluetooth classic microphones use HFP/SCO.** Mic audio is 16 kHz mSBC at best, and while SCO is
  active the music/A2DP quality drops. Use `AudioManager.setCommunicationDevice` (API 31+).
  **LE Audio** headsets (newer phones and buds) give better duplex audio. Wired/USB-C headsets have
  no issues. Offer a "use phone mic with BT headphones" option as a fallback.
- **A long session = a microphone foreground service with the screen off for a long time.** The
  battery cost is accepted, and the user must exclude the app from battery optimisation.
- Calls interrupt the session. Detect via audio focus / `AudioRecordingCallback` (silenced client),
  pause, and resume afterwards.

## 2. Audio & speech pipeline (performance-first)
**One capture pipeline owned by the app.** A single `AudioRecord` at 16 kHz mono feeds a lock-free
ring buffer, which feeds the wake detector, VAD and STT. No handing the mic back and forth.

- **Wake word:** openWakeWord ONNX (the trained `hey_pawn.onnx` from the Linux repo) on
  onnxruntime-android with NNAPI/XNNPACK. Runs only in Speaker hands-free mode.
- **VAD:** Silero VAD (ONNX) for endpointing in both modes.
  - Also gates barge-in.
  - Trims head and tail silence.
- **STT, behind a pluggable `SpeechToText` interface:**
  1. Android on-device `SpeechRecognizer`, fed **our own audio** via `RecognizerIntent.EXTRA_AUDIO_SOURCE`
     (API 33). Fast, gives partial results, needs no model. Default for commands. *(Spike: confirm
     feeding works with the on-device recognizer on the target phone.)*
  2. whisper.cpp (JNI, Vulkan/CPU) with Whisper small/turbo-q5 for higher accuracy or better Italian
     vocabulary.
  3. pawn-server Whisper (streamed upload) for the conversational route.
- **TTS, behind a pluggable `TextToSpeech` interface:**
  - Default: Android `TextToSpeech` (Google neural Italian voice), streaming sentence by sentence.
  - Optional: Piper via sherpa-onnx (GPL-3, opt-in).
  - Optional: pawn-server TTS (e.g. Kokoro).
- **Latency budget (target):**
  - Speaker command: end of speech → first audio in under 700 ms on the fast path.
  - Conversation: first audio within 1.2 s of the server's first token.
  - Everything is streaming: STT partials → LLM tokens → sentence splitter → TTS queue.

## 3. Brain
- **Router:**
  1. Active conversation floor (a skill holding the session).
  2. Skill fast-path matchers.
  3. On-device LLM function calling.
  4. Fallback: hand over to the pawn conversation.
- **On-device LLM:** LiteRT-LM with Gemma 3 1B or Qwen2.5-1.5B int4 on the GPU. It picks tools by
  **function calling, using the JSON schemas generated from the skill SDK** (below), and it rephrases
  replies (optional, with guards that keep numbers and dates intact). The system prompt + tool schemas
  are cached and prefilled once per change. Plan B: llama.cpp JNI + GBNF generated from the same schemas.
- **Conversational backend:** pawn-server `/v1/pawn/voice` SSE (progress/answer/controls). Headphones
  mode keeps a persistent conversation id for the session. The thinking cue is played locally.
- **Full-access unlock:** `BiometricPrompt` + a Keystore key, replacing the spoken PIN.

## 4. Skill & tool SDK (the extensibility core)
Goal: adding a skill = one Kotlin module plus tests, with no changes to the core.

```kotlin
interface Skill {
  val id: String
  val manifest: SkillManifest        // name, locales, permissions, settings schema
  fun intents(): List<IntentSpec>    // phrases/regex per locale + typed slots (→ fast path)
  fun tools(): List<ToolSpec>        // JSON-schema'd functions (→ LLM function calling)
  suspend fun handle(call: Invocation, ctx: SkillContext): SkillResult
}
```
- `SkillContext` gives:
  - `speak()` / `say(stream)`, and `ui.card(...)` (typed Compose cards: countdown, chat, list,
    keypad…).
  - `holdFloor(listenMs)` for conversational skills, and `announce()` for proactive alerts.
  - DataStore-scoped settings, secrets, network, clock and scheduling.
- **Declarative intents.** Phrases plus a typed slot DSL (int, duration, enum, free text) produce
  three things automatically: the fast-path matcher, the LLM tool schema, and the test fixtures.
- **Skill test kit.** A JVM harness runs YAML utterance fixtures (`"metti un timer di 5 minuti"` →
  `timer.set{seconds=300}`) through the fast path and, in instrumented tests, through the LLM. This
  makes skill development reliable and regression-proof.
- **Remote tools (progressive ecosystem).** An optional **MCP client** can attach tools hosted on
  pawn-server or other MCP servers. They appear as `ToolSpec`s to the router, so new capabilities
  arrive without an app release. The on-device skill registry is compile-time (Hilt multibinding);
  remote tools are discovered at runtime.
- **Initial skills:**
  - `core`: cancel, greeting, help/what-can-you-do (generated from the manifests).
  - `clock`
  - `timer`: app-owned countdowns (AlarmManager + HUD + Alexa-like voice control).
  - `pawn`: conversation floor, SSE, biometric unlock.

## 5. UI: same look and feel, native performance
- Compose throughout. The **presence animation is re-drawn on Compose Canvas** with the same states
  (idle/stir/listening/thinking/speaking), palette and motion as the Phaser HUD. Port the palette,
  timings and shapes from `pawnai-assistant/static/` (`presence.js`, CSS).
- Surfaces:
  - `VoiceInteractionSession` overlay (assistant role: gesture, lock screen) with skill cards.
  - Full-screen "session" activity for Headphones mode, with the transcript.
  - Persistent notification with controls (mute, push-to-talk, end), and a Quick Settings tile.
- Onboarding: assistant role request, mic/notification permissions, battery-optimisation exemption,
  model download (in-app downloader into `filesDir`), and pawn-server URL/token (Keystore).

## 6. Repo / module layout
```
pawnai-assistant-android/
  app/            Compose app shell, onboarding, settings, tile, session activity
  assistant/      VoiceInteractionService + Session, mode manager, foreground service
  audio/          capture ring buffer, routes/BT/SCO, AEC source selection, player, beeps
  speech/         wake (ORT), VAD (Silero), STT + TTS interfaces and engines
  brain/          router, LiteRT-LM engine, rephrasing, pawn-server client
  skill-sdk/      Skill API, slot DSL, schema generator, test kit
  skills/core, skills/clock, skills/timer, skills/pawn
  native/         CMake: whisper.cpp (optional), llama.cpp (plan B)
```

## 7. Phases
1. **Spike on the target phone:**
   - `EXTRA_AUDIO_SOURCE` with the on-device recognizer.
   - AEC barge-in quality in Speaker mode.
   - Microphone quality over BT SCO vs LE Audio.
   - LiteRT-LM function-calling latency and accuracy.
   - Battery cost of hands-free, per hour.
2. Repo scaffold, skill SDK + test kit, core/clock/timer skills (JVM tests only).
3. Audio pipeline + VAD + STT + TTS, then Speaker mode end to end via the assistant gesture and tile.
4. Hands-free wake toggle (foreground service).
5. Headphones mode: route detection, persistent session, barge-in, pawn conversation floor,
   biometric unlock.
6. On-device LLM function calling + rephrasing.
7. Presence animation / look-and-feel port. Remote MCP tools.

## 8. Upstream port (pawnai-assistant, December 2026)
Features the Linux assistant gained after this plan, ported in phases:
1. `pawn.read` ("leggimelo tutto") and language switching (`language.set`, persisted language,
   sticky detection).
2. Remote models from pawn-server's edge endpoints: intent backend, ASR, reply phrasing, per-role
   model picker.
3. Easier audio device selection: an explicit route picker (phone, wired, USB, each BT device, Auto).
4. Library playback (`media.*`, `media_play` / `media_control` device tools) and TuneIn radio
   (`radio.*`) on Media3.
5. Session recording to S3 + PawnQueue `transcribe-diarize` jobs (code from pawnai-recorder/android).
6. Ambient recording: VAD-segmented conversation candidates, edge coherence check, upload.

Not ported: browse, the HUD/Electron shell, the PulseAudio combined sink, screenshots, wake-word
training.

## Verification
- `./gradlew test`: skill fixtures (IT/EN), slot parsing, schema generation, router precedence.
- `./gradlew connectedAndroidTest`: LLM tool-selection accuracy on the fixture set, STT on recorded
  WAVs (reuse the Linux `debug/audio` dumps), and wake false-accept/false-reject rates on the same dumps.
- Manual on device:
  - Speaker mode: wake → command → reply, and barge-in while the reply is playing.
  - Headphones mode: a 30-min conversation with the screen off, on wired and on BT headsets.
  - A call interrupts the session and it resumes.
  - Timer fires after a reboot.
  - Assistant gesture works over the lock screen.
  - Battery drain per hour with hands-free on.
