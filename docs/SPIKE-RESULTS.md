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

## Still to measure
- Wake-word CPU and battery drain per hour in a foreground service.
- On-device LLM latency (Gemma 1B / Qwen 0.5B) on the Dimensity 920.
- Headphones mode: microphone quality over Bluetooth (SCO vs LE Audio).
