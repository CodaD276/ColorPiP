<p align="center">
  <img src="docs/icon.png" width="96" height="96" alt="ColorPiP" />
</p>

<h1 align="center">ColorPiP</h1>

<p align="center">Flexible sizing, glass controls, and playback gestures for ColorOS picture-in-picture.</p>

<p align="center">
  <strong>ColorOS 16–17 · LSPosed API 93+ · 1.9.2 preview · GPL-3.0-only</strong>
</p>

<p align="center">
  <a href="https://github.com/CodaD276/ColorPiP/releases"><strong>Download a released APK</strong></a> ·
  <a href="#compatibility">Compatibility</a> ·
  <a href="#install-and-use">Install</a> ·
  <a href="#build-from-source">Build</a> ·
  <a href="README.zh-CN.md">简体中文</a>
</p>

## What you can do in PiP

| Feature | How it works |
| --- | --- |
| **Window sizing** | Resize portrait and landscape videos while preserving their aspect ratio. Set the edge margin to 0 dp for edge-to-edge sizing where space permits. |
| **Menu appearance** | Choose classic or glass controls. The light, dark, and system options are independent of the settings theme. |
| **Playback gestures** | Hold and drag the progress bar to seek relative to the current position, or use the skip buttons. With auto-close enabled, PiP stays open while a known next item loads. |
| **Bilibili integration** | Keep subtitles and danmaku in PiP and return to the player from the floating window. |

## Compatibility

| System | 1.9.2 preview status |
| --- | --- |
| **ColorOS 17** | Tested on one OPPO phone running PiP2 with the sandbox, Chrome, Bilibili SDR and Dolby Vision, and YouTube HDR. Peak brightness has not been measured. |
| **ColorOS 16** | Shared legacy PiP and PiP2 interfaces adapted. On-device testing is pending. |
| **Other models and firmware** | Regional firmware, foldables, and additional models are pending verification. |

Some rotation, gesture animations, and player integrations use PiP2-specific interfaces. Live glass sampling and HDR depend on the firmware, player, and media. Diagnostics shows the active PiP engine, settings access, and hardware corner support.

## Install and use

1. Install the APK from [GitHub Releases](https://github.com/CodaD276/ColorPiP/releases) and enable the module in LSPosed (Xposed API 93+).
2. Scope **SystemUI** for window controls and the target video apps for player integration. The Android framework and launcher scopes enable their corresponding features. Scope ColorPiP itself for the in-app self-check.
3. Restart the phone, then open the built-in PiP sandbox. Grant picture-in-picture access to target apps in Android settings.

> **Migrating from an internal build**
>
> Export your settings JSON, uninstall the internal build, then install the public APK and import the JSON. The two builds use different certificates. Check your LSPosed scopes again after migrating.

For [bug reports](https://github.com/CodaD276/ColorPiP/issues), include the model, ColorOS version, player version, and steps to reproduce. Redact accounts, notifications, serial numbers, and private paths from screenshots and logs.

## Build from source

Use Python 3, JDK 17+, Android SDK Platform 36, and Build Tools 36.0.0. Set `JAVA_HOME` and `ANDROID_HOME`, or specify `jdk.dir` and `sdk.dir` in a local `local.properties`.

```sh
python build.py
```

The development APK is written to `dist/ColorPiP-v1.9.2-dev.apk`. To sign with your own publisher certificate, set `COLORPIP_KEYSTORE`, `COLORPIP_KEYSTORE_PASS`, and `COLORPIP_KEY_ALIAS`, then run `python build.py --release`. Set `COLORPIP_KEY_PASS` if the key uses a different password.

## License

Copyright © 2026 ColorPiP contributors. Distributed under the **GNU General Public License v3.0 only (GPL-3.0-only)**. When distributing the APK or a modified binary, provide the corresponding source under the terms of the license. [Full license text](LICENSE)
