# Pawn Reader

The Pawn library on a 10" BOOX e-reader: an encrypted vault that works offline, read page by page, marked with the
pen. It also reads the EPUB and PDF files that are on the device, and what you mark in them goes to Pawn too. The server side (pairing, sync routes, what the marks feed) is in pawnai's `docs/READER.md`.

| Module | Kind | Content |
|---|---|---|
| `reader-core` | JVM | Article parsing, EPUB and PDF text, anchors, pagination, pen marks, keys, encrypted files, store and sync. All unit-tested |
| `reader` | Android | Screens (`ui/`), paper design (`ui/paper/`), page and pen (`page/`), files of the device (`library/`), vault on the device (`vault/`), narration (`audio/`) |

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
- **Getting around:** touch the page number at the bottom. A panel opens over the lower part of the page, and the page
  above follows every move. Drag along the ruler (chapters are notched above it, your marks are the triangles below), step
  by chapter or by mark, touch a cell for a page of the open chapter, or type a page number. However many
  places you try, **To 91** at the bottom left leads back to the page you came from (in an article, **Back to 4** in the panel).
- **Only the page:** the button at the end of the black bar puts away the bar, the page controls and the device's status
  bar. A thin line with the page number stays, and the page holds four or five more lines. Touch the middle of the page
  and the controls lie over it until you turn the page, pick a tool or touch the middle again; the same button, now
  *Full view*, brings them back for good. Touch the thin line for the navigation panel. A tool that is on and the way
  back show at its left end: touch them to end the one or take the other. Each book and article keeps its own view.
- **One thought, one note:** what is written close to a margin note belongs to it, however long the pause. A gap of
  about a line and a half starts another. **Join to the one above** (tap the note) makes one of two.
- **Which lines:** a node marks a note's first line and a bracket the lines it belongs to: those it stands beside, or
  only the first (Text and page, *A margin note belongs to*). Tap the note, or use its post-it, for one line more or less.
- **Post-it:** hold a finger on a line, or press the post-it button and touch a line. A canvas floats over the page,
  wired to its lines; drag it by its title. Folded, it is a chip one line high, so every line can have one. Touch the
  chip to open it. *Write more* moves a margin note onto a post-it. The page's eraser leaves chips alone.
- A note that starts with `?` is a question to Pawn. **ANSWER** appears under it after a later sync.
- **The checkbox** on a row says whether the article is on this device. Untick it and its text, pictures and narration
  go, but it stays on the list with its marks; syncing leaves it alone until you tick it or open it.
- **Removing:** the bin on an article's row takes it off this reader: text, pictures and narration go, and syncing does
  not bring them back. Pawn keeps the article and your marks. The shelf **Removed**, there once something is on it,
  brings it back. Erasing the vault forgets what was removed: the next sync fetches everything.
- **Sort** orders the shelves: newest, last read, read first or unread first. An article counts as read by its status,
  or by how far you got.
- **Listen** asks Pawn for a narration, or saves the one it has. A saved one plays offline.

## Books on this device

Three tabs: **Home** is the last thing you read and what happened lately, from both sides. **Pawn** is the library as
above. **Device** is every EPUB and PDF on the reader, by recent, marked, format or folder.

- **Finding files** needs the storage permission, asked when *Device* is first opened. The scan looks at names, sizes
  and dates; a file is only opened when you open it. Titles, authors, covers and how far you got come from the BOOX
  library's own list where it has them, read only. MOBI, AZW3, CHM and protected (DRM) files cannot be read.
- **Your place** comes along. A book begun in BOOX's own reader opens at the page you left there, and again whenever
  you read on there later; the place you had here is then the way back at the bottom. Nothing is written to BOOX, so its
  reader does not follow this one. Page numbers are BOOX's own: they stay the same in every text size.
- **Linking.** Reading tells Pawn nothing. The first mark links the book, and a line on the screen says so: title,
  contents, marks and text go to Pawn, a chapter at a time, when the reader syncs. The file itself and its
  folder stay here; a file without a title of its own is called by its file name in Pawn too. The link button on the bar shows the state.
- **Keep out of Pawn** (link button) stops that for one book: nothing more is sent, marks stay on the reader. What
  Pawn already has stays there until you delete it in the library.
- **Discuss** (link button, or on a mark) opens a chat in Pawn's portal about the chapter, the book or the mark; with
  no network it waits for the next sync. A `?` note is answered in the margin, as on articles.
- **PDF:** the printed page, with its borders cropped, or its text reflowed (**Text view** button). A line underlined in one
  shows in the other. Handwriting stays where it was written; in the other view it is a folded chip. A scan has no
  text: handwriting works, word highlights and the text view do not.
- **A moved or copied file** is still the same book with the same marks: its content names it. A changed file is another.
- A book deleted in Pawn is unlinked here and keeps its marks.

## Security

| What | How |
|---|---|
| Vault key | Random, 256 bit. HKDF derives one key for the database and one for files |
| At rest | Sealed with Argon2id(passphrase) (64 MiB, 3 passes), then with a key that cannot leave the Android key store |
| Database | SQLCipher: articles, notes, search index, waiting edits, device token |
| Files of the device | **Not encrypted by the vault.** Any app with the storage permission can read them, as before. Their list, your place, covers and marks are in the vault |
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
- While a book is open, its pages come straight from the unprotected file. Move confidential documents to Pawn instead.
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
- **Looking at the list without your own vault:** with `-Ppawn.bench=true -Ppawn.screenshots=true`, start
  `com.pawnai.reader.VaultBench`. It fills the bench app's own vault with invented articles.
- **Fingerprint.** The Note3 has a Sunwave sensor behind Android's own interface. Fingers are registered in the device's
  settings, which want a screen lock first; an app cannot do it. The PIN pad is always beside the sensor, and after three
  misses, or when the sensor is silent or fails, the app leaves it alone until the next lock (Android itself blocks it
  after five). `FingerSensor` draws nothing: the system's dialog is animated.
- **Around the page:** `ReadingFrame` holds both views for books and articles. The page's height decides how the text is
  set, so the controls shown for a moment lie over it, and the line and the controls keep their height while a document
  opens. The view is a row in the vault's `meta` table (`reduced:<id>`) and never syncs.
- **The BOOX library** answers at `content://com.onyx.content.database.ContentProvider/Metadata` (`library/Shelves.kt`).
  An ordinary app may read it; where it is missing, titles are file names until a book is opened. Nothing is written to it.
- **BOOX's page numbers.** For an EPUB, BOOX counts the bytes of the documents in the spine, 85 more for each of them, and
  calls every 828 a page (`Epub.PAGE`). Found by comparing its bookmarks, a quote and a position each, with their
  files. `Epub.scale` ties the letters of a document to its bytes. `--ez time true --ez pages true` compares again: a
  quote may be up to a page, about 600 letters, from where its page starts.
- **Books, measured on the Note3** with 650 files: scan 0.3 s, BOOX's list 0.1 s. First opening of an EPUB 0.3 to 2.4 s
  (162 MB with 284 chapters: 17 s), later ones under 0.1 s. PDF page 0.1 s, the next one ready before you turn.
  A 491 MB scan needs about 5 s for a page.
- **PDF engine:** `io.legere:pdfiumandroid` (Apache 2.0, with PDFium under BSD). Android's own renderer has no text on
  Android 10. It is not thread safe: `library/OpenBook.kt` gives each book one thread.
- **Trying it with invented books:** as below, start `com.pawnai.reader.BookBench`. `--ez real true` lists the device's own
  files in the bench app's vault, `--ez time true` measures them (log tag `BookBench`; sizes and times, no names).
- **The Back key** goes to the BOOX home screen by default, the app never sees it: everything closes by a button too.
- **`requestUnbufferedDispatch` must not be used** for the pen: no event arrives after it and the app freezes.
- **Sleep silences narration.** The firmware sends a stop key, takes the audio focus and refuses wake locks. While
  audio plays the app keeps the device awake and only shows its cover. The power button stops it, and it resumes at
  the same place.
- Sync runs while the vault is open: on unlock, when the network returns, shortly after a mark, and every 15 minutes.
