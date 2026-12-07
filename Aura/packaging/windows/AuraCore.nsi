Unicode true
!include "MUI2.nsh"
Name "AuraCore ${VERSION}"
OutFile "${OUTFILE}"
InstallDir "$LOCALAPPDATA\Programs\AuraCore"
InstallDirRegKey HKCU "Software\AuraSystems\AuraCore" "InstallDir"
RequestExecutionLevel user
SetCompressor /SOLID lzma
!define MUI_ABORTWARNING
!define MUI_FINISHPAGE_RUN "$INSTDIR\AuraCore.exe"
!define MUI_FINISHPAGE_RUN_TEXT "Start AuraCore"
!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_DIRECTORY
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "English"
Section "AuraCore"
  InitPluginsDir
  SetOutPath "$PLUGINSDIR"
  File "${PREPARE}"
  nsExec::ExecToStack '"$SYSDIR\WindowsPowerShell\v1.0\powershell.exe" -NoProfile -NonInteractive -ExecutionPolicy Bypass -File "$PLUGINSDIR\Prepare-Update.ps1" -InstallDirectory "$INSTDIR"'
  Pop $0
  Pop $1
  StrCmp $0 "0" stopped
  MessageBox MB_OK|MB_ICONEXCLAMATION "Close AuraCore before installing this update. Your settings and library data have not been changed."
  Abort
stopped:
  SetOutPath "$INSTDIR"
  File /r "${PAYLOAD}\*"
  WriteRegStr HKCU "Software\AuraSystems\AuraCore" "InstallDir" "$INSTDIR"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\AuraCore" "DisplayName" "AuraCore"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\AuraCore" "DisplayVersion" "${VERSION}"
  WriteRegStr HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\AuraCore" "UninstallString" '$\"$INSTDIR\Uninstall.exe$\"'
  WriteRegDWORD HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\AuraCore" "NoModify" 1
  WriteRegDWORD HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\AuraCore" "NoRepair" 1
  WriteUninstaller "$INSTDIR\Uninstall.exe"
  CreateDirectory "$SMPROGRAMS\AuraCore"
  CreateShortcut "$SMPROGRAMS\AuraCore\AuraCore.lnk" "$INSTDIR\AuraCore.exe"
SectionEnd
Section "Uninstall"
  MessageBox MB_OKCANCEL "Close AuraCore before continuing. Settings and library data will be kept." IDOK +2
  Abort
  Delete "$SMPROGRAMS\AuraCore\AuraCore.lnk"
  RMDir "$SMPROGRAMS\AuraCore"
  Delete "$INSTDIR\AuraCore.exe"
  Delete "$INSTDIR\README.txt"
  RMDir /r "$INSTDIR\jarvis"
  RMDir /r "$INSTDIR\matter"
  RMDir /r "$INSTDIR\node"
  Delete "$INSTDIR\Uninstall.exe"
  RMDir "$INSTDIR"
  DeleteRegKey HKCU "Software\AuraSystems\AuraCore"
  DeleteRegKey HKCU "Software\Microsoft\Windows\CurrentVersion\Uninstall\AuraCore"
SectionEnd
