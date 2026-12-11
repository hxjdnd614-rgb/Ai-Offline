# pes
Generated offline by PC-to-APK-Offline-AI (route: from scratch).

## Get the APK
1. Create a new GitHub repo and upload ALL files (keep the `.github` folder).
2. Open **Actions** -> **Build APK** -> wait (first build ~20-30 min).
3. Open the finished run -> **Artifacts** -> download `pes-apk`, unzip, install.

## Edit
- `game_config.json`: which texture is the player / enemies / items, music, sfx, font.
- `controls.json`: joystick side, keyboard keys, on-screen buttons.
- `menu.json`: menu labels.
- `main.py`: the whole game (Kivy). Run on PC with `pip install kivy` then `python main.py`.

## Notes
- Built a new 2D game from the assets (textures=0, audio=0, obj models=0, menu labels=0).
- Missing textures are drawn as colored shapes; edit game_config.json to re-assign.
