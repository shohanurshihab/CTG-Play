# CTG Play - one app for Android TV and phones

A streaming-style front end for the nginx directory servers **ctghall.com/Data/** and **media.ctgfun.com**
(more servers can be added in Settings). The same APK installs on a TV and on a phone or tablet and switches
layout by itself: remote-control top bar on TV, touch bottom bar on phones.

## Get the APK (no Android Studio needed)

1. On https://github.com make a **new repository** (for example `CTG-Play`).
2. Upload everything from this folder, **including the hidden `.github` folder**
   (Add file > Upload files). If `.github/workflows/build.yml` did not upload, use Add file > Create new file,
   type `.github/workflows/build.yml` as the name and paste the contents of that file.
3. (Optional) Settings > Secrets and variables > Actions > New repository secret `TMDB_API_KEY`
   to bake your TMDB key into the APK. You can also type it in the app under Settings.
4. Open the **Actions** tab. "Build APK" runs by itself (3-5 minutes). If not, press "Run workflow".
5. Open the finished run, scroll to **Artifacts** and download **CtgPlay-APK** (a zip with `app-debug.apk`).
   Install it on the TV (USB stick / Downloader app) and on your phone (allow "Install unknown apps").

If the build fails, copy the red error lines from the failed step and send them to Claude.

## Features

- **Home**: hero banner, Continue watching (progress bars), My List, Recently added, and your folder rows.
  On TV the banner follows the highlighted poster.
- **Search**: searches every title on every server. The first launch scans the servers once in the background
  (uses some mobile data); rebuild it any time in Settings.
- **My List**: add or remove from any details page.
- **Library**: browse each server folder by folder with posters, Filter, Sort (A-Z / Newest) and "Add to Home".
- **Details**: poster, rating, genres, description, cast, seasons and episodes (watched / resume markers),
  and **More like this** (TMDB recommendations that exist in your library).
- **Player**: resume, next episode automatically, subtitles from the file's folder and its Subs/ folder,
  audio and subtitle menu, playback speed. Touch: double-tap to skip 10 s, swipe the left side for brightness,
  the right side for volume. Remote: left/right = 10 s.
- **Downloads** (phones): the Save button on a file stores it on the device; Library > Downloads plays it offline.
- **Settings**: TMDB key, subtitles default, auto-next, servers, search index, clear caches.

## Limits

- The device must be able to reach the servers (some may only work on a specific network).
- Some devices cannot decode certain audio (DTS, AC3) or video (HEVC on older models); the app then offers
  to open the file in an external player such as VLC or MX Player.
- Posters, cast and "More like this" need a TMDB key.
- Debug builds use a debug signing key, which is fine for installing on your own devices.
