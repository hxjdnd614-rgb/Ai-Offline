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

from pc2apk import pipeline

DEFAULT_SRC = "/storage/emulated/0/Download/game"  # folder, .zip or .exe
DEFAULT_OUT = "/storage/emulated/0/Download/pc2apk_out"


def ask_all_files_permission():
    if platform != "android":
        return
    try:
        from jnius import autoclass
        from android import api_version
        if api_version >= 30:
            Intent = autoclass("android.content.Intent")
            Settings = autoclass("android.provider.Settings")
            Uri = autoclass("android.net.Uri")
            act = autoclass("org.kivy.android.PythonActivity").mActivity
            i = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
            i.setData(Uri.parse("package:" + act.getPackageName()))
            act.startActivity(i)
        else:
            from android.permissions import request_permissions, Permission
            request_permissions([Permission.READ_EXTERNAL_STORAGE,
                                 Permission.WRITE_EXTERNAL_STORAGE])
    except Exception:
        pass


def field(hint, text=""):
    return TextInput(hint_text=hint, text=text, multiline=False,
                     size_hint_y=None, height=96)


class PC2APKApp(App):
    def build(self):
        Window.softinput_mode = "below_target"
        root = BoxLayout(orientation="vertical", padding=12, spacing=8)
        self.src = field("Game folder / .zip / .exe", DEFAULT_SRC)
        self.out = field("Output folder", DEFAULT_OUT)
        self.name = field("Project name (optional)")
        self.maxmb = field("Max MB to copy (default 300)", "300")
        for w in (self.src, self.out, self.name, self.maxmb):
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

    def _bg(self, mode):
        self.log.text = "Working..."
        src, out = self.src.text.strip(), self.out.text.strip()
        name = self.name.text.strip() or None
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
