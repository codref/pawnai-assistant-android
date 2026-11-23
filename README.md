# Pawn Assistant for Android

A native Android voice assistant. It is the mobile counterpart of the Linux
[`pawnai-assistant`](../pawnai-assistant), rebuilt for performance and native platform
integration rather than translated from Python. The full design (modes, platform limits,
phases) is in [docs/PLAN.md](docs/PLAN.md).

## Status

What exists now (phase 2 of the plan): the **skill SDK**, the **router** and the first skills
(`core`, `clock`, `timer`). They run behind a text **dev console** app that speaks replies
through Android TTS and hands timers to the system Clock app.

Not built yet: the audio pipeline (wake word, VAD, STT), the assistant role and session
overlay, Headphones mode, the pawn-server conversation skill, and the on-device LLM.

## Modules

| Module | Kind | Purpose |
|---|---|---|
| `skill-sdk` | JVM | Skill API, intent/slot DSL, template matcher, number/duration parsing (IT/EN), tool-schema generation |
| `skill-testkit` | JVM | `FakeSkillContext`, utterance fixtures runner |
| `brain` | JVM | `Router`: conversation floor → fast path → LLM tool selector → fallback |
| `skills/*` | JVM | One module per skill (`core`, `clock`, `timer`) |
| `app` | Android | Compose app, platform services (TTS, timers) |

Skills are plain Kotlin with no Android dependency. Platform access goes through
`SkillContext.services`, so every skill is unit-tested on the JVM.

## Build

```bash
./gradlew test                  # all JVM tests (SDK, skills, router)
./gradlew :app:assembleDebug    # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:installDebug     # with a device connected
```

Requires the Android SDK at the path in `local.properties` (`sdk.dir=`) with platform 37 and
build-tools 37.0.0. Gradle provisions JDK 17 itself.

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
