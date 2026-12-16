import json
import os
import threading
import urllib.parse
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import deemix.itemgen as dz_itemgen
import deezer.utils as dz_utils
from deezer import Deezer
from deemix import generateDownloadObject
from deemix.downloader import Downloader
from deemix.settings import DEFAULTS as DEFAULT_SETTINGS

HOST = "0.0.0.0"
PORT = int(os.environ.get("PORT", "10000"))
OUTPUT_DIR = os.path.abspath(os.environ.get("DZHACK_OUTPUT_DIR", "./dzhack_downloads"))
os.makedirs(OUTPUT_DIR, exist_ok=True)
DOWNLOAD_LOCK = threading.Lock()

_orig_map_track = dz_utils.map_track


def _safe_map_track(track):
    if not isinstance(track, dict):
        return _orig_map_track(track)

    media = track.get("MEDIA")
    if not isinstance(media, list) or len(media) == 0 or not isinstance(media[0], dict):
        track["MEDIA"] = [{"HREF": ""}]
    elif "HREF" not in media[0]:
        media[0]["HREF"] = ""

    try:
        return _orig_map_track(track)
    except (IndexError, KeyError, TypeError):
        track["MEDIA"] = [{"HREF": ""}]
        return _orig_map_track(track)


dz_utils.map_track = _safe_map_track
if hasattr(dz_itemgen, "map_track"):
    dz_itemgen.map_track = _safe_map_track


def _resolve_deezer_url(url):
    cleaned = url.strip().split("?", 1)[0]
    parsed = urllib.parse.urlparse(cleaned)
    if parsed.netloc.lower() not in ("link.deezer.com", "deezer.page.link"):
        return cleaned

    try:
        req = urllib.request.Request(
            cleaned,
            headers={"User-Agent": "Mozilla/5.0"}
        )
        with urllib.request.urlopen(req, timeout=15) as resp:
            final_url = resp.geturl()
            return (final_url or cleaned).strip().split("?", 1)[0]
    except Exception:
        return cleaned


class DummyListener:
    def send(self, key, value=None):
        pass


def _collect_audio_files(base_dir):
    found = []
    for root, _, files in os.walk(base_dir):
        for name in sorted(files):
            full_path = os.path.join(root, name)
            rel_path = os.path.relpath(full_path, base_dir).replace("\\", "/")
            found.append({
                "name": rel_path,
                "size": os.path.getsize(full_path)
            })
    return found


def run_deemix_job(raw_url, override_arl=None, bitrate_str="1"):
    with DOWNLOAD_LOCK:
        arl = (override_arl or os.environ.get("DEEZER_ARL") or "").strip()
        if not arl:
            return {"ok": False, "error": "Kein ARL-Token angegeben."}

        os.makedirs(OUTPUT_DIR, exist_ok=True)
        before_files = {item["name"] for item in _collect_audio_files(OUTPUT_DIR)}

        clean_url = _resolve_deezer_url(raw_url)
        dz = Deezer()
        if not dz.login_via_arl(arl):
            return {"ok": False, "error": "ARL-Login fehlgeschlagen."}

        settings = json.loads(json.dumps(DEFAULT_SETTINGS))
        settings["downloadLocation"] = OUTPUT_DIR
        settings["maxBitrate"] = str(bitrate_str)
        settings["fallbackBitrate"] = True
        settings["createErrorLog"] = False

        listener = DummyListener()
        dl_obj = generateDownloadObject(dz, clean_url, int(bitrate_str), listener=listener)
        if dl_obj is None:
            return {"ok": False, "error": "Download-Objekt konnte nicht erstellt werden."}

        Downloader(dz, dl_obj, settings, listener=listener).start()

        after_items = _collect_audio_files(OUTPUT_DIR)
        new_files = [item for item in after_items if item["name"] not in before_files]

        return {
            "ok": True,
            "url": clean_url,
            "files": new_files if new_files else after_items
        }


def _resolve_safe_file(rel_name):
    if not rel_name:
        return None
    normalized = os.path.normpath(rel_name).replace("\\", "/")
    if normalized.startswith("../") or normalized == "..":
        return None
    candidate = os.path.abspath(os.path.join(OUTPUT_DIR, normalized))
    if not candidate.startswith(OUTPUT_DIR + os.sep):
        return None
    if not os.path.isfile(candidate):
        return None
    return candidate


class Handler(BaseHTTPRequestHandler):
    def _send_cors_headers(self):
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        self.send_header("Access-Control-Allow-Headers", "Content-Type")

    def do_OPTIONS(self):
        self.send_response(204)
        self._send_cors_headers()
        self.end_headers()

    def _send_json(self, status_code, payload):
        raw = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        self.send_response(status_code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(raw)))
        self._send_cors_headers()
        self.end_headers()
        self.wfile.write(raw)

    def do_GET(self):
        parsed = urllib.parse.urlparse(self.path)
        if parsed.path == "/health":
            self._send_json(200, {"status": "running", "port": PORT})
        elif parsed.path == "/files":
            self._send_json(200, {"ok": True, "files": _collect_audio_files(OUTPUT_DIR)})
        elif parsed.path == "/file":
            params = urllib.parse.parse_qs(parsed.query)
            rel_name = (params.get("name") or [""])[0]
            target_file = _resolve_safe_file(rel_name)
            if not target_file:
                self._send_json(404, {"ok": False, "error": "Datei nicht gefunden"})
                return

            file_size = os.path.getsize(target_file)
            safe_download_name = os.path.basename(target_file).replace('"', "_")
            content_type = "audio/mpeg" if target_file.lower().endswith(".mp3") else "application/octet-stream"

            self.send_response(200)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(file_size))
            self.send_header("Content-Disposition", f'attachment; filename="{safe_download_name}"')
            self._send_cors_headers()
            self.end_headers()

            with open(target_file, "rb") as f:
                while True:
                    chunk = f.read(65536)
                    if not chunk:
                        break
                    self.wfile.write(chunk)
        else:
            self._send_json(404, {"error": "Not found"})

    def do_POST(self):
        if self.path != "/download":
            self._send_json(404, {"error": "Not found"})
            return

        length = int(self.headers.get("Content-Length", "0"))
        body = self.rfile.read(length).decode("utf-8")
        try:
            data = json.loads(body) if body else {}
        except json.JSONDecodeError:
            self._send_json(400, {"ok": False, "error": "Ungültiges JSON"})
            return

        url = (data.get("url") or "").strip()
        if not url:
            self._send_json(400, {"ok": False, "error": "Feld 'url' fehlt"})
            return

        arl = (data.get("arl") or "").strip() or None
        bitrate = str(data.get("bitrate") or "1")

        try:
            result = run_deemix_job(url, override_arl=arl, bitrate_str=bitrate)
            self._send_json(200 if result.get("ok") else 500, result)
        except Exception as e:
            print("[ERR] POST /download fehlgeschlagen:", repr(e))
            self._send_json(500, {"ok": False, "error": f"{type(e).__name__}: {e}"})

    def log_message(self, format, *args):
        print("[HTTP]", format % args)


if __name__ == "__main__":
    print(f"[+] dzHack Server läuft auf {HOST}:{PORT} | Output: {OUTPUT_DIR}")
    ThreadingHTTPServer((HOST, PORT), Handler).serve_forever()
