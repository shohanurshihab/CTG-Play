# Fliz - one app for Android TV and phones

A streaming-style front end for the nginx directory ("Index of /") servers **ctghall.com/Data/** and
**media.ctgfun.com** (more can be added in Settings). One APK for TVs, boxes, phones and tablets: it detects the
device and switches between a remote-control layout (TV: top bar, D-pad focus) and a touch layout (bottom bar).

Package id `com.ctgplay.app`, label "Fliz" (formerly CTG Play). Kotlin + Jetpack Compose, media3 ExoPlayer, OkHttp, jsoup, Coil.

## Install and update

- Download **Fliz.apk** from the latest entry under **Releases** and install it
  (allow "Install unknown apps" for the browser / file manager).
- Every push to `main` builds the app on GitHub Actions and publishes a new release `v1.0.<run number>`.
- Inside the app: **Settings > App updates > Check for updates**. The app also checks when it opens and shows
  *Install now / Skip this version / Later*. The downloaded file is kept, so pressing Update again installs it
  without downloading again; old files are deleted after the update is installed. Installing briefly shows a
  system confirmation screen, then the app closes and reopens itself on the new version, with a short
  "Updated to version X" message when it comes back.
- All builds are signed with the key committed at `app/ctgplay.jks` so a new build installs over the old one.
  (It is a personal app; the key is public on purpose. Builds before v1.0.22 used a different key and need one
  uninstall.)

## Features

**Home**
- Hero banner (follows the focused poster on TV), Continue watching with progress bars, My List.
- *Latest releases* row sorted by TMDB release date (cached TMDB date, else the year in the folder name).
- Netflix-style category rows: Trending movies / series, New releases, New series, genre rows (Action, Comedy,
  Drama, Thriller, Horror, Sci-Fi, Animation, Romance, Crime, Family, Documentary), Top rated, series genre rows.
  Rows come from TMDB lists and are matched by title (+ year within 1) against what is on your servers, newest
  release first; rows with fewer than 3 matches are hidden. They load lazily while scrolling.
- One row per folder you "Add to Home" from the Library.

**Search**
- Rounded search box with clear button, instant results from the local index, "Surprise me".
- **Recent searches** (last 10) shown under the box when it is empty, with Clear.
- Empty query lists the latest releases.

**Library, details, lists**
- **Library filters:** a Filters button (genre, decade, rating 6+/7+/8+) using cached TMDB info, which loads in the
  background while the dialog or a filter is in use. Titles without TMDB info don't pass an active filter.
- Browse server folders with posters, filter, sort (A-Z / Newest = newest release), Add to Home.
- Details page: poster, rating, genres, description, cast, seasons/episodes with resume and watched markers,
  trailer, "More like this" (TMDB recommendations that exist in your library), multiple servers per title.
- **File menu (the ⋮ next to each file):** Play, Play with... (any installed player), Details (popup with title info
  and file name / size / format / date / server), Share link, Copy link, Save to device (phones).
- My List, Downloads (phones, offline playback).

**Player** (`PlayerActivity`, plain Activity + media3 `PlayerView`)
- **Next-episode countdown:** in the last 10 s of an episode a card shows "Next episode in N s" with Play now / Cancel
  (Cancel keeps you on the current episode). Needs "Play next episode automatically" in Settings.
- **Skip intro:** a button appears 4 s - 4 min into an episode of a series. It jumps ahead by a fixed number of seconds
  (Settings: 60 / 85 / 90 / 120, default 85). The files have no intro markers, so it is a time jump, not detection.
- Resume position, next episode automatically, mark watched, English audio and English subtitles preferred.
- Tools row (icons): Subtitles (CC), Audio track (tune), Server (globe), Rotate screen (landscape / portrait /
  auto), Play in VLC, More (speed, picture fit, +85 s skip, volume, picture-in-picture on phones, software-decoder
  switch, external player, share link). Lock button (🔒/🔓) blocks touches.
  **Landscape:** a compact pill-shaped row at the top right. **Portrait:** an MX Player-style full-width strip
  under the status bar with the icons spread evenly across it (same tools, just more room and less crowding).
- Title of the video appears with the controls and goes away a few seconds after the last touch / key press.
- Touch: double-tap = 10 s, swipe left half = brightness, right half = volume, pinch / spread with two fingers =
  zoom the video in/out (1x-3x; resets when you change the picture-fit mode or move to the next episode).
  Remote: left/right = 10 s.
- Full screen (status / navigation bars hidden, swipe from an edge to peek) and display-cutout aware.
- **Software decoders**: FFmpeg extension (nextlib 0.7.0 = media3 1.3.1) as a fallback for AC3, E-AC3, DTS,
  TrueHD, HEVC, VP9, AV1 and more. Hardware decoders still go first. Switch in Settings / player More menu.
- Subtitles from the file's folder and its Subs/ folder, OpenSubtitles search, load a subtitle file.

**Indexing and speed**
- Search index (`index.jsonl` in app files) is parsed and searched off the UI thread; the crawl runs only when the
  saved index is older than a day (TV waits 10 s after start; TV crawls 2 pages in parallel, phones 6).
- A thin progress bar and status line under the top bar show indexing progress.
- A WorkManager job (`IndexWorker`, every 24 h, needs network) re-indexes in the background even when the app is
  closed; WorkManager restores it after a reboot. The old index stays if a crawl fails or finds nothing.
- Poster metadata is cached per file; posters use RGB565 and a small memory cache; focus changes on the TV home
  screen redraw only the banner.

**Settings**: TMDB key (a key is built in; paste your own to replace it), subtitles default, software decoders,
auto-next, servers (add / remove), rebuild index, app updates, clear caches / history, home rows.

## Build

GitHub Actions (`.github/workflows/build.yml`) runs `gradle assembleDebug` on every push to `main`/`master` and on
manual dispatch, uploads the APK as artifact `Fliz-APK`, and on `main` also creates the GitHub Release.
Optional repository secret `TMDB_API_KEY` bakes a key into the APK (otherwise the built-in key is used).
There is no local Android SDK requirement for contributors who only use CI.

See **docs/HANDOFF.md** for architecture, history and open work.

## Limits

- The device must reach the servers (some are BDIX / local-network only).
- Software video decoding of HEVC / AV1 can be slow on weak TVs; audio fallbacks are cheap.
- TMDB-based rows only show titles whose name matches TMDB; odd folder names will not match.
