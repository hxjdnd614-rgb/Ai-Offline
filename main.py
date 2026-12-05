"""PC-to-APK-Offline-AI: Android app. Analyze a PC game and generate a GitHub-ready project.
100% offline: no network, no API keys."""
import os
import threading
import traceback

from kivy.app import App
from kivy.clock import Clock
from kivy.core.window import Window
from kivy.uix.boxlayout import BoxLayout
from kivy.uix.button import Button
from kivy.uix.label import Label
from kivy.uix.scrollview import ScrollView
from kivy.uix.textinput import TextInput
from kivy.utils import platform

try:
    from pc2apk import pipeline
    IMPORT_ERR = None
except Exception:
    pipeline = None
    IMPORT_ERR = traceback.format_exc()


def write_crash(text):
    """Save the error where the user can read it, and also return it."""
    for d in ("/storage/emulated/0/Download", os.path.expanduser("~"), "."):
        try:
            with open(os.path.join(d, "pc2apk_crash.txt"), "w", encoding="utf-8") as f:
                f.write(text)
            break
        except Exception:
            continue
    return text

DEFAULT_SRC = "/storage/emulated/0/Download/game"  # folder, .zip or .exe
DEFAULT_OUT = "/storage/emulated/0/Download/pc2apk_out"


def sdk_int():
    try:
        from jnius import autoclass
        return autoclass("android.os.Build$VERSION").SDK_INT
    except Exception:
        return 0


def has_all_files_access():
    if platform != "android":
        return True
    try:
        from jnius import autoclass
        if sdk_int() >= 30:
            return bool(autoclass("android.os.Environment").isExternalStorageManager())
        return True
    except Exception:
        return False


def ask_all_files_permission():
    """Never leaves the app dead: on_pause returns True so Android keeps it alive."""
    if platform != "android":
        return
    try:
        from jnius import autoclass
        if sdk_int() >= 30:
            if has_all_files_access():
                return
            Intent = autoclass("android.content.Intent")
            Settings = autoclass("android.provider.Settings")
            Uri = autoclass("android.net.Uri")
            act = autoclass("org.kivy.android.PythonActivity").mActivity
            try:
                i = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                i.setData(Uri.parse("package:" + act.getPackageName()))
                act.startActivity(i)
            except Exception:
                # Some phones (e.g. Infinix/Transsion) lack the per-app screen
                act.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
        else:
            from android.permissions import request_permissions, Permission
            request_permissions([Permission.READ_EXTERNAL_STORAGE,
                                 Permission.WRITE_EXTERNAL_STORAGE])
    except Exception:
        traceback.print_exc()


def field(hint, text=""):
    return TextInput(hint_text=hint, text=text, multiline=False,
                     size_hint_y=None, height=96)


class PC2APKApp(App):
    def build(self):
        try:
            if IMPORT_ERR:
                raise RuntimeError(IMPORT_ERR)
            return self._build()
        except Exception:
            err = write_crash(traceback.format_exc())
            lab = Label(text="ERROR (also saved to Download/pc2apk_crash.txt):\n\n" + err,
                        halign="left", valign="top", font_size="12sp")
            lab.bind(width=lambda i, w: setattr(i, "text_size", (w, None)))
            sv = ScrollView()
            sv.add_widget(lab)
            return sv

    def _build(self):
        Window.softinput_mode = "below_target"
        root = BoxLayout(orientation="vertical", padding=12, spacing=8)
        self.src = field("Game folder / .zip / .exe", DEFAULT_SRC)
        self.out = field("Output folder", DEFAULT_OUT)
        self.proj_name = field("Project name (optional)")
        self.maxmb = field("Max MB to copy (default 300)", "300")
        for w in (self.src, self.out, self.proj_name, self.maxmb):
            root.add_widget(w)

        row = BoxLayout(size_hint_y=None, height=110, spacing=8)
        for text, fn in (("Permission", self.perm), ("Analyze", self.do_analyze),
                         ("AUTO", self.do_auto), ("SCRATCH", self.do_scratch)):
            row.add_widget(Button(text=text, on_release=fn))
        root.add_widget(row)

        self.log = Label(text="Ready. Fully offline.", size_hint_y=None, halign="left",
                         valign="top", markup=False)
        self.log.bind(texture_size=lambda i, s: setattr(i, "height", s[1]))
        self.log.bind(width=lambda i, w: setattr(i, "text_size", (w, None)))
        sv = ScrollView()
        sv.add_widget(self.log)
        root.add_widget(sv)
        return root

    def perm(self, *_):
        ask_all_files_permission()

    # Without these, Kivy stops the app when it goes to Settings / file picker.
    def on_pause(self):
        return True

    def on_resume(self):
        if has_all_files_access():
            self.log.text = "Permission OK. Ready."

    def _bg(self, mode):
        self.log.text = "Working..."
        src, out = self.src.text.strip(), self.out.text.strip()
        name = self.proj_name.text.strip() or None
        try:
            mb = int(self.maxmb.text.strip() or "300")
        except ValueError:
            mb = 300

        def work():
            try:
                res = pipeline.run(src, out, mode=mode, name=name, max_mb=mb)
            except Exception:
                res = traceback.format_exc()
            Clock.schedule_once(lambda dt: setattr(self.log, "text", res))
        threading.Thread(target=work, daemon=True).start()

    def do_analyze(self, *_):
        self._bg("analyze")

    def do_auto(self, *_):
        self._bg("auto")

    def do_scratch(self, *_):
        self._bg("scratch")


if __name__ == "__main__":
    PC2APKApp().run()
