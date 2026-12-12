; Per-user installer for the native Windows app. Build: iscc /DAppVersion=1.0.1 /DArch=x64 installer.iss  (expects ..\publish-<Arch>)
#ifndef AppVersion
  #define AppVersion "1.0.0"
#endif
#ifndef Arch
  #define Arch "x64"
#endif

[Setup]
AppId={{6D0B2F5A-3B1E-4C58-9E57-4A7E0C1D52B9}
AppName=Reprise
AppVersion={#AppVersion}
AppPublisher=Reprise
DefaultDirName={autopf}\Reprise
DefaultGroupName=Reprise
PrivilegesRequired=lowest
PrivilegesRequiredOverridesAllowed=dialog
OutputDir=output
OutputBaseFilename=Reprise-Setup-{#Arch}
SetupIconFile=Reprise\Assets\Reprise.ico
UninstallDisplayIcon={app}\Reprise.exe
Compression=lzma2/fast
SolidCompression=yes
WizardStyle=modern
DisableProgramGroupPage=yes
CloseApplications=yes
#if Arch == "arm64"
ArchitecturesAllowed=arm64
ArchitecturesInstallIn64BitMode=arm64
#else
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
#endif

[Files]
Source: "publish-{#Arch}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{autoprograms}\Reprise"; Filename: "{app}\Reprise.exe"
Name: "{autodesktop}\Reprise"; Filename: "{app}\Reprise.exe"; Tasks: desktopicon

[Tasks]
Name: "desktopicon"; Description: "Create a desktop shortcut"; Flags: unchecked

[Run]
Filename: "{app}\Reprise.exe"; Description: "Start Reprise"; Flags: nowait postinstall skipifsilent

