# EnkTel for Windows

The Windows 11 app: an Xtream Codes player, TV guide, sports hub and download
manager built for EnkTel's Eagle 4K lines. Replaces the old Tauri app that was
in `pc/`.

## Layout

```
windows/
├── src/EnkTel.Core/          everything that isn't a window (plain .NET 10, any OS)
│   ├── Xtream/               player_api.php client, models, stream/catch-up URLs
│   ├── Epg/                  short EPG + full table parsing, XMLTV streaming reader, guide cache
│   ├── Library/              catalogue cache, favourites + resume points, settings
│   ├── Search/               diacritic-folding search (č ć đ š ž)
│   ├── Sports/               sports channel + match detection for the sports hub
│   ├── Downloads/            one-at-a-time resumable downloads
│   └── Setup/                the "paste your welcome email" parser (port of SetupLink.kt)
├── src/EnkTel.App/           WinUI 3 app (Windows App SDK), unpackaged, self-contained
│   ├── Controls/PlayerView   libVLC player and its controls
│   └── Pages/                Home, Live TV, TV Guide, Movies, Series, Sports, Search, Downloads, Settings
├── src/EnkTel.PlaybackProbe/ plays test clips through the bundled libVLC in CI
├── tests/EnkTel.Core.Tests/  xUnit tests for the core
└── scripts/make-test-media.sh  makes the test clips (HEVC, AV1, AC-3, E-AC-3, DTS, TrueHD, MPEG-2)
```

## Playback

libVLC 3.0 (VideoLAN.LibVLC.Windows) through LibVLCSharp.WinUI, drawing into a
Direct3D 11 swap chain with D3D11VA hardware decoding. Both are LGPL-2.1-or-later
and ship as separate DLLs; see `src/EnkTel.App/LICENSES.md`.

Live TV opens MPEG-TS first (fastest start) and falls back to HLS when the line
allows it; live streams reconnect by themselves when the server drops them.
Catch-up tries the three timeshift URL shapes panels use, in order. The user
agent is `VLC/3.0.20 LibVLC/3.0.20`, the same as the Android apps, because
panels answer it.

## Building

On Windows with the .NET 10 SDK:

```powershell
dotnet test windows/tests/EnkTel.Core.Tests
dotnet run --project windows/src/EnkTel.App -c Debug -p:Platform=x64
```

The core and its tests also build on Linux and macOS. The app itself needs
Windows (WinUI's XAML compiler).

## CI and releases

`.github/workflows/build-windows.yml` runs on every change under `windows/`:
core tests, the playback probe on a Windows runner, a self-test of the app's
own player (`EnkTel.exe --selftest CLIP REPORT`), then Velopack packs
`EnkTel-win-Setup.exe`, a portable zip and the update files as build artifacts.

Nothing is published automatically. `attach-windows-build.yml`, run by hand,
attaches a tested build to an existing release beside the APKs; installed
copies then offer the update (Settings → Updates). The installer is unsigned
until code signing is set up, so Windows SmartScreen shows a warning.

## Version

`Directory.Build.props` holds the version, kept equal to the Android apps'.
