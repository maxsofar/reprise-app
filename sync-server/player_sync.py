#!/usr/bin/env python3
"""Player sync service: shares watch progress between your devices.

Single file, Python 3.9+ standard library only, data in one SQLite file.

    python3 player_sync.py --port 8095 --db /var/lib/player-sync/progress.db [--token SECRET]

Its two features are separate settings in the apps (each has its own address): progress sync,
on unless --no-sync, and the online catalog, on with --catalog-upstream. One server can run
both, or two servers one each (a catalog-only one keeps no database).

Environment variables work too: PLAYER_SYNC_PORT, PLAYER_SYNC_DB, PLAYER_SYNC_TOKEN.

API (JSON; send "Authorization: Bearer <token>" when a token is set):
    GET  /v1/health                     -> {"ok": true, "version": 1, "seq": N, "sync": bool, "catalog": bool}
                                           (seq is 0 with sync off)
    GET  /v1/progress?since=N&wait=S    -> {"seq": M, "records": [...]} records changed after N.
                                           With wait>0 and nothing new, waits up to S seconds (max 60)
                                           for another device to write, then answers.
    PUT  /v1/progress                   {"records": [...]} -> {"seq": M, "accepted": [keys]}

With --catalog-upstream (a Lampac provider such as http://127.0.0.1:9118/lite/rezka), an online catalog:
    GET  /v1/catalog/sources?q=&original=&year=&serial=&tmdb=  -> {"sources": [{"id", "name"}]} the providers
    GET  /v1/catalog/search?q=&original=&year=&serial=&source=  -> a title (source: a provider id;
                                           the upstream's own provider when left out)
    GET  /v1/catalog/item?ref=          -> what a ref from an answer opens to
    GET  /v1/catalog/asset?ref=         -> a stream or file, passed through

A record is the client's JSON object; the server only reads "key" (string) and "updatedAt"
(milliseconds since 1970). The most recent updatedAt wins; deletions are records with
"deleted": true, kept so they reach every device.
"""
import argparse
import base64
import json
import os
import re
import sqlite3
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.error import HTTPError, URLError
from urllib.parse import parse_qs, urlencode, urljoin, urlparse
from urllib.request import Request, urlopen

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


class CatalogBridge:
    """Translates generic /v1/catalog requests to a configured media backend."""

    PLAY_PREFIX = "play."
    SOURCE_ID = re.compile(r"^[a-z0-9_-]{1,40}$")

    def __init__(self, upstream_url):
        self.upstream_url = upstream_url.rstrip("/")
        p = urlparse(self.upstream_url)
        self.origin = f"{p.scheme}://{p.netloc}"
        # The upstream names one provider (…/lite/rezka); its siblings are the others.
        base, _, self.default_source = p.path.rstrip("/").rpartition("/")
        self.providers_base = f"{self.origin}{base}"

    def provider_url(self, source):
        """The address of a provider by id, or None for a name that isn't one."""
        if not source or source == self.default_source:
            return self.upstream_url
        if not self.SOURCE_ID.match(source):
            return None
        return f"{self.providers_base}/{source}"

    def sources(self, params):
        """The providers Lampac would offer for a title, in its order: [{"id", "name"}]."""
        rows = self.fetch_json(f"{self.providers_base}/events?{urlencode(params)}")
        out = []
        for row in sorted((r for r in rows or [] if isinstance(r, dict)), key=lambda r: r.get("index") or 0):
            sid = row.get("balanser") or ""
            if row.get("show") is False or not self.SOURCE_ID.match(sid):
                continue
            out.append({"id": sid, "name": row.get("name") or sid})
        return out

    @staticmethod
    def stream_format(raw_url):
        path = urlparse(raw_url or "").path.lower()
        if path.endswith(".m3u8"):
            return "hls"
        if path.endswith(".mp4") or path.endswith(".mkv"):
            return "file"
        return None

    def row_ref(self, row):
        """The ref for an episode or a film's voice: its upstream address, or for a row that
        already holds its streams (method "play"), the streams themselves."""
        if row.get("method") == "play":
            keep = {k: row.get(k) for k in ("url", "quality", "subtitles") if row.get(k)}
            raw = json.dumps(keep, separators=(",", ":")).encode("utf-8")
            return self.PLAY_PREFIX + base64.urlsafe_b64encode(raw).decode("ascii").rstrip("=")
        return self.encode_ref(row.get("url"))

    def play_payload(self, ref):
        """The streams a "play." ref holds, or None when it isn't one."""
        if not ref or not ref.startswith(self.PLAY_PREFIX):
            return None
        try:
            body = ref[len(self.PLAY_PREFIX):]
            row = json.loads(base64.urlsafe_b64decode((body + "=" * (-len(body) % 4)).encode("ascii")))
        except Exception:
            return None
        return dict(row, method="play") if isinstance(row, dict) else None

    def encode_ref(self, raw_url):
        if not raw_url:
            return None
        abs_url = urljoin(self.origin + "/", raw_url)
        if not abs_url.startswith(self.origin + "/") and abs_url != self.origin:
            return raw_url
        return base64.urlsafe_b64encode(abs_url.encode("utf-8")).decode("ascii").rstrip("=")

    def decode_ref(self, ref):
        if not ref:
            return None
        try:
            padded = ref + "=" * (-len(ref) % 4)
            url = base64.urlsafe_b64decode(padded.encode("ascii")).decode("utf-8")
        except Exception:
            return None
        if not url.startswith(self.origin + "/") and url != self.origin:
            return None
        return url

    def asset_path(self, raw_url):
        if not raw_url:
            return None
        if raw_url.startswith("/") or raw_url.startswith(self.origin):
            ref = self.encode_ref(raw_url)
            return f"/v1/catalog/asset?ref={ref}" if ref else None
        return raw_url

    def fetch_raw(self, url, timeout=20):
        req = Request(url, headers={"User-Agent": "PlayerCatalog/1.0"})
        with urlopen(req, timeout=timeout) as resp:
            return resp.status, dict(resp.headers), resp.read()

    def fetch_json(self, url, timeout=20):
        _, _, body = self.fetch_raw(url, timeout=timeout)
        return json.loads(body.decode("utf-8"))

    def normalize(self, payload):
        if not isinstance(payload, dict):
            return {"kind": "empty"}

        if payload.get("accsdb") is True:
            msg = (payload.get("msg") or "").strip()
            return {"kind": "empty", "message": msg or None}

        if payload.get("method") == "play":
            qualities = []
            for label, qurl in (payload.get("quality") or {}).items():
                if qurl:
                    qualities.append({"label": str(label), "url": self.asset_path(qurl),
                                      "format": self.stream_format(qurl)})
            subtitles = []
            for sub in payload.get("subtitles") or []:
                surl = sub.get("url")
                if surl:
                    subtitles.append({"label": sub.get("label") or "", "url": self.asset_path(surl)})
            return {
                "kind": "streams",
                "url": self.asset_path(payload.get("url")),
                "format": self.stream_format(payload.get("url")),
                "qualities": qualities,
                "subtitles": subtitles,
            }

        kind = payload.get("type")
        if kind == "similar":
            items = []
            for row in payload.get("data") or []:
                items.append({
                    "ref": self.encode_ref(row.get("url")),
                    "title": row.get("title") or "",
                    "year": row.get("year"),
                    "details": row.get("details") or "",
                    "poster": self.asset_path(row.get("img")),
                })
            return {"kind": "list", "items": items}

        if kind == "movie":
            variants = []
            for row in payload.get("data") or []:
                variants.append({
                    "ref": self.row_ref(row),
                    "name": row.get("translate") or row.get("title") or "",
                    "title": row.get("title") or "",
                })
            return {"kind": "movie", "variants": variants}

        if kind in ("season", "episode"):
            voices = [
                {
                    "ref": self.encode_ref(v.get("url")),
                    "name": v.get("name") or "",
                    "active": bool(v.get("active")),
                }
                for v in (payload.get("voice") or [])
            ]
            seasons = [
                {
                    "ref": self.encode_ref(s.get("url")),
                    "name": s.get("name") or "",
                    "active": bool(s.get("active")),
                }
                for s in (payload.get("data") or [])
                if kind == "season"
            ]
            episodes = [
                {
                    "ref": self.row_ref(e),
                    "name": e.get("name") or "",
                    "season": e.get("s"),
                    "episode": e.get("e"),
                }
                for e in (payload.get("data") or [])
                if kind == "episode"
            ]
            return {
                "kind": "series",
                "voices": voices,
                "seasons": seasons,
                "episodes": episodes,
            }

        return {"kind": "empty"}


class Handler(BaseHTTPRequestHandler):
    store = None
    token = None
    catalog = None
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
            return self.reply(200, {"ok": True, "version": VERSION, "seq": self.store.seq if self.store else 0,
                                    "auth": bool(self.token), "sync": self.store is not None,
                                    "catalog": self.catalog is not None})
        if not self.authorized():
            return
        if url.path == "/v1/progress":
            if not self.store:
                return self.reply(404, {"error": "sync not enabled on this server"})
            q = parse_qs(url.query)
            try:
                since = int(q.get("since", ["0"])[0])
                wait = float(q.get("wait", ["0"])[0])
            except ValueError:
                return self.reply(400, {"error": "bad since/wait"})
            seq, records = self.store.since(since, wait)
            return self.reply(200, {"seq": seq, "records": records})
        if url.path.startswith("/v1/catalog/"):
            return self.handle_catalog(url)
        self.reply(404, {"error": "not found"})

    def handle_catalog(self, url):
        if not self.catalog:
            return self.reply(503, {"error": "catalog not configured"})
        q = parse_qs(url.query)
        try:
            if url.path in ("/v1/catalog/search", "/v1/catalog/sources"):
                arg = lambda k: (q.get(k) or [""])[0].strip()
                query = arg("q")
                if not query:
                    return self.reply(400, {"error": "missing q"})
                params = {"title": query}
                for ours, theirs in (("original", "original_title"), ("year", "year"), ("serial", "serial")):
                    if arg(ours):
                        params[theirs] = arg(ours)
                if url.path == "/v1/catalog/sources":
                    # With the TMDB id, Lampac also says which providers it shows (as Lampa does).
                    if arg("tmdb").isdigit():
                        params.update(id=arg("tmdb"), source="tmdb")
                    return self.reply(200, {"sources": self.catalog.sources(params)})
                provider = self.catalog.provider_url(arg("source"))
                if not provider:
                    return self.reply(400, {"error": "invalid source"})
                target = f"{provider}?{urlencode(dict(params, rjson='true'))}"
                return self.reply(200, self.catalog.normalize(self.catalog.fetch_json(target)))

            if url.path == "/v1/catalog/item":
                ref = (q.get("ref") or [""])[0]
                held = self.catalog.play_payload(ref)
                if held:
                    return self.reply(200, self.catalog.normalize(held))
                target = self.catalog.decode_ref(ref)
                if not target:
                    return self.reply(400, {"error": "invalid ref"})
                return self.reply(200, self.catalog.normalize(self.catalog.fetch_json(target)))

            if url.path == "/v1/catalog/asset":
                ref = (q.get("ref") or [""])[0]
                target = self.catalog.decode_ref(ref)
                if not target:
                    return self.reply(400, {"error": "invalid ref"})
                status, hdrs, body = self.catalog.fetch_raw(target, timeout=30)
                ctype = hdrs.get("Content-Type") or hdrs.get("content-type") or "application/octet-stream"
                if "mpegurl" in ctype.lower() or target.split("?")[0].endswith(".m3u8"):
                    text = body.decode("utf-8", errors="replace")
                    lines = []
                    for line in text.splitlines():
                        s = line.strip()
                        if s and not s.startswith("#") and (s.startswith(self.catalog.origin + "/") or s.startswith("/")):
                            lines.append(self.catalog.asset_path(s))
                        else:
                            lines.append(line)
                    body = "\n".join(lines).encode("utf-8")
                self.send_response(status)
                self.send_header("Content-Type", ctype)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)
                return
        except HTTPError as exc:
            return self.reply(502, {"error": f"upstream http {exc.code}"})
        except URLError:
            return self.reply(502, {"error": "upstream unreachable"})
        except Exception:
            return self.reply(500, {"error": "catalog error"})
        self.reply(404, {"error": "not found"})

    def do_PUT(self):
        if not self.authorized():
            return
        if urlparse(self.path).path != "/v1/progress" or not self.store:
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
    ap.add_argument("--catalog-upstream", default=os.environ.get("PLAYER_CATALOG_UPSTREAM") or None)
    ap.add_argument("--no-sync", action="store_true", default=os.environ.get("PLAYER_SYNC_OFF") == "1",
                    help="serve only the online catalog: no progress sync, no database")
    args = ap.parse_args()
    if args.no_sync and not args.catalog_upstream:
        ap.error("--no-sync leaves nothing to serve without --catalog-upstream")

    Handler.store = None if args.no_sync else Store(args.db)
    Handler.token = args.token
    Handler.catalog = CatalogBridge(args.catalog_upstream) if args.catalog_upstream else None
    server = ThreadingHTTPServer((args.host, args.port), Handler)
    server.daemon_threads = True
    features = ", ".join(f for f, on in (("sync", Handler.store), ("catalog", Handler.catalog)) if on)
    db = "" if args.no_sync else f", db={args.db}"
    print(f"player-sync v{VERSION} on {args.host}:{args.port} ({features}){db}, auth={'on' if args.token else 'off'}",
          flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
