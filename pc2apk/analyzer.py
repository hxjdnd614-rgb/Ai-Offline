"""Local rule-based analyzer. Standard library only: no network, no API."""
import os
import re
import struct
import sys
import zipfile

SKIP_DIRS = {".git", "__macosx", "__pycache__", ".github", "node_modules"}

KINDS = {
    "model": {".obj", ".fbx", ".glb", ".gltf", ".dae", ".3ds", ".stl", ".ply", ".blend"},
    "texture": {".png", ".jpg", ".jpeg", ".bmp", ".gif", ".webp", ".tga", ".dds"},
    "audio": {".wav", ".ogg", ".mp3", ".flac", ".m4a"},
    "video": {".mp4", ".webm", ".avi", ".mkv", ".ogv"},
    "font": {".ttf", ".otf"},
    "data": {".json", ".xml", ".ini", ".cfg", ".csv", ".txt", ".yml", ".yaml",
             ".lang", ".properties"},
    "script": {".py", ".js", ".lua", ".cs", ".gd", ".rpy"},
}
KIVY_TEX = {".png", ".jpg", ".jpeg", ".bmp", ".gif", ".webp"}
KIVY_AUDIO = {".wav", ".ogg", ".mp3"}

MACHINES = {0x14C: "x86", 0x8664: "x64", 0x1C0: "ARM", 0xAA64: "ARM64"}
MARKERS = {
    b"UnityPlayer": "unity", b"UnityEngine": "unity",
    b"Unreal Engine": "unreal", b"UnrealEngine": "unreal",
    b"Godot Engine": "godot", b"PyInstaller": "pyinstaller",
}
ENGINE_LABELS = {
    "unity": "Unity", "unreal": "Unreal Engine", "godot": "Godot",
    "gamemaker": "GameMaker", "renpy": "Ren'Py", "rpgmaker_web": "RPG Maker MV/MZ",
    "rpgmaker_old": "RPG Maker XP/VX/Ace", "java": "Java", "love": "LOVE2D",
    "flash": "Flash", "web": "Web (HTML/JS)", "electron": "Electron",
    "python": "Python", "native": "Native Windows EXE", "unknown": "Unknown",
}
STD = getattr(sys, "stdlib_module_names", set())


def kind_of(rel):
    ext = os.path.splitext(rel)[1].lower()
    for k, s in KINDS.items():
        if ext in s:
            return k
    return None


def human(n):
    for u in ("B", "KB", "MB", "GB"):
        if n < 1024:
            return "%.1f%s" % (n, u)
        n /= 1024.0
    return "%.1fTB" % n


def prepare_source(path, workdir):
    """Return a folder to analyze. Accepts folder, .zip or a single file (.exe)."""
    path = os.path.abspath(path)
    if os.path.isdir(path):
        return path
    if os.path.isfile(path) and zipfile.is_zipfile(path):
        dest = os.path.join(workdir, "src")
        os.makedirs(dest, exist_ok=True)
        base = os.path.realpath(dest)
        with zipfile.ZipFile(path) as z:
            for m in z.infolist():
                target = os.path.realpath(os.path.join(dest, m.filename))
                if target != base and not target.startswith(base + os.sep):
                    continue  # zip-slip protection
                z.extract(m, dest)
        entries = [e for e in os.listdir(dest) if e.lower() != "__macosx"]
        if len(entries) == 1 and os.path.isdir(os.path.join(dest, entries[0])):
            return os.path.join(dest, entries[0])
        return dest
    if os.path.isfile(path):
        return os.path.dirname(path)
    raise RuntimeError("Source not found: " + path)


def walk(root):
    for base, dirs, files in os.walk(root):
        dirs[:] = [d for d in dirs if d.lower() not in SKIP_DIRS]
        for f in files:
            full = os.path.join(base, f)
            try:
                size = os.path.getsize(full)
            except OSError:
                continue
            yield full, os.path.relpath(full, root).replace("\\", "/"), size


def read_pe(path, scan_mb=32):
    """Tiny PE header reader (no pefile needed). Returns dict or None."""
    try:
        with open(path, "rb") as f:
            head = f.read(64)
            if head[:2] != b"MZ":
                return None
            off = struct.unpack_from("<I", head, 0x3C)[0]
            f.seek(off)
            h = f.read(96)
            if h[:4] != b"PE\0\0":
                return None
            machine = struct.unpack_from("<H", h, 4)[0]
            subsystem = struct.unpack_from("<H", h, 24 + 68)[0]
            f.seek(0)
            found, tail, left = set(), b"", scan_mb * 1048576
            while left > 0:
                chunk = f.read(min(4194304, left))
                if not chunk:
                    break
                left -= len(chunk)
                data = tail + chunk
                for m, e in MARKERS.items():
                    if m in data:
                        found.add(e)
                tail = data[-32:]
        return {"arch": MACHINES.get(machine, hex(machine)),
                "gui": subsystem == 2, "markers": sorted(found)}
    except (OSError, struct.error):
        return None


def py_imports(root, pys):
    mods = set()
    for rel in pys[:300]:
        try:
            with open(os.path.join(root, rel), "r", encoding="utf-8", errors="ignore") as f:
                txt = f.read(300000)
        except OSError:
            continue
        for m in re.finditer(r"^\s*(?:from|import)\s+([A-Za-z_][A-Za-z0-9_]*)", txt, re.M):
            mods.add(m.group(1))
    local = {os.path.splitext(os.path.basename(p))[0] for p in pys}
    local |= {p.split("/")[0] for p in pys if "/" in p}
    return sorted(m for m in mods if m not in STD and m not in local)


def pick_entry(rels, names, exts):
    """Shallowest file among preferred names, else shallowest file with the ext."""
    cands = [r for r in rels if os.path.splitext(r)[1].lower() in exts]
    if not cands:
        return None
    def score(r):
        base = os.path.basename(r).lower()
        pref = names.index(base) if base in names else len(names)
        return (pref, r.count("/"), len(r))
    return sorted(cands, key=score)[0]


def analyze(root):
    entries = list(walk(root))
    rels = [r for _, r, _ in entries]
    low = [r.lower() for r in rels]
    names = {os.path.basename(r) for r in low}
    total = sum(s for _, _, s in entries)

    assets = {k: [] for k in KINDS}
    for _, rel, size in entries:
        k = kind_of(rel)
        if k:
            assets[k].append((rel, size))

    exes = []
    for full, rel, size in sorted(entries, key=lambda e: -e[2]):
        if rel.lower().endswith(".exe") and len(exes) < 3:
            info = read_pe(full) or {}
            info["path"] = rel
            exes.append(info)
    markers = {m for e in exes for m in e.get("markers", [])}

    def part(s):
        return any(s in r for r in low)

    def ext(e):
        return any(r.endswith(e) for r in low)

    ev, notes = [], []
    engine, route = "unknown", "scratch"
    web_entry = py_entry = None
    imports = []

    if names & {"unityplayer.dll", "globalgamemanagers", "gameassembly.dll", "libunity.so"} \
            or part("_data/managed/") or part("_data/il2cpp_data/") or "unity" in markers:
        engine = "unity"
        ev.append("UnityPlayer.dll / *_Data / globalgamemanagers found")
        notes.append("Unity builds are compiled for Windows. Only the raw assets can be reused.")
    elif part("engine/binaries") or ext(".uasset") or ext(".uproject") \
            or part("content/paks/") or "unreal" in markers:
        engine = "unreal"
        ev.append("Unreal markers found (.pak / Engine/Binaries)")
        notes.append("Unreal assets are packed in .pak files and cannot be read offline.")
    elif ext(".pck") or "project.godot" in names or "godot" in markers:
        engine = "godot"
        ev.append("Godot .pck / project.godot found")
        notes.append("If you own the project, export it to Android from Godot directly.")
    elif names & {"data.win", "game.droid"}:
        engine = "gamemaker"
        ev.append("GameMaker data.win found")
    elif part("renpy/") or ext(".rpa") or ext(".rpyc") or ext(".rpy"):
        engine = "renpy"
        ev.append("Ren'Py files found")
        notes.append("Ren'Py has its own Android packager; use it if you have the source.")
    elif part("js/rpg_core.js") or part("js/rmmz_core.js"):
        engine, route = "rpgmaker_web", "webview"
        ev.append("rpg_core.js / rmmz_core.js found")
    elif any(re.search(r"rgss\d*\w*\.dll$", n) for n in names):
        engine = "rpgmaker_old"
        ev.append("RGSS DLL found")
    elif any(os.path.basename(r) == "index.html" or r.endswith(".html") for r in low):
        engine, route = "web", "webview"
        web_entry = pick_entry(rels, ["index.html", "game.html", "main.html"], {".html", ".htm"})
        ev.append("HTML entry: %s" % web_entry)
        if ext(".wasm"):
            notes.append(".wasm files may not load from file:// inside a WebView.")
    elif ext(".jar"):
        engine = "java"
        ev.append(".jar found")
    elif ext(".love"):
        engine = "love"
        ev.append(".love found")
    elif ext(".swf"):
        engine = "flash"
        ev.append(".swf found")
    elif part("resources/app.asar") or "electron" in markers:
        engine = "electron"
        ev.append("Electron app.asar found")
        notes.append("Extract app.asar offline (npx asar extract) and run again: it is usually plain HTML/JS.")
    elif assets["script"] and ext(".py"):
        pys = [r for r in rels if r.lower().endswith(".py")]
        imports = py_imports(root, pys)
        py_entry = pick_entry(pys, ["main.py", "game.py", "app.py", "run.py", "start.py"], {".py"})
        engine = "python"
        route = "direct" if "kivy" in imports else "partial"
        ev.append("%d .py files, entry: %s" % (len(pys), py_entry))
        if "pygame" in imports:
            notes.append("pygame is not supported by python-for-android's SDL2 bootstrap: "
                         "expect to port the game to Kivy.")
        if route == "partial":
            notes.append("Third-party imports: %s. Make sure each has a python-for-android recipe."
                         % (", ".join(imports) or "none"))
    elif exes:
        engine = "native"
        ev.append("Windows executable(s): %s" % ", ".join(e["path"] for e in exes))
        if "pyinstaller" in markers:
            ev.append("EXE looks PyInstaller-packed (extract the .pyc offline, then re-run)")
        notes.append("A compiled EXE cannot be translated to Android automatically.")

    if engine == "unknown" and not any(assets[k] for k in ("model", "texture", "audio")):
        notes.append("No recognizable game files found.")

    return {
        "root": root, "files": len(entries), "bytes": total,
        "engine": engine, "label": ENGINE_LABELS[engine], "route": route,
        "evidence": ev, "notes": notes, "exes": exes, "assets": assets,
        "web_entry": web_entry, "py_entry": py_entry, "py_imports": imports,
    }


def format_report(a):
    L = ["== ANALYSIS ==",
         "Engine : %s" % a["label"],
         "Route  : %s" % {"webview": "convert (WebView wrapper)",
                          "direct": "convert (Kivy/Python)",
                          "partial": "convert (experimental) or build from scratch",
                          "scratch": "build a new game from the assets"}[a["route"]],
         "Files  : %d (%s)" % (a["files"], human(a["bytes"]))]
    for e in a["evidence"]:
        L.append("  - " + e)
    for e in a["exes"]:
        if "arch" in e:
            L.append("  EXE %s: %s %s" % (e["path"], e["arch"], "GUI" if e.get("gui") else "console"))
    L.append("")
    L.append("== ASSETS ==")
    for k, items in a["assets"].items():
        if items:
            L.append("%-8s %4d files  %s" % (k, len(items), human(sum(s for _, s in items))))
    if a["notes"]:
        L.append("")
        L.append("== NOTES ==")
        L.extend("- " + n for n in a["notes"])
    return "\n".join(L)
