import json
import os
import re
import shutil
import subprocess
import sys
import webbrowser
from pathlib import Path
from urllib.parse import unquote, urljoin, urlparse

import requests
from bs4 import BeautifulSoup
from PySide6.QtCore import Qt, QThread, Signal
from PySide6.QtGui import QColor, QFont
from PySide6.QtWidgets import (
    QApplication,
    QDialog,
    QDialogButtonBox,
    QFrame,
    QGridLayout,
    QHBoxLayout,
    QLabel,
    QLineEdit,
    QMainWindow,
    QMenu,
    QMessageBox,
    QPushButton,
    QScrollArea,
    QSplitter,
    QVBoxLayout,
    QWidget,
)


DEFAULT_SERVERS = [
    ("CTG Hall", "https://ctghall.com/Data/"),
    ("CTG Fun", "https://media.ctgfun.com/"),
]
VIDEO_EXTENSIONS = {".mkv", ".mp4", ".avi", ".m4v", ".mov", ".webm", ".ts", ".wmv", ".mpg", ".mpeg"}
SUBTITLE_EXTENSIONS = {".srt", ".vtt", ".ass", ".ssa"}
YEAR_RE = re.compile(r"(?<!\d)((?:19[2-9]|20[0-3])\d)(?!\d)")
QUALITY_RE = re.compile(
    r"(?i)\b(2160p|1080p|720p|480p|4k|web-?rip|web-?dl|blu-?ray|brrip|bdrip|hdrip|hdtv|dvdrip|x264|x265|h264|hevc|aac)\b"
)
EXCLUDED_FOLDERS = {
    "games", "softwares", "software", "apps", "android", "ebooks", "books",
    "music", "songs", "pictures", "wallpapers",
}


def norm(value):
    return re.sub(r"[^a-z0-9]", "", value.lower())


def parse_title(name, is_dir):
    name = unquote(name)
    raw = name.rstrip("/")
    if not is_dir:
        raw = str(Path(raw).with_suffix(""))
    cleaned = raw.replace(".", " ").replace("_", " ")
    year_match = YEAR_RE.search(cleaned)
    year = year_match.group(1) if year_match else None
    quality_match = QUALITY_RE.search(cleaned)
    cut = year_match.start() if year_match else (quality_match.start() if quality_match else len(cleaned))
    title = re.sub(r"[\[\]()]", " ", cleaned[:cut])
    title = re.sub(r"\s+", " ", title).strip(" -")
    return title or raw, year


def server_name(url):
    return urlparse(url).netloc


class JsonStore:
    def __init__(self):
        self.path = Path.home() / ".ctgplay-python" / "library.json"
        self.path.parent.mkdir(parents=True, exist_ok=True)
        self.data = {
            "servers": DEFAULT_SERVERS,
            "my_list": [],
            "watched": [],
            "tmdb_key": "",
            "custom_player": "",
        }
        if self.path.exists():
            try:
                loaded = json.loads(self.path.read_text(encoding="utf-8"))
                self.data.update(loaded)
            except (json.JSONDecodeError, OSError):
                pass

    def save(self):
        self.path.write_text(json.dumps(self.data, ensure_ascii=False, indent=2), encoding="utf-8")

    def in_list(self, key):
        return any(item["key"] == key for item in self.data["my_list"])

    def toggle_list(self, item):
        key = item["key"]
        if self.in_list(key):
            self.data["my_list"] = [movie for movie in self.data["my_list"] if movie["key"] != key]
            changed = False
        else:
            self.data["my_list"].insert(0, item)
            changed = True
        self.save()
        return changed

    def watched(self, url):
        return url in self.data["watched"]

    def toggle_watched(self, url):
        if url in self.data["watched"]:
            self.data["watched"].remove(url)
            changed = False
        else:
            self.data["watched"].append(url)
            changed = True
        self.save()
        return changed


class DirectoryWorker(QThread):
    loaded = Signal(list, str)
    failed = Signal(str)

    def __init__(self, url):
        super().__init__()
        self.url = url

    def run(self):
        try:
            response = requests.get(
                self.url,
                headers={"User-Agent": "Mozilla/5.0 (compatible; CTGPlayPython/1.0)"},
                timeout=20,
            )
            response.raise_for_status()
            entries = []
            soup = BeautifulSoup(response.text, "html.parser")
            base = self.url if self.url.endswith("/") else self.url + "/"
            for anchor in soup.select("a[href]"):
                href = anchor.get("href", "")
                if not href or href.startswith(("?", "#", "../")) or href in ("./", ".."):
                    continue
                absolute = urljoin(base, href)
                if not absolute.startswith(base):
                    continue
                path = urlparse(absolute).path
                is_dir = href.endswith("/") or absolute.endswith("/")
                name = unquote(path.rstrip("/").rsplit("/", 1)[-1])
                if not name:
                    continue
                suffix = Path(name).suffix.lower()
                if not is_dir and suffix not in VIDEO_EXTENSIONS:
                    continue
                title, year = parse_title(name, is_dir)
                entries.append({
                    "name": name,
                    "url": absolute,
                    "is_dir": is_dir,
                    "title": title,
                    "year": year,
                })
            self.loaded.emit(entries, self.url)
        except Exception as exc:
            self.failed.emit(str(exc))


class UnifiedIndexWorker(QThread):
    progress = Signal(str)
    completed = Signal(dict)
    failed = Signal(str)

    def __init__(self, servers, max_depth=5, max_items=12000):
        super().__init__()
        self.servers = servers
        self.max_depth = max_depth
        self.max_items = max_items

    def run(self):
        found = {}
        visited = set()

        def list_directory(url):
            if url in visited:
                return []
            visited.add(url)
            response = requests.get(
                url,
                headers={"User-Agent": "Mozilla/5.0 (compatible; CTGPlayPython/1.0)"},
                timeout=15,
            )
            response.raise_for_status()
            soup = BeautifulSoup(response.text, "html.parser")
            entries = []
            base = url if url.endswith("/") else url + "/"
            for anchor in soup.select("a[href]"):
                href = anchor.get("href", "")
                if not href or href.startswith(("?", "#", "../")) or href in ("./", ".."):
                    continue
                absolute = urljoin(base, href)
                if not absolute.startswith(base):
                    continue
                path = urlparse(absolute).path
                is_dir = href.endswith("/") or absolute.endswith("/")
                name = unquote(path.rstrip("/").rsplit("/", 1)[-1])
                if not name:
                    continue
                entries.append((name, absolute, is_dir))
            return entries

        try:
            for server_name, server_url in self.servers:
                def visit(url, depth):
                    if len(found) >= self.max_items:
                        return
                    entries = list_directory(url)
                    if entries:
                        self.progress.emit(f"Scanning {server_name}: {len(found)} titles")

                    videos = [entry for entry in entries if not entry[2] and Path(entry[0]).suffix.lower() in VIDEO_EXTENSIONS]
                    if videos:
                        name = unquote(url.rstrip("/").rsplit("/", 1)[-1])
                        title, year = parse_title(name, True)
                        if title:
                            key = f"{norm(title)}|{year or ''}"
                            movie = found.setdefault(key, {
                                "key": key,
                                "title": title,
                                "year": year,
                                "servers": {},
                                "url": videos[0][1],
                            })
                            movie["servers"][server_name] = {
                                "url": url,
                                "videos": [{"name": n, "url": u} for n, u, _ in videos],
                            }
                        return

                    for name, absolute, is_dir in entries:
                        if len(found) >= self.max_items:
                            break
                        lower = name.lower()
                        if lower in EXCLUDED_FOLDERS:
                            continue
                        if is_dir:
                            if not is_dir:
                                continue
                            if lower in {"subs", "sub", "subtitles", "subtitle"}:
                                continue
                            if depth < self.max_depth:
                                year_match = YEAR_RE.search(name)
                                looks_like_title = bool(year_match) or bool(re.search(r"(?i)(tmdb-?\d+)", name))
                                if looks_like_title:
                                    title, year = parse_title(name, True)
                                    key = f"{norm(title)}|{year or ''}"
                                    movie = found.setdefault(key, {
                                        "key": key,
                                        "title": title,
                                        "year": year,
                                        "servers": {},
                                        "url": absolute,
                                    })
                                    try:
                                        details = list_directory(absolute)
                                        folder_videos = [
                                            {"name": n, "url": u}
                                            for n, u, d in details
                                            if not d and Path(n).suffix.lower() in VIDEO_EXTENSIONS
                                        ]
                                    except Exception:
                                        folder_videos = []
                                    if folder_videos:
                                        movie["servers"][server_name] = {"url": absolute, "videos": folder_videos}
                                else:
                                    visit(absolute, depth + 1)
                        elif Path(name).suffix.lower() in VIDEO_EXTENSIONS:
                            title, year = parse_title(name, False)
                            key = f"{norm(title)}|{year or ''}"
                            movie = found.setdefault(key, {
                                "key": key,
                                "title": title,
                                "year": year,
                                "servers": {},
                                "url": absolute,
                            })
                            movie["servers"][server_name] = {
                                "url": absolute,
                                "videos": [{"name": name, "url": absolute}],
                            }

                visit(server_url, 0)
            self.completed.emit(found)
        except Exception as exc:
            self.failed.emit(str(exc))


class PosterCard(QFrame):
    clicked = Signal(dict)

    def __init__(self, movie, server_count, watched=False, parent=None):
        super().__init__(parent)
        self.movie = movie
        self.setFixedSize(168, 244)
        self.setCursor(Qt.PointingHandCursor)
        self.setStyleSheet(
            "PosterCard { background: #171b24; border: 1px solid #2b3140; border-radius: 10px; }"
            "PosterCard:hover { border: 2px solid #f2b33d; }"
        )
        layout = QVBoxLayout(self)
        layout.setContentsMargins(12, 12, 12, 10)
        layout.setSpacing(6)

        poster = QLabel()
        poster.setFixedSize(144, 168)
        poster.setAlignment(Qt.AlignCenter)
        poster.setWordWrap(True)
        poster.setText(movie["title"])
        poster.setStyleSheet(
            "background: qlineargradient(x1:0,y1:0,x2:1,y2:1,"
            "stop:0 #263149, stop:1 #11141b); color: white; border-radius: 8px;"
            "font-size: 16px; font-weight: bold;"
        )
        layout.addWidget(poster)

        title = QLabel(movie["title"])
        title.setWordWrap(True)
        title.setFixedHeight(35)
        title.setStyleSheet("font-weight: bold; color: white;")
        layout.addWidget(title)

        details = []
        if movie.get("year"):
            details.append(movie["year"])
        details.append(f"{server_count} server{'s' if server_count != 1 else ''}")
        if watched:
            details.append("Watched")
        footer = QLabel("  •  ".join(details))
        footer.setStyleSheet("color: #aab1bf; font-size: 11px")
        layout.addWidget(footer)

    def mousePressEvent(self, event):
        if event.button() == Qt.LeftButton:
            self.clicked.emit(self.movie)
        super().mousePressEvent(event)


class SettingsDialog(QDialog):
    def __init__(self, store, parent=None):
        super().__init__(parent)
        self.store = store
        self.setWindowTitle("Settings")
        self.resize(520, 300)
        layout = QVBoxLayout(self)

        layout.addWidget(QLabel("TMDB API key"))
        self.tmdb_key = QLineEdit(store.data["tmdb_key"])
        layout.addWidget(self.tmdb_key)

        layout.addWidget(QLabel("Custom player command ({url} is replaced by the video URL)"))
        self.custom_player = QLineEdit(store.data["custom_player"])
        self.custom_player.setPlaceholderText("Example: C:\\Tools\\mpc-hc64.exe \"{url}\"")
        layout.addWidget(self.custom_player)

        layout.addWidget(QLabel("Add server"))
        self.server_name = QLineEdit()
        self.server_name.setPlaceholderText("Server name")
        layout.addWidget(self.server_name)
        self.server_url = QLineEdit()
        self.server_url.setPlaceholderText("https://example.com/files/")
        layout.addWidget(self.server_url)

        add_button = QPushButton("Add server")
        add_button.clicked.connect(self.add_server)
        layout.addWidget(add_button)

        buttons = QDialogButtonBox(QDialogButtonBox.Save | QDialogButtonBox.Cancel)
        buttons.accepted.connect(self.save)
        buttons.rejected.connect(self.reject)
        layout.addWidget(buttons)

    def add_server(self):
        name = self.server_name.text().strip()
        url = self.server_url.text().strip()
        if not name or not url.startswith(("http://", "https://")):
            QMessageBox.warning(self, "Invalid server", "Enter a name and an http(s) server address.")
            return
        if not url.endswith("/"):
            url += "/"
        if not any(existing_url == url for _, existing_url in self.store.data["servers"]):
            self.store.data["servers"].append([name, url])
            self.store.save()
        self.server_name.clear()
        self.server_url.clear()
        QMessageBox.information(self, "Server added", "The server was saved.")

    def save(self):
        self.store.data["tmdb_key"] = self.tmdb_key.text().strip()
        self.store.data["custom_player"] = self.custom_player.text().strip()
        self.store.save()
        self.accept()


class MainWindow(QMainWindow):
    def __init__(self):
        super().__init__()
        self.store = JsonStore()
        self.workers = []
        self.index = {}
        self.current_movie = None
        self.current_url = None
        self.setWindowTitle("CTG Play")
        self.resize(1180, 760)
        self.build_ui()
        self.start_index()

    def build_ui(self):
        root = QWidget()
        outer = QVBoxLayout(root)
        outer.setContentsMargins(12, 12, 12, 12)
        outer.setSpacing(10)

        top = QHBoxLayout()
        title = QLabel("CTG Play")
        title.setFont(QFont("Segoe UI", 20, QFont.Bold))
        top.addWidget(title)
        top.addStretch()
        self.status = QLabel("Building unified library...")
        self.status.setStyleSheet("color: #aab1bf")
        top.addWidget(self.status)
        settings = QPushButton("Settings")
        settings.clicked.connect(self.open_settings)
        top.addWidget(settings)
        outer.addLayout(top)

        search_row = QHBoxLayout()
        self.search = QLineEdit()
        self.search.setPlaceholderText("Search all servers...")
        self.search.setClearButtonEnabled(True)
        self.search.textChanged.connect(self.filter_cards)
        search_row.addWidget(self.search)
        self.index_button = QPushButton("Rebuild library")
        self.index_button.clicked.connect(self.start_index)
        search_row.addWidget(self.index_button)
        outer.addLayout(search_row)

        splitter = QSplitter(Qt.Horizontal)

        card_area = QScrollArea()
        card_area.setWidgetResizable(True)
        card_area.setFrameShape(QFrame.NoFrame)
        self.card_container = QWidget()
        self.card_layout = QGridLayout(self.card_container)
        self.card_layout.setAlignment(Qt.AlignTop | Qt.AlignLeft)
        self.card_layout.setSpacing(12)
        card_area.setWidget(self.card_container)
        splitter.addWidget(card_area)

        details = QWidget()
        details_layout = QVBoxLayout(details)
        details_layout.setContentsMargins(16, 12, 16, 12)
        details_layout.setSpacing(10)
        self.detail_title = QLabel("Select a title")
        self.detail_title.setWordWrap(True)
        self.detail_title.setStyleSheet("font-size: 22px; font-weight: bold")
        details_layout.addWidget(self.detail_title)
        self.detail_meta = QLabel("Unified search is ready once indexing finishes.")
        self.detail_meta.setWordWrap(True)
        self.detail_meta.setStyleSheet("color: #b8bfca")
        details_layout.addWidget(self.detail_meta)

        self.play_button = QPushButton("Play")
        self.play_button.clicked.connect(self.show_play_menu)
        self.play_button.setFixedHeight(42)
        self.play_button.setStyleSheet(
            "QPushButton { background: #f2b33d; color: black; font-weight: bold; border-radius: 7px; }"
            "QPushButton:hover { background: #ffd166; }"
        )
        details_layout.addWidget(self.play_button)

        self.list_button = QPushButton("+ My List")
        self.list_button.clicked.connect(self.toggle_my_list)
        details_layout.addWidget(self.list_button)

        self.watched_button = QPushButton("Mark watched")
        self.watched_button.clicked.connect(self.toggle_watched)
        details_layout.addWidget(self.watched_button)
        details_layout.addStretch()
        splitter.addWidget(details)
        splitter.setSizes([820, 300])
        outer.addWidget(splitter)

        self.setCentralWidget(root)

    def open_settings(self):
        dialog = SettingsDialog(self.store, self)
        dialog.exec()

    def start_index(self):
        self.status.setText("Building unified library...")
        self.index_button.setEnabled(False)
        worker = UnifiedIndexWorker(self.store.data["servers"])
        worker.progress.connect(lambda text: self.status.setText(text))
        worker.completed.connect(self.index_completed)
        worker.failed.connect(self.index_failed)
        self.workers.append(worker)
        worker.start()

    def index_failed(self, message):
        self.status.setText("Index failed: " + message)
        self.index_button.setEnabled(True)

    def index_completed(self, index):
        self.index = index
        self.status.setText(f"{len(index)} titles indexed")
        self.index_button.setEnabled(True)
        self.filter_cards(self.search.text())

    def filter_cards(self, text):
        while self.card_layout.count():
            item = self.card_layout.takeAt(0)
            if item.widget():
                item.widget().deleteLater()
        query = norm(text)
        movies = list(self.index.values())
        if query:
            movies = [movie for movie in movies if query in norm(movie["title"])]
        movies.sort(key=lambda movie: movie["title"].lower())

        columns = max(1, (self.card_container.width() - 12) // 180)
        for position, movie in enumerate(movies[:300]):
            card = PosterCard(
                movie,
                len(movie["servers"]),
                any(self.store.watched(url) for server in movie["servers"].values()
                    for url in [video["url"] for video in server["videos"]]),
            )
            card.clicked.connect(self.select_movie)
            row, column = divmod(position, columns)
            self.card_layout.addWidget(card, row, column)

        if not movies:
            empty = QLabel("No matching titles. Try rebuilding the library.")
            empty.setStyleSheet("color: #aab1bf; padding: 24px")
            self.card_layout.addWidget(empty, 0, 0)

    def select_movie(self, movie):
        self.current_movie = movie
        self.detail_title.setText(movie["title"] + (f" ({movie['year']})" if movie["year"] else ""))
        server_count = len(movie["servers"])
        video_count = sum(len(server["videos"]) for server in movie["servers"].values())
        self.detail_meta.setText(
            f"{server_count} server{'s' if server_count != 1 else ''}  •  "
            f"{video_count} playable file{'s' if video_count != 1 else ''}"
        )
        key = movie["key"]
        self.list_button.setText("Remove from My List" if self.store.in_list(key) else "+ My List")
        urls = [video["url"] for server in movie["servers"].values() for video in server["videos"]]
        watched = any(self.store.watched(url) for url in urls)
        self.watched_button.setText("Remove watched" if watched else "Mark watched")

    def toggle_my_list(self):
        if not self.current_movie:
            return
        added = self.store.toggle_list(self.current_movie)
        self.list_button.setText("Remove from My List" if added else "+ My List")

    def toggle_watched(self):
        if not self.current_movie:
            return
        urls = [video["url"] for server in self.current_movie["servers"].values() for video in server["videos"]]
        if not urls:
            return
        changed = self.store.toggle_watched(urls[0])
        self.watched_button.setText("Remove watched" if changed else "Mark watched")

    def show_play_menu(self):
        if not self.current_movie:
            QMessageBox.information(self, "Choose a title", "Select a poster first.")
            return

        server_entries = list(self.current_movie["servers"].items())
        if not server_entries:
            QMessageBox.warning(self, "No playable files", "No video files were found.")
            return

        menu = QMenu(self)
        player_names = self.player_choices()
        for server, server_data in server_entries:
            server_menu = menu.addMenu(server)
            for video in server_data["videos"]:
                video_label = video["name"] if len(server_data["videos"]) > 1 else "Play"
                video_menu = server_menu.addMenu(video_label)
                for player_name, player_kind in player_names:
                    action = video_menu.addAction(player_name)
                    action.triggered.connect(
                        lambda checked=False, u=video["url"], k=player_kind: self.launch_player(u, k)
                    )
        menu.exec(self.play_button.mapToGlobal(self.play_button.rect().bottomLeft()))

    def player_choices(self):
        choices = [("System default", "system")]
        for name, kind, candidates in (
            ("VLC", "vlc", ("vlc.exe", "vlc")),
            ("MPV", "mpv", ("mpv.exe", "mpv")),
        ):
            if shutil.which(candidates[0]) or shutil.which(candidates[1]):
                choices.append((name, kind))
        if self.store.data["custom_player"].strip():
            choices.append(("Custom player", "custom"))
        return choices

    def launch_player(self, url, kind):
        try:
            if kind == "vlc":
                executable = shutil.which("vlc.exe") or shutil.which("vlc")
                subprocess.Popen([executable, url])
            elif kind == "mpv":
                executable = shutil.which("mpv.exe") or shutil.which("mpv")
                subprocess.Popen([executable, url])
            elif kind == "custom":
                command = self.store.data["custom_player"].strip()
                subprocess.Popen(command.replace("{url}", url), shell=True)
            elif sys.platform == "win32":
                os.startfile(url)
            elif sys.platform == "darwin":
                subprocess.Popen(["open", url])
            else:
                webbrowser.open(url)
        except Exception as exc:
            QMessageBox.critical(self, "Could not open player", str(exc))

    def closeEvent(self, event):
        for worker in self.workers:
            if worker.isRunning():
                worker.requestInterruption()
        event.accept()


def main():
    app = QApplication(sys.argv)
    window = MainWindow()
    window.show()
    sys.exit(app.exec())


if __name__ == "__main__":
    main()
