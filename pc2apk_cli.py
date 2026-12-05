"""CLI (PC): python pc2apk_cli.py SRC OUT [--name N] [--analyze | --scratch] [--max-mb 300]"""
import argparse
import sys

from pc2apk import pipeline

p = argparse.ArgumentParser(description="PC game -> GitHub-ready Android project (offline).")
p.add_argument("src", help="game folder, .zip or .exe")
p.add_argument("out", nargs="?", help="output folder")
p.add_argument("--name")
p.add_argument("--max-mb", type=int, default=300)
g = p.add_mutually_exclusive_group()
g.add_argument("--analyze", action="store_true", help="only analyze")
g.add_argument("--scratch", action="store_true", help="force build-from-assets")
a = p.parse_args()
mode = "analyze" if a.analyze else "scratch" if a.scratch else "auto"
if mode != "analyze" and not a.out:
    sys.exit("need OUT folder")
print(pipeline.run(a.src, a.out or ".", mode=mode, name=a.name, max_mb=a.max_mb))
