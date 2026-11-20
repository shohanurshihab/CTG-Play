# CTG Play Web

A dependency-free HTML/CSS/JavaScript version of CTG Play.

## Run

Serve the folder over HTTP:

```bash
cd webapp
python -m http.server 8080
```

Open `http://localhost:8080`.

## Features

- Unified search across every configured server
- Deduplicated poster-style title cards
- Server and episode choices
- In-app HTML5 player
- Android external-player intents for VLC, MX Player, and VLC
- Share support
- My List and watched state in local storage
- Optional TMDB posters and descriptions
- Add/remove servers and rebuild the search index
- Installable PWA shell

The directory servers must allow browser cross-origin requests. If they do not,
the app should be served from the same origin or through a CORS-compatible reverse proxy.
