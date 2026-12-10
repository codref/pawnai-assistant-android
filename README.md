# Pawn Assistant for Android

A native Android voice assistant. It is the mobile counterpart of the Linux
[`pawnai-assistant`](../pawnai-assistant), rebuilt for performance and native platform
integration rather than translated from Python. The full design (modes, platform limits,
phases) is in [docs/PLAN.md](docs/PLAN.md).

## Status

**Done**
- **Phase 1 (spike):** measurements and decisions are in [docs/SPIKE-RESULTS.md](docs/SPIKE-RESULTS.md).
- **Phase 2:** the skill SDK, the router, and the `core`, `clock` and `timer` skills.
- **Phase 3, Speaker mode, end to end:**
  - Sessions start from the Console ring, the Quick Settings tile (also over the lock screen) or the
    assistant gesture, which opens an overlay over any app.
  - Audio is one echo-cancelled capture. Silero VAD handles endpointing and barge-in, and the
    on-device recognizer is fed our own audio.
  - Requests go to the fast path, then to Gemma 4 E2B (with a warm conversation) when the model is in
    `files/models`.
  - Replies are spoken with follow-up turns and a thinking cue.
- **Voice:** the Voice tab orders three engines, each with its own voice and tuning:
  - pawn-server Kokoro.
  - Google TTS.
  - Kokoro on the phone (sherpa-onnx). Run `scripts/fetch-voice.sh` to download it and push the model.

  Pawn uses the first engine that can speak and falls back to the next when it can't.

- **Phase 5 (in test): Headphones mode.**
  - Choose the session style on the Console: Auto (a conversation when a headset is connected),
    Speaker, or Conversation.
  - A conversation needs no wake word between turns. The recognizer opens only when the VAD hears
    speech.
  - A pawn-server conversation holds the floor from the first word, while exact local commands
    still run locally.
  - Barge-in is quicker on headphones, and saying "stop" or "basta" over a reply only silences it.
  - Headset button: press to interrupt or talk, double or long press to end. The notification has
    the same actions.
  - The session ends on "abbiamo finito", the headset disconnecting, or 10 minutes of silence.
  - A phone call pauses the conversation (mic and speaker released) and it resumes when the call
    ends, keeping the conversation and full access. A call over an hour ends the session.
  - "Sblocca le sessioni" asks for a fingerprint, face or screen lock, then gives pawn-server full
    access for a few minutes. "Blocca le sessioni", the end of the conversation or the timeout lock
    it again.
  - Audio routes:
    - Wired or USB headset: normal mode with full-band playback.
    - Bluetooth: the headset mic over SCO / LE Audio, or the phone mic with A2DP playback.

**Next**
- **Phase 4:** a hands-free "hey pawn" toggle.
- **Phase 5:** on-device tests of Headphones mode (a 30-minute conversation on wired and BT, a call
  mid-conversation), then mark it done.
- In-app model download and the full presence animation.
- **Upstream port** (`docs/PLAN.md` section 8): `pawn.read` and language switching, remote models
  (edge intent, ASR, phrasing), an audio route picker, library playback and radio, and session recording are
  in (device checks pending). Next: ambient recording.

## Modules

| Module | Kind | Purpose |
|---|---|---|
| `skill-sdk` | JVM | Skill API, intent/slot DSL, template matcher, number/duration parsing (IT/EN), tool-schema generation |
| `skill-testkit` | JVM | `FakeSkillContext`, utterance fixtures runner |
| `brain` | JVM | `Router`: conversation floor → fast path → reply chain (pawn-server / Gemma, user-ordered). Utterances that carry a skill's `cues` ("timer", "sveglia") ask Gemma for a local tool before pawn gets them |
| `skills/*` | JVM | One module per skill (`core`, `clock`, `timer`, `handsfree`, `pawn`, `phone`, `language`, `media`, `radio`, `recording`) |
| `recorder` | JVM | Session and ambient recording: time-based chunks, notes, S3 upload and PawnQueue `transcribe-diarize` jobs (pawnai-recorder's contract); the ambient segmenter, candidates and coherence check |
| `edge` | JVM | pawn-server edge models: `EdgeClient` (intent, phrase, ASR, warm), `RemoteGate` per-role breaker, `RemoteToolSelector`, `Phraser` with the fact guard |
| `phone-bridge` | JVM | pawn-server `/v1/devices/*` client, event and command DTOs, `CommandRunner`, presence, wake clips/models |
| `app` | Android | Compose app, platform services (TTS, timers, the Media3 player), phone-bridge collectors |

Skills are plain Kotlin with no Android dependency. Platform access goes through
`SkillContext.services`, so every skill is unit-tested on the JVM.

## Build

```bash
./gradlew test                          # all JVM tests (SDK, skills, router, phone-bridge)
./gradlew :app:assembleSideloadDebug    # app/build/outputs/apk/sideload/debug/app-sideload-debug.apk
./gradlew :app:installSideloadDebug     # with a device connected
./gradlew :app:assemblePlayDebug        # Play-compliant build (see Phone bridge)
```

Two product flavors: **sideload** (the main install path) and **play**, which leaves out the
permissions Google Play restricts (call log, SMS).

Requires the Android SDK at the path in `local.properties` (`sdk.dir=`) with platform 37 and
build-tools 37.0.0. Gradle provisions JDK 17 itself.

## Phone bridge

Opt-in context from the phone for pawn-server, plus live tools pawn-agent can run on the phone.
The server side and its API are documented in `pawnai/docs/PHONE_BRIDGE.md`. Set it up in
Settings → **Phone bridge**:

1. Set the pawn-server URL and token on the **Pawn server** page, then tap **Register phone**.
   The server issues a per-device token, which is stored Keystore-encrypted.
2. Turn on **Share with pawn-server** and pick the categories to share. Each one asks for its own
   permission:

| Category | sideload | play |
|---|---|---|
| Calls | call log (`READ_CALL_LOG`) | missed-call notifications |
| SMS | SMS provider (`READ_SMS`, `RECEIVE_SMS`) | the SMS app's notifications |
| Notifications | notification listener, only for the apps you pick | same |
| Location | coarse location every ~15 min (allow "all the time") | same |
| Battery & network | no permission needed | same |

3. **Live tools** (where am I now, battery now, show a notification, send an SMS) need the
   [ntfy](https://ntfy.sh) app as the UnifiedPush distributor. Point ntfy at the same server as
   pawn-server's `notify.ntfy_url`, then tap **Connect push**. Push messages carry no data: the
   phone always pulls the command over the authenticated API.
   - Every `sms_send` opens a screen with the recipient and the exact text, and needs your
     fingerprint or screen lock.
   - A command not answered within its expiry (45 s) is never run, even if you confirm it later.
   - `sms_send` is sideload only.

Privacy rules:
- Everything is off by default.
- Turning a category off drops what is queued for it, and the server deletes what it stored for it.
- Turning the master switch off clears the queue.
- **Forget server data** deletes the device and all its events on the server.
- By voice: "smetti di condividere la posizione", "pausa la condivisione", "cosa stai condividendo?".

Code layout:
- `phone-bridge/`: the HTTP client and the command rules, unit-tested on the JVM.
- `app/.../bridge/`: collectors, outbox (SQLite), WorkManager upload and command workers, the push service.
- `app/src/sideload/`: content-provider collectors and `SEND_SMS`.

## Understanding misheard commands

What the exact phrases miss goes to the intent models before the Pawn conversation:
- a word that is, or sounds like, a skill's cue ("taimer") asks every enabled model (Settings → Brain);
- without one, only **Server model** is asked, and only outside a conversation, so talk stays fast;
- a command with a required detail missing is asked about ("Per quanto tempo?"). The next sentence is
  the answer; "lascia perdere" drops the question;
- stopping or discarding a recording needs a "sì" when a model picked it, not when said exactly.

The server model gets example phrases and what the phone is doing ("the radio is playing"), without titles.

## Intent log

Every turn the exact fast path did not settle is logged on the phone with the reason each step passed
("cue: none", "remote: timer.set: missing duration"), in `files/logs/intent.jsonl`. It holds what you
said, conversations included, never the replies. It is never uploaded and is capped at about 1 MB.

- `scripts/intent-log.sh` pulls and prints it over adb. `--fixtures` prints lines to label and add to
  pawnai's `contracts/utterances/misheard.fixtures`.
- `scripts/export-intent-catalog.sh` refreshes the prompt and schema that pawnai's
  `scripts/eval_intents.py` uses. Run it after changing a skill's intents.

## Library playback and radio

One Media3 player (`app/.../playback/PlaybackHub.kt`) plays either the Pawn library or a radio
station, never both. It shows a notification and lock-screen controls, and a now-playing card on
the Console. It ducks to a sixth of its volume while Pawn listens, thinks or speaks. Set the
volume, radio presets, default station and preferred country in Settings → **Playback**.

- **Library** (`media.*`, needs the phone registered on the Phone bridge page):
  - Ask for it by voice: "metti la mia musica", "fammi ascoltare l'ultimo articolo", "riproduci la
    collezione jazz", "metti l'articolo sul nucleare".
  - Control it: "pausa", "riprendi", "salta", "indietro di trenta secondi", "cosa sto ascoltando",
    "ferma la riproduzione".
  - Queue it: "metti in coda la collezione jazz", "aggiungi la mia musica alla coda", "metti So
    What subito dopo", "play Kind of Blue next".
  - Browse it on the Player page's **LIBRARY** tab. It shows what you left halfway, the Listen and
    Music shelves, the collections (Pawn's playlists, ordered in the portal) and a search. Tap a
    row to play from there, `⤵` to play it next, `+` to add it to the queue. An article that isn't
    narrated yet says *narrate & play* and joins the queue when it's ready. Browsing is read-only
    (`GET /v1/devices/{id}/media/library` and `/media/items`); uploads and collections are managed
    in the Pawn portal.
  - When nothing in the library matches, the request goes to the pawn-server conversation.
  - Progress goes to the server every 15 s and on pause, skip, stop and finish.
  - With the **Play from your library** and **Control library playback** live tools on,
    pawn-server can push `media_play` / `media_control`.
- **Radio** (`radio.*`, TuneIn):
  - "metti radio deejay" or "accendi la radio" (plays the last station, else the default).
  - "che canzone è", "spegni la radio".
  - A station name needs a hint ("radio", "fm") or a preset.
- A bare "stop" / "basta" stops playback when nothing else claims it.

## Session recording

Say "inizia a registrare" or "registra la riunione come standup". During a take:
- "aggiungi una nota: …" adds a timestamped note. A plain "nota: …" is still a quick drop to Pawn.
- "salva la registrazione" uploads the chunk so far.
- "stai registrando?" says how long it has been running.
- "ferma la registrazione" ends the take.

Recording runs in a microphone foreground service. Its notification and the Console card offer
Stop and Save chunk.

- **Shared microphone:** `audio/MicCapture.kt` has one `MicHub` that fans one AudioRecord out to the
  voice session, the recorder and the audio tester. The session's echo-cancelled route wins while it
  runs, so a take keeps recording through a conversation.
- **Format:** chunks (120 s by default) are FLAC from the platform encoder (WAV where it is missing),
  in `files/recordings/<label>/`.
- **Upload:** with S3 set up in Settings → **Recording** (endpoint, bucket, keys stored
  Keystore-encrypted), each chunk goes to `prefix/<session>/`. A `transcribe-diarize` job goes to the
  PawnQueue topic (`audio-chunks`):
  - by default, one job when the take ends, carrying every note;
  - or one job per chunk;
  - then `analyze` if it is switched on.
- **Build dependency:** `pawn-queue` comes from the sibling `../pawnai-sqs/kotlin` checkout through a
  composite build.

## Ambient recording

"Attiva l'ascolto ambientale" (or Settings → **Ambient recording**) listens all the time and keeps
only real conversations. It ports pawnai-recorder's `AmbientMonitor` (`recorder/.../ambient/`):
- **Segmenting:** Silero VAD on a low-priority `MicHub` tap. 8 s of speech within 30 s opens a
  candidate (with 10 s of pre-roll); 2 minutes of silence or 3 hours close it.
- **Coherence check:** after 90 s of speech, pawn-server transcribes up to 3 minutes in 30 s pieces
  (`/edge/asr`) and one LLM call decides (`/edge/intent` with a JSON schema, then `/edge/phrase`),
  on the server's `background` model unless one is set. Under 25 words is not a conversation; with
  the server down the candidate stays *undecided*.
- **Upload:** kept candidates are named `amb-<yymmdd-HHMM>-<slug>` and, when they close, uploaded like
  a take with one `transcribe-diarize` job carrying `kind: ambient`.
- **Pausing:** a manual take closes the open candidate; a voice session only drops its frames.
- **Voice:** "scarta questa conversazione" discards the open one; "chiudi e invia questa
  conversazione" closes and sends it now.
- **On the phone:** rejected, undecided, discarded and failed candidates stay in
  `files/recordings/ambient/` (a JSON sidecar each), can be kept, renamed or discarded from the
  settings page, and are deleted after 3 days.

## Working with the laptop assistant

The phone and the Linux [`pawnai-assistant`](../pawnai-assistant) are one assistant on pawn-server
(pawnai `docs/ASSISTANTS.md`, protocol in `docs/VOICE_PROTOCOL.md`). The phone-bridge registration
is the phone's identity.

- **Presence:** while a session runs (or a call is on) the phone reports `active`, otherwise `idle`,
  so pawn-agent's `assistant_speak` / `assistant_timer` reach the device you are near.
- **More live tools** (Settings → Phone bridge, each off by default):
  - **Speak a message**: through the voice chain.
  - **Start a timer**: in-app countdown (voice-controllable).
  - **Approve other assistants**: when you say "sblocca col telefono" to the laptop, the phone shows
    "Allow laptop full access for N min?" and needs your fingerprint or screen lock. The expiry is
    checked again after the prompt, as for `sms_send`.
- **Hand-off:** "continua qui" / "riprendi la conversazione" takes over the conversation the laptop
  had in the last 10 minutes. Full access never travels with it. Turns carry the phone's device id,
  so the laptop can take the conversation back the same way.
- **Wake word** (Settings → Phone bridge → Wake word, both off by default):
  - **Share wake clips** saves the 2 s that triggered each "hey pawn" as `confirmed` (a request
    followed) or `false_wake`, and uploads them on Wi-Fi.
  - **Use pawn-server's wake model** downloads the model the laptop publishes
    (`wake-train publish`) when its checksum changes. Hands-free loads it on its next start.

Contract tests: pawnai's `scripts/sync-contracts.sh` copies the golden SSE transcripts and the shared
utterances into `skill-testkit/src/main/resources/contracts/`. Never edit them there.
`VoiceContractTest` (skills/pawn) and `RouterTest.sharedUtterancesMatchTheLinuxAssistant` (brain)
replay them.

## Writing a skill

1. Create `skills/<id>/` with the same `build.gradle.kts` as `skills/clock`, and add it to
   `settings.gradle.kts` and to the `app` dependencies.
2. Implement `Skill`. Intents are declarative. One definition feeds the fast-path matcher, the
   LLM function-calling schema (`ToolSchemas`) and validation of the LLM's arguments:

   ```kotlin
   intent("timer.set") {                      // ids are prefixed with the skill id
       description = "Start a countdown timer" // shown to the LLM
       slot("duration", SlotType.Duration(), "How long the timer runs")
       phrases(Lang.IT, "(metti|imposta) [un] timer [di|da] {duration}")
       phrases(Lang.EN, "set [a] timer for {duration}", "[a] {duration} timer")
   }
   ```

   Template syntax:
   - `{slot}` is a typed slot.
   - `[optional]` and `[a|b]` mark optional words.
   - `(a|b)` is a required choice.
   - Accents and punctuation are ignored.

   Slot types are `Integer`, `Duration` (seconds), `Choice` (with synonyms) and `FreeText`.
   Malformed templates fail when the skill is constructed, so a unit test catches them.
3. Return a `SkillResult`: speech (text, or a `Flow` of sentences), an optional `Card`, and a
   `Floor` action. `Floor.Hold(ms)` keeps the conversation with your skill: further
   utterances go to `converse()` with no wake word, and "stop" always works.
4. Add `src/main/resources/fixtures/<id>.fixtures`:

   ```
   it | metti un timer di 5 minuti | timer.set | duration=300
   en | what's the weather         | -
   ```

   Call `Fixtures.assertFastPath(...)` from a unit test. The `brain` tests also run all
   skills' fixtures together, to catch phrases two skills both claim. Later, the same files
   will measure the on-device LLM's tool-selection accuracy.
