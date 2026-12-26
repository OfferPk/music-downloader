# Music Downloader

A personal Android app: paste a YouTube link, download the song in the
best available audio quality, keep it in your own gallery — and let the
music play by itself while you drive. No server, no account, no paid
subscription, no ads. Your music lives on your phone and plays fully
offline.

> **Ad-free, no paid tier — by design.** This app was built because the
> reference app started showing ads. There is no ad SDK in it, no premium
> upsell, no "remove ads" prompt, and monetisation is out of scope.

## Install (Android)

Open the download page on your phone and tap **Download**:

**https://offerpk.github.io/music-downloader/**

(or the release asset directly:
https://github.com/OfferPk/music-downloader/releases/download/latest/music-downloader-debug.apk)

1. Tap **Download** — the APK file downloads.
2. When asked, allow **Install unknown apps** for your browser.
3. Open the downloaded APK and tap **Install**.
4. The app icon appears on your home screen — open it like any other app.
   It is a real installed app, not a browser page.

The APK is the debug build for now. All debug builds share one
signature (the debug keystore committed in this repo — see
"In-app updates" below), so a new version installs over the old one.
It updates whenever the `main` branch is pushed — the "latest" release
always holds the newest build.

## What's new in v3.70

- **Exact landing everywhere (NAV)** — AI-home and Tools &
  Studio doors now land on the exact place, not just the tab:
  Gemini settings scrolls the AI settings card into view on
  the Download tab; AI Downloads opens the Library All filter
  in your current section (Songs / Naat / Qawwali never mix)
  with the AI section scrolled into view; Default 100 opens
  Songs + the Default 100 segment from both AI home and
  Tools; Podcast Urdu sets the Urdu language and scrolls to
  the language card without auto-playing anything. AI home
  Back returns to the Tools hub, every overlay screen honours
  system Back, and the AI-home card scrolls with a fuller
  status (Wi-Fi-only and the last pick's reason). When daily
  AI is off or no Gemini key is saved, the main AI button
  leads to setup instead of a dead end. Tools search now
  matches each row's title/subtitle plus key / chabi / چابی /
  daily5 / settings, the AI row shows live status, and a
  no-match search offers clear + suggestion chips. Release
  safety: the what's-new notes marker is required and must
  match the version, and publishing now waits for the
  update-save proof. Same signing identity (installs over
  the old app), same database and library — nothing is
  deleted, and download/updater/library internals are
  untouched.

## What's new in v3.35

- **Smaller update, same app** — the bundled aria2c downloader
  was never started (downloads have always used yt-dlp's own
  engine), yet it cost about 9.4 MiB of the universal APK and
  about 5 MiB of each split. It is no longer packaged, so every
  update download is that much smaller. Nothing else changes:
  same signing identity (installs over the old app), same
  database, library, playlists, bookmarks and categories —
  nothing is deleted. Safety is proven in CI on an ARM
  emulator before merge: v3.34 is installed, a dummy
  library/playlist/bookmark is seeded across
  Songs/Naat/Qawwali, this build is installed over it, every
  row and audio file is verified unchanged, and a real yt-dlp
  download with ffmpeg conversion runs with aria2c absent.

## What's new in v3.34

- **Playback / category-queue regression batch** — car voice
  search now understands "play songs" / "gaane chalao" /
  "گانے چلاؤ" and lists recent Songs, exactly like "play
  naat"; a title spoken after the generic word still searches
  every section. End-of-track sleep now stops on a repeat-one
  / N-times wrap and when the queue ends on the same track
  (both were invisible to the old song-id check), adopts the
  first track when armed with nothing playing, and never
  pauses a preview/podcast started meanwhile. The repeat
  counter sanitizes unknown fallback modes and only badges
  "Completed plays" when the final counted play really ended.
  Section queues keep duplicate copies of the start song, an
  external (car) queue is scoped by the requested list even
  when earlier items dropped out, and queue-history rows count
  only tracks whose files can still play. No database,
  signing or library change; Songs/Naat/Qawwali isolation is
  unchanged and nothing is deleted.

## What's new in v3.33

- **Audio focus ducking choice (Gemini P6)** — when another
  app needs the sound for a moment (navigation prompt,
  voice note), the music now follows your choice in the
  equalizer screen: lower to 20% and come back (the
  default, the behaviour the app always had), or pause and
  resume by itself. A phone call always pauses and resumes
  after, in both modes. The choice travels in backups.
- **One-time battery guide** — shown exactly once, only
  while the phone battery-restricts the app, with a button
  to Android's own battery settings (no new permission).
  Dismissing it ends it forever; a permanent Battery card
  on the Download tab shows the live restricted /
  unrestricted status and opens the same setting.
- **WhatsApp clip share** — the trimmer can now send the
  trimmed clip straight to WhatsApp (system chooser
  fallback when WhatsApp is absent). The clip is a new
  file; the original track, library and categories are
  never touched. Tools hub gained doors to all three.
  No database, signing or library change.

## What's new in v3.32

- **Tools & Studio hub + Settings search (Gemini P5)** — one
  searchable door to every tool and setting, grouped Studio /
  Tools / Settings, opened from the Download and Library tabs.
  Search matches English, Roman Urdu and Urdu script (same
  normalization as library search), so "wifi", "وائی فائی" and
  "data budget" all find their setting. Zero deletion: no
  card, button or screen moved or was removed — each hub row
  only opens the existing screen, and routing never starts,
  stops or switches playback, so Songs / Naat / Qawwali stay
  isolated. No database, signing or library change.

## What's new in v3.31

- **Anti-block update engine + retry (YouTube / TikTok /
  Facebook)** — a bot-check, 403, 429 or network blip no
  longer fails the download on the first answer. YouTube
  pauses with bounded backoff between player clients
  (honouring a server Retry-After, capped), TikTok and
  Facebook retry transient failures the same way instead
  of exactly one attempt, yt-dlp's own internal retries
  now sleep exponentially (`--retry-sleep`) instead of
  firing instantly, and when every client is blocked and
  yt-dlp is not fresh, the downloader updates itself once
  and the download retries on the fresh extractor.
  Repeated update failures back off 1h → 2h → 4h instead
  of spending data every hour. Login/private/age/storage
  failures still stop at once with their real reason —
  retrying those only wastes data. Search and preview
  also try the next player client on a bot-check/403
  instead of giving up.
- **Optional login cookies** — if a platform asks for
  login, you may import your own Netscape `cookies.txt`
  exported from your browser (Download tab, under the
  downloader card). It is stored app-private in
  `noBackupFilesDir` (never in cloud backup, backup
  export, diagnostics or logs), shown only as active
  counts per platform, handed to yt-dlp only for that
  platform's own URLs, and deletable in one tap. Error
  details and diagnostics scrub cookie headers, session
  assignments, Netscape lines and the `--cookies` path.
  With nothing imported, everything works as before.

Signing, the database schema, library data and the Songs /
Naat / Qawwali separation are untouched.

## What's new in v3.21

- **Update download resumes instead of dying at 56%** —
  the in-app update no longer goes through
  DownloadManager to a fixed external-storage name (a
  leftover partial, an unavailable external folder or a
  full disk all surfaced as one opaque "Could not save
  update file", and the fetched megabytes were thrown
  away). It now downloads into internal storage as a
  .part file, resumes with an HTTP Range request after
  any drop or app kill, retries transient failures with
  backoff while keeping its bytes, checks free space
  before starting (and says exactly how much is needed
  vs free), names storage failures as storage, and is
  renamed and checksum-verified only when complete.
- **Song download names its real cause** — a full or
  unwritable disk is no longer reported as a generic
  "could not finish" (and no longer retried against
  every player client); free space is checked before a
  song download starts, the music folder falls back to
  internal storage when external storage is unavailable,
  and if conversion/embedding is what fails, a final
  attempt saves the exact stream preview plays, without
  conversion, instead of failing.

Signing, the database schema, library data and the Songs /
Naat / Qawwali separation are untouched.

## What's new in v3.20

- **Save the queue as a playlist** — the Up Next list gains
  a Save as playlist button: the playing song plus
  everything still coming, in queue order, goes into a new
  playlist (name it in the dialog) or one you already have.
  Songs already played are not saved, repeats inside the
  queue are kept once, songs already in the chosen playlist
  are skipped with an honest added/skipped count, and
  nothing is moved or deleted.
- **10-second skip** — back/forward buttons beside the seek
  bar jump ten seconds inside the track, clamped at both
  ends, with screen-reader labels.

Signing, the database schema, library data and the Songs /
Naat / Qawwali separation are untouched.

## What's new in v3.19

- **Favourite from the notification and the car** — while a
  library song plays, the media notification and Android
  Auto now-playing screen carry a heart button: outline to
  add the song to Favourites, filled when it already is one,
  tap again to remove. The face follows the stored flag, so
  toggling in the app updates it at once, and the button
  carries its song id so a stale tap after a track change
  can never toggle the wrong song. Podcasts keep their Stop
  button and preview streams get no heart (no library row to
  write to). Playback, queue order and the Songs / Naat /
  Qawwali separation are untouched, as are signing, the
  database schema and library data.

## What's new in v3.18

- **Artist / album / genre browsing** — the Library gains a
  Browse tab grouping the open section's songs by artist,
  album or genre, with song count, total time and favourite
  count per group. Spelling variants that normalise alike
  (case, airaab, Arabic/Urdu letter forms) merge into one
  group under their most common spelling; songs with no
  album/genre sit in an honest Unknown group (with a hint
  that metadata editing fills it in), never guessed. The
  search box narrows group names and then songs inside a
  group, groups open to their own song list with the usual
  sort, Play All, selection and row actions, and switching
  section closes the group — a browse queue can never mix
  Songs with Naat or Qawwali. Signing, database schema and
  library data are untouched.

## What's new in v3.17

- **Urdu-script library search** — library search used to be a
  plain substring, so a title stored with Arabic letter forms
  (ي/ك/ه), airaab, tatweel, a ZWNJ compound or Latin digits
  could not be found by typing it the Urdu way (ی/ک/ہ, no
  airaab, Urdu digits ۲۰۲۴), and a multi-word query had to
  appear verbatim in one field. Search now folds both sides
  to one comparable form (`LibrarySearchText`) and matches
  every query word across title, artist, album, genre and
  release year in any order, including joined typing.
  Stored titles and metadata are never rewritten; Songs /
  Naat / Qawwali stay in their own sections, and signing,
  database schema and library data are untouched.

## What's new in v3.16

- **Truthful share-to-download result** — sharing a link to
  the app used to toast "Download started" before the engine
  was even ready, and said the same when the link was actually
  held for Wi-Fi Only, the mobile-data budget or the download
  schedule, saved behind another held link, already queued,
  still being checked against the library for a duplicate,
  paused without being saved (shared-audio budget pause — the
  link was silently lost), or not started at all. Every engine
  entry point now returns a `ShareDownloadOutcome` and the
  share UI toasts exactly that, in English and Urdu. The
  download queue also refuses a second identical owner+URL job
  (re-share/double-tap), and the share sheet's Download button
  disables after the first tap while the engine warms up.
  Signing, database schema and library data are untouched;
  Songs/Naat/Qawwali routing is unchanged.

## What's new in v3.15

- **Podcast fixes** — an audit of the podcast queue,
  subscriptions and saved state found real faults, now fixed:
  the resume-point throttle remembered only a position number
  shared across episodes, so switching episodes near the same
  timestamp saved nothing and the resume point stayed stale
  (now per episode); cancelling an episode and quickly
  re-queueing it let the old attempt's late done/error land on
  the new attempt (now a generation gate, and the planner only
  lets a downloading episode land as downloaded/failed); a
  first subscription check that found an empty channel set the
  checked time with no baseline, so the next check flooded the
  list/auto-download with the back catalogue as "new" (now it
  seeds the baseline); played cleanup reported every candidate
  as deleted even when a delete failed (now the honest count);
  manual + background subscription checks could race and run
  twice (now an atomic guard); and corrupt saved state could
  stick an episode as DOWNLOADED with no safe file name —
  unplayable and undeletable — or duplicate rows/subscriptions
  (now decoded state is sanitised and de-duplicated, deleting
  nothing). Signing, database schema and library data are
  untouched; podcast files are still deleted only after
  explicit confirmation.

## What's new in v3.14

- **Separate Naat/Qawwali suggestions in Search & Discover** —
  Discover used to mix the three isolated libraries into one
  set of sections: top artists and favourites were picked
  across Songs + Naat + Qawwali together, every artist was
  searched as "<artist> songs" (a naat khawan's section offered
  songs), and the single trending row could carry a naat among
  the songs. Now every section belongs to one category: the top
  artist and newest favourite are picked inside each category
  the library actually has and searched with its own word
  ("<artist> naat" / "<artist> qawwali"), trending is one row
  per category (Songs always; Naat/Qawwali when the library
  holds any), and every suggested item must classify into its
  section's category before it is shown. Downloading from a
  Discover or Search row now carries that row's category
  explicitly, so a Naat suggestion can never land in Songs on
  a re-guess, and a recent Naat/Qawwali search on the Search
  tab is labelled and re-runs with its category filter on.
  Signing, database schema and existing library data are
  untouched; no audio is deleted.

## What's new in v3.13

- **Facebook audio-only + quality choice** — the Facebook
  tab used to download only the video, always at the best
  quality: a whole mp4 when the user wanted just the song
  from a naat/qawwali reel, and the biggest file when
  mobile data was tight. Now the tab offers Video or Audio
  only (MP3), and for video Best / 720p / 480p. H.264 mp4
  is still preferred at every cap so the file plays on
  every phone; the cap limits height only, and the last
  fallback still downloads a video that exists in one tall
  format instead of failing. Audio-only extracts the best
  audio to MP3 at Facebook's own ~128 kbps (no upconverted
  quality is claimed), embeds name and cover, and adds the
  song to the main library in its Songs, Naat or Qawwali
  section with the same rules as a TikTok song (v3.12):
  explicit choice first, an existing row's section kept on
  re-download, favourite/playlists/bookmarks preserved by
  the merge, stale wrong-section copies moved to
  MovedDuplicates, never deleted. The library identity is
  namespaced ("fb-<id>") so a Facebook song can never merge
  into a TikTok/YouTube row sharing the digits. The choice
  is remembered and also applies to shares, batch items
  and held/queued retries, which carry no choice of their
  own. Signing, database schema and existing library data
  are untouched.

## What's new in v3.12

- **TikTok songs join the main library** — a TikTok download
  used to live only as a file in the TikTok folder: no library
  row, so no favourite, playlist, bookmarks, lyrics, resume
  point, play count or Android Auto, and the main Library
  never showed it. Now every TikTok download also gets a
  library row in its Songs, Naat or Qawwali section (explicit
  share-sheet choice first, else an existing row's
  Naat/Qawwali section is kept on re-download, else the
  title/uploader classifier decides), with the private file
  kept in that section folder and the public copy published
  there too. Re-downloading merges into the existing row, so
  favourite, playlists, bookmarks and stats survive exactly
  (the v2.94 protection). Songs downloaded before v3.12 are
  backfilled once from the TikTok folder — section from
  their subfolder or title, dated by the file's own modified
  time — and a song the library already knows, live or in
  trash, is never duplicated or resurrected. Deleting from
  the TikTok list now moves the song to the 30-day trash
  like a Library delete; permanent deletion stays in trash
  behind its own confirmation. Quality stays honest: 128k
  MP3, TikTok's own audio. Signing, database schema and
  existing library data are untouched.

## What's new in v3.11

- **Public folder file names carry the title** — a YouTube
  download used to land in Music/MusicDownloader/<section> as
  "<videoId>.mp3", so folder browsers, car USB sticks and other
  players showed a library of random ids. New downloads are
  now published as "<Title> [<videoId>].mp3" (extension kept):
  the recognisable title, with the id in brackets so the file
  still identifies its download exactly for relink (v3.10),
  stale wrong-section copy relocation (v2.99, which now also
  matches the bracket form) and byte-identical duplicate
  cleanup (which checks both the titled and legacy names, so a
  re-download replaces its own old-named copy only when proven
  identical). Titles are made file-safe (illegal/control
  characters out, no leading/trailing dots, Urdu script kept)
  and capped by UTF-8 bytes with the bracket id always kept
  whole, so same-title songs never collide. The app-private
  file keeps its deterministic "<videoId>" name — download,
  resume and cleanup are unchanged — and TikTok/Facebook public
  names already carried their title and are unchanged.
  Existing public files are renamed only through Library
  Health: a read-only plan of files in their own section
  folder whose name still carries this song's id, the exact
  list, explicit confirmation, then one MediaStore rename at a
  time (owner/pending/section re-checked live, never
  overwriting a taken name) with the library row updated only
  after the renamed file is verified. A hand-renamed file, a
  private file and a wrong-section file are never renamed, and
  nothing moves between sections or is deleted. Signing,
  database schema and library data are untouched.

## What's new in v3.10

- **Relink missing songs, orphan file review** — a song whose
  audio file was moved or renamed outside the app used to stay
  "missing" forever: the row, favourite, playlists, bookmarks
  and lyrics all survived, but nothing could point the row at
  the file again, and audio files sitting in the app's folders
  with no library row were invisible. Library Health now has a
  Relink scan (read-only until confirmed) over the app's own
  private and public MusicDownloader folders — MovedDuplicates
  and the trash folder are deliberately not scanned. A missing
  song is paired with an orphan file only on an exact id in the
  file name (legacy "<videoId>.mp3", MediaStore's "(1)" rename,
  or the titled "[videoId]" form) or on a title that is unique
  among the section's missing songs and candidate files;
  ambiguous titles pair nothing rather than guessing a
  recording. Section isolation is hard: a Naat-folder file
  never relinks a Songs row, and a neutral root-folder file may
  relink any section but a same-section copy wins. Applying is
  behind a confirmation dialog naming the exact songs, is
  re-checked against a fresh scan and the fresh row, and
  changes only the stored path — no file is moved, renamed or
  deleted, and every field and link of the row survives.
  Unpaired orphan files are listed with section and size;
  section-folder orphans can be ticked and, after confirmation,
  added as new songs in their folder's section (never a
  guessed section), while root-folder orphans and spare copies
  of present songs are shown but never imported. Signing,
  database schema and library data are untouched.

## What's new in v3.09

- **30-day trash, explicit confirmation, no silent delete** —
  deleting a library song used to remove the row and the audio
  file at once, so one mistaken tap (or a regretted duplicate
  merge) was unrecoverable. Delete now moves the song to a
  30-day trash in Library Health: the row keeps every field and
  its playlist/bookmark/lyrics links, the audio file moves to
  the app-private trash folder, and restore puts both back
  exactly (a reference-imported original is never moved; if a
  re-downloaded copy took the original spot, the restored song
  keeps its trash-folder file instead of overwriting). Trashed
  songs are invisible to library, playlists, favourites,
  playback, car, backup and duplicate scans. Permanent deletion
  exists only in trash, behind explicit confirmation for the
  exact song/list shown (one song, the expired ones, or empty
  trash with count and size). The 30 days are a retention
  promise, never a timer: expired songs stay in trash, labelled,
  until the user confirms — no worker, launch sweep or age check
  deletes anything. Duplicate-merge extras and storage-analyzer
  selections also go to trash now, with honest wording that
  phone space frees only after permanent deletion. Database
  v17 is two nullable additive columns; signing and library
  data are untouched.

## What's new in v3.08

- **Backup restore preview, size and undo; missing settings
  audit** — picking a backup file used to import it at once
  (plain backups with no confirmation at all), so the user never
  saw the file's size, age, or how many songs, playlists and
  settings it held, could not back out after picking the wrong
  file, and had no undo. Now every restore (plain or
  password-unlocked) first shows a preview computed with the
  same merge policies as the import — file size, backup date,
  songs on this phone vs missing, favourites, categories,
  lyrics, bookmarks, playlists/links and settings that will
  change — and imports only after explicit confirmation; cancel
  changes nothing. Each restore records a guarded undo journal
  (persisted across restarts): undo puts back only what that
  restore changed and only while it still holds the restored
  value, so later user changes are never stomped, no audio is
  deleted, and a created playlist is removed only while it
  holds nothing beyond the restore's links. The audit also
  found whole settings groups missing from backups — download
  scheduler, theme, automatic EQ presets, crossfade/transition,
  loudness, shuffle/smart-shuffle/repeat, discover Wi-Fi-only,
  lyrics alternate language/visibility, auto-backup
  frequency/keep, saved searches, smart playlist rules and
  listening goals — all now travel in the backup, validated on
  import; device/session state (folder URIs, pending downloads,
  playback session, usage ledger, recent searches, listening
  history) stays on the phone by design.

## What's new in v3.07

- **Search, download and podcast waits are bounded** — no
  yt-dlp request set a socket timeout and no metadata call
  had a hard cap, so a connection that stalls without
  dropping (weak signal, captive portal, a server that
  accepts then goes quiet) hung the search spinner, the
  preview/podcast resolve, or the single download slot
  effectively forever, with yt-dlp's retry defaults
  multiplying the stall and the queue behind it never
  moving. Now every request carries a socket-inactivity
  timeout (20s metadata, 30s download) with bounded
  extractor/download/fragment retries, applied at the
  shared choke points so song, podcast episode, Facebook
  and TikTok downloads are all covered; metadata calls
  (search, subscription listing, stats batches, stream
  resolve, info fetch, playlist listing) also get a hard
  wall-clock cap and fail with plain timed-out wording
  instead of spinning. Downloads get no total cap: a
  slow-but-moving file may take as long as it flows, and
  a stalled one fails so --continue can resume it.

## What's new in v3.06

- **A failed downloader self-update no longer locks you out
  for 24 hours, and there is finally a manual button** — the
  yt-dlp self-check stamped "last checked" before the update
  even ran and swallowed every failure, so one attempt that
  failed (no internet at app start, a hiccup, the process
  killed) silently blocked every retry for a full day, with
  no button anywhere to force one — exactly when a stale
  yt-dlp makes downloads fail after a YouTube player change.
  Now only a completed update stamps the 24-hour clock; a
  failure stamps a one-hour backoff so an offline phone does
  not retry on every open, then the next launch retries by
  itself. The Download screen shows the downloader version,
  its update state (updating / complete / failed), and an
  "Update downloader now" button that ignores both clocks
  (disabled only while an update or a download is running).
  Clock-skew timestamps count as due instead of locking
  updates out past the interval.

## What's new in v3.05

- **Stale published version can no longer hide an update** —
  the update check used to trust version.json whenever it
  parsed, and only fell back to the GitHub releases API when
  it did not. A stale but valid published version (Pages
  serving yesterday's file after today's release) therefore
  reported "up to date" and hid the new release; a
  stale-but-newer version.json was worse, because its
  checksum no longer matched the rolling APK asset and the
  download failed verification. Both sources are now
  consulted on every check (the auto check runs at most
  once per 6 hours), the newest published version wins, a
  tie prefers the releases API's own asset digest, and
  "up to date" is reported only when every source that
  answered agrees nothing newer exists. Checksum/size
  verification and the pinned APK URL are unchanged.

## What's new in v3.04

- **MovedDuplicates review cleanup** — since v2.99 a stale
  wrong-section copy is moved into a MovedDuplicates folder
  instead of being deleted, so Songs/Naat/Qawwali folders
  never mix and no audio is lost without permission. Those
  copies were invisible and piled up. Library Health now
  lists them (app-private and public Music/Movies folders,
  with size and place), nothing is ticked by default, and
  only ticked copies delete — after an explicit confirmation
  dialog naming the count, total size and files. A copy the
  library itself points at is shown as kept and can never be
  ticked or deleted here, and every copy is re-checked
  against a fresh scan and the library paths at delete time,
  so a stale list cannot remove a file that came back into
  use. No schema change, no migration, library rows and
  section separation untouched.

## What's new in v3.03

- **Database migrations actually run in tests** — until now the
  migration tests only asserted version numbers, so a typo in any
  migration's SQL would first surface on the phone as a library
  that will not open after an update. The tests now build a real
  v1 database in in-memory SQLite (test-only JDBC dependency,
  nothing ships in the APK), seed it with songs, a favourite, a
  playlist, lyrics and bookmarks, and run the exact production
  chain step by step to v16, proving rows, playlist order, lyrics,
  offsets and every backfill survive, the final schema matches the
  entities, and cascades remove only dependent rows. The chain
  itself is now one `ALL_MIGRATIONS` list shared by the database
  builder and the tests, so a step can never be registered in the
  app but missing from the tests. No schema change, no new
  migration, library and audio untouched.

## What's new in v3.02

- **Android Auto shows only tracks whose file is really there** —
  a library row whose audio was deleted outside the app (or zeroed,
  or left behind by cleared storage) used to appear in every car
  list, voice-search result and track count, and tapping it in the
  car only produced a playback error. Car browse (section All /
  Recent / Favourites, custom libraries), search, counts, external
  queue/add requests and the car/Bluetooth resume fallback now
  filter missing files out first — before Recent limits and search
  ranking, so a missing newest track eats no slot. If the exact
  track a head unit asked to start is gone, the next surviving
  track starts instead. Nothing is deleted: the row stays in the
  library for the phone UI to mark, and the track returns to the
  car by itself when its file does. Reference (content://) imports
  still count as present, exactly as on the phone.

## What's new in v3.01

- **Corrupt queued file no longer auto-starts playback** — the
  player error handler unconditionally skipped to the next
  track and called play, so a restored queue that had loaded
  paused on purpose started playing by itself when its first
  file was corrupt. A skip now keeps the queue's state
  (playing stays playing, paused lands paused on the next
  track), the final corrupt track stops paused instead of
  retrying itself, the skip cap is the queue size instead of
  a fixed 3 (every item tried at most once per error streak:
  a good track after many corrupt ones is reached, an
  all-corrupt repeat-all queue terminates), and a new queue
  resets the error streak so a bad queue cannot spend the
  next queue's skips. Pure policy with unit tests.

## What's new in v3.00

- **Share File (WhatsApp) fixed** — a published library song's
  stored path is the public `Music/MusicDownloader/<category>/`
  copy, but `file_paths.xml` had no FileProvider root covering
  it, so `getUriForFile` threw and Share File crashed for
  essentially every downloaded song. The provider now carries
  that root plus `Movies/MusicDownloader/` and the
  pre-Android-10 `Imported/` folder, each scoped to this app's
  own folders only. Imported songs stored as a `content://`
  uri (which silently shared nothing) now share as-is, the
  real audio mime type is sent instead of bare `audio/*`, the
  read grant also rides in ClipData so it survives the
  chooser, and a missing/unopenable file shows a plain message
  instead of silence or a crash. Facebook/TikTok play and the
  playlist M3U share got the same guard. Pure share decisions
  with unit tests.

## What's new in v2.99

- **Stale wrong-category copies moved, never deleted** — a
  re-download into the correct category used to leave the
  earlier copy in the wrong category folder: a Naat first
  downloaded as Songs kept a copy in
  Music/MusicDownloader/Songs even after the library row
  pointed at the new Naat copy, so car USB and folder
  browsers still mixed it into Songs. Now, after a successful
  download, a proven same-download copy (deterministic id in
  the file name, app-owned MediaStore row) in another
  category folder — private or published, YouTube, Facebook
  and TikTok — is moved with its bytes preserved and never
  overwritten into a separate `MovedDuplicates` folder that
  is none of the Songs/Naat/Qawwali sections. No audio is
  deleted and the copy the library points at is never
  touched. Pure guard logic with unit tests.

## What's new in v2.98

- **Cancel/reset race safety** — three shared-state races fixed.
  (1) Cancel All ran the extra active downloads' cancel
  callbacks inside the queue lock: one throwing callback would
  have aborted it with the queue already cleared, dropping
  queued jobs and never cancelling the rest. All callbacks now
  run outside the lock, each isolated. (2) Dismissing a
  Done/Error/held dialog reset the engine with a
  check-then-write that could overwrite a brand-new download's
  state with Idle — read by the queue as that download being
  cancelled while yt-dlp ran orphaned. Reset now clears only
  the exact state observed, atomically, and never a running
  download. (3) Facebook/TikTok start yt-dlp from a background
  callback and stored the job afterwards; a cancel in between
  found no job and the download ran on past its cancellation.
  Job registration and cancel now share one gate lock, so a
  refused job is cancelled by its starter. Pure guard logic
  with unit tests.

## What's new in v2.97

- **Wi-Fi Only on every source** — the Wi-Fi Only gate used to
  apply only to YouTube: Facebook, TikTok, Instagram and generic
  web links spent mobile data even with it on. All of them now
  hold exactly like YouTube (no data spent, auto-start when
  unmetered Wi-Fi arrives, Download Now Anyway override,
  overflow links saved, category kept, restore after process
  death routes Instagram/web links back to the shared-audio
  path). Facebook/TikTok screens gained the same Wi-Fi waiting
  dialog. One pure `WifiOnlyGate` decision shared by all
  engines, with unit tests.

## What's new in v2.96

- **Download queue safety** — three queue flaws fixed. (1) An idle
  worker leaving the queue no longer drops the foreground-service
  protection while another download is still running (or a job is
  waiting out auto-retry backoff), so Android cannot kill the
  running download when the app is left. (2) A second download
  from the same source no longer looks instantly complete: the
  queue ignores the previous task's leftover Done/Error/Idle on
  the shared engine state until the new task shows its own
  progress, and YouTube/shared-audio starts now set FetchingInfo
  synchronously like Facebook/TikTok already did. (3) Cancelling
  a still-queued job no longer marks the running download
  cancelled: queued removal is owner-scoped and only resets the
  engine state when no other job of that engine is active or
  queued.

## What's new in v2.95

- **Queue and held-link protection** — a link arriving while its
  engine already held one job for Wi-Fi / data-saver budget /
  scheduler (or was busy downloading) used to be silently dropped;
  overflow links are now saved and drain through the engine when
  the gates open, or restore on next launch. Failed downloads
  persist across process death and stay retryable from the queue
  screen after a restart. Auto-retry backoff jobs stay visible
  and persisted (and cancellable) instead of vanishing during
  the wait. Pending/held/failed link records are written with
  commit() so a process death right after enqueue cannot lose
  them, and pending dedupe never drops an explicit
  Songs/Naat/Qawwali choice.

## What's new in v2.94

- **Re-download protection** — downloading a song already in the
  library used to save it with an INSERT-OR-REPLACE, whose cascade
  delete silently removed the song from every playlist and erased
  its bookmarks/chapters/notes, and reset play count, favourite
  time, custom cover and edited metadata. The fresh copy now
  merges into the existing row and updates it in place: playlist
  membership, bookmarks, lyrics, favourite, play count, resume
  point, custom cover and edited title/artist/album/year/genre all
  survive; only the file, quality, duration and a fresh thumbnail
  move. Re-downloading after the audio file was deleted outside
  the app likewise keeps the row instead of deleting it first.

## What's new in v2.93

- **Library buttons and filters no longer cut off** — from
  babar's screenshot, where the buttons below Library Health
  Check were half-clipped. The controls above the filter
  chips were a fixed stack taller than the screen; they now
  scroll in the leftover space, so every button is reachable
  whole while the filter chips and song list below always
  keep their own visible space. Auto-Sort, Import, Library
  Health Check and Storage Analyzer now sit two to a row
  with wrapping centred labels, and the section/repeat chip
  rows scroll sideways — nothing clips at 360px.

## What's new in v2.92

- **Download percent and bar, clear and in their own place**
  — from babar's Preview screenshot, where the bar covered
  the play button and no percent could be seen. Preview,
  Search and the Download tab now share one progress block:
  the percent is big and bold on its own side, the title is a
  single ellipsised line that can never push it off a 360px
  screen, and a thick rounded bar below fills to exactly
  that percent. It sits in normal layout flow under the
  Download button — never an overlay — so play/pause stays
  fully visible and tappable while a download runs. While
  the percent is still unknown the bar is indeterminate with
  "…", never a made-up number.

## What's new in v2.91

- **Download failures retry properly and say the real reason**
  — from a real phone report: preview played, the net was
  fine, yet a download failed with "check your connection".
  The old retry only tried the next YouTube player client for
  a narrow list of format errors, and every unrecognised
  failure blamed the connection. Now a bot check, a 403, a
  missing format or a failed finishing step (cover/tags)
  retries on the next client, and the last attempt is plain:
  explicit best-audio format, no thumbnail/metadata embedding,
  so a song whose finishing step breaks still lands in the
  library. Private, removed, age-restricted and rate-limited
  videos still stop at once. Error messages name the actual
  cause (bot check, 403, no downloadable format, finishing
  step, or a genuinely dropped connection) in English and
  Urdu; only a real network failure mentions the connection.
  Library, categories and signing are untouched.

## What's new in v2.90

- **Search results show views, likes and upload age, sorted by
  views** — YouTube search results now come most-viewed first,
  with the top-views song on top; a result whose views YouTube
  does not report stays below every counted one (unknown is
  never treated as 0 or guessed). Under each result: total
  views, likes, how old the upload is ("1 month old",
  "6 months old") and its upload date, in English and Urdu.
  Searching stays fast: the list appears from the same quick
  flat search as before (which already carries views), and
  likes + upload date are fetched afterwards in small batches,
  filling each row in as its real numbers arrive and re-sorting
  if a fresher count moves a song up. Anything YouTube does not
  report is simply left out. Saved-search offline results keep
  the numbers too, and older saved data still reads back.
  Songs / Naat / Qawwali separation, the library and audio
  files are untouched.

## What's new in v2.77

- **Smart playlist rules** — in the Library Smart tab, make a
  playlist from rules instead of picking tracks one by one:
  artist / album / genre contains, year range, section
  (Songs / Naat / Qawwali), favourite state and play-count range,
  combined as match-all or match-any. The editor shows a live
  preview (count, total time, first matches) before saving, and
  only the rule is stored, so the playlist updates itself
  whenever the library changes — a new matching download,
  favourite toggle, metadata edit, play count or section move is
  reflected at once. A smart playlist belongs to exactly one
  section and can never pull tracks from another, even with
  match-any; Play All and track taps queue only that playlist.
  Manual playlists are a separate store and are never changed,
  and deleting a smart playlist deletes only its rule — songs
  and audio files are never touched. Rules live on the phone
  only (no account, no server).

## What's new in v2.78

- **Discover offline packs** — the last successful Discover
  suggestions are saved on the phone in one pack per category
  (Songs, Naat and Qawwali stay apart, like the library). The
  Offline packs card on Discover shows each pack's count, size
  and freshness; a pack a day old or more is labelled **Stale**.
  Offline — or on mobile data with the new **Refresh only on
  Wi-Fi** option on — no search runs at all: the saved packs are
  shown, marked as saved with their real age, never dressed up
  as live results. **Refresh now** updates them manually
  whenever you choose. Packs hold only suggestion metadata in
  the app's private folder; downloaded audio is never touched
  and nothing is deleted.

## What's new in v2.79

- **Bookmarks, chapters & notes + A–B repeat** — on Now Playing,
  save any moment of the playing track as a bookmark, a chapter or
  a timestamped note (title + note, time editable as `1:30`),
  jump to it with one tap, and step previous/next chapter. Set A
  and B to repeat one part of the track, or loop a whole chapter
  (to its end point, the next chapter, or the track end). A jump
  or loop only ever seeks inside the track already playing: it
  stops when another track starts and can never cross the
  Songs/Naat/Qawwali boundary — a bookmark made before a track
  changed section stays saved but inert until the track is back.
  Bookmarks travel in the normal backup (plain, encrypted and
  automatic) and import add-only: duplicates and section
  mismatches are skipped, re-importing adds zero, and nothing is
  deleted. Deleting a bookmark removes only that bookmark row —
  the audio file is never touched. Database v15 adds one new
  table (additive migration only).

## What's new in v2.80

- **Failed-download Repair Center** — every failed job on the
  Downloads screen now shows the diagnosed cause and the fix in
  plain words (English / Roman Urdu): unreadable link, private or
  login-only, geo-restricted, removed, audio format unavailable,
  storage full, rate-limited, or network. Only safe retry variants
  are offered — the same link, a tracking-cleaned link, a playlist
  link narrowed to its single video, or a short/share link in
  standard form — and the Songs/Naat/Qawwali section is always
  preserved. Private, login, paywall and geo-blocked links get no
  retry at all (never bypassed), grouped retry skips them too, and
  a storage failure only advises freeing space by hand: no audio
  is ever deleted to make room.

## What's new in v2.88

- **Queue history** — the recently played queues (newest first,
  up to eight) now appear under Up Next on the Now Playing
  screen. Restoring one brings back its exact order, track and
  position, loaded **paused** — it never starts playing by
  itself, whatever the auto-resume setting says. Only
  one-section queues are recorded (Songs / Naat / Qawwali never
  mix, and an intentionally mixed custom-library queue never
  enters history); tracks deleted, moved or moved to another
  section since are skipped and counted on the row. Clearing
  history asks for confirmation first and removes only the
  list — no song or audio file is ever deleted.

## What's new in v2.81

- **Theme Studio** — in Settings: light / dark / follow-system
  mode, six accent colours, optional dynamic colour from the
  wallpaper on Android 12+, and a high-contrast scheme for sun or
  low vision. Songs, Naat and Qawwali each get their own accent
  colour on the Library section chips, with a live preview card
  (including the text-contrast ratio) and one-tap reset. Every
  palette pair passes the WCAG AA contrast check in unit tests,
  choices are saved on-device only, and changing colours never
  touches playback, the library or any audio file.

## What's new in v2.82

- **Smart Shuffle** — shuffled queues now spread artists instead
  of pure random: the same artist does not play back-to-back
  while another artist is still waiting (a repeat only happens
  when nothing else is left), and a dominant artist is spread
  through the queue rather than stranded in a block at the end.
  Inside an intentional mixed playlist, Songs / Naat / Qawwali
  also stay proportionally balanced instead of clumping.
  Section queues are exactly as isolated as before — the section
  filter still runs first, favourites still come first, and only
  the order changes: the library and audio files are never
  touched. Settings has a Smart Shuffle on/off switch (off =
  the old plain shuffle) and a **fixed seed** option: with a seed
  number saved, the same library and start track always shuffle
  into the same order; off, every shuffle is fresh.

## What's new in v2.83

- **Lyrics translation / transliteration** — in the lyrics sheet, add
  your own translation or Roman transliteration in your language
  (English or Roman Urdu). It is cached offline in the same lyrics
  row, shown under each original line (synced and plain), and can be
  hidden without deleting it. The app never invents a translation:
  blank text and the original pasted back are refused, and the
  original lyrics are never changed or hidden. Each alternate is
  bound to a checksum of the original it was written for — if the
  original later changes (refresh or paste), the stale alternate is
  stripped with a note instead of being shown against the wrong
  words. It travels in the normal backup (fill-only on import, the
  phone's own alternate wins, stale ones are stripped). Database
  v16 adds four nullable columns (additive migration only); the
  library and audio files are never touched.

## What's new in v2.84

- **Podcast subscriptions** — in the Podcast tab, follow a YouTube
  channel or playlist (paste its link or an @handle). "Check now"
  looks for new episodes at once; a background check also runs
  roughly every 12 hours when Android allows it — the phone picks
  the exact moment and battery saver can delay it, so it is not a
  live alert, and each subscription shows when it was last
  checked. The first check only notes what is already there, so
  subscribing never floods the list or auto-downloads a back
  catalogue; after that, genuinely new episodes join the episode
  list. Per subscription you can turn on auto-download for new
  episodes, with a Wi-Fi-only rule (on mobile data the episode
  waits instead of downloading; the global Download-only-on-Wi-Fi,
  data budget and scheduler gates still apply). "Clean played
  downloads" frees space from played episode files only after you
  confirm — unplayed episodes and the Songs / Naat / Qawwali
  library are never touched, and nothing is ever deleted
  automatically.

## What's new in v2.85

- **Storage Analyzer** — from the Library: where the library's
  space goes, broken down by section (Songs / Naat / Qawwali),
  file format, age and size band, with the largest files listed
  first. Tracks whose size cannot be measured (missing file or
  reference import) are counted separately and never folded
  into size totals as a guess. Cache cleanup shows an exact
  preview (file count and size) and needs confirmation; it only
  ever touches the app cache, never downloaded audio. Audio
  deletes only the tracks explicitly ticked in the largest
  list, after a confirmation stating the exact count, freed
  size, favourites and reference imports (whose original files
  are always kept) — unticked tracks are unreachable. All
  grouping and planning rules are pure and unit-tested, strings
  are English + Roman Urdu, and no library data is wiped or
  migrated.

## What's new in v2.86

- **Voice control** — a big microphone button in the Library and
  an even bigger one in Car Mode, for hands-busy and low-vision
  use. Tap it and say, in English, Roman Urdu or Urdu script:
  *play / chalao*, *pause / roko*, *next / agla*, *previous /
  pichla*, a section name (*naat kholo*, *qawwali section*,
  *gano wala hissa*), *pasandeeda dikhao* (favourites, optionally
  per section: *naat ke pasandeeda*), or *is ko pasandeeda karo*
  to mark the playing track. Every command is confirmed on
  screen and to TalkBack. The command set is closed and
  non-destructive by design: there is no voice delete, remove,
  clear or unfavourite, asking for one is refused out loud, and
  a negated command (*don't play*, *mat chalao*) does nothing.
  Section and favourites commands only navigate — they never
  start playback and never build a queue — so Songs, Naat and
  Qawwali stay apart, and marking a favourite only ever sets it.
  While listening, the music pauses so the phone hears you, then
  resumes unless you said pause. The microphone permission is
  asked for only when the button is tapped; recognition is the
  phone's own speech service (online or offline depending on
  the phone), and the app stores no audio and no transcript.

## What's new in v2.87

- **Listening goals & streaks** — in the Library Smart tab, each
  section (Songs / Naat / Qawwali) gets its own weekly-minutes
  goal (30–300 minutes, or off), its own progress bar, today's
  minutes, active days this week and a day streak. Minutes are
  real seconds actually played, recorded by the playback service
  from this version on — older play counts are never turned into
  invented minutes, so the first week honestly fills up as you
  listen. Sections never mix: Naat minutes cannot fill a Songs
  goal. The gentle reminder is strictly opt-in per section
  (morning / afternoon / evening / night), fires at most once a
  day per section and only while that section's goal is unmet;
  with it off, nothing is scheduled and nothing is sent. Goals
  and history live in on-device settings only (no database
  migration), and the library and audio files are never touched.

## What's new in v2.89

- **Download health score** — at the top of Diagnostics: one
  explainable score from four measured checks (download engine
  ready, current network state from Android — offline / limited /
  metered / unmetered — real free storage with cache and leftover
  counts, and the real queue plus scrubbed error-history counts).
  Every deduction names the problem and the next step in English /
  Roman Urdu (connect Wi-Fi, free space by hand, clear cache from
  Storage, retry from Downloads). No fake metrics: a check that is
  not known yet — storage still scanning, network probe failed —
  is excluded from both earned points and the maximum, and the
  card says how many of the four checks were known; no speed,
  success rate or finish time is guessed. The copyable report
  carries the score, section points and issue codes only — the
  engine input is enums, counts and byte sizes, so no title, link
  or file path can enter. Nothing is deleted or changed by the
  score, finished audio is never touched, and Songs / Naat /
  Qawwali routing is unchanged.

## What's new in v2.74

- **Download scheduler** — in Network & Backup: a start/end time
  window (it may cross midnight, e.g. 22:00–06:00; same start and
  end means all day), optional quiet hours that block new starts
  even inside the window, and optional only-on-Wi-Fi (unmetered)
  and only-while-charging conditions. It can apply to songs only,
  podcasts only, or both. A held job waits like a Wi-Fi-waiting
  job — not queued, no data spent — is persisted with its
  Songs/Naat/Qawwali category (podcasts stay in the podcast
  queue), survives the app closing and the phone restarting, and
  is woken by WorkManager when its window opens (Android may
  delay that wake in deep sleep; the job then starts at the next
  wake or when the app opens, and is never lost). Download Now
  Anyway is always a manual override, and a download already
  running when the window ends is never killed. Nothing is
  deleted and no audio is touched.

## What's new in v2.67

- **Download Data Saver** — in Network & Backup: a global speed
  limit (shared between downloads running at the same time) and a
  per-download speed limit, both applied through yt-dlp's own
  `--limit-rate` on YouTube, TikTok, Facebook, podcast and shared
  links; daily and monthly mobile-data budgets with a warning at
  80% and, at 100%, either warn-only or pausing new downloads
  (they wait like Wi-Fi-waiting jobs, spend no data, survive the
  app closing, start by themselves on unmetered Wi-Fi, and can
  always be started with Download Now Anyway); and a Wi-Fi
  Unlimited option so caps/budgets skip unmetered Wi-Fi. Usage is
  measured from download progress bytes and labelled measured
  (approximate — resumed parts can recount, info/thumbnail
  traffic is not counted); the Downloads screen total remains a
  separate estimate. A download already running when a budget
  fills up is not killed — the next one waits. Queue order and
  Songs/Naat/Qawwali category routing are unchanged, and nothing
  is deleted.

## What's new in v2.68

- **Saved searches + favourite channels/artists** — on the Search
  tab, save a query together with its category (Songs / Naat /
  Qawwali stay separate: the same words saved for two categories
  are two saved searches). One tap re-runs it with that category
  restored; rename it, or delete only the saved entry —
  downloaded songs and files are never touched. Any result row on
  Search or Discover can save its channel/artist as a favourite
  under that result's own category.
- **Recent results, honestly labelled offline** — a saved search
  keeps its most recent results on the phone with the time they
  were fetched. When a re-run fails (for example offline), those
  saved results show with their timestamp instead of pretending
  to be fresh, and when there is no cache the screen says so
  plainly. Everything is local: no account, no server, no
  notifications, and nothing runs by itself.

## What's new in v2.69

- **Safe metadata editor** — from a track's menu in the Library,
  edit title, artist, album, year and genre. A preview shows
  every old → new change before saving, and the last edit can
  be undone. On mp3 files the values are also written into the
  file's ID3 tag (unknown frames and cover art preserved, audio
  bytes copied exactly, file name and section never change);
  if the tag write fails, nothing is changed, so the library
  and the file never disagree. Other formats (m4a etc.) are
  library-only edits, and the preview says so before you
  confirm. Album/year/genre are new additive database columns
  (DB v13, no data rewritten) and travel in backups, fill-only
  on import like the other metadata.
- **Bulk artist/album fix** — in multi-select, set the same
  artist and/or album on the selected tracks after a
  confirmation that shows how many will change; blank fields
  are left as they are, already-correct tracks are untouched,
  and the whole bulk edit is undoable as one.

## What's new in v2.70

- **Crossfade + gapless playback** — the Equalizer screen gains
  Track transition: Off (normal hand-over, the default), Gapless
  (seamless join, no pause and no overlap), or Crossfade (the next
  track fades in over 2-12 seconds while this one fades out, on a
  second player; the main player then continues from where the
  overlap reached). Crossfade never crosses between Songs / Naat /
  Qawwali, and inside Naat/Qawwali it stays off unless you allow
  it. Repeat-one, a counted repeat, or an armed sleep timer blocks
  crossfade, and pause/seek/queue change cancels a running fade
  and restores the listening volume exactly. Volume normalisation
  gains in the planner are attenuate-only, so they can never push
  a fade above the listening volume; no per-track loudness data
  exists yet, so that gain is currently 1. The overlap player has
  no EQ/bass of its own for those few seconds. Needs a phone test:
  listen to a Songs hand-over at 5 s, check Naat stays normal, and
  pause/seek mid-fade.

## What's new in v2.40

- **What's-new in the update prompt** — when a new version is ready,
  the update dialog now lists what changed before you download it.
  The notes come from `release-notes.txt`, are checked in CI (500
  characters at most), and are copied by the publish job into
  `version.json` and the GitHub release only after the new APK is
  uploaded. Older versions ignore the notes and keep updating
  exactly as before; a release with no notes simply shows no list.

## What's new in v2.21

- **Queue drag-to-reorder** — in Now Playing's Up Next list, drag
  the handle on the right of a row to move it; neighbours slide
  into place with a haptic tick per swap. The up/down arrows stay
  (now with proper "Move <title> up/down" labels), and the drag
  handle offers the same Move up/down actions for TalkBack. Only
  upcoming tracks move — the playing track and played history
  never shift.

## What's new in v2.20

- **Songs / Naat / Qawwali sections** — downloads are auto-sorted
  by title/artist keywords (English, Roman Urdu, Urdu script) into
  Songs/, Naat/ and Qawwali/ folders. Library has section tabs
  with counts, Move Category in the track menu, and playback is
  strictly section-scoped: Naat/Qawwali never mix into Songs, even
  on shuffle or car Next. Naat/Qawwali sections get One by One /
  Repeat controls with exact N-times repeat (3x/5x/10x/∞) and a
  live counter badge.
- **Car Mode dashboard (v2.75)** — Library opens a big-button
  phone dashboard for driving: Songs / Naat / Qawwali tabs kept
  strictly apart, each section's Favourites / Recent / All, huge
  Play/Pause/Next/Previous, voice-safe labels naming their
  section (English + Roman Urdu), and no typing anywhere on the
  screen, with a do-not-type-while-driving warning. Opening Car
  Mode on car Bluetooth connect and auto-playing on connect are
  separate explicit settings, both off by default: connecting
  the car alone neither opens a screen nor starts music. (A
  saved auto-play choice from before is kept; only the
  never-touched default changed.)
- **Password-encrypted backup (v2.71)** — Export Backup can now lock
  the backup file with a password (PBKDF2-HMAC-SHA256 + AES-256-GCM):
  nobody can read playlists/favourites/lyrics from the file, the
  password is never stored anywhere, and a wrong password or a
  tampered file imports nothing. Plain backups from older versions
  still import exactly as before. Automatic backup stays plain by
  design — the app cannot ask for your password by itself and never
  saves it — and Settings says so.
- **Custom covers (v2.63)** — any song or playlist can get its own
  cover image from the track menu / playlist header: pick an image,
  preview the square crop, save, or remove it to return to the
  original thumbnail or member collage. The cover is a small square
  copy inside the app; audio and original thumbnails never change,
  and Android Auto shows the same artwork.

## What's new in v2.19

- **Smart network + backup** — Download on Wi-Fi Only (with
  Download Now Anyway override), Max Concurrent Downloads 1/2/3,
  Auto-Retry failed downloads up to 3 times with backoff, and
  Backup & Restore: export playlists/favourites/track mappings to
  a JSON file you pick, import merges safely with a summary.

## What's new in v2.18

- **Offline synced lyrics** — full player gains a Lyrics sheet:
  synced lines from LRCLIB highlight and auto-scroll, tap a line to
  seek, plain lyrics when synced are missing, font size toggle,
  Refresh, and Paste/Edit for local tracks. Lyrics cache in the
  database and work fully offline after one fetch.

## What's new in v2.17

- **Trimmer & ringtone maker** — track menu gains Trim / Set as
  Ringtone: drag start/end handles with exact timestamps, loop
  preview, save a trimmed clip, or set it as ringtone, notification
  or alarm tone (with the system-settings permission explained).
  The original track is never touched.

## What's new in v2.16

- **Equalizer, bass & speed** — full player gains an Equalizer /
  Speed screen: 5-band vertical sliders, presets (Normal, Bass
  Boost, Club / Desi Beat, Pop, Rock, Vocal, Custom), bass boost
  slider, reset, and 0.5x–2x playback speed. Settings persist and
  auto-apply; phones without hardware effects just play normally.

## What's new in v2.15

- **Batch & queue** — paste many links (one per line) or a playlist
  link: playlists show a preview with Select All / individual
  ticks before downloading. The new Downloads screen shows Active,
  Queued and Failed/Completed with progress, Pause/Cancel, Retry,
  Retry All Failed and Clear Completed. Pending jobs survive an
  app restart and resume when the app opens. TikTok batch items
  still land in the TikTok folder.

## What's new in v2.14

- **Duplicate check + Storage Manager** — downloading a song that
  is already in your Library asks first: Play Now, Download
  Anyway, or Cancel. A record whose file was deleted outside the
  app is cleaned so re-download just works. Settings gains
  Storage & Downloads: Music/TikTok/cache sizes, one-tap Clear
  Cache (audio untouched) and Clean Up Broken Entries.

## What's new in v2.13

- **Playback & sleep timer** — lock-screen/notification metadata
  now carries album and duration; unplugging headphones or
  Bluetooth pauses instead of blasting the speaker; calls pause
  and navigation ducks via audio focus (already in Media3). Sleep
  timer: 15/30/45/60 min, end of track, or custom minutes, with a
  live countdown and a smooth 3-second fade-out. Shuffle and
  sleep buttons are wired up for real.

## What's new in v2.12

- **Playlists, Favourites & Queue** — every track's menu now has
  Play Next, Add to Queue, Add to Playlist, Favourite, Share File
  and Delete. The player's Up Next list reorders with arrows,
  removes tracks and clears the queue. Playlists keep their track
  order; deleting a playlist never deletes audio files.

## What's new in v2.11

- **Quality picker + clean tags** — choose MP3 128k, MP3 320k or
  M4A Best (original audio) on the Download tab or in the share
  sheet; the choice is remembered. Titles are cleaned of
  "[Official Video]" clutter, cover art is squared for library and
  car displays, title/artist/art are embedded in the file, and the
  library shows a small quality badge (e.g. "320k MP3").

## What's new in v2.10

- **Share-to-download** — share a TikTok, YouTube, Instagram or
  Facebook link (or any web media link from a browser) straight to
  Music Downloader. A small sheet shows the source, link and format
  (MP3/M4A, your saved choice) before anything downloads; turn on
  **Auto-start share downloads** in Settings to skip the sheet and
  start at once with a Toast. Either way you stay in the app you
  shared from — the download runs in the background queue with
  notification progress. TikTok shares still land in the TikTok
  folder, Facebook shares download the video, and Instagram/web
  audio joins your Library.

## What's new in v2.9

- **Discover: songs people actually love** — "New & trending" now
  shows songs with over 1 million views, most-viewed first, with the
  view count on every row (e.g. "350M views"). Long compilations and
  jukeboxes no longer crowd the top — real songs (1–10 min) come
  first, and anything longer only fills leftover slots.
- **Hindi / Urdu filter (on by default)** — the trending section
  shows Hindi and Urdu songs only. Turn the switch off (right under
  the info card on Discover) to see trending songs in any language —
  still over 1M views. Your choice is remembered when you reopen
  the app.

## What's new in v2.8.1

- **Bottom-nav labels fixed** — with seven tabs the 12sp labels wrapped
  mid-word and the second line was cut by the bar ("Downl/oad",
  "Faceb/ook", ...). Labels are now 8sp, single-line, no wrapping: the
  longest label ("Download") measures 35.5dp against the 36.6dp a label
  actually gets on a 360dp phone, so all seven fit on one line. Tab
  names are unchanged.

## What's new in v2.8

- **Podcast tab** — paste a YouTube link and its audio streams in the
  background, without downloading anything. It keeps playing with the
  screen off, in the background, and across tab switches, until you tap
  Stop on the tab or on the notification. Nothing is saved to the phone,
  nothing is added to your Library, and there is no offline play for
  podcasts — the tab says so plainly. Works with watch, youtu.be, shorts
  and live links. A new link while one plays stops the old stream and
  starts the new one. YouTube stream links expire after a few hours, so
  if a long podcast dies mid-play the app re-resolves the stream once
  and resumes where it stopped; if that fails too, it says so instead of
  stopping silently.

## What's new in v2.7

- **TikTok song tab** — paste a TikTok link and only the song in it
  downloads, as an MP3 to the phone's Music folder — the video itself
  is not downloaded. Tap a downloaded song to play it in the phone's
  audio player. The MP3 is TikTok's own audio quality (128 kbps), so
  nothing higher is claimed. Works with tiktok.com video links and
  vt.tiktok.com / vm.tiktok.com short links.
- **Share from the TikTok app** — share a TikTok video to Music
  Downloader and the link lands in the TikTok tab and starts
  downloading its song by itself (same as YouTube and Facebook shares).
- **Facebook videos now play** — v2.6 downloaded Facebook's best mp4,
  which is often AV1 video that many phones cannot decode ("Can't
  play video"). v2.7 downloads H.264 mp4 instead, which plays on every
  phone. A video downloaded by v2.6 in AV1 stays unplayable — just
  download it again after updating and it is replaced with the H.264
  file.

## What's new in v2.6

- **Facebook video tab** — paste a link to a public Facebook video or
  Reel and it downloads as an mp4 to the phone's Movies folder
  (best quality: best video + best audio merged to mp4). Progress bar
  with % and downloaded size, then the video appears in the tab's
  downloaded-videos list — tap it to play it in the phone's video
  player.
- **Public videos only** — a private or friends-only video needs login,
  so it shows a plain message instead of downloading. No account or
  cookies needed.
- **Share from the Facebook app** — share a video to Music Downloader
  and the link lands in the Facebook tab and starts downloading by
  itself (same as YouTube shares on the Download tab).
- Works with watch, reel, videos and fb.watch links. A short fb.watch
  or share link sometimes needs opening in a browser first to get the
  full watch or reel link.

## What's new in v2.5 — share from YouTube + Android Auto

- **Share from YouTube:** in the YouTube app, tap **Share** on a video,
  pick **Music Downloader** — the app opens on the Download tab with
  the link already filled in, and the download starts by itself (no
  paste, no extra tap). Sharing to a downloader is explicit intent, so
  it starts right away; if a download is already running, the shared
  one starts when it finishes. Works with watch, youtu.be, Shorts,
  YouTube Music and embed links (the video id is pulled out of whatever
  text YouTube shares, title line included). If the shared text holds
  no YouTube link, it just lands in the link field for you to fix —
  nothing starts by itself. Same downloader as the link paste, same
  error message on failure.
- **Android Auto:** the app now appears on the car screen. The car
  shows your library — **All songs**, **Favourites**, and each of your
  own named libraries — and plays from it, with the same playback
  (favourites-first lazy queue, repeat-all, resume where you left off)
  as on the phone. Bluetooth auto-play when the car connects is
  unchanged. Note: no car was available to test this on — the build is
  green and the code follows Android's own MediaLibraryService guide,
  but please check it on a real car and say if anything looks off.
- Nothing else changed: same downloads, search, preview, libraries,
  in-app updates, offline playback. No database change.

## What's new in v2.4 — visual polish

No new features, no behaviour change — the same app, tidied up
everywhere, in one design system (colours, corner radii and type now
live in `ui/Theme.kt` instead of being hardcoded per screen).

- **One design system:** screen titles semibold, section headers
  semibold, song titles medium weight (the title used to be the same
  weight as the artist line); one corner-radius family — 8dp chips,
  12dp cards and row artwork, 16dp hero artwork and primary buttons;
  one 16dp screen padding rhythm.
- **Bottom navigation:** the selected tab now sits in a dark-green pill
  with a light-green icon and label — clearly distinct from the
  unselected grey tabs (before, the pill was Material's default
  grey-green).
- **Mini-player:** a thin green progress bar across its top shows where
  the song is, and play/pause is the same filled green circle as the
  big player — one "play" treatment everywhere, easy to hit while
  driving. Library cards use the same green play circle.
- **Lists:** song rows and search results now have a hairline divider
  under each row, so dense lists stay scannable while scrolling fast.
- **Empty states:** every empty screen (no songs, no favourites, no
  libraries, no results, Discover could not load) now shows the same
  thing — a muted icon, the message, and a button where one helps
  (Try again) — instead of a bare line of text in a different layout
  on each screen.
- **Download progress:** the downloading state on the Download tab now
  sits in the same Card as every other status (before, it was a bare
  column). The Discover refresh icon is aligned with the info card
  edge, and the library-detail header lines up with the other screens.
- **Fixed on the way:** in the "add songs to a library" picker, a long
  song title could push the row out of the screen (the text column had
  no width limit) — it now ellipsises like every other row.
- Nothing else changed: same downloads, search, preview streaming,
  libraries, in-app updates, offline playback. No database change.

## What's new in v2.3 — stuck "Allow installs from this app" dialog fixed

- **The bug:** after tapping "Open settings", turning ON "Allow from
  this source" and coming back, the permission dialog stayed on screen
  forever — nothing ever re-checked the permission on return, so the
  app still believed it was missing even though the toggle was ON.
- **The fix:** every time the app comes back to the foreground it now
  re-reads the LIVE install permission. If it is now ON, the dialog
  goes away by itself and the system installer opens with the
  already-downloaded update — no re-download, no extra tap. If it is
  still OFF, the dialog correctly stays. If the user cancels the
  installer, the Ready-to-install dialog is there with Install to
  retry — never the permission dialog again.
- **"Later" really dismisses:** the Later button (and the back button)
  close the dialog; tapping "Check for updates" again with the toggle
  ON goes straight to Download &amp; Install, never back to the
  permission dialog. The Settings status line refreshes on return too
  — it no longer says "Allow installs from this app" once the toggle
  is ON.
- Nothing else changed: same downloads, search, preview streaming,
  libraries, in-app updates, offline playback. No database change.

## What's new in v2.2 — Preview / Now Playing visibility

- **Root cause found:** the Preview, Now Playing and Library Detail
  screens are shown outside the Scaffold, so there is no Surface above
  them — and Compose's default content colour is black. Every title,
  back arrow, play/pause and Previous/Next icon inherited that black
  and vanished on the dark background. All three screens are now
  wrapped in a Surface with the dark background / light content colour,
  and every text and icon on them also carries an explicit light colour,
  so nothing can go black-on-dark again.
- **Previous/Next:** big white icons on light circular buttons on both
  sides of Play/Pause — on Now Playing (the offline queue) and on
  Preview too, where they step through the current search results
  (hidden when a preview has no neighbours, e.g. from Discover).
  Play/Pause is the filled green circle, dark icon on green.
- **Download button:** pinned at the bottom of the Preview screen —
  the artwork and controls above it scroll instead — so "Download this
  song" is always fully visible, never cut off by the navigation bar,
  on any screen height.
- Nothing else changed: same downloads, search, preview streaming,
  libraries, in-app updates, offline playback. No database change.

## In-app updates (new in v2.1)

New versions arrive inside the app — no browser, no link to open.

- The app checks for a new version quietly when it opens (at most once
  every 6 hours). If one is ready, it asks: **"New version 2.1
  available"** with a **Download & Install** button — or **Later**.
- There is also a visible refresh button: **Download tab → Settings →
  App updates → Check for updates** (the round refresh icon). It shows
  "You're up to date", "New version … available", or "Couldn't check —
  no internet" if there is no connection. A failed background check
  never pops up an error.
- Tapping **Download & Install** downloads the new APK inside the app
  (progress shows), then hands it to Android's installer. **Android
  always asks you to tap "Install" once** — a sideloaded app cannot
  install silently, and this app never pretends otherwise.
- If Android says the app may not install other apps, the dialog offers
  **Open settings** — turn on "Allow from this source" for this app,
  come back, and tap Install again. The downloaded file is kept, so
  there is nothing to download twice.
- **Your music survives an update.** Installing over the same package
  keeps the downloaded songs, libraries and favourites exactly as they
  are (same package, same signature, no database change).

The check sends **no user data anywhere** — it only fetches a public
version number and a public APK link from this project's own GitHub
release (`version.json` on the download page, with the GitHub releases
API as a fallback).

### Release order — version.json goes live LAST

`version.json` is a committed file served by the download page about a
minute after a push, while Android CI takes ~10 minutes to build and
publish the APK. So every version bump has a window where the version
file advertises the new version but the release still holds the old
APK — and in v2.3 a user hit exactly that: the app offered 2.3, every
download fetched the old 2.2 APK, and the prompt came back again after
each install.

The rule, learned from that loop: **never let version.json advertise a
version whose APK is not yet in the release.** The pipeline now
enforces it: the publish job uploads the APK to the rolling `latest`
release first, and only then commits the `version.json` update itself
— nobody pushes it by hand, and a build that main has already
superseded publishes nothing.

### What's-new notes — one source file, generated everywhere

To tell users what changed, edit **`release-notes.txt`** in the same
pull request as the version bump, including its `# version: X.Y`
marker: notes marked for another version are stale and are dropped
rather than shown for the wrong release (CI compares the marker with
the build config and fails the pull request on a mismatch). Other
lines starting with `#` are comments; the rest is the shown text, at
most **500 characters**
(CI fails the pull request above that, so shorten instead of being
truncated). On publish, `.github/scripts/release_notes.py` sanitises
the text (comments and control characters stripped, blank lines
collapsed) and writes it into `version.json` as the optional `notes`
field and into the GitHub release body under "What's new:" — always
after the APK upload, and passed through files/`json.dump`, never
shell text. The in-app update prompt shows the notes; older app
versions ignore the extra field. A missing or comments-only
`release-notes.txt` means no notes section for that release (any
stale `notes` value is removed, never carried over), and a notes
problem can never block publishing the APK itself. Never hand-edit
the `notes` field in `version.json` — it is generated.

### One honest exception: the first update needs a fresh install

v1.0 and v2.0 were built on GitHub Actions before the signing key was
pinned, and every Actions run generated a fresh debug key — so v1.0
and v2.0 carry *different* signatures, and Android refuses to install
one over the other. From v2.1 on, every build is signed with the same
debug keystore committed in this repo (`app/debug.keystore`, the
standard Android debug key, password "android"), so all later updates
install over the previous version. But moving **to** v2.1 from v1.0 or
v2.0 needs a one-time fresh install: uninstall the old app, install
v2.1, and re-download your songs (they are still on YouTube — a few
taps). After that, updates happen inside the app.

That keystore is debug-only and public by design — anyone with the repo
can sign an APK with it, so it must never be used for a release build.

### Why the signing key is not rotated (v2.56)

Rotating to a private release key sounds safer, but Android only
installs an update over an existing app when the signature matches.
A new key therefore cannot update any installed copy: every user
would have to uninstall first (app-private data — library database,
favourites, settings — is lost; audio files in shared storage
survive) and then install fresh. That one-time migration may be
worth it one day, deliberately and announced — it must never happen
silently in a routine update.

Until then, v2.56 hardens everything around the unchanged identity:

- The update APK may only come from the pinned rolling-release URL
  (`github.com/OfferPk/music-downloader/releases/download/latest/
  music-downloader-debug.apk`). `version.json` or the releases API
  can describe an update but can no longer point the downloader at
  another host, path or asset; metadata redirects must stay on
  `offerpk.github.io` / `api.github.com`.
- CI publishes the exact size and SHA-256 of the APK it uploads —
  in `version.json` (`apkSize`/`apkSha256`), in the release body,
  and as a `music-downloader-debug.apk.sha256` sidecar asset. The
  app verifies the downloaded bytes against them (plus same
  package, strictly newer, same signer) before the installer ever
  sees the file; any mismatch blocks install with a plain-language
  English/Roman Urdu error and leaves the installed app untouched.
- A release without published checksum metadata is not offered at
  all — there is no unverified fallback download link any more.
- Since v3.29 CI also publishes one APK per ABI
  (`music-downloader-arm64-v8a.apk`,
  `music-downloader-armeabi-v7a.apk`, same version and signing
  identity, R8-minified as since v3.23) beside the universal
  `music-downloader-debug.apk`, which keeps its exact name and
  stays the fallback for already-installed copies and any other
  ABI — no ABI is dropped. `version.json` carries each split's
  own URL/size/SHA-256 under `apks`, the release body carries
  `apkArm64V8a*` / `apkArmeabiV7a*` lines, and the updater
  downloads only the phone's own ABI, verifies that split's
  hash, and resumes from a `.part` file keyed by ABI + checksum
  so variants can never mix.

## How it works

1. **Download tab** — paste a YouTube link, pick MP3 or M4A, tap
   Download. The phone itself downloads the best audio stream with
   [yt-dlp](https://github.com/yt-dlp/yt-dlp) (via the
   [youtubedl-boom](https://github.com/farimarwat/youtubedl-boom) Android
   library, which bundles yt-dlp + ffmpeg). Progress shows while it
   downloads; a checkmark confirms it. This route is unchanged since
   v1 — it works, so it stays exactly as it is.
2. **Search tab** — the second route, new in v2: type a song name,
   see the top results from YouTube, tap one to **listen to a preview**
   first (streamed — the screen says "Preview — uses internet"), and
   download it only if you like it. A song you already have shows a
   checkmark; tap it to play the downloaded file.
3. **Library tab** — all downloaded songs, with title, artist, length and
   thumbnail. Tap the heart to mark a favourite; the Favourites filter
   shows only favourites. Tap a song to play it; delete removes the file
   and the record. The **My libraries** filter holds your own named
   libraries (see below).
4. **Discover tab** — new in v2: suggestions built from your own
   library — "More from" your top artists, "Because you liked" a
   favourite song, and what's new & trending. Every suggestion is a
   plain YouTube search; tap to preview, download to keep.
5. **Facebook tab** — paste a public Facebook video or Reel link and
   it downloads as an mp4 to the Movies folder; tap it in the list to
   play it. Private videos need a login, so they show a plain message
   instead. Sharing a video from the Facebook app to Music Downloader
   starts the download by itself.
6. **TikTok tab** — paste a TikTok link and only the song in it
   downloads, as an MP3; the video itself is not downloaded. Sharing
   from the TikTok app works the same way.
7. **Podcast tab** — paste a YouTube link and its audio streams in the
   background (screen off, across tabs) without downloading anything.
   Nothing is saved and there is no offline play for podcasts.
8. **Now Playing** — big controls for the car, seek bar, and the queue
   coming next. A small **Offline** chip reminds you the file is on the
   phone.

## Your own libraries (new in v2)

On the Library tab, **My libraries** lets you create as many libraries
as you want, each with your own name ("Driving", "Morning", anything).
From a library's screen you can add downloaded songs by multi-select,
play the whole library shuffled, rename it, or delete it. From any
song's menu you can add it to a library — or create a new one on the
spot. Deleting a library, or removing a song from one, never deletes
songs or files: the music stays in your gallery.

## The lazy part (the point of the app)

- **Continuous playback** — when a song ends, the next one starts on its
  own. The queue is built as *favourites first (shuffled), then the rest
  (shuffled)* and repeats forever. One tap on **Play all (shuffle)** and
  the music just runs.
- **Auto-play on car Bluetooth** — only if you switch it on in
  Settings (off by default since v2.75): get in the car, the phone
  connects, the music starts by itself (last song, favourites
  first). A separate setting can open the Car Mode dashboard on
  connect instead, without starting anything.
- **Auto-resume** — optionally, reopening the app picks up from the
  last song and position (Settings toggle, off by default).
- **Background playback** — the music keeps playing with the screen off,
  in the background, and over car Bluetooth (Media3 ExoPlayer +
  MediaSession + foreground service). The lock screen / car shows
  Play/Pause/Next/Previous with the song title. A call pauses it; a
  navigation prompt ducks it; it resumes afterwards.

## Honest limits (read this before complaining)

- **Quality is YouTube's best, not lossless.** YouTube's best audio
  stream is about 160 kbps. There is no higher quality to download, and
  the app never claims otherwise — the UI says "best available quality".
- **YouTube changes break downloaders.** When YouTube changes its
  player, downloads can fail until yt-dlp is updated. The app checks for
  a newer yt-dlp once a day and updates itself in the background; the
  current version shows on the Download tab.
- **Some videos fail on the first try, then work.** YouTube sometimes
  answers one player with formats that have no download link (its
  SABR-only experiment). The app retries automatically with other
  players before giving up, and a failed download says so in plain
  words instead of showing the raw error log.
- **Age-restricted / private / removed videos cannot be downloaded.**
  The app says so in plain words instead of crashing.
- **Bluetooth auto-play needs the app process alive.** Open the app once
  after install; after that it stays cached and the car trigger works.
  If the app was force-stopped, opening it while already connected to
  the car starts the music instead (with auto-play switched on), or
  opens Car Mode (with that setting on) — Android can refuse a
  background screen open, so the already-connected launch check is
  the reliable path.
- **Android Auto** shows your library on the car screen (All songs,
  Favourites, and each of your own libraries) since v2.5.
- **Debug APK only (still, at v2.9).** No release signing yet — see
  "In-app updates" for the debug-key story. Moving to v2.1 from v1.0
  or v2.0 needs a one-time fresh install (the old builds were signed
  with different keys); after v2.1, updates happen inside the app.
- **Previews need the internet.** A preview streams the song from
  YouTube; it is never saved. Downloaded songs play fully offline.
- **Searches and previews use the same yt-dlp engine as downloads,**
  so a YouTube change can break them the same way until yt-dlp
  updates itself.

## Reference

The UX reference is **YMusic Lite** (YouTube audio player with
background playback, playlists and offline downloads) — the app the
author used for a very long time. YMusic Lite is the model for the
behaviour only: this app is its own code, its own name and its own icon,
with nothing copied from it, and no affiliation.

## Spotify — planned (not in v2)

Spotify Free does not serve audio downloads: its streams are
DRM-protected, offline download is a Premium feature, and the free
Spotify API gives metadata only, never audio. So the Spotify step
follows the spotDL pattern:

1. Paste a Spotify track or playlist link.
2. Resolve it to track names + artists (free Spotify Web API,
   client-credentials — a free developer app is needed for playlists).
3. Download each matching song from YouTube with yt-dlp, into the same
   gallery/favourites flow.

The audio still comes from YouTube; Spotify supplies discovery and
metadata. No DRM bypass, no direct Spotify audio, quality = YouTube's
best. The Spotify client ID/secret will live in `local.properties` /
a BuildConfig field — never committed to the repo.

## Building it yourself

This repo has no Android SDK checked in; the APK builds on GitHub
Actions (`.github/workflows/android.yml`: JDK 17 + Android SDK, then
`./gradlew assembleDebug`). Locally, with Android Studio or the SDK
installed:

```sh
./gradlew assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

## Permissions (and why)

- **Internet** — downloading songs, updating yt-dlp, and checking for
  app updates (a public version number only). Playback needs
  no internet at all.
- **Install packages** — hand a downloaded update APK to Android's
  installer from inside the app. Android still asks you to confirm
  the install once.
- **Foreground service (media playback)** — music keeps playing with the
  screen off.
- **Bluetooth connect** — notice when the car connects, to start the
  music by itself.
- **Wake lock** — keep the CPU awake while playing.
- **Microphone** — voice control only, asked for when the big
  microphone button is tapped, never at launch. Denying it
  changes nothing else.

No storage permission: downloads go to the app's own music folder
(`Android/data/com.offerpk.musicdownloader/files/Music/MusicDownloader/`),
which needs no permission on Android 10+.

## Privacy

No account, no sync, no cloud, no analytics, no ads, no tracking. The
app only talks to the internet to download a song you asked for, to
check for yt-dlp updates, and to check for app updates (it fetches a
public version number and APK link — no user data is sent). Your
library and your settings stay on your phone. Voice control
sends your spoken command to the phone's own speech service
(which may process it online, depending on the phone); the app
itself stores no audio and no transcript.
