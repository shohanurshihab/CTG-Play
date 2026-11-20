const DEFAULT_SERVERS = [
  { name: "CTG Hall", url: "https://ctghall.com/Data/" },
  { name: "CTG Fun", url: "https://media.ctgfun.com/" },
];

const VIDEO_EXTENSIONS = /\.(mkv|mp4|avi|m4v|mov|webm|ts|wmv|mpg|mpeg)$/i;
const SUBTITLE_EXTENSIONS = /\.(srt|vtt|ass|ssa)$/i;
const EXCLUDED = new Set(["games", "softwares", "software", "apps", "android", "ebooks", "books", "music", "songs", "pictures", "wallpapers"]);
const YEAR_RE = /(?<!\d)((?:19[2-9]|20[0-3])\d)(?!\d)/;
const QUALITY_RE = /\b(2160p|1080p|720p|480p|4k|web-?rip|web-?dl|blu-?ray|brrip|bdrip|hdrip|hdtv|dvdrip|x264|x265|h264|hevc|aac)\b/i;

const store = {
  get(key, fallback) {
    try {
      const value = localStorage.getItem(key);
      return value === null ? fallback : JSON.parse(value);
    } catch {
      return fallback;
    }
  },
  set(key, value) {
    localStorage.setItem(key, JSON.stringify(value));
  },
};

const state = {
  servers: store.get("servers", DEFAULT_SERVERS),
  myList: store.get("myList", []),
  watched: store.get("watched", []),
  tmdbKey: store.get("tmdbKey", ""),
  index: new Map(),
  selected: null,
  metaCache: new Map(),
  crawling: false,
};

const el = id => document.getElementById(id);

function norm(value) {
  return (value || "").toLowerCase().replace(/[^a-z0-9]/g, "");
}

function parseTitle(name, isDir = false) {
  const raw = decodeURIComponent(name).replace(/\/$/, "");
  const base = isDir ? raw : raw.replace(/\.[^.]*$/, "");
  const cleaned = base.replace(/[._]/g, " ");
  const yearMatch = cleaned.match(YEAR_RE);
  const qualityMatch = cleaned.match(QUALITY_RE);
  const cut = yearMatch?.index ?? qualityMatch?.index ?? cleaned.length;
  let title = cleaned.slice(0, cut).replace(/[\[\]()]/g, " ").replace(/\s+/g, " ").trim(" -");
  return { title: title || base, year: yearMatch?.[1] || null };
}

function looksLikeTitle(name) {
  return YEAR_RE.test(name) || /tmdb-?\d+/i.test(name);
}

async function fetchDirectory(url) {
  const response = await fetch(url, { headers: { "Accept": "text/html" } });
  if (!response.ok) throw new Error(`HTTP ${response.status}`);
  const html = await response.text();
  const doc = new DOMParser().parseFromString(html, "text/html");
  const base = url.endsWith("/") ? url : `${url}/`;
  const entries = [];

  for (const anchor of doc.querySelectorAll("a[href]")) {
    const href = anchor.getAttribute("href") || "";
    if (!href || href.startsWith("#") || href.startsWith("?") || href === "../" || href === ".." || href === "./") continue;
    const absolute = new URL(href, base).href;
    if (!absolute.startsWith(base)) continue;
    const path = new URL(absolute).pathname;
    const isDir = href.endsWith("/") || absolute.endsWith("/");
    const name = decodeURIComponent(path.replace(/\/$/, "").split("/").pop() || "");
    if (!name) continue;
    entries.push({ name, url: absolute, isDir });
  }
  return entries;
}

async function buildIndex() {
  if (state.crawling) return;
  state.crawling = true;
  el("rebuildBtn").disabled = true;
  el("statusText").textContent = "Building unified library...";
  const found = new Map();
  const visited = new Set();
  let pages = 0;

  async function visit(url, depth, server) {
    if (visited.has(url) || found.size >= 12000) return;
    visited.add(url);
    let entries;
    try {
      entries = await fetchDirectory(url);
    } catch {
      return;
    }
    pages++;
    if (pages % 5 === 0) el("statusText").textContent = `Scanning ${server.name}: ${pages} folders, ${found.size} titles`;

    const videos = entries.filter(entry => !entry.isDir && VIDEO_EXTENSIONS.test(entry.name));
    if (videos.length) {
      const folderName = decodeURIComponent(new URL(url).pathname.replace(/\/$/, "").split("/").pop() || "");
      const parsed = parseTitle(folderName, true);
      const key = `${norm(parsed.title)}|${parsed.year || ""}`;
      const movie = found.get(key) || {
        key,
        title: parsed.title,
        year: parsed.year,
        servers: {},
        url,
      };
      const subs = entries.filter(entry => !entry.isDir && SUBTITLE_EXTENSIONS.test(entry.name));
      for (const subEntry of entries.filter(entry => entry.isDir && /^(subs?|subtitles)$/i.test(entry.name))) {
        try {
          const subEntries = await fetchDirectory(subEntry.url);
          subs.push(...subEntries.filter(entry => !entry.isDir && SUBTITLE_EXTENSIONS.test(entry.name)));
        } catch {}
      }
      movie.servers[server.name] = {
        url,
        videos: videos.map(video => ({ name: video.name, url: video.url })),
        subs: subs.map(sub => ({ name: sub.name, url: sub.url })),
      };
      found.set(key, movie);
      return;
    }

    for (const entry of entries) {
      if (found.size >= 12000) break;
      if (!entry.isDir) {
        if (!VIDEO_EXTENSIONS.test(entry.name)) continue;
        const parsed = parseTitle(entry.name, false);
        const key = `${norm(parsed.title)}|${parsed.year || ""}`;
        const movie = found.get(key) || {
          key,
          title: parsed.title,
          year: parsed.year,
          servers: {},
          url: entry.url,
        };
        movie.servers[server.name] = {
          url: entry.url,
          videos: [{ name: entry.name, url: entry.url }],
          subs: [],
        };
        found.set(key, movie);
      } else if (!EXCLUDED.has(entry.name.toLowerCase()) && depth < 6) {
        if (looksLikeTitle(entry.name)) {
          const parsed = parseTitle(entry.name, true);
          const key = `${norm(parsed.title)}|${parsed.year || ""}`;
          const movie = found.get(key) || {
            key,
            title: parsed.title,
            year: parsed.year,
            servers: {},
            url: entry.url,
          };
          try {
            const details = await fetchDirectory(entry.url);
            const videos = details.filter(item => !item.isDir && VIDEO_EXTENSIONS.test(item.name));
            const subs = details.filter(item => !item.isDir && SUBTITLE_EXTENSIONS.test(item.name));
            if (videos.length) {
              movie.servers[server.name] = {
                url: entry.url,
                videos: videos.map(video => ({ name: video.name, url: video.url })),
                subs: subs.map(sub => ({ name: sub.name, url: sub.url })),
              };
              found.set(key, movie);
            }
          } catch {}
        } else {
          await visit(entry.url, depth + 1, server);
        }
      }
    }
  }

  await Promise.all(state.servers.map(server => visit(server.url, 0, server)));
  state.index = found;
  state.crawling = false;
  el("rebuildBtn").disabled = false;
  el("statusText").textContent = `${found.size} titles indexed`;
  renderCards();
}

function renderCards() {
  const query = norm(el("searchInput").value);
  const movies = [...state.index.values()]
    .filter(movie => !query || norm(movie.title).includes(query))
    .sort((a, b) => a.title.localeCompare(b.title));
  const grid = el("cardGrid");
  grid.replaceChildren();

  if (!movies.length) {
    const empty = document.createElement("p");
    empty.textContent = state.index.size ? "No titles match your search." : "No titles indexed yet.";
    empty.style.gridColumn = "1 / -1";
    empty.style.color = "var(--muted)";
    grid.append(empty);
    return;
  }

  for (const movie of movies.slice(0, 300)) {
    const card = document.createElement("article");
    card.className = "posterCard";
    card.tabIndex = 0;
    card.innerHTML = `
      <div class="poster"><span>${escapeHtml(movie.title)}</span></div>
      <div class="cardCopy">
        <strong>${escapeHtml(movie.title)}</strong>
        <small>${movie.year ? `${escapeHtml(movie.year)} · ` : ""}${Object.keys(movie.servers).length} server${Object.keys(movie.servers).length === 1 ? "" : "s"}</small>
      </div>`;
    card.addEventListener("click", () => openDetails(movie));
    card.addEventListener("keydown", event => {
      if (event.key === "Enter") openDetails(movie);
    });
    grid.append(card);
    loadPoster(movie, card);
  }
}

async function loadPoster(movie, card) {
  const meta = await fetchMovieMeta(movie);
  if (!meta?.poster) return;
  const poster = card.querySelector(".poster");
  if (!poster) return;
  poster.replaceChildren();
  const image = document.createElement("img");
  image.src = meta.poster;
  image.alt = movie.title;
  poster.append(image);
  if (state.selected?.key === movie.key) updateDetailPoster(meta);
}

async function fetchMovieMeta(movie) {
  if (!state.tmdbKey) return null;
  const cacheKey = `${movie.title}|${movie.year || ""}`;
  let meta = state.metaCache.get(cacheKey);
  if (!meta) {
    try {
      const kind = /series|season|episode/i.test(movie.title) ? "tv" : "movie";
      const params = new URLSearchParams({
        api_key: state.tmdbKey,
        query: movie.title,
        include_adult: "false",
      });
      if (movie.year) params.set(kind === "tv" ? "first_air_date_year" : "year", movie.year);
      const response = await fetch(`https://api.themoviedb.org/3/search/${kind}?${params}`);
      if (!response.ok) return null;
      const data = await response.json();
      if (!data.results?.length) return null;
      const item = data.results[0];
      meta = {
        title: item.title || item.name,
        overview: item.overview || "",
        poster: item.poster_path ? `https://image.tmdb.org/t/p/w342${item.poster_path}` : "",
        backdrop: item.backdrop_path ? `https://image.tmdb.org/t/p/w780${item.backdrop_path}` : "",
      };
      state.metaCache.set(cacheKey, meta);
    } catch {
      return null;
    }
  }
  return meta;
}

function openDetails(movie) {
  state.selected = movie;
  el("detailTitle").textContent = movie.title;
  el("detailMeta").textContent = `${movie.year || ""}${movie.year ? " · " : ""}${Object.keys(movie.servers).length} server${Object.keys(movie.servers).length === 1 ? "" : "s"}`;
  el("detailOverview").textContent = "";
  el("detailPoster").removeAttribute("src");
  el("detailPoster").alt = movie.title;
  el("listBtn").textContent = state.myList.some(item => item.key === movie.key) ? "Remove from My List" : "+ My List";
  el("watchedBtn").textContent = isWatched(movie) ? "Remove watched" : "Mark watched";
  el("detailDialog").showModal();
  fetchMovieMeta(movie).then(meta => meta && updateDetailPoster(meta));
}

function updateDetailPoster(meta) {
  if (meta.poster) el("detailPoster").src = meta.poster;
  if (meta.overview) el("detailOverview").textContent = meta.overview;
}

function isWatched(movie) {
  return Object.values(movie.servers).some(server =>
    server.videos.some(video => state.watched.includes(video.url))
  );
}

function showPlayChoices() {
  if (!state.selected) return;
  const container = el("serverChoices");
  container.replaceChildren();

  for (const [serverName, server] of Object.entries(state.selected.servers)) {
    const box = document.createElement("section");
    box.className = "serverChoice";
    box.innerHTML = `<h3>${escapeHtml(serverName)}</h3>`;
    const actions = document.createElement("div");
    actions.className = "choiceActions";

    for (const video of server.videos) {
      const label = server.videos.length > 1 ? video.name : "Play";
      const group = document.createElement("div");
      group.innerHTML = `<strong>${escapeHtml(label)}</strong>`;
      group.style.flex = "1 1 180px";

      const inApp = makeChoiceButton("In app", () => playInApp(video, server));
      const vlc = makeChoiceButton("VLC", () => openExternal(video.url, "vlc"));
      const mx = makeChoiceButton("MX Player", () => openExternal(video.url, "mx"));
      const browser = makeChoiceButton("Browser", () => openExternal(video.url, "browser"));
      group.append(inApp, vlc, mx, browser);
      actions.append(group);
    }
    box.append(actions);
    container.append(box);
  }

  el("playDialog").showModal();
}

function makeChoiceButton(label, handler) {
  const button = document.createElement("button");
  button.className = "secondaryButton";
  button.textContent = label;
  button.addEventListener("click", handler);
  return button;
}

function playInApp(video, server) {
  const player = el("videoPlayer");
  player.replaceChildren();
  player.src = video.url;
  for (const subtitle of server.subs || []) {
    const track = document.createElement("track");
    track.src = subtitle.url;
    track.kind = "subtitles";
    track.label = subtitle.name;
    track.default = (server.subs || []).indexOf(subtitle) === 0;
    player.append(track);
  }
  el("playDialog").close();
  el("videoDialog").showModal();
  player.play().catch(() => {});
}

function openExternal(url, player) {
  if (player === "browser") {
    window.open(url, "_blank", "noopener");
    return;
  }
  const encoded = encodeURI(url);
  if (player === "vlc") {
    const intent = androidIntent(encoded, "org.videolan.vlc");
    window.location.href = intent;
  } else if (player === "mx") {
    const intent = androidIntent(encoded, "com.mxtech.videoplayer.ad");
    window.location.href = intent;
  }
}

function androidIntent(url, packageName) {
  const parsed = new URL(url);
  return `intent://${parsed.host}${parsed.pathname}${parsed.search}#Intent;scheme=${parsed.protocol.replace(":", "")};package=${packageName};S.browser_fallback_url=${encodeURIComponent(url)};end`;
}

async function shareSelected() {
  if (!state.selected) return;
  const server = Object.values(state.selected.servers)[0];
  const url = server?.videos[0]?.url;
  if (!url) return;
  if (navigator.share) {
    await navigator.share({ title: state.selected.title, url }).catch(() => {});
  } else {
    await navigator.clipboard?.writeText(url);
  }
}

function toggleMyList() {
  if (!state.selected) return;
  const key = state.selected.key;
  const exists = state.myList.some(item => item.key === key);
  state.myList = exists
    ? state.myList.filter(item => item.key !== key)
    : [state.selected, ...state.myList];
  store.set("myList", state.myList);
  el("listBtn").textContent = exists ? "+ My List" : "Remove from My List";
}

function toggleWatched() {
  if (!state.selected) return;
  const urls = Object.values(state.selected.servers).flatMap(server =>
    server.videos.map(video => video.url)
  );
  const watched = isWatched(state.selected);
  if (watched) {
    state.watched = state.watched.filter(url => !urls.includes(url));
  } else {
    state.watched = [...new Set([...state.watched, ...urls])];
  }
  store.set("watched", state.watched);
  el("watchedBtn").textContent = watched ? "Mark watched" : "Remove watched";
  renderCards();
}

function renderServerSettings() {
  const list = el("serverSettingsList");
  list.replaceChildren();
  state.servers.forEach((server, index) => {
    const row = document.createElement("div");
    row.className = "serverSettingRow";
    row.innerHTML = `<span><strong>${escapeHtml(server.name)}</strong><br><small>${escapeHtml(server.url)}</small></span>`;
    const remove = document.createElement("button");
    remove.className = "secondaryButton";
    remove.textContent = "Remove";
    remove.addEventListener("click", () => {
      state.servers.splice(index, 1);
      store.set("servers", state.servers);
      renderServerSettings();
    });
    row.append(remove);
    list.append(row);
  });
}

function escapeHtml(value) {
  const span = document.createElement("span");
  span.textContent = value == null ? "" : String(value);
  return span.innerHTML;
}

function bindEvents() {
  el("searchInput").addEventListener("input", renderCards);
  el("rebuildBtn").addEventListener("click", buildIndex);
  el("homeBtn").addEventListener("click", () => {
    el("searchInput").value = "";
    renderCards();
  });
  el("detailClose").addEventListener("click", () => el("detailDialog").close());
  el("playClose").addEventListener("click", () => el("playDialog").close());
  el("settingsClose").addEventListener("click", () => el("settingsDialog").close());
  el("videoClose").addEventListener("click", () => {
    el("videoPlayer").pause();
    el("videoPlayer").removeAttribute("src");
    el("videoPlayer").load();
    el("videoDialog").close();
  });
  el("settingsBtn").addEventListener("click", () => {
    el("tmdbKey").value = state.tmdbKey;
    renderServerSettings();
    el("settingsDialog").showModal();
  });
  el("tmdbKey").addEventListener("change", () => {
    state.tmdbKey = el("tmdbKey").value.trim();
    store.set("tmdbKey", state.tmdbKey);
  });
  el("addServerBtn").addEventListener("click", () => {
    const name = el("serverName").value.trim();
    let url = el("serverUrl").value.trim();
    if (!name || !/^https?:\/\//i.test(url)) {
      alert("Enter a server name and an http(s) address.");
      return;
    }
    if (!url.endsWith("/")) url += "/";
    if (!state.servers.some(server => server.url === url)) {
      state.servers.push({ name, url });
      store.set("servers", state.servers);
      el("serverName").value = "";
      el("serverUrl").value = "";
      renderServerSettings();
    }
  });
  el("playBtn").addEventListener("click", showPlayChoices);
  el("listBtn").addEventListener("click", toggleMyList);
  el("watchedBtn").addEventListener("click", toggleWatched);
  el("shareBtn").addEventListener("click", shareSelected);
}

bindEvents();
buildIndex();

if ("serviceWorker" in navigator) {
  window.addEventListener("load", () => navigator.serviceWorker.register("./sw.js").catch(() => {}));
}
