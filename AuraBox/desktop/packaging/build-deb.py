#!/usr/bin/env python3
"""Builds aurabox_<version>_amd64.deb on any OS (no dpkg needed): Java runtime included, libVLC from the system
(Depends: libvlc5 + vlc-plugin-base, so apt / the App Center installs them). Installs into /opt/aurabox with a menu
entry, an icon and the command `aurabox`.

usage: build-deb.py VERSION JAR RUNTIME_DIR ICON_PNG OUT.deb
"""
import gzip, hashlib, io, lzma, os, sys, tarfile, tempfile, time

version, jar, runtime, icon, out = sys.argv[1:6]
now = int(time.time())

DESKTOP = """[Desktop Entry]
Type=Application
Name=AuraBox
GenericName=Media center
Comment=Movies, series, sports and music (AuraAmp)
Comment[nb]=Filmer, serier, sport og musikk (AuraAmp)
Exec=/opt/aurabox/AuraBox.sh
Icon=aurabox
Terminal=false
Categories=AudioVideo;Video;Audio;Player;
StartupWMClass=no-aura-box-desktop-MainKt
"""
LAUNCHER = """#!/bin/sh
# AuraBox: Java is included; libVLC (video and music in the app) comes from the vlc packages.
cd /opt/aurabox
exec /opt/aurabox/runtime/bin/java -jar /opt/aurabox/AuraBox-linux-x64.jar "$@"
"""
BIN = "#!/bin/sh\nexec /opt/aurabox/AuraBox.sh \"$@\"\n"
REFRESH = """#!/bin/sh
set -e
command -v update-desktop-database >/dev/null 2>&1 && update-desktop-database -q /usr/share/applications || true
command -v gtk-update-icon-cache >/dev/null 2>&1 && gtk-update-icon-cache -q -t /usr/share/icons/hicolor || true
exit 0
"""

entries = []  # (path in package, source file or bytes, executable)
for root, dirs, files in os.walk(runtime):
    dirs.sort()
    for f in sorted(files):
        src = os.path.join(root, f)
        rel = os.path.relpath(src, runtime)
        entries.append(("opt/aurabox/runtime/" + rel, src, os.access(src, os.X_OK)))
entries += [
    ("opt/aurabox/AuraBox-linux-x64.jar", jar, False),
    ("opt/aurabox/AuraBox.sh", LAUNCHER.encode(), True),
    ("usr/bin/aurabox", BIN.encode(), True),
    ("usr/share/applications/aurabox.desktop", DESKTOP.encode(), False),
    ("usr/share/icons/hicolor/512x512/apps/aurabox.png", icon, False),
]

def info(name, size, executable, kind=tarfile.REGTYPE):
    t = tarfile.TarInfo("./" + name)
    t.size, t.mtime, t.type = size, now, kind
    t.mode = 0o755 if executable or kind == tarfile.DIRTYPE else 0o644
    t.uid = t.gid = 0
    t.uname = t.gname = "root"
    return t

def content(src):
    if isinstance(src, bytes):
        return src
    with open(src, "rb") as f:
        return f.read()

tmp = tempfile.TemporaryDirectory()
data_path = os.path.join(tmp.name, "data.tar.xz")
md5 = []
size = 0
with lzma.open(data_path, "wb", preset=6) as xz, tarfile.open(fileobj=xz, mode="w", format=tarfile.GNU_FORMAT) as tar:
    made = set()
    for name, src, exe in entries:
        parts = name.split("/")[:-1]
        for i in range(1, len(parts) + 1):
            d = "/".join(parts[:i])
            if d not in made:
                made.add(d)
                tar.addfile(info(d, 0, True, tarfile.DIRTYPE))
        blob = content(src)
        size += len(blob)
        md5.append(f"{hashlib.md5(blob).hexdigest()}  {name}\n")
        tar.addfile(info(name, len(blob), exe), io.BytesIO(blob))

control = f"""Package: aurabox
Version: {version}
Architecture: amd64
Maintainer: Aura <aurabox@localhost>
Installed-Size: {size // 1024 + 1}
Depends: libvlc5, vlc-plugin-base
Recommends: vlc-plugin-video-output
Section: video
Priority: optional
Description: AuraBox media center
 Movies, series, sports and music (AuraAmp) on the PC, with video and music
 played inside the app. Java is included; libVLC comes from the vlc packages.
"""
cbuf = io.BytesIO()
with gzip.GzipFile(fileobj=cbuf, mode="wb", mtime=now) as gz, tarfile.open(fileobj=gz, mode="w", format=tarfile.GNU_FORMAT) as tar:
    tar.addfile(info("", 0, True, tarfile.DIRTYPE))  # "./"
    for name, text, exe in [("control", control, False), ("md5sums", "".join(md5), False), ("postinst", REFRESH, True), ("postrm", REFRESH, True)]:
        b = text.encode()
        tar.addfile(info(name, len(b), exe), io.BytesIO(b))

def member(f, name, blob=None, path=None):
    sz = len(blob) if blob is not None else os.path.getsize(path)
    f.write(f"{name:<16}{now:<12}{0:<6}{0:<6}{'100644':<8}{sz:<10}`\n".encode())
    if blob is not None:
        f.write(blob)
    else:
        with open(path, "rb") as src:
            while chunk := src.read(1 << 20):
                f.write(chunk)
    if sz % 2:
        f.write(b"\n")

with open(out, "wb") as f:
    f.write(b"!<arch>\n")
    member(f, "debian-binary", b"2.0\n")
    member(f, "control.tar.gz", cbuf.getvalue())
    member(f, "data.tar.xz", path=data_path)
print(f"Done: {out} ({os.path.getsize(out) // 1_000_000} MB)")
