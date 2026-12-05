# PC-to-APK-Offline-AI
Analyzes a PC game (folder, `.zip` or `.exe`) and generates a GitHub-ready Android project.
**100% offline: no API, no keys, no network code.** (Same style as GameTrimmer: Kivy app + core + CLI + GitHub Actions.)

| Detected | What happens |
|---|---|
| Web game (HTML/JS), RPG Maker MV/MZ | Converted: WebView wrapper + on-screen joystick/buttons (`controls.json`) |
| Python + Kivy | Converted directly |
| Python + pygame / other | Experimental copy (pygame usually needs a port) |
| Unity, Unreal, Godot, EXE, unknown | **Built from scratch** from the assets: textures, audio, fonts, `.obj` models, menu labels |

The from-scratch game is a 2D arcade game (joystick, dash, enemies, items, score, menus,
sound settings) plus a 3D wireframe **model viewer** for `.obj` files.
Honest limit: compiled game code cannot be converted; only assets are reused.

## Get the APK of this tool
1. Upload all files to a new GitHub repo (keep `.github`).
2. Actions -> Build APK -> download the artifact, install.

## Use on the phone
1. Put the game in `Download/game` (folder, zip or exe). Open the app -> **Permission**.
2. **Analyze** (report only) / **AUTO** (convert if possible, else scratch) / **SCRATCH** (force).
3. Result: `Download/pc2apk_out/<Name>/` and `<Name>_project.zip`. Upload to GitHub -> Actions -> APK.

## On PC
`python pc2apk_cli.py GAME_DIR OUT_DIR [--analyze|--scratch] [--name N] [--max-mb 300]`

## Tests (no Kivy needed)
`python tests/check_offline.py` / `python tests/selftest.py` / `python tests/game_smoke.py <generated project>`

## عربي
ارفع الملفات على GitHub، ابنِ الـ APK من تبويب Actions، ثبّته، حط اللعبة في `Download/game`،
اضغط AUTO. لو اللعبة Unity/EXE ما تتحول، يبني لعبة جديدة من الصور والصوت والمجسمات (.obj) والقوائم.
الأزرار تتعدل من `controls.json`.
