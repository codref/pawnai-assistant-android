# The player

One queue for the phone, the portal and the laptop, kept by pawn-server, that also works with no server at
all.

## Parts

| Where | What |
|---|---|
| `player/` (JVM, tested without a phone) | `QueueRules` (what follows what, shuffle, repeat: the portal's rules), `Follower` (what this phone must do when the shared queue changes), `Crossfade`, `Equaliser`, `SleepTimer`, `SpectrumBands` |
| `app/.../playback/PlaybackHub` | The one door for screens, voice, widget and notification |
| `PlayerEngine` | The one ExoPlayer: a list of entries or one radio stream. Knows nothing of servers |
| `SharedQueue` | Follows the queue over server-sent events, sends edits, claims the sound, reports the position |
| `QueueStore` | The queue on disk: back at the same second after the app was killed |
| `MediaLinks` | Signed links by item id |
| `AudioStore`, `Downloads` | What was kept on purpose, and what was played lately up to a limit |
| `Crossfader`, `SoundFx` | Crossfade, equaliser and "level volume" |
| `PlaybackService` | The media session: notification, lock screen, headset keys |
| `ui/player/` | Home, library, search, lists, Now Playing, queue, devices |

## Rules worth knowing

- **Who plays.** One device holds the sound. Pressing play here claims it; another device claiming it pauses
  this one. The devices sheet moves it, or controls the other device from here.
- **Links never expire in the queue.** Entries are `pawn://item/{id}`. The signed link is asked for when the
  sound is needed, and again when it is refused.
- **Edits show at once** and are sent after. When the server has moved on meanwhile, its queue is read again
  and the edit applied to that.
- **Offline.** The queue goes on from what is on the phone. Back online, a phone that is playing gives its
  queue to the server; otherwise it takes the server's.
- **An older server** has no shared queue: the phone keeps its own (`QueueLink.ALONE`) and tries again every
  ten minutes.
- **Previous** goes back to the start after the first seconds of a track, and to the track before otherwise.
- **Crossfade** (0–12 s) is for music only. An album in its own order keeps its own joins, and spoken audio is
  heard to the end. The tail plays on a second, short-lived player; if anything is late the change is a plain
  one.
- **Talking over it** lowers the volume, then gives it back. A Bluetooth headset in call mode is waited for
  before sound starts again (`playWhenRouteFree`).
- **The spectrum** is drawn from the sound being played, only while it is on screen. It needs no permission.
- **Downloads** wait for Wi-Fi unless Settings → **Playback** says otherwise.

Progress is reported every 10 seconds and on pause, skip, stop and finish. What is heard offline is kept and
sent later.

The server's side is in pawnai `docs/LIBRARY.md`; the shapes of its answers are pinned by the contracts in
`skill-testkit/src/main/resources/contracts/voice/`.
