#!/bin/sh
# AuraBox in the Flatpak: Java from /app/jre, libVLC and the Tailscale helper from /app/share/aurabox.
# Java's own settings go to the app's config folder (the home folder itself is not writable in the sandbox).
prefs="${XDG_CONFIG_HOME:-$HOME/.config}/java"
mkdir -p "$prefs"
exec /app/jre/bin/java \
  -Djava.util.prefs.userRoot="$prefs" \
  -Dcompose.application.resources.dir=/app/share/aurabox \
  -jar /app/share/aurabox/AuraBox-linux-x64.jar "$@"
