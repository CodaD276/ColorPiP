<p align="center">
  <img src="docs/icon.png" width="96" height="96" alt="ColorPiP" />
</p>

<h1 align="center">ColorPiP</h1>

<p align="center">Flexible sizing, glass controls, and playback gestures for ColorOS picture-in-picture.</p>

<p align="center">
  <strong>ColorOS 16–17 · LSPosed API 93+ · 1.10.1 · GPL-3.0-only</strong>
</p>

<p align="center">
  <a href="https://github.com/CodaD276/ColorPiP/releases"><strong>Download a released APK</strong></a> ·
  <a href="#compatibility">Compatibility</a> ·
  <a href="#install-and-use">Install</a> ·
  <a href="#build-from-source">Build</a> ·
  <a href="README.zh-CN.md">简体中文</a>
</p>

## 1.10.1 hotfix

This maintenance build keeps the 1.10.0 controls, gestures, optics and animation timing. It uses the visible player and media item to route playback and close actions. When a required system interface is missing, it keeps the corresponding stock action. Extended ratios apply only to the module's Bilibili bridge after a framework capability check. Other apps keep their original PiP parameters.

Diagnostics distinguish a running build, available hooks and observed usage. Backups can restore the highlight loop. Older files leave this preference untouched. Language and LSPosed scopes stay on the device. The import and export limits are 2 MiB and 32,768 preference entries.

In Bilibili’s mainland app, portrait feed comments now stay near the top of PiP and a manual pause with the screen off survives unlocking. See the [bilingual release notes](https://github.com/CodaD276/ColorPiP/releases/tag/v1.10.1).

## New in 1.10.0

Drag or pinch the preview on Home, then fine-tune the values in the panel below it. Choose the iOS layout to position and resize each playback control and the seek bar. Swipe the panel down to collapse it or up for more room. Choose a global or per-app profile before saving.

In **Settings → PiP controls and gestures**, choose whether dragging the seek bar scales with video length or uses a fixed rate. The fixed rate ranges from 1 to 120 seconds per 100 dp of movement and defaults to 30 seconds. Skip buttons have their own interval.

**Diagnostics and repair** compares the installed version with the versions reported by running processes. If a player has not started, open it and check again. To report a problem, copy the redacted summary and add the steps to reproduce it.

### Language and Bilibili support

ColorPiP follows the system language by default. Open **Settings → 语言** to select System default, 简体中文 or English. In Chinese, the same entry is **设置 → Language**. Android 13 and later share this selection with the system's app language setting. This preference does not affect video apps or PiP profiles.

Tap the badge beside Bilibili in Apps to see the installed edition, version and support notes. The mainland client has additional player integration. HD and international editions use basic controls. Matching interfaces alone do not confirm playback. If you encounter an issue, send both app versions, the Bilibili edition and steps to reproduce it to the author. Copying version details sends nothing.

ColorPiP recognizes the mainland, international and HD editions of Bilibili separately. The native Chronos subtitle patch, in-player SDR glass rendering and player-specific end-of-video detection target the mainland edition. Automatic closing via a stopped Android media session can also work on other editions, depending on their PiP and media interfaces. Enable the app’s playback overrides to customize danmaku. Danmaku that was hidden before PiP stays hidden.

## What you can do in PiP

| Feature | How it works |
| --- | --- |
| **Window sizing** | Resize portrait and landscape videos while preserving their aspect ratio. Set the edge margin to 0 dp for edge-to-edge sizing where space permits. |
| **Menu appearance** | Choose classic or glass controls. The light, dark, and system options are independent of the settings theme. |
| **Playback gestures** | Hold and drag the progress bar to seek relative to the current position, or use the skip buttons. With auto-close enabled, PiP stays open while a known next item loads. |
| **Bilibili integration** | Keep subtitles and danmaku in PiP and return to the player from the floating window. |

## Compatibility

| Environment | Verification for 1.10.1 |
| --- | --- |
| **ColorOS 17** | Candidate testing on an OPPO PMX110 (17.0.1.202) with Bilibili mainland 9.17.0 covered PiP, portrait comments, screen-off pause, manual resume after unlock and returning after closing PiP. Only selected interfaces were checked offline for 17.0.2.301. |
| **ColorOS 16** | Legacy PiP and PiP2 paths are included. A report of missing diagnostic replies across processes on 1.10.0 remains under investigation. Device verification of 1.10.1 is pending. |
| **Other devices** | Results may vary across models, foldables, regional firmware and player builds. |

Some rotation, gesture animations, and player integrations use PiP2-specific interfaces. Live glass sampling and HDR depend on the firmware, player, and media. Diagnostics shows the active PiP engine, settings access, and hardware corner support.

## Install and use

1. Install the APK from [GitHub Releases](https://github.com/CodaD276/ColorPiP/releases) and enable the module in LSPosed (Xposed API 93+).
2. Scope **SystemUI** for window controls and the target video apps for player integration. The Android framework and launcher scopes enable their corresponding features. Scope ColorPiP itself for the in-app self-check.
3. Reload affected processes using your framework’s supported method. Grant PiP access to target apps in Android settings and check the running versions in Diagnostics.

**Upgrading from public 1.9.2 or 1.10.0** — Export your settings from Backup and restore, keep the file and install the signed release over the existing app.

> **Migrating from an internal build**
>
> Export your JSON outside the app directory and verify that it opens. Once the backup is safe, uninstall the internal build, install the public APK and restore the JSON. The two builds use different certificates. Check your LSPosed scopes again after migrating.

For [bug reports](https://github.com/CodaD276/ColorPiP/issues), include the model, ColorOS version, player version, and steps to reproduce. Redact accounts, notifications, serial numbers, and private paths from screenshots and logs.

## Build from source

Use Python 3, JDK 17+, Android SDK Platform 36, and Build Tools 36.0.0. Set `JAVA_HOME` and `ANDROID_HOME`, or specify `jdk.dir` and `sdk.dir` in a local `local.properties`.

```sh
python build.py
```

The development APK is written to `dist/ColorPiP-v1.10.1-dev.apk`. To sign with your own publisher certificate, set `COLORPIP_KEYSTORE`, `COLORPIP_KEYSTORE_PASS`, and `COLORPIP_KEY_ALIAS`, then run `python build.py --release`. Set `COLORPIP_KEY_PASS` if the key uses a different password.

[Offline verification](tests/README.md)

## License

Original author [CodaD276](https://github.com/CodaD276) · [Original project](https://github.com/CodaD276/ColorPiP)

Copyright © 2026 CodaD276 and ColorPiP contributors. Distributed under the **GNU General Public License v3.0 only (GPL-3.0-only)**. When distributing the APK or a modified binary, provide the corresponding source under the terms of the license. [Full license text](LICENSE)
