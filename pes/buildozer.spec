[app]
title = pes
package.name = pes
package.domain = org.pc2apk
source.dir = .
source.include_exts = json,py
source.exclude_dirs = .github,bin,.buildozer,__pycache__
version = 1.0
requirements = python3==3.11.5,hostpython3==3.11.5,kivy==2.3.0
orientation = landscape
fullscreen = 1
android.api = 33
android.minapi = 24
android.archs = arm64-v8a
android.ndk = 25b
android.ndk_api = 24
p4a.branch = v2024.01.21
android.accept_sdk_license = True

[buildozer]
build_dir = /tmp/pes_buildozer
bin_dir = ./bin
log_level = 2
warn_on_root = 1
