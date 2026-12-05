#!/usr/bin/env python3
"""A tiny WebDAV server for trying folder sync without a cloud account.

Just enough of WebDAV for the players: PROPFIND (depth 0 or 1), GET, PUT, MKCOL and DELETE,
with ETags and optional Basic sign-in. Standard library only. For testing on your own network:
it has no HTTPS and keeps files as plain files under --root.

    python3 scripts/webdav_test_server.py --port 8097 --root /tmp/dav --user me --password secret

Then in a player: Settings → Progress sync → WebDAV folder, http://<this machine>:8097/Player
"""

import argparse
import base64
import hashlib
import os
import sys
from email.utils import formatdate
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import quote, unquote, urlsplit
from xml.sax.saxutils import escape


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    root = "."
    auth = None  # "user:password", or None for no sign-in

    def log_message(self, fmt, *args):
        if not os.environ.get("WEBDAV_QUIET"):
            sys.stderr.write("%s %s\n" % (self.command, self.path))

    # Helpers

    def local(self):
        path = unquote(urlsplit(self.path).path)
        parts = [p for p in path.split("/") if p not in ("", ".", "..")]
        return os.path.join(self.root, *parts), "/" + "/".join(parts)

    def reply(self, code, body=b"", content_type="text/plain", headers=None):
        self.send_response(code)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        for k, v in (headers or {}).items():
            self.send_header(k, v)
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(body)

    def body(self):
        n = int(self.headers.get("Content-Length") or 0)
        return self.rfile.read(n) if n else b""

    def signed_in(self):
        if self.auth is None:
            return True
        given = self.headers.get("Authorization", "")
        if given.startswith("Basic ") and base64.b64decode(given[6:]).decode() == self.auth:
            return True
        self.body()
        self.reply(401, b"sign in", headers={"WWW-Authenticate": 'Basic realm="webdav"'})
        return False

    @staticmethod
    def etag(path):
        with open(path, "rb") as f:
            return '"%s"' % hashlib.md5(f.read()).hexdigest()

    def entry(self, path, href):
        st = os.stat(path)
        if os.path.isdir(path):
            props = "<d:resourcetype><d:collection/></d:resourcetype>"
            href = href.rstrip("/") + "/"
        else:
            props = "<d:resourcetype/><d:getetag>%s</d:getetag><d:getcontentlength>%d</d:getcontentlength>" % (
                escape(self.etag(path)), st.st_size)
        props += "<d:getlastmodified>%s</d:getlastmodified>" % formatdate(st.st_mtime, usegmt=True)
        return ("<d:response><d:href>%s</d:href><d:propstat><d:prop>%s</d:prop>"
                "<d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>") % (escape(quote(href)), props)

    # Methods

    def do_PROPFIND(self):
        if not self.signed_in():
            return
        self.body()
        path, href = self.local()
        if not os.path.exists(path):
            return self.reply(404)
        entries = [self.entry(path, href)]
        if os.path.isdir(path) and self.headers.get("Depth", "1") != "0":
            for name in sorted(os.listdir(path)):
                entries.append(self.entry(os.path.join(path, name), href.rstrip("/") + "/" + name))
        xml = '<?xml version="1.0" encoding="utf-8"?><d:multistatus xmlns:d="DAV:">%s</d:multistatus>' % "".join(entries)
        self.reply(207, xml.encode(), "application/xml; charset=utf-8")

    def do_GET(self):
        if not self.signed_in():
            return
        path, _ = self.local()
        if not os.path.isfile(path):
            return self.reply(404)
        with open(path, "rb") as f:
            data = f.read()
        self.reply(200, data, "application/octet-stream", {"ETag": self.etag(path)})

    do_HEAD = do_GET

    def do_PUT(self):
        if not self.signed_in():
            return
        data = self.body()
        path, _ = self.local()
        if not os.path.isdir(os.path.dirname(path)):
            return self.reply(409, b"no parent folder")
        existed = os.path.exists(path)
        tmp = path + ".part"
        with open(tmp, "wb") as f:
            f.write(data)
        os.replace(tmp, path)
        self.reply(204 if existed else 201, headers={"ETag": self.etag(path)})

    def do_MKCOL(self):
        if not self.signed_in():
            return
        self.body()
        path, _ = self.local()
        if os.path.exists(path):
            return self.reply(405, b"exists")
        if not os.path.isdir(os.path.dirname(path)):
            return self.reply(409, b"no parent folder")
        os.mkdir(path)
        self.reply(201)

    def do_DELETE(self):
        if not self.signed_in():
            return
        path, _ = self.local()
        if not os.path.isfile(path):
            return self.reply(404)
        os.remove(path)
        self.reply(204)


def main():
    p = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    p.add_argument("--host", default="0.0.0.0")
    p.add_argument("--port", type=int, default=8097)
    p.add_argument("--root", default="./webdav")
    p.add_argument("--user")
    p.add_argument("--password")
    a = p.parse_args()
    os.makedirs(a.root, exist_ok=True)
    Handler.root = os.path.abspath(a.root)
    Handler.auth = "%s:%s" % (a.user, a.password or "") if a.user else None
    server = ThreadingHTTPServer((a.host, a.port), Handler)
    if not os.environ.get("WEBDAV_QUIET"):
        print("WebDAV on %s:%d, files in %s%s" % (a.host, a.port, Handler.root, ", sign-in on" if a.user else ""))
    server.serve_forever()


if __name__ == "__main__":
    main()
