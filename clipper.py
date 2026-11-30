#!/usr/bin/env python3
# Clipper Lokal v1.0 - AI video clipper lokal untuk Termux (Android)
# Alur: tempel link YouTube -> yt-dlp unduh -> Gemini (key sendiri) cari momen
#       -> pilih klip -> atur layout 9:16 -> ffmpeg render -> unduh hasil.
# Hanya memakai pustaka standar Python + binary yt-dlp & ffmpeg.
import base64
import json
import os
import re
import subprocess
import shutil
import sys
import threading
import time
import urllib.request
import urllib.error
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs

VERSION = "2.0"
PORT = 8899
APP_DIR = os.path.dirname(os.path.abspath(__file__))
WORK = os.path.join(APP_DIR, "work")
OUT = os.path.join(APP_DIR, "outputs")
FRAMES = os.path.join(WORK, "frames")
CONFIG = os.path.join(APP_DIR, "config.json")
DEFAULT_BASE_URL = "https://openrouter.ai/api/v1"

os.makedirs(WORK, exist_ok=True)
os.makedirs(OUT, exist_ok=True)
os.makedirs(FRAMES, exist_ok=True)

# ---------------- state ----------------
state_lock = threading.Lock()
job = {
    "busy": False,
    "stage": "Siap",
    "pct": 0,
    "log": [],
    "source": None,   # {file, title, duration}
    "clips": [],      # [{start, end, title, reason, score}]
    "output": None,   # nama file hasil render
    "error": None,
}


def log(msg):
    with state_lock:
        job["log"].append(str(msg))
        job["log"] = job["log"][-60:]


def set_job(**kw):
    with state_lock:
        job.update(kw)


def load_config():
    try:
        with open(CONFIG, "r", encoding="utf-8") as f:
            return json.load(f)
    except Exception:
        return {}


def save_config(cfg):
    with open(CONFIG, "w", encoding="utf-8") as f:
        json.dump(cfg, f)
    try:
        os.chmod(CONFIG, 0o600)
    except Exception:
        pass


# ---------------- helpers ----------------
def run_stream(cmd, on_line=None):
    """Jalankan perintah, kumpulkan output baris demi baris. Return kode keluar."""
    proc = subprocess.Popen(
        cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
        text=True, bufsize=1,
    )
    for line in proc.stdout:
        line = line.rstrip("\n")
        if on_line:
            on_line(line)
    proc.wait()
    return proc.returncode


def fmt_t(sec):
    sec = int(sec)
    return "%02d:%02d" % (sec // 60, sec % 60)


def parse_vtt(path):
    """Ubah file VTT (subtitle YouTube) menjadi transkrip bersih bertanda waktu."""
    try:
        with open(path, "r", encoding="utf-8", errors="ignore") as f:
            raw = f.read()
    except Exception:
        return ""
    out = []
    last_text = ""
    cur_start = 0.0
    for block in re.split(r"\n\s*\n", raw):
        m = re.search(r"(\d+):(\d+):(\d+)[.,]\d+\s*-->", block)
        lines = [ln.strip() for ln in block.splitlines()
                 if ln.strip() and "-->" not in ln and not ln.startswith("WEBVTT")
                 and not ln.startswith("Kind:") and not ln.startswith("Language:")]
        if not lines:
            continue
        text = re.sub(r"<[^>]+>", "", " ".join(lines)).strip()
        if not text or text == last_text:
            continue
        if m:
            cur_start = int(m.group(1)) * 3600 + int(m.group(2)) * 60 + int(m.group(3))
        out.append("[%s] %s" % (fmt_t(cur_start), text))
        last_text = text
    return "\n".join(out)


def extract_frames(src, duration):
    for f in os.listdir(FRAMES):
        try:
            os.remove(os.path.join(FRAMES, f))
        except Exception:
            pass
    n = 24
    interval = max(4, int(duration // n)) if duration else 10
    cmd = ["ffmpeg", "-y", "-i", src, "-vf",
           "fps=1/%d,scale=512:-2" % interval, "-q:v", "5",
           "-frames:v", str(n), os.path.join(FRAMES, "f%03d.jpg")]
    run_stream(cmd)
    files = sorted(os.listdir(FRAMES))
    return [(os.path.join(FRAMES, f), (i + 1) * interval) for i, f in enumerate(files)]


def api_root(base_url):
    base = (base_url or "").strip().rstrip("/")
    if not base:
        raise RuntimeError("Base URL belum diisi.")
    if base.endswith("/chat/completions"):
        base = base[:-len("/chat/completions")]
    if base.endswith("/models"):
        base = base[:-len("/models")]
    return base


def api_request(url, api_key, payload=None, method="GET"):
    data = json.dumps(payload).encode("utf-8") if payload is not None else None
    headers = {"Authorization": "Bearer " + api_key, "Content-Type": "application/json"}
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=300) as resp:
            return json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as e:
        detail = e.read().decode("utf-8", errors="ignore")[:600]
        raise RuntimeError("API error HTTP %d: %s" % (e.code, detail))
    except urllib.error.URLError as e:
        raise RuntimeError("Tidak bisa menghubungi API: %s" % e)


def fetch_models(base_url, api_key):
    data = api_request(api_root(base_url) + "/models", api_key)
    models = data.get("data", []) if isinstance(data, dict) else []
    return sorted([str(m.get("id")) for m in models if isinstance(m, dict) and m.get("id")])


def ai_analyze(base_url, api_key, model, transcript, frames, duration, count, target_seconds):
    if not model:
        raise RuntimeError("Pilih model AI terlebih dahulu.")
    system_prompt = (
        "Kamu editor video profesional. Analisis SELURUH video dari frame berurutan dan transkrip. "
        "Pilih momen paling menarik, bukan otomatis bagian awal. Buat beberapa potongan dari waktu berbeda "
        "yang jika disambung menjadi satu video pendek berdurasi total tepat sekitar %d detik. "
        "Buat tepat sekitar %d potongan pendek (atau sebanyak mungkin hingga batas maksimal), idealnya masing-masing %d-%d detik. "
        "Setiap segmen harus kontigu, tidak tumpang tindih, relevan, punya konteks, dan hindari jeda kosong. "
        "Sebar pilihan ke berbagai bagian video jika memang menarik. Balas JSON saja: "
        '{"segments":[{"start":angka,"end":angka,"title":"...","reason":"...","score":1}]}. '
        "Maksimal %d segmen. Durasi total semua (end-start) harus %d detik; toleransi 1 detik. "
        "Jangan mengarang isi yang tidak terlihat/terdengar. Waktu dalam detik dari awal video."
        % (target_seconds, count, max(3, target_seconds // max(count, 1) - 1), max(4, target_seconds // max(count, 1) + 2), count, target_seconds)
    )
    content = [{"type": "text", "text": system_prompt}]
    if transcript:
        content.append({"type": "text", "text": "TRANSKRIP BERTANDA WAKTU:\n" + transcript[:50000]})
    for i, (path, ts) in enumerate(frames):
        try:
            with open(path, "rb") as f:
                b64 = base64.b64encode(f.read()).decode("ascii")
            content.append({"type": "text", "text": "Frame %d, sekitar detik %d" % (i+1, ts)})
            content.append({"type": "image_url", "image_url": {"url": "data:image/jpeg;base64," + b64}})
        except Exception as e:
            log("Frame dilewati: " + str(e))
    if not transcript and not frames:
        raise RuntimeError("Tidak ada transkrip maupun frame untuk dianalisis.")
    payload = {
        "model": model,
        "messages": [
            {"role": "system", "content": "Jawab hanya JSON valid. Jangan gunakan markdown."},
            {"role": "user", "content": content},
        ],
        "temperature": 0.2,
        "response_format": {"type": "json_object"},
    }
    data = api_request(api_root(base_url) + "/chat/completions", api_key, payload, "POST")
    try:
        answer = data["choices"][0]["message"]["content"]
        if isinstance(answer, list):
            answer = "".join(x.get("text", "") for x in answer if isinstance(x, dict))
        answer = re.sub(r"^```(?:json)?\s*|\s*```$", "", str(answer).strip(), flags=re.I)
        parsed = json.loads(answer)
    except Exception as e:
        raise RuntimeError("Respons model bukan JSON segmen yang valid: %s" % e)
    raw = parsed.get("segments", parsed.get("clips", []))
    segments = []
    for c in raw:
        try:
            a = max(0.0, float(c["start"]))
            b = min(float(duration), float(c["end"]))
            if b > a + 1:
                segments.append({"start": a, "end": b,
                    "title": str(c.get("title", "Momen pilihan"))[:80],
                    "reason": str(c.get("reason", ""))[:200],
                    "score": c.get("score", 0)})
        except Exception:
            continue
    if not segments:
        raise RuntimeError("Model tidak mengembalikan segmen video yang valid.")
    # Prioritaskan skor tertinggi, lalu susun berdasarkan kronologi untuk menjaga alur.
    segments.sort(key=lambda x: float(x.get("score") or 0), reverse=True)
    chosen = []
    total = 0.0
    max_piece = max(4.0, target_seconds / max(count, 1) + 2.0)
    for seg in segments:
        if len(chosen) >= count or total >= target_seconds:
            break
        length = seg["end"] - seg["start"]
        take = min(length, max_piece, target_seconds - total)
        if take < 2:
            continue
        # Hindari memilih rentang waktu yang bertumpuk dengan momen yang sudah dipilih.
        if any(not (seg["end"] <= old["start"] or seg["start"] >= old["end"]) for old in chosen):
            continue
        seg = dict(seg)
        seg["end"] = seg["start"] + take
        chosen.append(seg)
        total += take
    if total < target_seconds:
        raise RuntimeError("Total durasi momen dari AI hanya %.1f detik. Kurangi target durasi atau naikkan jumlah segmen/model." % total)
    chosen.sort(key=lambda x: x["start"])
    return chosen


# ---------------- jobs ----------------
def job_fetch(url):
    set_job(busy=True, stage="Mengambil info video", pct=0, error=None, clips=[], output=None)
    job["log"] = []
    try:
        info_cmd = ["yt-dlp", "--no-playlist", "--no-download",
                    "--print", "%(id)s\t%(title)s\t%(duration)s", url]
        proc = subprocess.run(info_cmd, capture_output=True, text=True, timeout=120)
        if proc.returncode != 0:
            raise RuntimeError("yt-dlp gagal membaca link: " + proc.stderr.strip()[-300:])
        vid, title, dur = proc.stdout.strip().split("\t")[:3]
        duration = float(dur) if dur and dur != "NA" else 0
        log("Video: %s (%s)" % (title, fmt_t(duration)))
        set_job(stage="Mengunduh video (H.264 <=1080p)")

        def on_line(line):
            m = re.search(r"\[download\]\s+([\d.]+)%", line)
            if m:
                set_job(pct=int(float(m.group(1))))
            if "download" in line.lower() or "merg" in line.lower():
                log(line[:200])

        # Unduh video terlebih dahulu. Subtitle sengaja dipisah agar HTTP 429
        # dari server subtitle YouTube tidak menggagalkan unduhan video.
        dl_cmd = [
            "yt-dlp", "--no-playlist", "--newline",
            "-f", "bv*[height<=1080][vcodec^=avc1]+ba[ext=m4a]/bv*[height<=1080]+ba/b[height<=1080]/b",
            "--merge-output-format", "mp4",
            "-o", os.path.join(WORK, "%(id)s.%(ext)s"), url,
        ]
        rc = run_stream(dl_cmd, on_line)
        if rc != 0:
            raise RuntimeError("Unduhan video gagal (kode %d). Cek log." % rc)

        # Subtitle hanya fitur tambahan. Jika YouTube membatasi permintaan
        # (HTTP 429) atau subtitle tidak tersedia, proses tetap dilanjutkan.
        set_job(stage="Video terunduh. Mencoba mengambil subtitle", pct=100)
        sub_cmd = [
            "yt-dlp", "--no-playlist", "--newline", "--skip-download",
            "--write-subs", "--write-auto-subs",
            "--sub-langs", "id.*,en.*", "--sub-format", "vtt",
            "-o", os.path.join(WORK, "%(id)s.%(ext)s"), url,
        ]
        sub_rc = run_stream(sub_cmd, lambda line: log(("[subtitle] " + line)[:200]))
        if sub_rc != 0:
            log("Peringatan: subtitle gagal diambil (mungkin HTTP 429). Video tetap bisa diproses; analisis AI akan memakai frame video.")
        else:
            log("Percobaan pengambilan subtitle selesai.")
        src = os.path.join(WORK, vid + ".mp4")
        if not os.path.exists(src):
            cands = [f for f in os.listdir(WORK) if f.startswith(vid) and not f.endswith(".vtt")]
            if not cands:
                raise RuntimeError("File video tidak ditemukan setelah unduh.")
            src = os.path.join(WORK, cands[0])
        if not duration:
            pr = subprocess.run(["ffprobe", "-v", "error", "-show_entries",
                                 "format=duration", "-of", "csv=p=0", src],
                                capture_output=True, text=True)
            try:
                duration = float(pr.stdout.strip())
            except Exception:
                duration = 0
        set_job(source={"file": src, "title": title, "duration": duration},
                stage="Video siap. Lanjut ke Analisis AI.", pct=100)
        log("Selesai. Durasi %s." % fmt_t(duration))
    except Exception as e:
        set_job(stage="Gagal", error=str(e))
        log("ERROR: " + str(e))
    finally:
        set_job(busy=False)


def job_analyze(count, target_seconds):
    src_info = job.get("source")
    if not src_info:
        set_job(error="Belum ada video. Ambil video dulu.")
        return
    cfg = load_config()
    api_key = cfg.get("api_key", "").strip()
    base_url = cfg.get("base_url", DEFAULT_BASE_URL).strip()
    model = cfg.get("model", "").strip()
    if not api_key:
        set_job(error="API key belum diisi.")
        return
    if not model:
        set_job(error="Pilih model dari daftar model terlebih dahulu.")
        return
    set_job(busy=True, stage="Menyiapkan transkrip", pct=5, error=None, clips=[], output=None)
    try:
        src = src_info["file"]
        duration = src_info["duration"]
        vid = os.path.splitext(os.path.basename(src))[0]
        vtts = [f for f in os.listdir(WORK) if f.startswith(vid) and f.endswith(".vtt")]
        vtts.sort(key=lambda f: (0 if ".id" in f else 1, len(f)))
        transcript = parse_vtt(os.path.join(WORK, vtts[0])) if vtts else ""
        log("Transkrip: %s" % ("ada (%d karakter)" % len(transcript) if transcript else "tidak tersedia; analisis visual"))
        set_job(stage="Mengambil frame seluruh video", pct=25)
        frames = extract_frames(src, duration)
        log("Frame sampel: %d" % len(frames))
        set_job(stage="Model AI menganalisis momen terbaik", pct=50)
        clips = ai_analyze(base_url, api_key, model, transcript, frames, duration, count, target_seconds)
        set_job(clips=clips, stage="Momen terpilih: %d segmen, total %d detik" % (len(clips), target_seconds), pct=100)
        log("AI memilih %d segmen dari berbagai timestamp; total %d detik." % (len(clips), target_seconds))
    except Exception as e:
        set_job(stage="Gagal", error=str(e))
        log("ERROR: " + str(e))
    finally:
        set_job(busy=False)


def build_filter(layout, crop, w, h):
    if layout == "blur":
        return ("[0:v]split[a][b];"
                "[a]scale=%d:%d:force_original_aspect_ratio=increase,crop=%d:%d,gblur=sigma=35[bg];"
                "[b]scale=%d:%d:force_original_aspect_ratio=decrease[fg];"
                "[bg][fg]overlay=(W-w)/2:(H-h)/2[v]" % (w, h, w, h, w, h))
    if layout == "zoom":
        x = {"left": "0", "centre": "(iw-ow)/2", "right": "(iw-ow)"}.get(crop, "(iw-ow)/2")
        return ("[0:v]scale=%d:%d:force_original_aspect_ratio=increase,"
                "crop=%d:%d:x='%s':y='(ih-oh)/2'[v]" % (w, h, w, h, x))
    # fit: utuh dengan bar hitam
    return ("[0:v]scale=%d:%d:force_original_aspect_ratio=decrease,"
            "pad=%d:%d:(ow-iw)/2:(oh-ih)/2:black[v]" % (w, h, w, h))


def job_render(segments, layout, crop, size):
    src_info = job.get("source")
    if not src_info:
        set_job(error="Belum ada video.")
        return
    if not segments:
        set_job(error="Belum ada hasil analisis AI. Tekan Cari momen terbaik dahulu.")
        return
    w, h = (720, 1280) if size == "720" else (1080, 1920)
    out_name = "clipper_%d.mp4" % int(time.time())
    out_path = os.path.join(OUT, out_name)
    temp_files = []
    concat_path = os.path.join(WORK, "concat_%d.txt" % int(time.time()))
    set_job(busy=True, stage="Merender dan menyusun %d momen" % len(segments), pct=0, error=None, output=None)
    try:
        for i, seg in enumerate(segments):
            a, b = float(seg["start"]), float(seg["end"])
            dur = b - a
            if dur <= 0:
                continue
            tmp = os.path.join(WORK, "segment_%02d_%d.mp4" % (i, int(time.time())))
            vf = build_filter(layout, crop, w, h)
            cmd = ["ffmpeg", "-y", "-ss", str(a), "-i", src_info["file"], "-t", str(dur),
                   "-filter_complex", vf, "-map", "[v]", "-map", "0:a?",
                   "-c:v", "libx264", "-preset", "veryfast", "-crf", "20",
                   "-c:a", "aac", "-b:a", "128k", "-ar", "44100", "-ac", "2",
                   "-avoid_negative_ts", "make_zero", "-movflags", "+faststart", tmp]
            log("Render segmen %d/%d: %s–%s (%s)" % (i+1, len(segments), fmt_t(a), fmt_t(b), seg.get("title", "Momen")))
            rc = run_stream(cmd, lambda line: log(line[:160]) if "error" in line.lower() else None)
            if rc != 0 or not os.path.exists(tmp):
                raise RuntimeError("Render segmen %d gagal (kode %d)." % (i+1, rc))
            temp_files.append(tmp)
            set_job(pct=int((i+1) / (len(segments)+1) * 85))
        if not temp_files:
            raise RuntimeError("Tidak ada segmen yang bisa dirender.")
        with open(concat_path, "w", encoding="utf-8") as f:
            for fp in temp_files:
                safe = fp.replace("'", "'\\''")
                f.write("file '%s'\n" % safe)
        log("Menggabungkan %d segmen menjadi satu video..." % len(temp_files))
        rc = run_stream(["ffmpeg", "-y", "-f", "concat", "-safe", "0", "-i", concat_path,
                         "-c", "copy", "-movflags", "+faststart", out_path],
                        lambda line: log(line[:160]) if "error" in line.lower() else None)
        if rc != 0 or not os.path.exists(out_path):
            # fallback encode concat if stream-copy concat has timestamp/codec mismatch
            rc = run_stream(["ffmpeg", "-y", "-f", "concat", "-safe", "0", "-i", concat_path,
                             "-c:v", "libx264", "-preset", "veryfast", "-crf", "20",
                             "-c:a", "aac", "-b:a", "128k", "-movflags", "+faststart", out_path])
        if rc != 0 or not os.path.exists(out_path):
            raise RuntimeError("Penggabungan segmen gagal (kode %d)." % rc)
        set_job(output=out_name, stage="Selesai: %d momen dirangkai" % len(temp_files), pct=100)
        log("Video final: outputs/" + out_name)
    except Exception as e:
        set_job(stage="Gagal", error=str(e))
        log("ERROR: " + str(e))
    finally:
        for fp in temp_files:
            try: os.remove(fp)
            except Exception: pass
        try: os.remove(concat_path)
        except Exception: pass
        set_job(busy=False)


# ---------------- UI ----------------
HTML = r"""<!DOCTYPE html>
<html lang="id"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Clipper Lokal v__VER__</title>
<style>
*{box-sizing:border-box} body{margin:0;font-family:system-ui,sans-serif;background:#0d0d1f;color:#e8e8f5;padding:14px}
h1{font-size:20px;margin:4px 0 2px} .sub{color:#9a9ac0;font-size:13px;margin-bottom:14px}
.card{background:#171730;border:1px solid #2a2a4d;border-radius:14px;padding:14px;margin-bottom:14px}
.card h2{font-size:15px;margin:0 0 10px;color:#b9a7ff}
label{display:block;font-size:13px;color:#9a9ac0;margin:8px 0 4px}
input[type=text],input[type=password],input[type=number],select{width:100%;padding:11px;border-radius:10px;border:1px solid #33335e;background:#0d0d1f;color:#fff;font-size:15px}
button{width:100%;padding:13px;border:0;border-radius:12px;background:linear-gradient(90deg,#6d3df0,#2f7fe0);color:#fff;font-size:16px;font-weight:600;margin-top:10px}
button:disabled{opacity:.45}
.row{display:flex;gap:8px}.row>*{flex:1}
.bar{height:12px;background:#26264a;border-radius:8px;overflow:hidden;margin:8px 0}
.bar>i{display:block;height:100%;width:0;background:linear-gradient(90deg,#a06bff,#4fc3f7);transition:width .4s}
#log{background:#07071a;border-radius:10px;padding:10px;font-family:monospace;font-size:11px;white-space:pre-wrap;max-height:170px;overflow:auto;color:#9fd0a8}
.clip{border:1px solid #33335e;border-radius:12px;padding:10px;margin:8px 0;background:#10102a}
.clip b{color:#ffd479}.clip .r{color:#9a9ac0;font-size:12px}
.clip input[type=number]{width:86px;display:inline-block}
.err{color:#ff8a8a;font-size:14px;min-height:18px}
video{width:100%;border-radius:12px;background:#000}
a.dl{display:block;text-align:center;background:#1d7a3a;color:#fff;padding:13px;border-radius:12px;text-decoration:none;font-weight:600;margin-top:10px}
.pill{display:inline-block;background:#26264a;border-radius:20px;padding:3px 10px;font-size:12px;color:#c9c9ee}
</style></head><body>
<h1>🎬 Clipper Lokal <span class="pill">v__VER__</span></h1>
<div class="sub">Clipper video otomatis: AI memilih momen terbaik dari seluruh video lalu merangkainya menjadi satu video pendek.</div>

<div class="card"><h2>1 · Koneksi AI (OpenAI-compatible)</h2>
<label>Base URL API</label><input type="text" id="base" placeholder="https://openrouter.ai/api/v1">
<label>API Key</label><input type="password" id="key" placeholder="API key provider">
<label>Model vision</label><select id="model"><option value="">Ambil daftar model terlebih dahulu</option></select>
<button id="btnModels">Fetch model available</button><button id="btnKey">Simpan konfigurasi AI</button>
<div id="keyState" class="sub" style="margin-top:6px">Gunakan endpoint OpenAI-compatible dan model yang mendukung input gambar/vision.</div></div>

<div class="card"><h2>2 · Link YouTube</h2>
<input type="text" id="url" placeholder="https://www.youtube.com/watch?v=...">
<button id="btnFetch">Ambil video</button>
<div id="srcInfo" class="sub" style="margin-top:8px"></div></div>

<div class="card"><h2>3 · Analisis AI</h2>
<label>Maksimal jumlah potongan</label>
<select id="count"><option>3</option><option selected>5</option><option>8</option><option>12</option></select>
<label>Durasi total video akhir (detik)</label><input type="number" id="target" value="30" min="10" max="180">
<button id="btnAnalyze">AI cari best moments</button>
<div id="clips"></div></div>

<div class="card"><h2>4 · Rangkai & Render (9:16)</h2>
<div class="sub">Semua segmen pilihan AI akan dipotong dari timestamp masing-masing dan digabung berurutan menjadi satu video.</div>
<label>Layout</label>
<select id="layout"><option value="blur">Blur (latar buram, video utuh di tengah)</option>
<option value="zoom">Zoom to fill (penuh, terpotong)</option>
<option value="fit">Utuh (bar hitam)</option></select>
<label>Posisi crop (untuk Zoom)</label>
<select id="crop"><option value="left">Kiri</option><option value="centre" selected>Tengah</option><option value="right">Kanan</option></select>
<label>Ukuran output</label>
<select id="size"><option value="720" selected>720×1280 (cepat)</option><option value="1080">1080×1920 (tajam, lebih lambat)</option></select>
<button id="btnRender">Render & rangkai semua momen AI</button>
<div id="result"></div></div>

<div class="card"><h2>Proses</h2>
<div id="stage">Siap</div>
<div class="bar"><i id="bar"></i></div>
<div class="err" id="err"></div>
<div id="log"></div></div>

<script>
const $=id=>document.getElementById(id);
async function post(p,b){const r=await fetch(p,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(b||{})});return r.json()}
function pick(i,s,e){document.querySelectorAll('.clip').forEach(c=>c.style.borderColor='#33335e');$('clip'+i).style.borderColor='#a06bff';}
$('btnKey').onclick=async()=>{const r=await post('/api/config',{base_url:$('base').value.trim(),key:$('key').value.trim(),model:$('model').value});$('keyState').textContent=r.msg||r.error||''};
$('btnModels').onclick=async()=>{const r=await post('/api/models',{base_url:$('base').value.trim(),key:$('key').value.trim()});if(r.error){$('keyState').textContent=r.error;return}$('model').innerHTML=(r.models||[]).map(m=>'<option value="'+m.replace(/"/g,'&quot;')+'">'+m+'</option>').join('');$('keyState').textContent='Model ditemukan: '+r.models.length+'. Pilih model vision.'};
$('btnFetch').onclick=async()=>{const r=await post('/api/fetch',{url:$('url').value.trim()});if(r.error)alert(r.error)};
$('btnAnalyze').onclick=async()=>{const r=await post('/api/analyze',{count:parseInt($('count').value),target:parseInt($('target').value)});if(r.error)alert(r.error)};
$('btnRender').onclick=async()=>{const r=await post('/api/render',{layout:$('layout').value,crop:$('crop').value,size:$('size').value});if(r.error)alert(r.error)};
let lastClips='';
async function tick(){
  try{
    const s=await (await fetch('/api/state')).json();
    $('stage').textContent=s.stage+(s.busy?' · '+s.pct+'%':'');
    $('bar').style.width=s.pct+'%';
    $('err').textContent=s.error||'';
    $('log').textContent=(s.log||[]).join('\n');
    $('log').scrollTop=1e6;
    $('btnFetch').disabled=s.busy;$('btnAnalyze').disabled=s.busy;$('btnRender').disabled=s.busy;
    if(s.config){if(!$('base').value)$('base').value=s.config.base_url||'';if(s.config.model&&!$('model').value)$('model').innerHTML='<option value="'+s.config.model+'">'+s.config.model+'</option>';}
    if(s.has_key)$('keyState').textContent='Konfigurasi AI tersimpan ✓';
    if(s.source)$('srcInfo').innerHTML='📹 <b>'+s.source.title+'</b> · durasi '+Math.floor(s.source.duration/60)+'m '+Math.round(s.source.duration%60)+'d';
    const cj=JSON.stringify(s.clips||[]);
    if(cj!==lastClips){lastClips=cj;
      $('clips').innerHTML=(s.clips||[]).map((c,i)=>'<div class="clip" id="clip'+i+'"><b>'+c.title+'</b> · skor '+c.score+'<div class="r">'+c.reason+'</div><div class="r">'+Math.floor(c.start/60)+':'+String(c.start%60).padStart(2,'0')+' – '+Math.floor(c.end/60)+':'+String(c.end%60).padStart(2,'0')+' ('+(c.end-c.start).toFixed(1)+' detik)</div></div>').join('');
    }
    if(s.output)$('result').innerHTML='<video controls src="/outputs/'+s.output+'"></video><a class="dl" href="/outputs/'+s.output+'" download>⬇ Unduh '+s.output+'</a>';
  }catch(e){}
}
setInterval(tick,1200);tick();
</script></body></html>"""

# ---------------- HTTP ----------------
class Handler(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def _json(self, obj, code=200):
        data = json.dumps(obj).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def _body(self):
        try:
            n = int(self.headers.get("Content-Length", 0))
            return json.loads(self.rfile.read(n).decode("utf-8")) if n else {}
        except Exception:
            return {}

    def do_GET(self):
        path = urlparse(self.path).path
        if path == "/":
            data = HTML.replace("__VER__", VERSION).encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)
        elif path == "/api/state":
            with state_lock:
                snap = dict(job)
            cfg = load_config()
            snap["has_key"] = bool(cfg.get("api_key"))
            snap["config"] = {"base_url": cfg.get("base_url", DEFAULT_BASE_URL), "model": cfg.get("model", "")}
            snap["log"] = list(snap["log"])
            self._json(snap)
        elif path.startswith("/outputs/"):
            name = os.path.basename(path)
            fp = os.path.join(OUT, name)
            if not os.path.exists(fp):
                self.send_error(404)
                return
            size = os.path.getsize(fp)
            rng = self.headers.get("Range")
            start, end = 0, size - 1
            code = 200
            if rng:
                m = re.match(r"bytes=(\d+)-(\d*)", rng)
                if m:
                    start = int(m.group(1))
                    end = int(m.group(2)) if m.group(2) else size - 1
                    code = 206
            self.send_response(code)
            self.send_header("Content-Type", "video/mp4")
            self.send_header("Accept-Ranges", "bytes")
            self.send_header("Content-Length", str(end - start + 1))
            if code == 206:
                self.send_header("Content-Range", "bytes %d-%d/%d" % (start, end, size))
            self.end_headers()
            with open(fp, "rb") as f:
                f.seek(start)
                left = end - start + 1
                while left > 0:
                    chunk = f.read(min(65536, left))
                    if not chunk:
                        break
                    self.wfile.write(chunk)
                    left -= len(chunk)
        else:
            self.send_error(404)

    def do_POST(self):
        path = urlparse(self.path).path
        body = self._body()
        if path == "/api/models":
            base_url = str(body.get("base_url", DEFAULT_BASE_URL)).strip()
            key = str(body.get("key", "")).strip()
            if not key:
                return self._json({"error": "Isi API key terlebih dahulu."}, 400)
            try:
                return self._json({"models": fetch_models(base_url, key)})
            except Exception as e:
                return self._json({"error": str(e)}, 400)
        if path == "/api/config":
            base_url = str(body.get("base_url", DEFAULT_BASE_URL)).strip()
            key = str(body.get("key", "")).strip()
            model = str(body.get("model", "")).strip()
            if not key:
                key = load_config().get("api_key", "")
            if not key:
                return self._json({"error": "API key belum diisi."}, 400)
            if not model:
                model = load_config().get("model", "")
            cfg = load_config()
            cfg.update({"base_url": base_url, "api_key": key, "model": model})
            save_config(cfg)
            return self._json({"msg": "Konfigurasi AI tersimpan ✓"})
        if job.get("busy"):
            return self._json({"error": "Masih ada proses berjalan, tunggu selesai."}, 409)
        if path == "/api/fetch":
            url = str(body.get("url", "")).strip()
            if "youtu" not in url:
                return self._json({"error": "Itu bukan link YouTube."}, 400)
            threading.Thread(target=job_fetch, args=(url,), daemon=True).start()
            return self._json({"ok": True})
        if path == "/api/analyze":
            threading.Thread(target=job_analyze, args=(int(body.get("count", 5)), int(body.get("target", 30))), daemon=True).start()
            return self._json({"ok": True})
        if path == "/api/render":
            segments = list(job.get("clips") or [])
            if not segments:
                return self._json({"error": "Jalankan analisis AI terlebih dahulu."}, 400)
            threading.Thread(
                target=job_render,
                args=(segments, body.get("layout", "blur"), body.get("crop", "centre"), body.get("size", "720")),
                daemon=True).start()
            return self._json({"ok": True})
        self.send_error(404)


def main():
    for tool in ("ffmpeg", "yt-dlp"):
        if shutil.which(tool) is None:
            print("PERINGATAN: '%s' tidak ditemukan. Jalankan setup.sh dulu." % tool)
    srv = ThreadingHTTPServer(("127.0.0.1", PORT), Handler)
    print("Clipper Lokal v%s berjalan." % VERSION)
    print("Buka di browser HP:  http://127.0.0.1:%d" % PORT)
    print("Biarkan Termux tetap terbuka selama memproses. Ctrl+C untuk berhenti.")
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
