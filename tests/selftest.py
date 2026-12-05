"""Offline self-test: builds fake games, runs the pipeline, checks outputs."""
import json
import os
import py_compile
import shutil
import struct
import sys
import tempfile
import wave
import zlib

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
from pc2apk import pipeline  # noqa: E402


def png(path, rgb=(200, 50, 50), n=8):
    raw = b"".join(b"\x00" + bytes(rgb) * n for _ in range(n))
    def chunk(t, d):
        c = struct.pack(">I", len(d)) + t + d
        return c + struct.pack(">I", zlib.crc32(t + d) & 0xFFFFFFFF)
    data = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", n, n, 8, 2, 0, 0, 0)) \
        + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b"")
    os.makedirs(os.path.dirname(path), exist_ok=True)
    open(path, "wb").write(data)


def wav(path):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with wave.open(path, "w") as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(8000)
        w.writeframes(b"\x00\x00" * 800)


def w(path, text, mode="w"):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    open(path, mode).write(text)


def fake_pe(path):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    head = bytearray(64); head[:2] = b"MZ"; head[0x3C:0x40] = struct.pack("<I", 64)
    pe = b"PE\0\0" + struct.pack("<H", 0x8664) + b"\0" * 18 + struct.pack("<H", 0x20B) + b"\0" * 66 \
        + struct.pack("<H", 2) + b"\0" * 20
    open(path, "wb").write(bytes(head) + pe + b"UnityPlayer" + b"\0" * 100)


def make_unity(d):
    fake_pe(d + "/Game.exe")
    w(d + "/UnityPlayer.dll", "x"); w(d + "/Game_Data/globalgamemanagers", "x")
    png(d + "/Game_Data/tex/player_hero.png", (0, 200, 255))
    png(d + "/Game_Data/tex/enemy_zombie.png"); png(d + "/Game_Data/tex/coin.png", (255, 220, 0))
    png(d + "/Game_Data/tex/bg_sky.png", (20, 20, 80))
    wav(d + "/Game_Data/audio/music_theme.wav"); wav(d + "/Game_Data/audio/hit.wav")
    w(d + "/Game_Data/models/cube.obj",
      "v -1 -1 -1\nv 1 -1 -1\nv 1 1 -1\nv -1 1 -1\nv -1 -1 1\nv 1 -1 1\nv 1 1 1\nv -1 1 1\n"
      "f 1 2 3 4\nf 5 6 7 8\nf 1 2 6 5\nf 2 3 7 6\nf 3 4 8 7\nf 4 1 5 8\n")
    w(d + "/Game_Data/models/ship.fbx", "fbx")
    w(d + "/Game_Data/ui/menu_en.json", json.dumps({"btn1": "Start Career", "btn2": "Options", "btn3": "Exit"}))
    w(d + "/Game_Data/input_config.ini", "[keys]\nsprint=shift\njump=space\n")


def make_web(d):
    w(d + "/www/index.html", "<html><body><canvas id=c></canvas><script src='js/g.js'></script></body></html>")
    w(d + "/www/js/g.js", "console.log(1)"); png(d + "/www/img/a.png"); w(d + "/Game.exe", "MZ")


def make_py(d):
    w(d + "/src/game.py", "import pygame\nimport utils\nif __name__ == '__main__':\n    pass\n")
    w(d + "/src/utils.py", "x = 1\n")


def check(cond, msg):
    if not cond:
        raise AssertionError(msg)
    print("  ok:", msg)


def main():
    tmp = tempfile.mkdtemp()
    try:
        out = tmp + "/out"
        # --- Unity -> scratch
        u = tmp + "/UnityGame"; make_unity(u)
        r = pipeline.run(u, out); print(r)
        check("Engine : Unity" in r, "Unity detected")
        proj = [p for p in os.listdir(out) if os.path.isdir(os.path.join(out, p)) and p.startswith("UnityGame")][0]
        P = os.path.join(out, proj)
        cfg = json.load(open(P + "/game_config.json"))
        check(cfg["player"] and "player" in cfg["player"], "player texture assigned")
        check(cfg["enemies"] and cfg["items"] and cfg["backgrounds"], "enemy/item/background assigned")
        check(cfg["music"] and cfg["sfx"], "audio assigned")
        check(cfg["models"] == ["assets/models/o01_cube.obj"], "obj model copied, fbx skipped")
        menu = json.load(open(P + "/menu.json"))
        check(menu == {"play": "Start Career", "settings": "Options", "quit": "Exit"}, "menu labels extracted")
        check(json.load(open(P + "/controls.json"))["buttons"][0]["label"] == "SPRINT", "controls detected")
        py_compile.compile(P + "/main.py", doraise=True); check(True, "generated main.py compiles")
        check(os.path.exists(P + "/.github/workflows/build.yml") and os.path.exists(P + "/buildozer.spec"),
              "workflow + spec written")
        check(os.path.exists(P + "_project.zip"), "zip written")
        # --- Web -> webview
        wd = tmp + "/WebGame"; make_web(wd)
        r = pipeline.run(wd, out); print(r)
        P = os.path.join(out, "WebGame")
        html = open(P + "/game/www/index.html").read()
        check("pc2apk_touch.js" in html, "touch controls injected")
        check(os.path.exists(P + "/game/www/pc2apk_controls.js"), "controls js written")
        check(not os.path.exists(P + "/game/Game.exe"), "exe skipped")
        py_compile.compile(P + "/main.py", doraise=True); check("www/index.html" in open(P + "/main.py").read(), "entry set")
        # --- Python -> partial
        pd = tmp + "/PyGame"; make_py(pd)
        r = pipeline.run(pd, out); print(r)
        P = os.path.join(out, "PyGame")
        check("pygame" in open(P + "/buildozer.spec").read(), "python requirements")
        check("runpy" in open(P + "/main.py").read(), "wrapper main.py for nested entry")
        # --- zip input + unsafe output
        shutil.make_archive(tmp + "/z", "zip", u)
        r = pipeline.run(tmp + "/z.zip", out, mode="scratch", name="FromZip"); check("FromZip" in r, "zip input works")
        try:
            pipeline.run(u, u + "/inside"); check(False, "should refuse output inside source")
        except RuntimeError:
            check(True, "refuses output inside source")
        print("ALL TESTS PASSED")
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


main()
