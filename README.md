<p align="center">
  <img src="docs/icon.png" width="96" height="96" alt="ColorPiP" />
</p>

<h1 align="center">ColorPiP</h1>

<p align="center">Flexible sizing, glass controls, and playback gestures for ColorOS picture-in-picture.</p>

<p align="center">
  <strong>ColorOS 16–17 · LSPosed API 93+ · 1.10.4 · GPL-3.0-only</strong>
</p>

<p align="center">
  <a href="https://github.com/CodaD276/ColorPiP/releases"><strong>Download a released APK</strong></a> ·
  <a href="#compatibility">Compatibility</a> ·
  <a href="#install-and-use">Install</a> ·
  <a href="#build-from-source">Build</a> ·
  <a href="README.zh-CN.md">简体中文</a>
</p>

## New in 1.10.4

- **Captions** scale with PiP on supported YouTube players. Returning to the app restores its layout. Existing per-app playback overrides take priority.
- **Bilibili** retains its own fullscreen state on supported mainland players. Failed caption size updates can be retried on the next layout pass. Live video realigns when the room replaces its player container.
- **Controls** in the iOS layout’s Quality mode rebound more distinctly on release. Play, rewind, and fast-forward contract slightly before settling.
- **Diagnostics** distinguishes pending player replies from faults. Check again during PiP playback. Profiles for uninstalled apps no longer count as permission problems.

Candidates were tested on an OPPO PMX110 (ColorOS 17.0.1.202) with Bilibili mainland 9.17.0 and YouTube 21.35.448 with Morphe extensions. ColorOS 16 received offline checks only. On supported legacy PiP implementations, ColorPiP tries to restore the Bilibili player when you tap the app icon or a media card that launches the app the same way. This requires ColorPiP to be managing the window and able to identify the original task and media session. The system still handles closing the window.

## New in 1.10.3

[Bilingual release notes](https://github.com/CodaD276/ColorPiP/releases/tag/v1.10.3)

- **Returning to Bilibili**　Swiping along the gesture bar or choosing Bilibili in Recents now returns to the active player when available. This fixes cases where the feed opened with PiP still on top. In the vertical feed, controls could disappear and the next video could stay cropped to the old PiP size. ColorPiP also checks progress, subtitles and danmaku again when the video changes.
- **Live streams**　Fixes room controls covering the stream, cropped or displaced video, and the room shifting down after expanding PiP on affected builds. PiP hides rankings, chat and separate live danmaku overlays. Text and effects embedded in the video remain visible. Regular videos keep their danmaku settings.
- **Window and margins**　Set minimum, default and maximum sizes in Settings → Window and margins → Landscape size, or customize them per app. Watching a wide video with the phone upright still uses portrait sizing. Upgrades retain existing ratios within available space. Double-tapping or pinching to the maximum size centers PiP horizontally in the available area once. You can still drag it afterward.
- **Control material**　Select the iOS layout in Settings → PiP controls and gestures. Speed uses static glass to skip video sampling and real-time lens calculations. Switch back to Quality to reuse saved blur, refraction and dispersion settings.
- **Quick tour**　On first launch, follow the five steps or tap Use app to skip. Replay the tour from Settings → More → Quick tour.

## New in 1.10.2

[Bilingual release notes](https://github.com/CodaD276/ColorPiP/releases/tag/v1.10.2)

- Bilibili playback from Watch Later and shared playlist screens can enter PiP. Listen mode stays with the app. For plain Bilibili launcher requests from SystemUI, the module uses the same task flags as a home screen icon. Links to specific content keep their original routing.
- Menu and launcher entry effects use the interfaces provided by the installed firmware. The three ColorOS 16 samples use the earlier PiP engine. This build adds seek gestures, live corner updates and end-of-playback dismissal on that engine. They lack the transaction required for enhanced close. The system handles × on those builds, so the player and OS determine whether playback position is retained.
- Home and Diagnostics use the same SystemUI response. Missing replies, incompatible menus, unreadable preferences and older running versions are reported separately. Open PiP once and check again to identify the active menu.
- Settings → About ColorPiP → Check for updates runs only on demand. Auto routing reads the exit country code from Cloudflare, preferring GH-Proxy for mainland China and GitHub elsewhere or when detection fails. The app does not store IP addresses. Services contacted can see the exit IP. You can switch routes manually. If the GitHub API is limited, the checker tries the official release page. Auto checks can reuse verified results in memory for two minutes in the same language without another region or release request. A manual route change bypasses this cache. Closing an unfinished check cancels it.
- Browser downloads require a newer stable version and matching asset confirmed by GitHub. GH-Proxy is a third party. Matching release details cannot verify bytes received by the browser. Update in place and keep the original installation if signatures conflict. With only a mirror record, use the official releases page. No background polling, automatic installation or installation permission.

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
| **Window sizing** | Open Settings → Window and margins → Screen margin. Choose a fixed distance in dp or a percentage of the shorter screen edge. Both snapping and free movement respect the margin. System insets still apply at zero. |
| **Menu appearance** | Choose classic or glass controls. The light, dark, and system options are independent of the settings theme. |
| **Playback gestures** | Hold and drag the progress bar to seek relative to the current position, or use the skip buttons. With auto-close enabled, PiP stays open while a known next item loads. |
| **Bilibili integration** | Regular videos support subtitle and danmaku placement and a return to the player. Live PiP hides separate chat and danmaku layers. |

## Compatibility

| Environment | Verification scope |
| --- | --- |
| **ColorOS 17** | Tests of 1.10.3 candidates on OPPO PMX110 (17.0.1.202) with Bilibili mainland 9.17.0 covered gesture switching, Recents, the vertical feed, Watch Later, Listen mode, Fluid Cloud, portrait and landscape streams, and a two-person live stream. Only selected interfaces were checked offline for 17.0.2.301. |
| **ColorOS 16** | Offline checks covered PKB110 and PKX110 16.0.10.500 (CN), plus CPH2797 16.0.10.600 (EX). All three lack the dedicated interface used to correct the live room offset, so the system handles expansion. Device testing is pending. |
| **Other devices** | Results may vary across models, foldables, regional firmware and player builds. |

Some rotation, gesture animations, and player integrations use PiP2-specific interfaces. Live glass sampling and HDR depend on the firmware, player, and media. Diagnostics shows the active PiP engine, settings access, and hardware corner support.

## Install and use

1. Install the APK from [GitHub Releases](https://github.com/CodaD276/ColorPiP/releases) and enable the module in LSPosed (Xposed API 93+).
2. Scope **SystemUI** for window controls and the target video apps for player integration. For Bilibili playlist PiP and returning from Fluid Cloud, also select the Android framework. Select the system launcher for enhanced PiP entry animations. The SystemUI check works without scoping ColorPiP itself.
3. Reload affected processes using your framework’s supported method. Grant PiP access to target apps in Android settings and check the running versions in Diagnostics.

**Updating with the same certificate** — Install over your current copy to keep settings, scopes and app data. Reload affected processes if Diagnostics still reports an older version, then check again. For a certificate conflict, stop and verify the source and certificate. Export settings before considering migration between signing keys.

For [bug reports](https://github.com/CodaD276/ColorPiP/issues), include the model, ColorOS version, player version, and steps to reproduce. Redact accounts, notifications, serial numbers, and private paths from screenshots and logs.

## Build from source

Use Python 3, JDK 17+, Android SDK Platform 36, and Build Tools 36.0.0. Set `JAVA_HOME` and `ANDROID_HOME`, or specify `jdk.dir` and `sdk.dir` in a local `local.properties`.

```sh
python build.py
```

The development APK is written to `dist/ColorPiP-v1.10.4-dev.apk`. To sign with your own publisher certificate, set `COLORPIP_KEYSTORE`, `COLORPIP_KEYSTORE_PASS`, and `COLORPIP_KEY_ALIAS`, then run `python build.py --release`. Set `COLORPIP_KEY_PASS` if the key uses a different password.

[Offline verification](tests/README.md)

## License

Original author [CodaD276](https://github.com/CodaD276) · [Original project](https://github.com/CodaD276/ColorPiP)

Copyright © 2026 CodaD276 and ColorPiP contributors. Distributed under the **GNU General Public License v3.0 only (GPL-3.0-only)**. When distributing the APK or a modified binary, provide the corresponding source under the terms of the license. [Full license text](LICENSE)
