; AuraBox for Windows: an ordinary setup wizard that needs no administrator rights.
; Installs for the current user in %LOCALAPPDATA%\Programs\AuraBox (Java and libVLC included), adds Start menu and
; desktop shortcuts and an entry under Settings > Apps > Installed apps. Running it again updates AuraBox; settings
; and sign-ins (%APPDATA%\AuraBox) are kept. Built on the Mac by build-installers.sh (makensis).
; Defines from the command line: VERSION, BUILD, JAR, RUNTIME, LIBVLC, ICON, OUTFILE, [WIZARD].

Unicode true
ManifestDPIAware true
RequestExecutionLevel user
SetCompressor /SOLID lzma
SetCompressorDictSize 64

!include "MUI2.nsh"
!include "FileFunc.nsh"

Name "AuraBox"
OutFile "${OUTFILE}"
InstallDir "$LOCALAPPDATA\Programs\AuraBox"
!ifndef BUILD
  !error "Pass the build number from Gradle with -DBUILD"
!endif
BrandingText "AuraBox ${VERSION} (build ${BUILD})"
VIProductVersion "${VERSION}.${BUILD}"
VIAddVersionKey /LANG=0 "ProductName" "AuraBox"
VIAddVersionKey /LANG=0 "FileDescription" "AuraBox Setup"
VIAddVersionKey /LANG=0 "FileVersion" "${VERSION}.${BUILD}"
VIAddVersionKey /LANG=0 "ProductVersion" "${VERSION}"
VIAddVersionKey /LANG=0 "CompanyName" "Aura"
VIAddVersionKey /LANG=0 "LegalCopyright" "Aura"

!define UNINST_KEY "Software\Microsoft\Windows\CurrentVersion\Uninstall\AuraBox"
!define MUI_ICON "${ICON}"
!define MUI_UNICON "${ICON}"
!define MUI_ABORTWARNING
!ifdef WIZARD
  !define MUI_WELCOMEFINISHPAGE_BITMAP "${WIZARD}"
  !define MUI_UNWELCOMEFINISHPAGE_BITMAP "${WIZARD}"
!endif
!define MUI_FINISHPAGE_RUN
!define MUI_FINISHPAGE_RUN_FUNCTION StartAuraBox

!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES

; English first (the default); Windows picks the user's language when it is in the list.
!insertmacro MUI_LANGUAGE "English"
!insertmacro MUI_LANGUAGE "Norwegian"
!insertmacro MUI_LANGUAGE "German"
!insertmacro MUI_LANGUAGE "French"
!insertmacro MUI_LANGUAGE "Spanish"
!insertmacro MUI_LANGUAGE "Portuguese"
!insertmacro MUI_LANGUAGE "PortugueseBR"
!insertmacro MUI_LANGUAGE "Dutch"
!insertmacro MUI_LANGUAGE "Danish"
!insertmacro MUI_LANGUAGE "Swedish"
!insertmacro MUI_LANGUAGE "Polish"
!insertmacro MUI_LANGUAGE "Russian"
!insertmacro MUI_LANGUAGE "Ukrainian"
!insertmacro MUI_LANGUAGE "Japanese"
!insertmacro MUI_LANGUAGE "Korean"
!insertmacro MUI_LANGUAGE "SimpChinese"

; Closes a running AuraBox (its window, not other Java programs) so its files can be replaced.
!macro CloseAuraBox
  nsExec::Exec 'taskkill /IM javaw.exe /FI "WINDOWTITLE eq AuraBox"'
  Pop $0
  StrCmp $0 "0" 0 +2
    Sleep 2500
!macroend

Section "AuraBox"
  !insertmacro CloseAuraBox
  ; An update replaces the program files; user data lives elsewhere (%APPDATA%\AuraBox).
  RMDir /r "$INSTDIR\runtime"
  RMDir /r "$INSTDIR\libvlc"
  SetOutPath "$INSTDIR"
  File "${JAR}"
  File "/oname=AuraBox.ico" "${ICON}"
  SetOutPath "$INSTDIR\runtime"
  File /r "${RUNTIME}/*"
  SetOutPath "$INSTDIR\libvlc"
  File /r "${LIBVLC}/*"

  SetOutPath "$INSTDIR"
  CreateShortCut "$SMPROGRAMS\AuraBox.lnk" "$INSTDIR\runtime\bin\javaw.exe" '-jar "$INSTDIR\AuraBox-windows-x64.jar"' "$INSTDIR\AuraBox.ico" 0 SW_SHOWNORMAL "" "AuraBox"
  CreateShortCut "$DESKTOP\AuraBox.lnk" "$INSTDIR\runtime\bin\javaw.exe" '-jar "$INSTDIR\AuraBox-windows-x64.jar"' "$INSTDIR\AuraBox.ico" 0 SW_SHOWNORMAL "" "AuraBox"

  WriteUninstaller "$INSTDIR\Uninstall AuraBox.exe"
  WriteRegStr HKCU "${UNINST_KEY}" "DisplayName" "AuraBox"
  WriteRegStr HKCU "${UNINST_KEY}" "DisplayVersion" "${VERSION}"
  WriteRegStr HKCU "${UNINST_KEY}" "Publisher" "Aura"
  WriteRegStr HKCU "${UNINST_KEY}" "DisplayIcon" "$INSTDIR\AuraBox.ico"
  WriteRegStr HKCU "${UNINST_KEY}" "InstallLocation" "$INSTDIR"
  WriteRegStr HKCU "${UNINST_KEY}" "UninstallString" '"$INSTDIR\Uninstall AuraBox.exe"'
  WriteRegStr HKCU "${UNINST_KEY}" "QuietUninstallString" '"$INSTDIR\Uninstall AuraBox.exe" /S'
  WriteRegDWORD HKCU "${UNINST_KEY}" "NoModify" 1
  WriteRegDWORD HKCU "${UNINST_KEY}" "NoRepair" 1
  ${GetSize} "$INSTDIR" "/S=0K" $0 $1 $2
  IntFmt $0 "0x%08X" $0
  WriteRegDWORD HKCU "${UNINST_KEY}" "EstimatedSize" "$0"
SectionEnd

Function StartAuraBox
  SetOutPath "$INSTDIR"
  Exec '"$INSTDIR\runtime\bin\javaw.exe" -jar "$INSTDIR\AuraBox-windows-x64.jar"'
FunctionEnd

Section "Uninstall"
  !insertmacro CloseAuraBox
  Delete "$SMPROGRAMS\AuraBox.lnk"
  Delete "$DESKTOP\AuraBox.lnk"
  RMDir /r "$INSTDIR\runtime"
  RMDir /r "$INSTDIR\libvlc"
  Delete "$INSTDIR\AuraBox-windows-x64.jar"
  Delete "$INSTDIR\AuraBox.ico"
  Delete "$INSTDIR\Uninstall AuraBox.exe"
  RMDir "$INSTDIR"
  DeleteRegKey HKCU "${UNINST_KEY}"
SectionEnd
