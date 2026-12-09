# CTG Play - hand-off notes for the next developer / agent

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
- **Tools row is our own view at the top right** because the stock media3 `exo_extra_controls` row clips buttons
  off-screen on phones. In portrait the title moves below the row (`applyOverlayLayout`).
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
- **Built-in TMDB key** is XOR + Base64 in `Store.defaultKey()` (obfuscation only, not security). It was missing earlier
  because the key only came from the GitHub secret `TMDB_API_KEY`, which was never set.

## Working on this repo
- No Android SDK in the agent sandbox: **compile only through CI**. Dispatch a build on a branch with
  `gh api -X POST repos/shohanurshihab/ctg-play/actions/workflows/build.yml/dispatches -f ref=<branch>` and poll the run.
  Release publishing only happens for `main`/`master`.
- Agent-sandbox quirks: `gh` GraphQL commands are blocked (use `gh api` REST), downloads of release assets / artifacts
  are blocked (the owner downloads APKs from Releases), the repo URL redirects to `CTG-Play` (harmless).
- Every push to `main` creates a public release; use a feature branch for risky work and merge when CI is green.
- Test on a real TV: the owner's TV is the performance target. Phones are used for quick checks.
- Commit messages should end with the attribution lines the session requests.

## Open ideas / not done
1. **Remote config:** a `config.json` in the repo (servers, TMDB key) fetched at startup (cached offline), so servers and
   keys can change without a new APK; user-set values should override.
2. Restrictions (password / per-user codes) were discussed for the web app only.
3. Web app: proxy usage reduction, Cloudflare Worker video range support, lite TV version.
4. Possible polish: poster-less row skeletons, per-title genre data for the library, ABI filters to shrink the APK,
   rotating the picture itself (currently Rotate turns the screen: landscape -> portrait -> auto).
5. Release hygiene: old test releases v1.0.20-v1.0.23 are signed with other keys (v1.0.20/21) and can be deleted.

## Timeline (condensed)
1. CtgPlay v2 built and delivered; FTP-Flix web app finished and deployed (GitHub Pages, Cloudflare Worker).
2. TV freezing -> performance branch (index/search off main thread, caches, lighter images) + player extras
   (audio picker, speed, fit, +85 s, PiP).
3. Built-in TMDB key, progress bar, daily WorkManager indexing, in-app updates with release publishing.
4. Player UI reworked (tools row, icons, lock icon, title, immersive, rotate), FFmpeg decoders, search history,
   release-date sorting, Netflix-style rows, file menu (play with / details / share), update prompt, install via
   PackageInstaller, key fixes ("package invalid", "conflicts with an existing package").
