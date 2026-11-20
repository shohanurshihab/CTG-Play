# CTG Play Python GUI

A desktop library for browsing CTG directory servers, searching every server together,
viewing poster-style cards, and choosing a server plus media player for playback.

## Setup

```bash
cd python_gui
pip install -r requirements.txt
python app.py
```

The app rebuilds a unified library in the background. Search covers all indexed servers,
duplicate titles are combined into one card, and Play lets you choose the server and player.
Player choices include VLC or MPV when detected, system default, and a custom command
configured in Settings.

Settings can also store the TMDB API key and add servers. Custom player commands use
`{url}` as the video URL placeholder.
