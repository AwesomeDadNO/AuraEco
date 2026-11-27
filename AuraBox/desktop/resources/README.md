# Innebygd libVLC (avspilling i appen)

AuraBox spiller musikk og video med libVLC (vlcj). Appen bruker først en libVLC som ligger i appen og
deretter en installert VLC. Legg libVLC her for å bygge den inn, så trenger ikke brukeren VLC:

```
resources/macos-arm64/libvlc/lib/libvlc.dylib, libvlccore.dylib    (fra VLC.app/Contents/MacOS/lib)
resources/macos-arm64/libvlc/plugins/…                             (fra VLC.app/Contents/MacOS/plugins)
resources/windows-x64/libvlc/libvlc.dll, libvlccore.dll, plugins/  (fra VLC-zip for Windows)
resources/linux-x64/                                               (Linux: bruk systemets libvlc, f.eks. apt install vlc)
```

Bruk VLC 3.0.x (libVLC 3), som vlcj 4.12 krever. VLC og libVLC er lisensiert under LGPL/GPL og kan distribueres med appen.
Filene er git-ignorert fordi de er store.
