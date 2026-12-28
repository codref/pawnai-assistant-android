# Pawn Assistant for Android: design and what is left

The mobile counterpart of the Linux [`pawnai-assistant`](../../pawnai-assistant): the same assistant on the
same pawn-server, native and rebuilt for a phone. Sections 1 and 2 are the original design and still hold;
the rest says how it is built now.

Decisions:
- Android 13 and up (minSdk 33), a recent phone with 8 GB of RAM or more.
- Local first, with pawn-server as the full alternative. Everything degrades: no server, an older server
  and no network each leave a working app.
- What both assistants do is defined once, in pawnai `contracts/`, and tested here from the synced copies.
- Hands-free is a manual toggle; its battery cost is accepted.
- Android Auto is out.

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

`brain/Router` decides, in this order:
1. The skill that holds the floor (a pawn conversation, a question it asked).
2. **The length gate:** more than 12 words is content, unless it is dictation ("nota: …") or starts with an
   opener a skill declares ("ti racconto …"). Content never reaches the command matchers.
3. The skills' exact phrases.
4. A skill's cue ("taimer") sends the sentence to the intent models: pawn-server's and Gemma on the phone.
5. The user's reply chain, normally the pawn-server conversation.

`TurnLog` writes which rule decided. Full access to pawn's tools needs a fingerprint or the screen lock.

## 4. Skills

One JVM module each, no Android: `Skill` with declarative intents that feed the phrase matcher, the tool
schema and the validation. Platform access goes through `SkillContext.services`. The README says how to write
one.

## 5. App

- `AppContainer` holds everything with the life of the process, built on first use. `Context.pawn` reaches it.
- `MainActivity` does only what needs an activity. `MainModel` keeps the state; `ui/nav` is a typed back stack.
- `ui/hud` is the only source of styling ([DESIGN.md](DESIGN.md)), enforced by `DesignRulesTest`.
- `PawnHttp` (skill-sdk) is the only HTTP client. The phone talks to `/v1/devices/{id}/…` with its own token,
  and to the assistant routes with the shared one.

## 6. Parts with their own document

- The player: [PLAYER.md](PLAYER.md).
- Quick drops and reminders by voice: [QUICK_DROP.md](QUICK_DROP.md).
- On the server's side: pawnai `docs/PHONE_BRIDGE.md`, `docs/LIBRARY.md`, `docs/VOICE_PROTOCOL.md`,
  `docs/ASSISTANTS.md`.

## 7. Left to do

- In-app download of the on-device models (Gemma, the Kokoro voice); today a script pushes them.
- Long-session tests on real headsets: a 30-minute conversation on wired and on Bluetooth, with a call in the
  middle.
- Tools offered by pawn-server at run time (MCP), so new capabilities need no app release.

Not planned: the laptop-only features (browse, screenshots, combined sinks) and wake-word training, which
stays on the laptop.

## Verification

- `./gradlew test`: phrases in both languages, router order, long speech, queue rules, alerts, insights, design
  rules, and the shared contracts.
- `pawnai/scripts/sync-contracts.sh --check`: the copies are the server's.
- On a phone:
  - An album survives killing the app: same queue, same second.
  - Start on the phone, go on in the portal, and back. Skip from the portal with ntfy stopped.
  - Download a playlist, go offline, reorder, reconnect.
  - A voice session in the middle of a track ducks it and gives it back.
  - A reminder rings with the app swiped away; a timer rings after a reboot.
  - Talk for a minute with pauses: Pawn gets all of it.
  - Record three minutes: insight cards appear and the take is complete.
