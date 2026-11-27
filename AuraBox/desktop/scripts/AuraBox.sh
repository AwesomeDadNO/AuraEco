#!/bin/sh
# AuraBox for Linux. Java is included (runtime/). For video and music in the app,
# install libVLC once: sudo apt install vlc   (Fedora: sudo dnf install vlc)
cd "$(dirname "$0")"
JAVA=./runtime/bin/java
[ -x "$JAVA" ] || JAVA=java
exec "$JAVA" -jar AuraBox-linux-x64.jar "$@"
