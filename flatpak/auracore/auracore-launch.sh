#!/bin/sh
# Starts AuraCore. The first time, it asks the desktop (through the Flatpak portal) to start AuraCore with the
# computer, in the background, so Aura devices can always reach it. A second start just opens the admin page.
open=auto
[ "$1" = "--background" ] && open=never
asked="${XDG_CONFIG_HOME:-$HOME/.config}/auracore/.autostart-asked"
if [ ! -e "$asked" ]; then
  if gdbus call --session --dest org.freedesktop.portal.Desktop --object-path /org/freedesktop/portal/desktop \
      --method org.freedesktop.portal.Background.RequestBackground "" \
      "{'reason': <'AuraCore runs in the background so your Aura devices can always reach it.'>, 'autostart': <true>, 'commandline': <['auracore-launch', '--background']>, 'dbus-activatable': <false>}" \
      >/dev/null 2>&1; then
    mkdir -p "$(dirname "$asked")" && touch "$asked"
  fi
fi
exec /app/bin/auracore -open "$open"
