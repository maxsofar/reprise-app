#!/usr/bin/env python3
"""Player sync service: shares watch progress between your devices.

Single file, Python 3.9+ standard library only, data in one SQLite file.

    python3 player_sync.py --port 8095 --db /var/lib/player-sync/progress.db [--token SECRET]

Environment variables work too: PLAYER_SYNC_PORT, PLAYER_SYNC_DB, PLAYER_SYNC_TOKEN.

API (JSON; send "Authorization: Bearer <token>" when a token is set):
    GET  /v1/health                     -> {"ok": true, "version": 1, "seq": N, "sync": true}
    GET  /v1/progress?since=N&wait=S    -> {"seq": M, "records": [...]} records changed after N.
                                           With wait>0 and nothing new, waits up to S seconds (max 60)
                                           for another device to write, then answers.
    PUT  /v1/progress                   {"records": [...]} -> {"seq": M, "accepted": [keys]}

A record is the client's JSON object; the server only reads "key" (string) and "updatedAt"
(milliseconds since 1970). The most recent updatedAt wins; deletions are records with
"deleted": true, kept so they reach every device.
"""
import argparse
import json
import os
import sqlite3
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

VERSION = 1
MAX_BODY = 4 * 1024 * 1024
MAX_WAIT = 60


class Store:
    def __init__(self, path):
        os.makedirs(os.path.dirname(os.path.abspath(path)), exist_ok=True)
        self.db = sqlite3.connect(path, check_same_thread=False, isolation_level=None)
        self.db.execute("PRAGMA journal_mode=WAL")
        self.db.execute(
            "CREATE TABLE IF NOT EXISTS progress ("
            " key TEXT PRIMARY KEY, record TEXT NOT NULL, updated_ms INTEGER NOT NULL, seq INTEGER NOT NULL)"
        )
        self.db.execute("CREATE INDEX IF NOT EXISTS progress_seq ON progress(seq)")
        self.lock = threading.Lock()
        self.changed = threading.Condition(self.lock)
        self.seq = self.db.execute("SELECT COALESCE(MAX(seq), 0) FROM progress").fetchone()[0]

    def put(self, records):
        accepted = []
        with self.changed:
            for r in records:
                key, updated = r.get("key"), r.get("updatedAt")
                if not isinstance(key, str) or not key or not isinstance(updated, (int, float)):
                    continue
                row = self.db.execute("SELECT updated_ms FROM progress WHERE key = ?", (key,)).fetchone()
                if row and row[0] >= updated:
                    continue  # stored copy is as new or newer
                self.seq += 1
                self.db.execute(
                    "INSERT INTO progress(key, record, updated_ms, seq) VALUES (?, ?, ?, ?)"
                    " ON CONFLICT(key) DO UPDATE SET record=excluded.record,"
                    " updated_ms=excluded.updated_ms, seq=excluded.seq",
                    (key, json.dumps(r, ensure_ascii=False), int(updated), self.seq),
                )
                accepted.append(key)
            if accepted:
                self.changed.notify_all()
            return self.seq, accepted

    def since(self, seq, wait):
        deadline = time.monotonic() + min(max(wait, 0), MAX_WAIT)
        with self.changed:
            while self.seq <= seq:
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    break
                self.changed.wait(remaining)
            rows = self.db.execute(
                "SELECT record FROM progress WHERE seq > ? ORDER BY seq", (seq,)
            ).fetchall()
            return self.seq, [json.loads(r[0]) for r in rows]


class Handler(BaseHTTPRequestHandler):
    store = None
    token = None
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        if os.environ.get("PLAYER_SYNC_QUIET") != "1":
            super().log_message(fmt, *args)

    def reply(self, status, obj):
        body = json.dumps(obj, ensure_ascii=False).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def authorized(self):
        if not self.token:
            return True
        if self.headers.get("Authorization", "") == f"Bearer {self.token}":
            return True
        self.reply(401, {"error": "unauthorized"})
        return False

    def do_GET(self):
        url = urlparse(self.path)
        if url.path == "/v1/health":
            return self.reply(200, {"ok": True, "version": VERSION, "seq": self.store.seq,
                                    "auth": bool(self.token), "sync": True})
        if not self.authorized():
            return
        if url.path == "/v1/progress":
            q = parse_qs(url.query)
            try:
                since = int(q.get("since", ["0"])[0])
                wait = float(q.get("wait", ["0"])[0])
            except ValueError:
                return self.reply(400, {"error": "bad since/wait"})
            seq, records = self.store.since(since, wait)
            return self.reply(200, {"seq": seq, "records": records})
        self.reply(404, {"error": "not found"})

    def do_PUT(self):
        if not self.authorized():
            return
        if urlparse(self.path).path != "/v1/progress":
            return self.reply(404, {"error": "not found"})
        length = int(self.headers.get("Content-Length", "0"))
        if length <= 0 or length > MAX_BODY:
            return self.reply(400, {"error": "bad body size"})
        try:
            body = json.loads(self.rfile.read(length))
            records = body["records"]
            assert isinstance(records, list)
        except Exception:
            return self.reply(400, {"error": "expected {\"records\": [...]}"})
        seq, accepted = self.store.put(records)
        self.reply(200, {"seq": seq, "accepted": accepted})


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--host", default=os.environ.get("PLAYER_SYNC_HOST", "0.0.0.0"))
    ap.add_argument("--port", type=int, default=int(os.environ.get("PLAYER_SYNC_PORT", "8095")))
    ap.add_argument("--db", default=os.environ.get("PLAYER_SYNC_DB", "progress.db"))
    ap.add_argument("--token", default=os.environ.get("PLAYER_SYNC_TOKEN") or None)
    args = ap.parse_args()

    Handler.store = Store(args.db)
    Handler.token = args.token
    server = ThreadingHTTPServer((args.host, args.port), Handler)
    server.daemon_threads = True
    print(f"player-sync v{VERSION} on {args.host}:{args.port}, db={args.db}, auth={'on' if args.token else 'off'}",
          flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
