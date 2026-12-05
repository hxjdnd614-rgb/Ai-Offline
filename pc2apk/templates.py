"""Text templates for generated projects. Everything is local, nothing is downloaded."""
import os

HERE = os.path.dirname(os.path.abspath(__file__))


def read_kit(name):
    with open(os.path.join(HERE, "gamekit", name), "r", encoding="utf-8") as f:
        return f.read()


SPEC = """[app]
title = __TITLE__
package.name = __PKG__
package.domain = org.pc2apk
source.dir = .
source.include_exts = __EXTS__
source.exclude_dirs = .github,bin,.buildozer,__pycache__
version = 1.0
requirements = __REQS__
orientation = __ORIENT__
fullscreen = 1
android.api = 33
android.minapi = 24
android.archs = arm64-v8a
android.accept_sdk_license = True

[buildozer]
log_level = 2
warn_on_root = 1
"""

WORKFLOW = """name: Build APK
on:
  push:
    branches: [main, master]
  workflow_dispatch:

jobs:
  build:
    runs-on: ubuntu-22.04
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-python@v5
        with:
          python-version: "3.10"
      - name: System deps
        run: |
          sudo apt-get update
          sudo apt-get install -y git zip unzip openjdk-17-jdk autoconf libtool \\
            pkg-config zlib1g-dev libncurses5-dev libncursesw5-dev libtinfo5 \\
            cmake libffi-dev libssl-dev
      - name: Python deps
        run: pip install buildozer "cython==0.29.36" virtualenv
      - name: Cache buildozer
        uses: actions/cache@v4
        with:
          path: |
            ~/.buildozer
            .buildozer
          key: buildozer-${{ hashFiles('buildozer.spec') }}
      - name: Build
        run: buildozer -v android debug
      - uses: actions/upload-artifact@v4
        with:
          name: __ARTIFACT__-apk
          path: bin/*.apk
"""

README = """# __TITLE__
Generated offline by PC-to-APK-Offline-AI (route: __ROUTE__).

## Get the APK
1. Create a new GitHub repo and upload ALL files (keep the `.github` folder).
2. Open **Actions** -> **Build APK** -> wait (first build ~20-30 min).
3. Open the finished run -> **Artifacts** -> download `__ARTIFACT__-apk`, unzip, install.

## Edit
__EDIT__

## Notes
__NOTES__
"""

EDIT_SCRATCH = """- `game_config.json`: which texture is the player / enemies / items, music, sfx, font.
- `controls.json`: joystick side, keyboard keys, on-screen buttons.
- `menu.json`: menu labels.
- `main.py`: the whole game (Kivy). Run on PC with `pip install kivy` then `python main.py`."""

EDIT_WEB = """- `game/`: your original web game (unchanged, except one injected touch-controls script).
- `controls.json`: WASD/arrows/Space -> on-screen joystick + buttons. Set
  `"touch_overlay": false` if the game already supports touch."""

EDIT_PY = """- `main.py`: entry point (wraps your original entry if it was not called main.py).
- Your original `buildozer.spec` (if any) was kept as `buildozer.spec.orig`."""
