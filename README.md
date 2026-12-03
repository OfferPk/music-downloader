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

The APK is the debug build for now (no signing yet). It updates whenever
the `main` branch is pushed — the "latest" release always holds the
newest build.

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
5. **Now Playing** — big controls for the car, seek bar, and the queue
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
- **Auto-play on car Bluetooth** — get in the car, the phone connects,
  the music starts by itself (last song, favourites first). A setting
  turns this off.
- **Auto-resume** — reopen the app and it picks up from the last song and
  position.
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
  the car starts the music instead.
- **No Android Auto yet.** That needs a separate declaration and review
  — a later step.
- **Debug APK only (v1 + v2).** No release signing yet.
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

- **Internet** — downloading songs and updating yt-dlp. Playback needs
  no internet at all.
- **Foreground service (media playback)** — music keeps playing with the
  screen off.
- **Bluetooth connect** — notice when the car connects, to start the
  music by itself.
- **Wake lock** — keep the CPU awake while playing.

No storage permission: downloads go to the app's own music folder
(`Android/data/com.offerpk.musicdownloader/files/Music/MusicDownloader/`),
which needs no permission on Android 10+.

## Privacy

No account, no sync, no cloud, no analytics, no ads, no tracking. The
app only talks to the internet to download a song you asked for and to
check for yt-dlp updates. Your library and your settings stay on your
phone.
