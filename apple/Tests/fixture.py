"""Read-only media source for the Apple build checks and LAN playback acceptance."""
import argparse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
import re
from urllib.parse import parse_qs, quote, unquote, urlsplit
from xml.etree import ElementTree as ET

CLIP = Path(__file__).parent / "Fixtures" / "Clip.mp4"
FILES = ("Luma.Test.2024.1080p.mp4", "Luma.Test.2024.720p.mp4", "Luma.Test.Sample.mp4")
PLAYLIST = "#EXTM3U\n" + "".join(
    f'#EXTINF:-1 group-title="演示" original-language="en",{name}\n/dav/Films/{quote(name)}\n' for name in FILES)
SINGLE_VERSION = "\n".join(PLAYLIST.splitlines()[:3]) + "\n"


class Fixture(BaseHTTPRequestHandler):
    def reply(self, code, body=b"", mime="text/plain", extra=()):
        self.send_response(code)
        self.send_header("Content-Type", mime)
        self.send_header("Content-Length", str(len(body)))
        for name, value in extra:
            self.send_header(name, value)
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(body)

    def do_GET(self):
        path = unquote(urlsplit(self.path).path)
        if path == "/metadata/search/movie":
            query = parse_qs(urlsplit(self.path).query)
            if self.headers.get("Authorization") != "Bearer fixture" or query.get("language") != ["zh-CN"]:
                return self.reply(403)
            movie = {"id": 533535, "title": "死侍与金刚狼", "original_title": "Deadpool & Wolverine",
                     "release_date": "2024-07-26", "original_language": "en"}
            matches = query.get("query") == ["Deadpool and Wolverine"] and query.get("year") == ["2024"]
            return self.reply(200, json.dumps({"results": [movie] if matches else [], "total_pages": 1}).encode(),
                              "application/json")
        if path == "/movies.m3u":
            return self.reply(200, PLAYLIST.encode(), "audio/x-mpegurl")
        if path == "/changing.m3u":
            status, contents = next(self.server.revisions, (200, SINGLE_VERSION))
            return self.reply(status, contents.encode(), "audio/x-mpegurl")
        if path not in {"/dav/Films/" + name for name in FILES}:
            return self.reply(404)
        data = CLIP.read_bytes()
        span = self.headers.get("Range")
        if span:
            match = re.fullmatch(r"bytes=(\d+)-(\d*)", span)
            if not match or int(match[1]) >= len(data):
                return self.reply(416, extra=[("Content-Range", f"bytes */{len(data)}")])
            start = int(match[1])
            end = min(int(match[2]) if match[2] else len(data) - 1, len(data) - 1)
            if end < start:
                return self.reply(416)
            return self.reply(206, data[start:end+1], "video/mp4",
                              [("Accept-Ranges", "bytes"), ("Content-Range", f"bytes {start}-{end}/{len(data)}")])
        self.reply(200, data, "video/mp4", [("Accept-Ranges", "bytes")])

    do_HEAD = do_GET

    def do_PROPFIND(self):
        path = unquote(urlsplit(self.path).path)
        if path not in ("/dav/", "/dav/Films/") or self.headers.get("Depth") != "1":
            return self.reply(404)
        self.rfile.read(int(self.headers.get("Content-Length", "0")))
        xml = ET.Element("{DAV:}multistatus")
        names = ["Films/"] if path == "/dav/" else list(FILES)
        for name in [""] + names:
            ref = path + name
            response = ET.SubElement(xml, "{DAV:}response")
            ET.SubElement(response, "{DAV:}href").text = quote(ref)
            properties = ET.SubElement(response, "{DAV:}propstat")
            prop = ET.SubElement(properties, "{DAV:}prop")
            kind = ET.SubElement(prop, "{DAV:}resourcetype")
            if ref.endswith("/"):
                ET.SubElement(kind, "{DAV:}collection")
            else:
                ET.SubElement(prop, "{DAV:}getcontentlength").text = str(CLIP.stat().st_size)
            ET.SubElement(prop, "{DAV:}creationdate").text = "2024-01-02T08:00:00Z"
            ET.SubElement(properties, "{DAV:}status").text = "HTTP/1.1 200 OK"
        self.reply(207, ET.tostring(xml, encoding="utf-8", xml_declaration=True), "application/xml")

    def log_message(self, *args):
        pass


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--bind", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8898)
    args = parser.parse_args()
    server = ThreadingHTTPServer((args.bind, args.port), Fixture)
    server.revisions = iter([(200, PLAYLIST), (503, ""), (200, SINGLE_VERSION)])
    print(f"Fixture ready on {args.bind}:{server.server_port} (/movies.m3u and /dav/)", flush=True)
    server.serve_forever()
