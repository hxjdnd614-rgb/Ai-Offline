#!/usr/bin/env python3
"""
Downloads everything the app bundles, at build time:
  - proot (+ loader + libs it needs) from the Termux package repository
  - an Alpine Linux minimal root filesystem

Usage: python3 scripts/fetch_assets.py <termux_arch> <alpine_arch>
  e.g. aarch64 aarch64   (64-bit phones)
       arm     armv7     (32-bit phones)
"""
import gzip
import lzma
import os
import re
import shutil
import subprocess
import sys
import tempfile
import urllib.request

TERMUX_REPO = "https://packages.termux.dev/apt/termux-main/"
ALPINE_BASE = "https://dl-cdn.alpinelinux.org/alpine/latest-stable/releases/{arch}/"
ASSETS = os.path.join("app", "src", "main", "assets")


def fetch(url):
    req = urllib.request.Request(url, headers={"User-Agent": "linuxbox-build"})
    with urllib.request.urlopen(req, timeout=180) as r:
        return r.read()


def load_index(termux_arch):
    base = TERMUX_REPO + f"dists/stable/main/binary-{termux_arch}/Packages"
    for suffix, opener in (("", lambda b: b), (".gz", gzip.decompress), (".xz", lzma.decompress)):
        try:
            return opener(fetch(base + suffix)).decode("utf-8", "replace")
        except Exception as e:  # try next format
            print(f"index{suffix or ' (plain)'} failed: {e}")
    sys.exit("Could not download the Termux package index")


def parse_index(text):
    packages = {}
    for block in text.split("\n\n"):
        fields = {}
        for line in block.splitlines():
            if line and not line.startswith(" ") and ": " in line:
                k, v = line.split(": ", 1)
                fields[k] = v
        if "Package" in fields:
            packages[fields["Package"]] = fields
    return packages


def dependency_order(packages, wanted):
    seen, order = set(), []

    def visit(name):
        if name in seen:
            return
        seen.add(name)
        if name not in packages:
            print("skipping (not in repo):", name)
            return
        for part in packages[name].get("Depends", "").split(","):
            part = part.strip()
            if part:
                visit(part.split("|")[0].strip().split(" ")[0])
        order.append(name)

    visit(wanted)
    return order


def prepare_proot(termux_arch):
    packages = parse_index(load_index(termux_arch))
    order = dependency_order(packages, "proot")
    print("Termux packages:", ", ".join(order))

    work = tempfile.mkdtemp(prefix="termux-")
    stage = os.path.join(work, "stage")
    os.makedirs(stage)
    for name in order:
        deb_path = os.path.join(work, name + ".deb")
        with open(deb_path, "wb") as f:
            f.write(fetch(TERMUX_REPO + packages[name]["Filename"]))
        subprocess.check_call(["dpkg-deb", "-x", deb_path, stage])

    proot = loader = None
    libs = []
    for dirpath, _dirs, files in os.walk(stage):
        for fn in files:
            full = os.path.join(dirpath, fn)
            if not os.path.exists(full):  # broken symlink
                continue
            if fn == "proot" and dirpath.endswith(os.path.join("usr", "bin")):
                proot = full
            elif fn == "loader" and os.path.basename(dirpath) == "proot":
                loader = full
            elif ".so" in fn and dirpath.endswith(os.path.join("usr", "lib")):
                libs.append(full)

    if not proot or not loader:
        sys.exit(f"proot or loader not found in packages (proot={proot}, loader={loader})")

    bin_dir = os.path.join(ASSETS, "bin")
    lib_dir = os.path.join(ASSETS, "lib")
    for d in (bin_dir, lib_dir):
        shutil.rmtree(d, ignore_errors=True)
        os.makedirs(d)
    shutil.copy2(proot, os.path.join(bin_dir, "proot"))
    shutil.copy2(loader, os.path.join(bin_dir, "loader"))
    for lib in libs:
        shutil.copy2(lib, os.path.join(lib_dir, os.path.basename(lib)))  # follows symlinks
    print("bundled libs:", ", ".join(sorted(os.listdir(lib_dir))))


def prepare_rootfs(alpine_arch):
    base = ALPINE_BASE.format(arch=alpine_arch)
    listing = fetch(base + "latest-releases.yaml").decode("utf-8", "replace")
    m = re.search(rf"alpine-minirootfs-[0-9.]+-{alpine_arch}\.tar\.gz", listing)
    if not m:
        sys.exit("Alpine minirootfs not found in the release listing")
    print("Alpine file:", m.group(0))
    os.makedirs(ASSETS, exist_ok=True)
    with open(os.path.join(ASSETS, "rootfs.tar.gz"), "wb") as f:
        f.write(fetch(base + m.group(0)))


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    prepare_proot(sys.argv[1])
    prepare_rootfs(sys.argv[2])
    print("assets ready:")
    for dirpath, _d, files in os.walk(ASSETS):
        for fn in files:
            p = os.path.join(dirpath, fn)
            print(f"  {p}  {os.path.getsize(p)} bytes")
