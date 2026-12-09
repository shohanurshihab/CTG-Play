# Fliz (formerly CTG Play) - hand-off notes for the next developer / agent

Read README.md first for what the app does. This file is *why it is the way it is* and what is left to do.

## Project family (same owner, same servers)
- **CtgPlay v2** (this repo, Android TV + phone) - Kotlin / Compose.
- **FTP-Flix** web app (repo `shohanurshihab/FTP-Flix`, GitHub Pages + a Cloudflare Worker) - single-page vanilla JS
  version of the same idea. Not part of this repo. A "lite" web version for old (6-7 y/o, non-Android) Sony TVs was
  discussed only; nothing built (idea: first a tiny browser/codec test page).
- Older Android apps CtgTv / CtgHall exist in other repos and are superseded by this app.
- Media servers: `https://ctghall.com/Data/`, `https://media.ctgfun.com/` (nginx "Index of /"), BDIX FTP
  `fs.plus.net.bd` for the web app. The user's own use only.

## Architecture (app/src/main/java/com/ctgplay/app)
| File | Role |
|---|---|
| `MainActivity.kt` | Init Store, `Device.detect`, Coil loader, starts `Indexer`, schedules `IndexWorker`, checks for updates, hosts `App` + `UpdatePrompt`. |
| `App.kt` | Screen stack / navigation (Home, Search, MyList, Settings, Downloads, Library, Detail). |
| `Theme.kt` | Colors, `Device` (tv flag), `Memory` (scroll/focus restore), `Shell` (nav bar + indexing progress bar), `NavBar`, `BottomBar`, `FocusButton`, `PosterCard`, hero backdrop. |
| `HomeUi.kt` / `HomeRows.kt` | Home screen; `HomeRows` defines the Netflix-style TMDB category rows (`Cat`), `CategoryRow` composable. |
| `LibraryUi.kt` | Library browser, Search screen (+ recent searches), My List, poster grid. |
| `DetailUi.kt` | Details page, episode list, `FileMenu` (play with / details / share / copy / save). |
| `PlayerActivity.kt` | Own `Activity` (not Compose) around media3 `PlayerView`; icon tool row, lock, rotate, immersive mode, pickers, FFmpeg renderers. |
| `Index.kt` | `Indexer` - crawl, `index.jsonl`, `Snap` lookup tables, `search`, `matchTitles`, `matchRelease`, progress state, `rebuildAndWait` for the worker. |
| `IndexWorker.kt` | WorkManager periodic (24 h) background re-index. |
| `Tmdb.kt` | TMDB API (`lookup`, `list`, cast, recommendations, trailer) and `MetaRepo` (memory + disk cache, `releaseKey`). |
| `Net.kt` | OkHttp client, directory parsing (jsoup), `listDir` / `folder` with caches. |
| `Models.kt` | `Movie`, `Meta` (incl. release `date`), `DirEntry`, `Folder`, `Names` (title/year/season parsing). |
| `Store.kt` | SharedPreferences + files: servers, roots, My List, positions, recents, search history, flags, meta cache (one file per title in cacheDir/meta). TMDB key: user override > BuildConfig secret > built-in obfuscated default. |
| `Updater.kt` / `UpdatePrompt.kt` | Self-update from GitHub Releases (see below). |
| `SettingsUi.kt` | Settings screen. |

## Decisions and why
- **TV freezing fix (branch perf-tv, now merged):** the freeze came from parsing the index and deduping 40k items on the
  main thread, crawling on every launch, recomposing the whole Home on every focus change, and rewriting the whole meta
  cache on every put. Fixes: `Snap` lookup tables built once, search in `produceState` on `Dispatchers.Default`, crawl only
  when index > 24 h, hero state read only by `HeroLayer`/`HeroTextLayer`, per-file meta cache, lower TV parallelism.
- **Rows use TMDB lists matched to the library**, not per-title genre data, because enriching thousands of library titles
  with TMDB calls is too expensive. Trade-off: only titles whose name equals the TMDB title are matched.
- **Sorting by release date** uses cached `Meta.date`, else the year parsed from the folder name (`releaseKey`).
  Titles never opened have no TMDB date until their poster loads once.
- **Tools row is our own view** because the stock media3 `exo_extra_controls` row clips buttons off-screen on
  phones. In portrait the title moves below the row (`applyOverlayLayout`). The row itself is styled per
  orientation in `restyleToolRow()`: landscape keeps the original compact top-right pill (plenty of width there);
  portrait switches to an MX Player-style full-width strip with the icons spread evenly (`weight = 1` each) so
  they are not squeezed into one corner, with a right margin that clears the lock button's circle.
- **Pinch-to-zoom** is a `ScaleGestureDetector` applied as `scaleX`/`scaleY` on the `PlayerView` itself (1x-3x),
  not a change to ExoPlayer's `resizeMode`/`AspectRatioFrameLayout` - simplest way to get a smooth, continuous
  zoom without fighting the letterbox/crop logic. It resets to 1x on cycling picture-fit (`cycleFit()`) and on
  every `onMediaItemTransition`, so it never carries over oddly into a video of a different aspect ratio. A short
  `pinching` flag suppresses the swipe-for-brightness/volume gesture and the tap-to-toggle-controls gesture while
  two fingers are down (and briefly after, so lifting one finger of a pinch doesn't register as a tap).
- **FFmpeg decoders:** `com.github.anilbeesetti.nextlib:nextlib-media3ext:0.7.0` from **JitPack** (`settings.gradle.kts`).
  Version mapping matters: nextlib 0.7.0 = media3 1.3.1 (0.8.x = 1.4/1.5, newer need newer media3 + compileSdk).
  `io.github.anilbeesetti:...` coordinates only exist for much newer versions.
- **Background indexing** via WorkManager (survives reboot, no boot receiver needed). Android may delay it on sleeping
  devices and limits a run to ~10 minutes; the previous index is kept on failure.
- **Signing:** `app/ctgplay.jks` (JKS, RSA 2048, SHA256withRSA, v1+v2+v3 enabled, passwords in `app/build.gradle.kts`).
  GitHub runners otherwise generate a new debug key every run, which makes updates fail with "conflicts with an existing
  package". An earlier PKCS12 key generated with a new JDK produced "package appears to be invalid" on the owner's phone,
  hence JKS + explicit schemes. `debug` build type uses this config.
- **Versioning:** `versionCode = GITHUB_RUN_NUMBER`, `versionName = 1.0.<run>`; release tag `v1.0.<run>`. The app
  compares the tag's last number with `BuildConfig.VERSION_CODE`.
- **Updater:** `GET api.github.com/repos/shohanurshihab/ctg-play/releases/latest` (repo must stay public), downloads the
  `.apk` asset to `filesDir/update/CtgPlay-<n>.apk` (size-checked, kept for reuse, cleaned when <= installed version),
  installs through `PackageInstaller` sessions; `InstallReceiver` receives the status (asks for confirmation, reports
  success / failure into `Updater.status`). Falls back to `ACTION_VIEW` + FileProvider if a session can't be created.
  Needs `REQUEST_INSTALL_PACKAGES` and the user's "install unknown apps" permission.
  **`USER_ACTION_NOT_REQUIRED` is deliberately not set** (it was for API 31+ before): that flag lets Android replace
  the running foreground app silently and instantly the moment the session commits, with no visible step and no
  guaranteed relaunch afterward - from the user's side the app just vanishes and may not come back on its own. The
  confirmation screen is a small bit of friction but it is what gets the app relaunched reliably. `Store.pendingUpdateVersion`
  is set right before the session commits and checked in `MainActivity.onCreate` so that even a bare relaunch (no
  confirmation screen seen, or a slow OEM) still shows "Updated to version X" once, instead of silence either way.
- **Built-in TMDB key** is XOR + Base64 in `Store.defaultKey()` (obfuscation only, not security). It was missing earlier
  because the key only came from the GitHub secret `TMDB_API_KEY`, which was never set.

## Session 3 changes (branch `fix/perf-player-update-search`) - NOT yet compiled or tested
Written without an Android SDK, so the first CI run and a test on the real TV are the real check.
- **Launch lag root cause:** Home "Latest releases" and the empty Search view did `items.sortedByDescending { MetaRepo.releaseKey(it) }`;
  `releaseKey` defaulted to reading the per-title meta file from disk, once per sort comparison (over 1M file reads for 40k
  titles). Now `Indexer.latest(n)` computes each key once from memory only (`disk = false`) and caches the result per index.
  Never sort the whole index with a disk-backed selector again.
- **Rows:** `HomeRows` saves TMDB candidate lists to `filesDir/rows/` (12 h; an old copy is used if TMDB fails). The cache key is
  `tv|title`, not the request text (that contains today's date). At most 2 list downloads run at once. `CategoryRow` and the
  Latest row keep their previous list while refreshing instead of `produceState` resetting to empty on every index revision.
- **Index load** no longer re-dedupes (the saved file is already deduped).
- **Search:** on TV it runs only when the keyboard's Search button is pressed (`submitted` state); on phone it waits 350 ms after
  typing. All words must match (`Indexer.search(q, limit)`); limits 60 (TV) / 120 (phone).
- **Update speed:** `ndk.abiFilters` = arm64-v8a + armeabi-v7a (the FFmpeg libs made the APK huge). Download state is only written
  when the percent changes. The debug build type is now `isDebuggable = false` (faster runtime; same signing key).
- **Update reopen:** Android kills the app during a self-update and does not relaunch it. `AppUpdatedReceiver`
  (`MY_PACKAGE_REPLACED`) tries `startActivity`, and also posts a high-priority "Tap to open" notification with a full-screen
  intent, because Android 10+ blocks background activity starts. Needs POST_NOTIFICATIONS on 13+ (requested on phones when
  Install is pressed). Best effort: confirm on the real TV and phone.
- **Player pinch:** `pinching` is set on `ACTION_POINTER_DOWN` (second finger) and cleared 150 ms after the last finger lifts; the
  gesture detector gets a CANCEL so no brightness/volume swipe starts. Zoom range is now 0.5x-3x and snaps to 1x within 7%.
- **Player portrait layout:** `topInset` (max of display cutout and status bar, from a window-insets listener) puts the title and
  lock button below the notch; `placeToolRow()` puts the tool row under the title (follows 1-3 title lines) and the lock button.
  Landscape is unchanged.
- **Still open:** R8/minify (skipped, untestable here), moving the signing key and passwords from the public repo into GitHub
  Secrets, and checking the new notification permission flow on a real device.

## Session 4 (branch `work`, shipped as one release)
- **Player:** `addAssistViews()` / `updateAssists()` (1 s ticker, started in `startPlayback`, stopped in `onStop`).
  Skip intro = fixed jump (`Store.introSeconds`, Settings button cycles 60/85/90/120) shown for series playlists
  (`urls.size > 1`) between 4 s and 4 min. Next-episode card appears when `autoNext` is on, there is a next item and
  < 10 s remain; Cancel sets `setPauseAtEndOfMediaItems(true)` for that episode only (reset on every transition).
- **Library filters** (`LibraryScreen`, `FiltersDialog`): genre / decade / rating filter over the folder's titles using
  `MetaRepo.peek` (memory only). A `LaunchedEffect` warms `MetaRepo.get` for all titles while the dialog is open or a filter is
  active, bumping `loaded` every 8 titles to recompute. Genres are split from `Meta.genres` (" • ", max 3 per title).
- **Performance:** Coil disk cache 150 MB (`cacheDir/img`, `respectCacheHeaders(false)`), `PosterCard` draws its border only
  while focused and shares one `RoundedCornerShape`, poster rows have `contentType`. **R8** is on for the `debug` build type
  (`isMinifyEnabled`, `isShrinkResources`) with `-dontobfuscate` and keep rules in `app/proguard-rules.pro` (our package,
  nextlib JNI classes, media3 decoder classes). Shrink-only was chosen so a reflection problem cannot brick an installed app
  (a broken build can't update itself; downgrades need an uninstall). If a library misbehaves after a shrink, add a `-keep`.
- Not compiled-and-run on a device by the agent; CI compile + R8 passed.

## Update check fallback (session 3, later)
- Symptom: old installs showed "No update information found (403)". The app called `api.github.com/.../releases/latest`
  anonymously; GitHub allows only 60 such requests per hour per IP, and shared connections (CGNAT, ISPs) exhaust it.
- Fix: `Updater.check()` tries the API, and on any non-success falls back to `https://github.com/<repo>/releases/latest`
  (follows the redirect to `/releases/tag/<tag>`, no rate limit) and builds the download URL
  `.../releases/download/<tag>/CtgPlay.apk` (the workflow always names the asset CtgPlay.apk; size is unknown, so the size
  check is skipped). Installs older than this fix still use the API only and must be updated once by hand from the Releases page.

## Releases from session 3 and how to verify them
- v1.0.33: performance, update-reopen, player and TV-search work (see "Session 3 changes"). v1.0.35: adds the update-check
  fallback. The user confirmed everything works on their devices.
- **APK size 36.8 MB -> 20.6 MB:** `ndk.abiFilters` keeps only arm64-v8a and armeabi-v7a, which removes the x86/x86_64 copies of the
  FFmpeg native libraries (the bulk of the saving; the parts were not measured separately).
- **What that costs:** x86 / x86_64 devices (PC emulators, some Intel TV boxes, Chromebooks) may not install or may crash when the
  player loads its decoders. To restore them, add `"x86"` and `"x86_64"` to the list in `app/build.gradle.kts`. The installed build is
  also no longer debuggable (`isDebuggable = false` on the debug type), so no debugger can attach. No features were removed.
- **Testing the in-app update:** it needs two releases. Install release N, push any change to `main` (release N+1 is created), then
  on the device fully close and reopen the app: the "Update available" popup shows (or Settings > App updates > Check for updates).
  After confirming, the app should reopen, or show "CTG Play was updated - tap to open", plus an "Updated to version" toast.
  Not yet observed on a real device: the reopen/notification part. If it fails, note the Android version and device here.
- **CI with a token:** a fine-grained PAT needs Contents read/write to push, and Actions read/write to dispatch builds or read runs
  (Contents alone gets 403 on `/dispatches`). Fast-forwarding `main` is done with a plain `git push HEAD:main`; the `/merges` API
  needs Contents write too. Branch builds do not publish releases; only pushes to `main` do. Revoke tokens after use.
- **Sandbox note:** `github.com` was unreachable for the first few minutes of a session, then worked; retry before assuming it is blocked.

## Session 5: Fliz rename, per-track software decoding, focus glow, remote config
Built from `Fliz_implementation_handoff.md` (the edits it listed had never been pushed, so everything was redone). CI compile passed;
not yet run on a device.
- **Rename:** launcher label, TV nav brand, welcome text, update notification and the downloaded file (`Fliz-<n>.apk`) now say Fliz.
  Unchanged on purpose: `applicationId com.ctgplay.app`, the `ctgplay` SharedPreferences name, the XOR key, `ctgplay.jks`, the
  Gradle project name, and media-server labels ("CTG Hall").
- **Release asset name (NOT done):** the workflow still publishes `CtgPlay.apk`. Pushing `.github/workflows/build.yml` needs a token
  with the Workflows permission. The prepared change publishes both `Fliz.apk` and `CtgPlay.apk` (old installs' web fallback asks
  for `CtgPlay.apk`); until then `Updater.viaWeb` HEAD-checks `Fliz.apk` and falls back to `CtgPlay.apk`.
- **Software decoders per track:** default is hardware only. `SelectiveFfmpegFactory` (bottom of `PlayerActivity.kt`) adds the FFmpeg
  audio and/or video renderer on top of the default factory (nextlib's `NextRenderersFactory` is final in 0.7.0 and always adds
  both). Audio is enabled automatically when `onTracksChanged` shows audio tracks but none playable (the "video, no sound" case; it
  does not raise an error), or on a decoder error whose renderer format is audio. Video is enabled only on a video decoder error.
  Each kind is switched on at most once per viewing (`sessionSoftAudio/Video`), stays on for the rest of the playlist, is never
  saved, and the player is rebuilt via `restartPlayer()` at the same position with the same track choices (`savedTrackParams`).
- **SW helper button:** chip icon beside Audio in the tool row (gold when on, by hand or automatically); the More-menu entry is gone.
  Tapping it toggles the saved `Store.softDecoders` override (software audio + video for everything) and restarts in place.
- **Focus glow:** `Modifier.focusGlow(focused, corner)` in `Theme.kt` (gold halo + ring, drawn outside the element, apply before
  `.clip`) on NavTab, FocusButton, Chip, FocusRow, FolderTile and PosterCard. Player icon buttons and the lock button got a white
  ring and a 1.2x scale on focus.
- **Remote config:** `RemoteConfig.kt` + `config.json` at the repo root (default URL is its raw GitHub address; Settings > Remote
  config can override the URL or refresh now). Fields: `version`, `refresh_hours` (1-168, default 6), `servers[{name,url}]`,
  `tmdb_api_key`, `features{}` (next_episode_card, skip_intro, library_filters, auto_soft_fallback; unmentioned = on). The last good
  copy is stored in SharedPreferences; a missing/invalid/unreachable file never breaks the app. **Precedence:** the user's own server
  list REPLACES the config list (first server a user adds starts their own list); the user's TMDB key beats the config key, which beats
  the built-in key. The shipped `tmdb_api_key` is empty (the repo is public: anything in `config.json` is readable by everyone).
- **Not verified on a device:** automatic audio fallback on a real "no audio" file, whether FFmpeg audio keeps the picture smooth,
  focus visibility from the couch, config precedence with a user list.

## Session 5b: low-RAM box fixes (after testing on a 1 GB TV box)
- **Root cause of the stutter:** the old `Store.softDecoders` defaulted to ON (`getBoolean("softdec", true)`), so FFmpeg video
  was always registered. Replaced by `Store.softMode` (key `softmode`, default 0): 0 automatic, 1 audio always, 2 audio + video
  always. The old key is intentionally ignored, which resets everyone to automatic. The chip button and Settings cycle the 3 modes.
- **Low RAM (`memoryClass <= 192` or `isLowRamDevice`):** smaller ExoPlayer load control (10-25 s, 16 MB target), Coil memory cache
  7% instead of 15/25%, Coil memory cleared when the player starts and on `onTrimMemory(RUNNING_LOW)` in both activities.
- **Errors mid-playback:** the "Can't play this file / Open external player" dialog is `showError`, shown for any unhandled
  `PlaybackException`. Now transient ones (network, decoder init/failed, audio write, unspecified) get two quiet restarts from the same
  position first (`tryAutoRetry`; counter resets after 2 minutes of good playback); the dialog also has "Try again".
- **Controller focus:** `strengthenControllerFocus()` gives prev / rewind / play-pause / forward / next a gold disc, white ring and
  1.3x scale while focused.

## Open items after session 5 (as of v1.0.44)
- Release asset still `CtgPlay.apk`: apply `workflow-fliz-asset.patch` (publishes `Fliz.apk` and `CtgPlay.apk`); needs a token with the
  Workflows permission or a manual edit on GitHub. The app handles both names.
- Feature flags beyond the four in `config.json` (next_episode_card, skip_intro, library_filters, auto_soft_fallback): the owner chose
  "something else" and has not said which. Ask before adding more.
- Possible doubled / overlapping subtitle text seen in one photo (could be camera blur); not investigated.
- Everything from sessions 3 to 5 compiles in CI but has only been partly tested on the owner's devices (1 GB RAM TV box, phone).
  Still unconfirmed: automatic audio fallback on a real "no sound" file, the new focus visibility, config precedence with a user list.
- Security: the signing key and its passwords are still in the public repo; access tokens used in these sessions must be revoked.

## Working on this repo
- No Android SDK in the agent sandbox: **compile only through CI**. Dispatch a build on a branch with
  `gh api -X POST repos/shohanurshihab/ctg-play/actions/workflows/build.yml/dispatches -f ref=<branch>` and poll the run.
  Release publishing only happens for `main`/`master`.
- Agent-sandbox quirks: `gh` GraphQL commands are blocked (use `gh api` REST), downloads of release assets / artifacts
  are blocked (the owner downloads APKs from Releases), the repo URL redirects to `CTG-Play` (harmless). Creating,
  editing or deleting *releases* is also blocked for this session type (`gh api -X DELETE .../releases/<id>` 403s)
  - old releases have to be deleted by hand from the GitHub Releases page.
- Every push to `main` creates a public release; use a feature branch for risky work and merge when CI is green.
- Test on a real TV: the owner's TV is the performance target. Phones are used for quick checks.
- Commit messages should end with the attribution lines the session requests.

## Open ideas / not done
0. **Candidates discussed at the end of session 3 (not started, pick with the owner):** more speed (R8 minify + resource shrinking
   with keep rules for media3/nextlib; Baseline Profile; poster thumbnails sized to the card; persisting the search index in a
   faster binary format instead of JSONL; pre-warming the first rows); features (continue-watching sync across devices, subtitle
   style/size and delay, audio/subtitle language memory per show, next-episode auto-play with countdown, skip-intro, parental PIN
   or kid profiles, watched/unwatched marks, download queue with resume, cast/DLNA, voice search on TV, genre/year/rating
   filters in Library, "new episodes" badge, per-title notes in My List, backup/restore of My List and positions).
1. **Remote config:** a `config.json` in the repo (servers, TMDB key) fetched at startup (cached offline), so servers and
   keys can change without a new APK; user-set values should override.
2. Restrictions (password / per-user codes) were discussed for the web app only.
3. Web app: proxy usage reduction, Cloudflare Worker video range support, lite TV version.
4. Possible polish: poster-less row skeletons, per-title genre data for the library, ABI filters to shrink the APK,
   rotating the picture itself (currently Rotate turns the screen: landscape -> portrait -> auto).
5. Verify and, if good, merge the session 3 branch above (build via workflow_dispatch on the branch first).
6. Release hygiene: old releases signed with other/test keys pile up (v1.0.20-23 and similar); delete by hand from
   the GitHub Releases page since the agent sandbox can't do it (see "Agent-sandbox quirks" above).

## Timeline (condensed)
1. CtgPlay v2 built and delivered; FTP-Flix web app finished and deployed (GitHub Pages, Cloudflare Worker).
2. TV freezing -> performance branch (index/search off main thread, caches, lighter images) + player extras
   (audio picker, speed, fit, +85 s, PiP).
3. Built-in TMDB key, progress bar, daily WorkManager indexing, in-app updates with release publishing.
4. Player UI reworked (tools row, icons, lock icon, title, immersive, rotate), FFmpeg decoders, search history,
   release-date sorting, Netflix-style rows, file menu (play with / details / share), update prompt, install via
   PackageInstaller, key fixes ("package invalid", "conflicts with an existing package").
5. Update flow fixed: stopped silencing the install confirmation (`USER_ACTION_NOT_REQUIRED` removed) since that
   silently killed the running app with no visible step and no guaranteed relaunch; added a "Updated to version X"
   toast on next open as a backstop either way. Portrait player toolbar redone as an MX Player-style full-width
   strip (landscape kept as-is). Added pinch-to-zoom on the player (1x-3x).
