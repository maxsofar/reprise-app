#!/usr/bin/env python3
"""A tiny stand-in for TorrServer, for testing the player without a real server.

Implements the endpoints the player uses (/echo, /torrents, /stream) and serves files from a
folder with HTTP range support. Each sub-folder of the media folder becomes one "torrent".

    python3 scripts/mock_torrserver.py --media scripts/testmedia --port 8090
"""
import argparse
import hashlib
import json
import os
import re
import time
import urllib.parse
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse


def scan(media_dir):
    torrents = {}
    for name in sorted(os.listdir(media_dir)):
        folder = os.path.join(media_dir, name)
        if not os.path.isdir(folder):
            continue
        files = []
        for i, fname in enumerate(sorted(os.listdir(folder)), start=1):
            path = os.path.join(folder, fname)
            if os.path.isfile(path):
                files.append({"id": i, "path": f"{name}/{fname}", "length": os.path.getsize(path), "_disk": path})
        h = hashlib.sha1(name.encode()).hexdigest()
        torrents[h] = {
            "title": name, "hash": h, "stat": 3, "stat_string": "Torrent working",
            "timestamp": int(time.time()), "torrent_size": sum(f["length"] for f in files),
            "preloaded_bytes": 0, "preload_size": 0, "download_speed": 0,
            "active_peers": 7, "total_peers": 20, "connected_seeders": 3, "file_stats": files,
        }
    return torrents


TMDB_PROXY = "https://player-site-delta.vercel.app/api/tmdb"  # the apps' own proxy: no key needed


def tmdb(path, **query):
    url = TMDB_PROXY + "?" + urllib.parse.urlencode({"path": path, **query})
    with urllib.request.urlopen(url, timeout=20) as r:
        return json.load(r)


def add_tmdb_info(torrents):
    """Gives each "Title (Year)" folder what Lampa would have stored with it: TMDB's record and the poster."""
    for t in torrents.values():
        m = re.match(r"(.+?)\s*\((\d{4})\)", t["title"])
        if not m:
            continue
        name, year = m.group(1), m.group(2)
        try:
            # Episodes make it a show. Matching the type and the exact name keeps the short film "Spring"
            # from being taken for a series with "Spring" in its title.
            kind = "tv" if any(re.search(r"S\d+E\d+", f["path"]) for f in t["file_stats"]) else "movie"
            hits = [h for h in tmdb("search/multi", query=name, language="en-US")["results"] if h.get("media_type") == kind]
            hits = [h for h in hits if (h.get("title") or h.get("name") or "").lower() == name.lower()]
            hit = next((h for h in hits if (h.get("release_date") or h.get("first_air_date") or "")[:4] == year), None)
            if not hit:
                print(f"[mock] no TMDB match for {t['title']}")
                continue
            detail = tmdb(f"{hit['media_type']}/{hit['id']}", language="en-US")
            t["data"] = json.dumps({"movie": detail})
            if detail.get("poster_path"):
                t["poster"] = "https://image.tmdb.org/t/p/w342" + detail["poster_path"]
        except Exception as e:  # offline: the titles just stay plain
            print(f"[mock] TMDB lookup failed for {t['title']}: {e}")


def public(t):
    out = dict(t)
    out["file_stats"] = [{k: v for k, v in f.items() if not k.startswith("_")} for f in t["file_stats"]]
    return out


class Handler(BaseHTTPRequestHandler):
    torrents = {}
    delay = 0.0

    def log_message(self, fmt, *args):
        print("[mock]", self.command, self.path, "->", args[1] if len(args) > 1 else "")

    def send_json(self, obj, status=200):
        body = json.dumps(obj).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        url = urlparse(self.path)
        if url.path == "/echo":
            body = b"MatriX.mock"
            self.send_response(200)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
        elif url.path.startswith("/stream"):
            self.stream(parse_qs(url.query, keep_blank_values=True), head=False)
        else:
            self.send_error(404)

    def do_HEAD(self):
        url = urlparse(self.path)
        if url.path.startswith("/stream"):
            self.stream(parse_qs(url.query, keep_blank_values=True), head=True)
        else:
            self.send_error(404)

    def do_POST(self):
        if urlparse(self.path).path != "/torrents":
            return self.send_error(404)
        req = json.loads(self.rfile.read(int(self.headers.get("Content-Length", 0))) or b"{}")
        action = req.get("action")
        if action == "list":
            self.send_json([public(t) for t in self.torrents.values()])
        elif action == "get":
            t = self.torrents.get(req.get("hash", "").lower())
            self.send_json(public(t)) if t else self.send_error(404)
        elif action == "rem":
            self.torrents.pop(req.get("hash", "").lower(), None)
            self.send_response(200); self.end_headers()
        elif action == "add":
            self.send_error(400, "mock server cannot add torrents")
        else:
            self.send_error(400)

    def stream(self, q, head):
        t = self.torrents.get(q.get("link", [""])[0].lower())
        index = int(q.get("index", ["0"])[0] or 0)
        if t and "stat" in q:  # asked without an index, to list the files
            return self.send_json(public(t))
        f = next((f for f in (t or {}).get("file_stats", []) if f["id"] == index), None)
        if not f:
            return self.send_error(404)
        if "preload" in q:
            self.send_response(200); self.end_headers(); return
        if self.delay:
            time.sleep(self.delay)  # simulate peers warming up
        size = f["length"]
        start, end = 0, size - 1
        m = re.match(r"bytes=(\d*)-(\d*)", self.headers.get("Range", ""))
        if m:
            if m.group(1):
                start = int(m.group(1))
                end = int(m.group(2)) if m.group(2) else size - 1
            else:  # suffix range: last N bytes
                start = max(0, size - int(m.group(2)))
            end = min(end, size - 1)
            self.send_response(206)
            self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
        else:
            self.send_response(200)
        ctype = "video/mp4" if f["path"].endswith((".mp4", ".m4v")) else "video/x-matroska"
        self.send_header("Content-Type", ctype)
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("Content-Length", str(end - start + 1))
        self.end_headers()
        if head:
            return
        with open(f["_disk"], "rb") as fh:
            fh.seek(start)
            remaining = end - start + 1
            try:
                while remaining > 0:
                    chunk = fh.read(min(256 * 1024, remaining))
                    if not chunk:
                        break
                    self.wfile.write(chunk)
                    remaining -= len(chunk)
            except (BrokenPipeError, ConnectionResetError):
                pass


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--media", required=True)
    ap.add_argument("--port", type=int, default=8090)
    ap.add_argument("--delay", type=float, default=0.0, help="seconds to wait before each stream response")
    ap.add_argument("--tmdb", action="store_true", help='look each "Title (Year)" folder up on TMDB, so the apps show artwork and descriptions')
    args = ap.parse_args()
    Handler.torrents = scan(args.media)
    if args.tmdb:
        add_tmdb_info(Handler.torrents)
    Handler.delay = args.delay
    print(f"[mock] serving {len(Handler.torrents)} torrents on :{args.port}")
    ThreadingHTTPServer(("127.0.0.1", args.port), Handler).serve_forever()


if __name__ == "__main__":
    main()
