# Pawn Reader

The Pawn library on a 10" BOOX e-reader: an encrypted vault that works offline, read page by page, marked with the
pen. The server side (pairing, sync routes, what the marks feed) is in pawnai's `docs/READER.md`.

| Module | Kind | Content |
|---|---|---|
| `reader-core` | JVM | Article parsing, anchors, pagination, pen marks, keys, encrypted files, store and sync. All unit-tested |
| `reader` | Android | Screens (`ui/`), paper design (`ui/paper/`), page and pen (`page/`), vault on the device (`vault/`), narration (`audio/`) |

```bash
make reader          # build, install and open it on the attached reader
make reader-test
```

`-Ppawn.screenshots=true` allows screenshots in a debug build, to look at layouts over `adb`. Without it the app is
protected against them; a release build always is.

## Using it

- **Pen:** underline words to highlight them. A bar down the margin highlights the lines beside it. Anything else in
  the margin is a note, tied to the line it starts at. The pen button makes every stroke handwriting. The pen's
  eraser, its side button or the eraser button wipe. Undo takes back one action at a time.
- **Finger:** the left third or a swipe right goes back, the right side or a swipe left goes on. Page keys work too.
  Tap a mark to open it.
- **One thought, one note:** what is written close to a margin note belongs to it, however long the pause. A gap of
  about a line and a half starts another. **Join to the one above** (tap the note) makes one of two.
- **Which lines:** a node marks a note's first line and a bracket the lines it belongs to: those it stands beside, or
  only the first (Text and page, *A margin note belongs to*). Tap the note, or use its post-it, for one line more or less.
- **Post-it:** hold a finger on a line, or press the post-it button and touch a line. A canvas floats over the page,
  wired to its lines; drag it by its title. Folded, it is a chip one line high, so every line can have one. Touch the
  chip to open it. *Write more* moves a margin note onto a post-it. The page's eraser leaves chips alone.
- A note that starts with `?` is a question to Pawn. **ANSWER** appears under it after a later sync.
- **Listen** asks Pawn for a narration, or saves the one it has. A saved one plays offline.

## Security

| What | How |
|---|---|
| Vault key | Random, 256 bit. HKDF derives one key for the database and one for files |
| At rest | Sealed with Argon2id(passphrase) (64 MiB, 3 passes), then with a key that cannot leave the Android key store |
| Database | SQLCipher: articles, notes, search index, waiting edits, device token |
| Pictures, audio | Tink streaming AES-GCM, random names, the article's id bound in. Audio is decrypted in memory as it plays |
| PIN | 6 digits or more. Opens the vault only while the app is in memory; ten wrong ones (Settings: 3 to 20), a restart or a reboot need the passphrase |
| Fingerprint | Optional, instead of the PIN and with the same reach: only while the app is in memory. The vault key is sealed for a hardware key that only a matching finger releases. A finger added on the device ends it, and it has to be turned on again |
| Typed secrets | Hidden, with a button to show them. Leaving the app hides them again, because the panel keeps its last picture |
| Panel | A cover replaces the page when the app locks, pauses or is left alone: e-ink keeps its last picture without power |
| Network | Certificate pinned when the system does not know it, checked as usual otherwise. Plain http after a warning |
| Elsewhere | No backup, no screenshots, no content in logs or notifications, keyboards asked not to learn |

Limits, stated plainly:

- While the vault is open or locked with the PIN, its key is in memory. A rooted or compromised device is not covered.
- Every finger registered on the device opens the vault, not only yours.
- A forgotten passphrase cannot be recovered. Erase and sync again; notes that never reached Pawn are lost.
- On a device without a usable key store the passphrase alone protects the vault. Settings says so.
- Links open in the device's browser, outside the vault.

## The BOOX

Checked on a Note3 (Android 10, 1404 × 1872).

- **No Onyx SDK.** It is closed source and brings a tail of libraries. `page/Epd.kt` calls the firmware's own
  `android.onyx.ViewUpdateHelper` instead, as the SDK does underneath: a clean refresh every few pages, fast black and
  white while erasing, and **fast ink**. With fast ink the firmware draws the pen's line on the panel (pen state start,
  draw, pause, stop) while the app only collects the points and paints nothing; 0.9 s after the pen rests, or at once
  on a page turn, an underline or a lost window focus, the app takes over with its own drawing. Where the class is out
  of reach (Android 11+ blocks the way in) and on other brands, the panel's standard mode is used. Settings shows
  which (**Panel**: "BOOX, fast ink", "BOOX" or "standard").
- **The eraser** has no line for the firmware to draw. Ink vanishes as the eraser touches it, and only that spot is
  refreshed (`Marker.Sweep`); one go from pen down to pen up is one undo.
- **Post-its need no server support.** Their ink is sent like margin ink, with its canvas's width (480, wider than any
  margin): that is how they are told apart (`Ink.slip`). `page/Nib.kt` is the pen for both, page and post-it.
- **Trying the pen without a vault:** `./gradlew :reader:installDebug -Ppawn.bench=true` installs a second app
  (`com.pawnai.reader.bench`) with one invented page; start `com.pawnai.reader.PenBench`. Screenshots never show
  firmware ink: only the panel does.
- **Fingerprint.** The Note3 has a Sunwave sensor behind Android's own interface. Fingers are registered in the device's
  settings, which want a screen lock first; an app cannot do it. The PIN pad is always beside the sensor, and after three
  misses, or when the sensor is silent or fails, the app leaves it alone until the next lock (Android itself blocks it
  after five). `FingerSensor` draws nothing: the system's dialog is animated.
- **The Back key** goes to the BOOX home screen by default, the app never sees it: everything closes by a button too.
- **`requestUnbufferedDispatch` must not be used** for the pen: no event arrives after it and the app freezes.
- **Sleep silences narration.** The firmware sends a stop key, takes the audio focus and refuses wake locks. While
  audio plays the app keeps the device awake and only shows its cover. The power button stops it, and it resumes at
  the same place.
- Sync runs while the vault is open: on unlock, when the network returns, shortly after a mark, and every 15 minutes.
