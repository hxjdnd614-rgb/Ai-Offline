"""Headless smoke test of the generated game logic using stub Kivy modules (no Kivy needed)."""
import os
import sys
import types
from unittest.mock import MagicMock

HERE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def stub(name, **attrs):
    m = types.ModuleType(name)
    m.__dict__.update(attrs)
    sys.modules[name] = m
    return m


class Widget:
    def __init__(self, **kw):
        self.pos, self.size, self.canvas = (0, 0), (800, 480), MagicMock()
        self.width, self.height, self.center_x, self.center_y = 800, 480, 400, 240
        self.children = []

    def bind(self, **kw): pass
    def add_widget(self, w): self.children.append(w)
    def remove_widget(self, w): self.children.remove(w)
    def collide_point(self, x, y): return True


class Screen(Widget):
    def __init__(self, **kw):
        super().__init__()
        self.name = kw.get("name")


for n in ("kivy", "kivy.uix", "kivy.graphics", "kivy.core"):
    stub(n)
stub("kivy.app", App=type("App", (), {"get_running_app": staticmethod(lambda: None)}))
stub("kivy.clock", Clock=MagicMock())
stub("kivy.core.audio", SoundLoader=MagicMock())
stub("kivy.core.image", Image=MagicMock())
stub("kivy.core.window", Window=MagicMock())
stub("kivy.graphics", **{k: MagicMock() for k in ("Color", "Ellipse", "Mesh", "Rectangle")})
stub("kivy.metrics", dp=lambda v: v)
for mod, cls in (("boxlayout", "BoxLayout"), ("button", "Button"), ("floatlayout", "FloatLayout"),
                 ("label", "Label"), ("widget", "Widget")):
    stub("kivy.uix." + mod, **{cls: Widget})
stub("kivy.uix.screenmanager", Screen=Screen, ScreenManager=Widget)

src = os.path.join(sys.argv[1], "main.py")
g = {"__name__": "game", "__file__": src}
exec(compile(open(src).read(), src, "exec"), g)

class Owner:
    paused = over = 0
    def pause(self): self.paused += 1
    def game_over(self, s, h): self.over += 1

o = Owner()
w = g["GameWorld"](o)
for i in range(60 * 90):             # 90 simulated seconds, circling input
    w.joy_v = (1.0, 0.0) if (i // 120) % 2 else (-1.0, 0.5)
    w.update(1 / 60.0)
    if w.state == "over":
        break
print("state=%s score=%d lives=%d enemies=%d" % (w.state, w.score, w.lives, len(w.enemies)))
w.reset(); w.do_action("dash"); w.do_action("pause")
assert o.paused == 1 and w.dash > 0
vs, es = g["load_obj"](os.path.join(sys.argv[1], "assets/models/o01_cube.obj"))
assert len(vs) == 8 and len(es) == 12, (len(vs), len(es))
assert all(abs(c) <= 1.0001 for v in vs for c in v)
for cls in ("MenuScreen", "GameScreen", "ModelsScreen", "SettingsScreen"):
    g[cls](name=cls)
print("SMOKE OK")
