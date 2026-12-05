"""Build-from-scratch route: take models, textures, audio, menus and make a new Kivy game."""
import json
import os
import re

from . import converter as C
from . import templates as T
from .analyzer import KIVY_AUDIO, KIVY_TEX

ROLE_WORDS = {
    "player": ("player", "hero", "character", "char", "protagonist", "pilot", "ship", "avatar"),
    "enemy": ("enemy", "monster", "zombie", "ai", "foe", "mob", "boss", "villain", "bot"),
    "item": ("item", "coin", "pickup", "star", "gem", "orb", "ball", "gold", "collect",
             "powerup", "bonus", "fruit"),
    "background": ("bg", "background", "backdrop", "sky", "map", "level", "floor",
                   "ground", "terrain", "scene", "wallpaper"),
    "ui": ("ui", "icon", "button", "logo", "hud", "cursor", "font"),
}
MUSIC_WORDS = ("music", "bgm", "theme", "song", "ambient", "soundtrack", "menu", "loop")
MENU_HINTS = ("menu", "ui", "lang", "locale", "string", "text", "english", "arabic", "l10n")
MENU_KEYS = {
    "play": ("play", "start", "new game", "continue", "career", "campaign",
             "العب", "ابدأ", "بدء", "لعب", "مسيرة"),
    "settings": ("setting", "option", "إعدادات", "خيارات"),
    "quit": ("quit", "exit", "خروج", "إنهاء"),
    "back": ("back", "return", "رجوع", "عودة"),
}


def tokens(rel):
    return [t for t in re.split(r"[^a-z0-9]+", rel.lower()) if t]


def role_of(rel):
    toks = tokens(rel)
    for role, words in ROLE_WORDS.items():
        for w in words:
            for t in toks:
                if t == w or (len(w) > 3 and t.startswith(w)):
                    return role
    return None


def assign_textures(textures):
    """textures: [(rel, size)] -> dict of roles. Rule-based, with a size heuristic fallback."""
    by = {"player": [], "enemy": [], "item": [], "background": [], "ui": [], None: []}
    for rel, size in textures:
        by[role_of(rel)].append((rel, size))
    rest = sorted(by[None], key=lambda x: x[1])
    if not by["player"] and rest:
        by["player"].append(rest.pop(len(rest) // 2))
    if not by["enemy"] and rest:
        by["enemy"] = rest[:3]
        rest = rest[3:]
    if not by["item"] and rest:
        by["item"] = rest[:3]
    return by


def extract_menu(root, data_files):
    """Pick menu labels from menu/ui/lang-like data files. Returns dict action->label."""
    found = {}
    for rel, size in data_files:
        if size > 512 * 1024 or not any(h in rel.lower() for h in MENU_HINTS):
            continue
        try:
            with open(os.path.join(root, rel), "r", encoding="utf-8", errors="ignore") as f:
                text = f.read()
        except OSError:
            continue
        cands = []
        try:
            def walk(o):
                if isinstance(o, dict):
                    for v in o.values():
                        walk(v)
                elif isinstance(o, list):
                    for v in o:
                        walk(v)
                elif isinstance(o, str):
                    cands.append(o)
            walk(json.loads(text))
        except ValueError:
            for line in text.splitlines():
                m = re.split(r"[=:,;\t]", line, maxsplit=1)
                cands.append(m[-1] if len(m) > 1 else line)
                cands.extend(re.findall(r">([^<>]{2,24})<", line))
        for c in cands:
            c = c.strip().strip("\"'")
            if not (2 <= len(c) <= 24) or not any(ch.isalpha() for ch in c) or re.search(r"[{}/\\]", c):
                continue
            low = c.lower()
            for action, words in MENU_KEYS.items():
                if action not in found and any(w in low for w in words):
                    found[action] = c
    return found


def detect_controls(root, data_files):
    controls = json.loads(json.dumps(C.DEFAULT_CONTROLS))
    for rel, size in data_files:
        low = rel.lower()
        if size > 256 * 1024 or not any(k in low for k in
                                         ("input", "control", "keybind", "keymap", "binding", "config")):
            continue
        try:
            with open(os.path.join(root, rel), "r", encoding="utf-8", errors="ignore") as f:
                text = f.read().lower()
        except OSError:
            continue
        for word in ("sprint", "run", "dash", "boost"):
            if re.search(r"\b" + word + r"\b", text):
                controls["buttons"][0]["label"] = word.upper()
                return controls
    return controls


def build_scratch(a, proj, title, max_bytes):
    root = a["root"]
    A = a["assets"]
    used = [0]
    cfg = {"title": title, "font": None, "player": None, "enemies": [], "items": [],
           "backgrounds": [], "music": [], "sfx": [], "models": []}

    def put(rel, folder, prefix, idx, max_file=20 * 1048576):
        src = os.path.join(root, rel)
        size = os.path.getsize(src)
        if size > max_file or used[0] + size > max_bytes:
            return None
        stem, ext = os.path.splitext(os.path.basename(rel))
        name = "%s%02d_%s%s" % (prefix, idx, C.safe_file(stem)[:24], ext.lower())
        dst = os.path.join(proj, "assets", folder, name)
        os.makedirs(os.path.dirname(dst), exist_ok=True)
        with open(src, "rb") as fi, open(dst, "wb") as fo:
            fo.write(fi.read())
        used[0] += size
        return "assets/%s/%s" % (folder, name)

    usable = [(r, s) for r, s in A["texture"] if os.path.splitext(r)[1].lower() in KIVY_TEX]
    tex = [(r, s) for r, s in usable if s >= 16]
    roles = assign_textures(tex)
    i = 0

    def take(role, limit, folder="textures"):
        nonlocal i
        out = []
        for rel, _ in roles[role][:limit]:
            i += 1
            p = put(rel, folder, "t", i)
            if p:
                out.append(p)
        return out

    pl = take("player", 1)
    cfg["player"] = pl[0] if pl else None
    cfg["enemies"] = take("enemy", 4)
    cfg["items"] = take("item", 4)
    cfg["backgrounds"] = take("background", 3)

    aud = [(r, s) for r, s in A["audio"] if os.path.splitext(r)[1].lower() in KIVY_AUDIO]
    music = [x for x in aud if any(w in tokens(x[0]) for w in MUSIC_WORDS) or x[1] > 1500000]
    sfx = sorted([x for x in aud if x not in music], key=lambda x: x[1])
    for n, (rel, _) in enumerate(music[:1]):
        p = put(rel, "audio", "m", n + 1)
        if p:
            cfg["music"].append(p)
    for n, (rel, _) in enumerate(sfx[:4]):
        p = put(rel, "audio", "s", n + 1)
        if p:
            cfg["sfx"].append(p)

    fonts = sorted(A["font"], key=lambda x: (0 if "regular" in x[0].lower() else 1, x[1]))
    for rel, size in fonts[:1]:
        cfg["font"] = put(rel, "fonts", "f", 1, 8 * 1048576)

    objs = [(r, s) for r, s in A["model"] if r.lower().endswith(".obj")]
    for n, (rel, _) in enumerate(objs[:6]):
        p = put(rel, "models", "o", n + 1, 8 * 1048576)
        if p:
            cfg["models"].append(p)

    menu = extract_menu(root, A["data"])
    controls = detect_controls(root, A["data"])

    C.write_text(os.path.join(proj, "game_config.json"), json.dumps(cfg, indent=2))
    C.write_text(os.path.join(proj, "controls.json"), json.dumps(controls, indent=2))
    C.write_text(os.path.join(proj, "menu.json"), json.dumps(menu, indent=2, ensure_ascii=False))
    C.write_text(os.path.join(proj, "main.py"), T.read_kit("scratch_main.txt"))

    other = [r for r, _ in A["model"] if not r.lower().endswith(".obj")]
    notes = [
        "Built a new 2D game from the assets (textures=%d, audio=%d, obj models=%d, menu labels=%d)."
        % (len(cfg["enemies"]) + len(cfg["items"]) + len(cfg["backgrounds"]) + (1 if cfg["player"] else 0),
           len(cfg["music"]) + len(cfg["sfx"]), len(cfg["models"]), len(menu)),
        "Missing textures are drawn as colored shapes; edit game_config.json to re-assign.",
    ]
    if other:
        notes.append("%d model files (fbx/glb/...) were not used: convert them to .obj "
                     "(e.g. in Blender) and add them to assets/models." % len(other))
    if A["texture"] and not usable:
        notes.append("Textures were tga/dds only: convert them to png.")
    C.write_common(proj, title, "from scratch", ["python3", "kivy==2.3.0"], T.EDIT_SCRATCH, notes)
    return notes
