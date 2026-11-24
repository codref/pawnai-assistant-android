# Phase 1 spike results

Device: Xiaomi Redmi Note 11 Pro+ 5G (MediaTek Dimensity 920, 7.3 GB RAM), Android 13 / API 33, MIUI.
Probes live in `app/src/main/kotlin/com/pawnai/assistant/spike/`. Run them from the Spike tab, or with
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
- **Battery drain per hour:** pending. Run `scripts/battery-report.sh` after the 60-minute unplugged run.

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
- **Results:** pending. Run `scripts/llm-probe.sh`.

## Still to measure
- Headphones mode: microphone quality over Bluetooth (SCO vs LE Audio).
