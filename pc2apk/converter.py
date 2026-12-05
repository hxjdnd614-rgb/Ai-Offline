"""Project writers for the 'convert' routes. Standard library only."""
import json
import os
import re
import shutil
import zipfile

from . import templates as T

JUNK = {"thumbs.db", ".ds_store", "desktop.ini"}
NATIVE_EXT = {".exe", ".dll", ".msi", ".bat", ".pdb", ".lib", ".ilk"}

DEFAULT_CONTROLS = {
    "_comment": "Edit me. Keys are names: w a s d up down left right space escape enter shift.",
    "touch_overlay": True,
    "mouse_to_touch": True,
    "joystick": {"side": "left",
                 "keys": {"up": ["w", "up"], "down": ["s", "down"],
                          "left": ["a", "left"], "right": ["d", "right"]}},
    "buttons": [
        {"id": "A", "label": "DASH", "action": "dash", "keys": ["space"]},
        {"id": "B", "label": "II", "action": "pause", "keys": ["escape", "p"]},
    ],
}


def safe_ident(name, default="game"):
    s = re.sub(r"[^A-Za-z0-9]+", "", name).lower()
    if not s or not s[0].isalpha():
        s = default + s
    return s[:30]


def safe_file(name):
    return re.sub(r"[^A-Za-z0-9_.-]+", "_", name).strip("_") or "x"


def unique_dir(base):
    p, i = base, 2
    while os.path.exists(p):
        p = "%s_%d" % (base, i)
        i += 1
    return p


def copy_tree(src, dst, max_bytes, skip_ext=()):
    n = total = skipped = 0
    for base, dirs, files in os.walk(src):
        dirs[:] = [d for d in dirs if d.lower() not in ("__macosx", ".git", ".github")]
        for f in files:
            ext = os.path.splitext(f)[1].lower()
            full = os.path.join(base, f)
            try:
                size = os.path.getsize(full)
            except OSError:
                continue
            if f.lower() in JUNK or ext in skip_ext or total + size > max_bytes:
                skipped += 1
                continue
            dst_file = os.path.join(dst, os.path.relpath(full, src))
            os.makedirs(os.path.dirname(dst_file), exist_ok=True)
            shutil.copy2(full, dst_file)
            n += 1
            total += size
    return n, total, skipped


def write_text(path, text):
    os.makedirs(os.path.dirname(path) or ".", exist_ok=True)
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)


def project_exts(proj):
    exts = {"py"}
    for _, _, files in os.walk(proj):
        for f in files:
            e = os.path.splitext(f)[1].lower().lstrip(".")
            if e and re.match(r"^[a-z0-9]+$", e):
                exts.add(e)
    return sorted(exts)


def write_common(proj, title, route, requirements, edit, notes, orientation="landscape"):
    pkg = safe_ident(title)
    spec = os.path.join(proj, "buildozer.spec")
    if os.path.exists(spec):
        os.replace(spec, spec + ".orig")
    text = (T.SPEC.replace("__TITLE__", title.replace("\n", " "))
            .replace("__PKG__", pkg)
            .replace("__EXTS__", ",".join(project_exts(proj)))
            .replace("__REQS__", ",".join(requirements))
            .replace("__ORIENT__", orientation))
    write_text(spec, text)
    write_text(os.path.join(proj, ".github", "workflows", "build.yml"),
               T.WORKFLOW.replace("__ARTIFACT__", pkg))
    readme = (T.README.replace("__TITLE__", title).replace("__ROUTE__", route)
              .replace("__ARTIFACT__", pkg).replace("__EDIT__", edit)
              .replace("__NOTES__", "\n".join("- " + n for n in notes) or "-"))
    write_text(os.path.join(proj, "README.md"), readme)


def inject_touch(entry_abs, controls):
    d = os.path.dirname(entry_abs)
    write_text(os.path.join(d, "pc2apk_controls.js"),
               "window.PC2APK_CONTROLS = " + json.dumps(controls) + ";\n")
    write_text(os.path.join(d, "pc2apk_touch.js"), T.read_kit("touch_controls.txt"))
    with open(entry_abs, "rb") as f:
        raw = f.read()
    try:
        html, enc = raw.decode("utf-8"), "utf-8"
    except UnicodeDecodeError:
        html, enc = raw.decode("latin-1"), "latin-1"
    if "pc2apk_touch.js" in html:
        return
    tag = '<script src="pc2apk_controls.js"></script>\n<script src="pc2apk_touch.js"></script>\n'
    idx = html.lower().rfind("</body>")
    html = html + tag if idx < 0 else html[:idx] + tag + html[idx:]
    with open(entry_abs, "wb") as f:
        f.write(html.encode(enc))


def convert_web(a, proj, title, max_bytes, controls):
    game = os.path.join(proj, "game")
    n, total, skipped = copy_tree(a["root"], game, max_bytes, NATIVE_EXT)
    entry = a["web_entry"]
    inject_touch(os.path.join(game, *entry.split("/")), controls)
    write_text(os.path.join(proj, "controls.json"), json.dumps(controls, indent=2))
    write_text(os.path.join(proj, "main.py"),
               T.read_kit("web_main.txt").replace("__ENTRY__", entry))
    notes = ["Copied %d files, skipped %d (EXE/DLL or over the size limit)." % (n, skipped)]
    notes += a["notes"]
    write_common(proj, title, "WebView wrapper", ["python3", "kivy==2.3.0", "pyjnius", "android"],
                 T.EDIT_WEB, notes)
    return notes


def convert_python(a, proj, title, max_bytes):
    n, total, skipped = copy_tree(a["root"], proj, max_bytes, NATIVE_EXT)
    entry = a["py_entry"]
    if entry != "main.py":
        folder = os.path.dirname(entry)
        write_text(os.path.join(proj, "main.py"),
                   "import os, runpy\n"
                   "HERE = os.path.dirname(os.path.abspath(__file__))\n"
                   "os.chdir(os.path.join(HERE, %r))\n"
                   "runpy.run_path(os.path.join(HERE, %r), run_name='__main__')\n"
                   % (folder, entry))
    reqs = ["python3"]
    for m in a["py_imports"]:
        reqs.append("kivy==2.3.0" if m == "kivy" else m)
    notes = ["Copied %d files, skipped %d." % (n, skipped)] + a["notes"]
    write_common(proj, title, "Python project", reqs, T.EDIT_PY, notes)
    return notes


def zip_dir(folder, zip_path):
    with zipfile.ZipFile(zip_path, "w", zipfile.ZIP_DEFLATED) as z:
        for base, _, files in os.walk(folder):
            for f in files:
                full = os.path.join(base, f)
                z.write(full, os.path.join(os.path.basename(folder),
                                           os.path.relpath(full, folder)))
    return zip_path
