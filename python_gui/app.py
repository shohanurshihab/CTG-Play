import json
import os
import re
import subprocess
import sys
import webbrowser
from pathlib import Path
from urllib.parse import unquote, urljoin, urlparse

import requests
from bs4 import BeautifulSoup
from PySide6.QtCore import Qt, QThread, Signal
from PySide6.QtWidgets import (
    QApplication,
    QHBoxLayout,
    QLabel,
    QListWidget,
    QListWidgetItem,
    QLineEdit,
    QMainWindow,
    QMenu,
    QMessageBox,
    QPushButton,
    QSplitter,
    QVBoxLayout,
    QWidget,
)


DEFAULT_SERVERS = [
    ("CTG Hall", "https://ctghall.com/Data/"),
    ("CTG Fun", "https://media.ctgfun.com/"),
]
VIDEO_EXTENSIONS = {".mkv", ".mp4", ".avi", ".m4v", ".mov", ".webm", ".ts", ".wmv", ".mpg", ".mpeg"}
YEAR_RE = re.compile(r"(?<!\d)((?:19[2-9]|20[0-3])\d)(?!\d)")
QUALITY_RE = re.compile(
    r"(?i)\b(2160p|1080p|720p|480p|4k|web-?rip|web-?dl|blu-?ray|brrip|bdrip|hdrip|hdtv|dvdrip|x264|x265|h264|hevc|aac)\b"
)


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
    cut = year_match.start() if year_match else (QUALITY_RE.search(cleaned).start() if QUALITY_RE.search(cleaned) else len(cleaned))
    title = re.sub(r"\s+", " ", cleaned[:cut])
    title = re.sub(r"[\[\]()]", " ", title).strip(" -")
    return title or raw, year


class JsonStore:
    def __init__(self):
        self.path = Path.home() / ".ctgplay-python" / "library.json"
        self.path.parent.mkdir(parents=True, exist_ok=True)
        self.data = {"my_list": [], "watched": [], "progress": {}}
        if self.path.exists():
            try:
                self.data.update(json.loads(self.path.read_text(encoding="utf-8")))
            except (json.JSONDecodeError, OSError):
                pass

    def save(self):
        self.path.write_text(json.dumps(self.data, ensure_ascii=False, indent=2), encoding="utf-8")

    def in_list(self, url):
        return any(item["url"] == url for item in self.data["my_list"])

    def toggle_list(self, item):
        if self.in_list(item["url"]):
            self.data["my_list"] = [m for m in self.data["my_list"] if m["url"] != item["url"]]
            return False
        self.data["my_list"].insert(0, item)
        self.save()
        return True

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
            soup = BeautifulSoup(response.text, "html.parser")
            entries = []
            base = self.url if self.url.endswith("/") else self.url + "/"
            for anchor in soup.select("a[href]"):
                href = anchor.get("href", "")
                if not href or href.startswith("?") or href.startswith("#") or href in ("../", "./", ".."):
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


class MainWindow(QMainWindow):
    def __init__(current):
        super().__init__()
        current.store = JsonStore()
        current.workers = []
        current.server_entries = {}
        current.all_titles = {}
        current.current_url = DEFAULT_SERVERS[0][1]
        current.current_item = None

        current.setWindowTitle("CTG Play")
        current.resize(1100, 700)
        root = QWidget()
        layout = QHBoxLayout(root)
        current.setCentralWidget(root)

        left = QVBoxLayout()
        left.addWidget(QLabel("Servers"))
        current.server_list = QListWidget()
        for name, url in DEFAULT_SERVERS:
            item = QListWidgetItem(name)
            item.setData(Qt.UserRole, url)
            current.server_list.addItem(item)
        current.server_list.currentItemChanged.connect(current.server_changed)
        left.addWidget(current.server_list)

        left.addWidget(QLabel("Add server"))
        current.server_url = QLineEdit()
        current.server_url.setPlaceholderText("https://example.com/files/")
        left.addWidget(current.server_url)
        add_server = QPushButton("Add")
        add_server.clicked.connect(current.add_server)
        left.addWidget(add_server)
        left.addStretch()

        current.search = QLineEdit()
        current.search.setPlaceholderText("Search current server")
        current.search.textChanged.connect(current.filter_entries)

        current.entries = QListWidget()
        current.entries.itemDoubleClicked.connect(current.open_entry)

        middle = QVBoxLayout()
        middle.addWidget(current.search)
        middle.addWidget(current.entries)

        right = QVBoxLayout()
        current.title_label = QLabel("Select a title")
        current.title_label.setWordWrap(True)
        current.title_label.setStyleSheet("font-size: 20px; font-weight: bold")
        right.addWidget(current.title_label)
        current.url_label = QLabel("")
        current.url_label.setWordWrap(True)
        right.addWidget(current.url_label)

        current.play_button = QPushButton("Play")
        current.play_button.clicked.connect(current.play_current)
        right.addWidget(current.play_button)

        current.list_button = QPushButton("+ My List")
        current.list_button.clicked.connect(current.toggle_my_list)
        right.addWidget(current.list_button)

        current.watched_button = QPushButton("Mark watched")
        current.watched_button.clicked.connect(current.toggle_watched)
        right.addWidget(current.watched_button)
        right.addStretch()

        left_widget = QWidget()
        left_widget.setLayout(left)
        left_widget.setMinimumWidth(180)
        middle_widget = QWidget()
        middle_widget.setLayout(middle)
        right_widget = QWidget()
        right_widget.setLayout(right)
        right_widget.setMinimumWidth(260)

        splitter = QSplitter(Qt.Horizontal)
        splitter.addWidget(left_widget)
        splitter.addWidget(middle_widget)
        splitter.addWidget(right_widget)
        layout.addWidget(splitter)
        current.server_list.setCurrentRow(0)

    def server_changed(current, item, _previous):
        if item:
            current.current_url = item.data(Qt.UserRole)
            current.load_directory(current.current_url)

    def add_server(current):
        url = current.server_url.text().strip()
        if not url.startswith(("http://", "https://")):
            QMessageBox.warning(current, "Invalid server", "The address must start with http:// or https://")
            return
        if not url.endswith("/"):
            url += "/"
        item = QListWidgetItem(urlparse(url).netloc or url)
        item.setData(Qt.UserRole, url)
        current.server_list.addItem(item)
        current.server_list.setCurrentItem(item)
        current.server_url.clear()

    def load_directory(current, url):
        current.entries.clear()
        current.entries.addItem("Loading...")
        worker = DirectoryWorker(url)
        worker.loaded.connect(current.directory_loaded)
        worker.failed.connect(current.directory_failed)
        current.workers.append(worker)
        worker.start()

    def directory_failed(current, message):
        current.entries.clear()
        current.entries.addItem("Could not load: " + message)

    def directory_loaded(current, entries, url):
        current.server_entries[url] = entries
        current.entries.clear()
        for entry in entries:
            item = QListWidgetItem(entry["name"])
            item.setData(Qt.UserRole, entry)
            current.entries.addItem(item)
            if not entry["is_dir"]:
                key = f"{norm(entry['title'])}|{entry['year'] or ''}"
                variants = current.all_titles.setdefault(key, [])
                variants.append(entry)

    def filter_entries(current, text):
        text = text.lower().strip()
        entries = current.server_entries.get(current.current_url, [])
        current.entries.clear()
        for entry in entries:
            if not text or text in entry["name"].lower():
                item = QListWidgetItem(entry["name"])
                item.setData(Qt.UserRole, entry)
                current.entries.addItem(item)

    def open_entry(current, item):
        entry = item.data(Qt.UserRole)
        if not isinstance(entry, dict):
            return
        if entry["is_dir"]:
            current.load_directory(entry["url"])
            return
        current.select_item(entry)

    def select_item(current, entry):
        current.current_item = entry
        current.title_label.setText(entry["title"] + ((" (" + entry["year"] + ")") if entry["year"] else ""))
        current.url_label.setText(entry["url"])
        in_list = current.store.in_list(entry["url"])
        current.list_button.setText("Remove from My List" if in_list else "+ My List")
        watched = current.store.watched(entry["url"])
        current.watched_button.setText("Remove watched" if watched else "Mark watched")

    def toggle_my_list(current):
        if current.current_item:
            added = current.store.toggle_list(current.current_item)
            current.list_button.setText("Remove from My List" if added else "+ My List")

    def toggle_watched(current):
        if current.current_item:
            watched = current.store.toggle_watched(current.current_item["url"])
            current.watched_button.setText("Remove watched" if watched else "Mark watched")

    def play_current(current):
        if not current.current_item:
            return
        key = f"{norm(current.current_item['title'])}|{current.current_item['year'] or ''}"
        variants = current.all_titles.get(key, [current.current_item])
        urls = list(dict.fromkeys(v["url"] for v in variants))
        if len(urls) > 1:
            menu = QMenu(current)
            for url in urls:
                host = urlparse(url).netloc
                menu.addAction(host).triggered.connect(lambda checked=False, u=url: current.open_external(u))
            menu.exec(current.play_button.mapToGlobal(current.play_button.rect().bottomLeft()))
        else:
            current.open_external(urls[0])

    def open_external(current, url):
        try:
            if sys.platform == "win32":
                os.startfile(url)
            elif sys.platform == "darwin":
                subprocess.Popen(["open", url])
            else:
                webbrowser.open(url)
        except Exception as exc:
            QMessageBox.critical(current, "Could not open player", str(exc))


def main():
    app = QApplication(sys.argv)
    window = MainWindow()
    window.show()
    sys.exit(app.exec())


if __name__ == "__main__":
    main()
