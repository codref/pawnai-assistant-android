# Phase 1 spike results

Device: Xiaomi Redmi Note 11 Pro+ 5G (MediaTek Dimensity 920, 7.3 GB RAM), Android 13 / API 33, MIUI.
Probes live in `app/src/debug/kotlin/com/pawnai/assistant/spike/`. Run them in a debug build from Settings › Diagnostics, or with
`adb shell am start -n com.pawnai.assistant/.MainActivity --es probe stt|echo|bargein|all`.

## On-device STT with our own audio (`EXTRA_AUDIO_SOURCE`): works
- The recognizer is Android System Intelligence (SODA). It reads the audio stream we hand it instead of
  opening the mic itself.
- Italian was not installed at first (`LANGUAGE_PACK_ERROR`). `triggerModelDownload` fetched it within
  minutes. Onboarding must request it.
- Clean TTS audio gave 5/5 exact transcripts in IT and EN, including "Virgin Radio", with digits written
  as numbers ("5 minuti").
- The first partial arrives about 1 s after the stream starts (300 ms of that is leading silence).
- When we close the stream, the final arrives 30–320 ms later but is **empty**. The last partial or
  segment holds the text. Single short words ("basta") arrive only as segment finals, not as partials.

## Echo / barge-in (Speaker mode)

| Capture | Noise | Phone TTS in mic | Your voice peak | Barge-in "basta" |
|---|---|---|---|---|
| VOICE_RECOGNITION | −65 dBFS | −25…−45 dBFS (STT transcribes it) | −28 dBFS | lost in the phone's own speech |
| VOICE_COMMUNICATION + AEC, MODE_IN_COMMUNICATION, speaker | −83 dBFS | about −83 dBFS (gone) | −32…−36 dBFS | detected, no TTS leakage |

- TTS through the communication path sounded fine to the user.

## Decisions
- **Speaker mode** captures with VOICE_COMMUNICATION + AEC, and TTS plays with
  USAGE_VOICE_COMMUNICATION, routed to the speaker.
- **Barge-in is triggered by our VAD** on the echo-cancelled stream (any speech while TTS plays), not by
  STT keywords. STT then transcribes the interruption.
- **STT** uses the on-device recognizer through `EXTRA_AUDIO_SOURCE`. Our VAD closes the stream at
  end-of-speech, and we use the last partial or segment result.
- **MIUI** moves the app to idle about 2 s after the screen locks, and then hibernates it. Anything
  running in the background needs a foreground service and the MIUI exemptions (Autostart, battery
  "No restrictions").

## Wake word ("hey pawn", openWakeWord on onnxruntime-android)
- **The Kotlin port matches the Python reference** on 30 Linux clips (12 positives, 18 ambient, keyboard
  and TTS negatives). The per-chunk traces are identical to within ±0.002.
- **Cost per 80 ms chunk:** 18 ms with XNNPACK with the screen on; 44 ms on the little cores with the
  screen off (about 55% of one core). The embedding model is about 75% of the time. NNAPI (MediaTek APU)
  did not help.
- **The gate makes always-on affordable.** It runs a loudness pre-check, then Silero VAD, then the wake
  model, replaying 320 ms of audio when it opens. In a quiet room, process CPU drops from 36 s/min (FULL)
  to 2 s/min (GATED).
- **Battery: measured over 60 min unplugged** (2026-11-24, screen off most of the time, app exempt from
  battery optimisation). The service ran to completion and was not killed. Drain is taken from the
  charge counter over screen-off stretches (`scripts/battery-report.sh`):

  | Phase | Drain | CPU | Wake model ran on |
  |---|---|---|---|
  | OFF (mic closed) | about 26 mA | 0% | – |
  | FULL (every chunk) | about 45 mA | 60% of a core | 100% of chunks |
  | GATED (loudness → VAD → wake) | about 46 mA | 8% of a core | 4% of chunks |

  - **Hands-free costs about 20 mA** (±5; the charge counter has 1 mAh steps). That is about 0.45%/h of
    the 4500 mAh battery, roughly 15% over a 16 h day. **The gate does not change the drain.** Keeping
    the microphone path and CPU awake dominates; little-core inference is cheap by comparison.
  - The gate is still worth keeping: 8% vs 60% CPU means less heat and leaves headroom for
    STT/LLM/TTS. Real power savings would need fewer wake-ups (larger AudioRecord reads). The hardware
    DSP hotword is not available to us.
  - **Detections:** 11, all real "hey pawn" utterances by the user, so **no false accepts in the hour**.
    7 were in GATED (the 320 ms replay works) and 4 in FULL, some with the screen off.
  - MIUI's `CURRENT_NOW` flips sign and is unusable, so the drain uses the charge counter instead.

## On-device LLM (LiteRT-LM 0.20.0)
- The runtime is LiteRT-LM `com.google.ai.edge.litertlm:litertlm-android:0.20.0`. It needs Kotlin 2.4
  (the project is now on 2.4.21).
- **Candidates** (ungated, with a tool-calling template, Italian-capable):
  - Qwen3-0.6B `dynamic_wi4b32` (343 MB)
  - Qwen3.5-0.8B `mixed48_h1024` (487 MB)

  Gemma 3 1B is gated on Hugging Face, and Gemma 4 E2B (2.3–2.6 GB) is too heavy for this phone.
- **The probe** (`spike/LlmProbe.kt`) passes the SDK-generated tool schemas as tools, with thinking and
  automatic tool calling off. It validates each call with `ToolSchemas.decode`. It runs 7 paraphrases the
  fast path misses, plus one free-text answer, on both CPU and GPU.
- **Results** (2026-11-24, 7 paraphrases the fast path misses, fresh conversation per turn):

  | Model / backend | Init / memory (PSS) | Prefill (~470–580 tok) | Decode | Time to first token | Turn (median) | Correct tool |
  |---|---|---|---|---|---|---|
  | Qwen3-0.6B wi4 / CPU | 1.9 s / 777 MB | ~60 tok/s | 5.7 tok/s | ~8 s | 12.7 s | 1/7 |
  | Qwen3-0.6B wi4 / GPU | 3.1 s / 1.4 GB | ~140 tok/s | ~19 tok/s | ~3.4 s | 4.9 s | 2/7 |
  | Qwen3.5-0.8B mixed48 / CPU | 1.8 s / 478 MB | ~57 tok/s | ~14 tok/s | ~10 s | ~11 s | 0/4, then a runtime error |
  | Qwen3.5-0.8B mixed48 / GPU | 2.0 s / 1.1 GB | ~60 tok/s (not really on the GPU) | ~14 tok/s | ~9.5 s | ~11 s | 2/4, then a runtime error |

  - **Not viable on this phone.** The models answered in prose instead of calling tools, made up dates
    ("15 giugno 2025"), and once looped ("Ecco la risposta: …").
  - The latency is mostly prefill of the system prompt and tool schemas: about 500 tokens every turn.
  - Qwen3.5 hit a chat-template error (`new rendered string does not start with the previous`) after a
    few conversations.
  - Free-text answers are usable for short replies on the GPU: Qwen3-0.6B gave 0.9 s to first token and
    19 tok/s.

### Gemma 4 E2B (`gemma-4-E2B-it.litertlm`, 2.59 GB, ungated): works
- **Run 1** used the same prompt as the Qwen runs (durations in seconds, preface prefilled on every turn):
  - The right tool on all 7 requests, on GPU and CPU alike, and no prose instead of tool calls. It scored
    5/7 only because it got the unit arithmetic wrong ("sette minuti" → 300 s, "un quarto d'ora" → 1500 s).
  - GPU (Mali): 35 s first init (kernel compile), 2 GB memory, ~140 tok/s prefill, 8 tok/s decode,
    3.9 s median turn.
  - CPU: 6 s init, 1.2 GB memory, ~80 tok/s prefill, 10.7 tok/s decode, 4.7 s median turn. **The GPU is
    not worth it on this phone.**
- **Run 2** added two changes:
  1. **Duration slots are now asked for "as spoken"** (`"sette minuti"`), and `Numbers.parseDuration`
     converts them. This change is in the SDK: `SlotType.Duration` schema and `decode(json, lang)`.
  2. **The system prompt and tools are prefilled when the conversation is created**
     (`prefillPrefaceOnInit`). That costs about 3 s, which the assistant pays ahead of time by keeping one
     warm conversation.
- **Run 2 results (CPU): 7/7 correct.** A tool-call turn takes **1.8–3.1 s (median 2.6 s)** after speech
  ends. Init was 0.8 s with the cache warm, and memory 475 MB (weights are memory-mapped). A short
  free-text answer takes 1.2 s to the first token, at 11 tok/s.

## Decision: Gemma 4 E2B on CPU is the local fallback for fast-path misses
- **Order:** the fast path handles commands first, in about 0 s. Misses go to the `ToolSelector`, backed by
  Gemma 4 E2B with a warm conversation (about 2.6 s). If no tool fits, the request goes to pawn-server
  (the conversation route).
- **Slot schemas ask the model to extract, and our parsers compute.** Apply this to future slot types
  too (dates, numbers with units).
- **Model delivery:** the 2.6 GB model is downloaded in-app on first run, Wi-Fi only.
- **Smaller models are not reliable:** Qwen3-0.6B and Qwen3.5-0.8B were tested and rejected.
- **Rephrasing replies** with Gemma is possible (1.2 s to the first token) but adds latency to every turn.
  It stays off by default.

## Reply voice (November 2026)

Same Italian sample sentence, Redmi Note 11 Pro+ (Dimensity 920). RTF = synthesis time / audio length.

| Engine | Result |
|---|---|
| pawn-server Kokoro (`POST /v1/audio/speech`), voice `im_nicola` | Warm: first words after 0.36 s (sentence by sentence). The first call after the server unloads Kokoro takes ~12 s, so sessions prewarm it. Concurrent requests get HTTP 500, so requests go one at a time. |
| Kokoro v1.0 on-device, sherpa-onnx, fp32, 4 CPU threads | RTF ~1.25 (first words ~4 s for a short sentence, model load 1.5 s). Too slow for live replies; kept as the no-server fallback. |
| Same, int8 | RTF ~1.6 (int8 is slower than fp32 on this CPU) |
| Same, 2 threads / XNNPACK / NNAPI | No gain; this sherpa-onnx build has neither XNNPACK nor NNAPI and falls back to CPU |
| Google TTS (rendered to file, sentence by sentence) | 0.1–1 s per sentence, offline |

Notes:
- sherpa-onnx 2.x dropped espeak-ng: Kokoro then only reads words in a lexicon (en/zh). We pin
  **1.13.8**, whose espeak-ng reads any Italian word (`lang = "it"`). espeak-ng is GPL-3.
- Use the `static-link-onnxruntime` AAR: it carries its own onnxruntime, so it does not clash with
  onnxruntime-android (wake word). Its x86 `libonnxruntime.so` still collides at merge time, so
  x86/armeabi-v7a are excluded in packaging.
- sherpa-onnx's JNI looks up `invoke([F)Ljava/lang/Integer;` on the callback: Kotlin 2.x lambdas
  (invokedynamic) don't have it and abort the VM. Use plain `generate()` or a real class.
- The Speaker-mode call path (`USAGE_VOICE_COMMUNICATION`) may sound duller than the assistant path;
  the Voice tab plays either for comparison.

## Decision: user-ordered voice chain

Voice tab: three engines (pawn-server Kokoro, Google, on-device Kokoro), each with a chosen voice,
speed (and pitch for Google), switchable on or off and ordered by the user. Each sentence is spoken by the first
engine that can; a failure falls to the next one for that sentence. An unreachable server is skipped
for 60 s, and a failing one for 20 s. Default order: server → Google → on-device Kokoro.

## Still to measure
- Headphones mode: microphone quality over Bluetooth (SCO vs LE Audio).
