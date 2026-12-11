<p align="center">
  <img src="docs/icon.png" width="96" height="96" alt="ColorPiP" />
</p>

<h1 align="center">ColorPiP · 画中画增强</h1>

<p align="center">为 ColorOS 的系统小窗加入自由缩放、玻璃控件和更细的播放手势。</p>

<p align="center">
  <img src="docs/readme-badges.png" width="403" alt="ColorOS 16–17 · LSPosed API 93+ · 1.9.0 公测 · GPL-3.0-only" />
</p>

<p align="center">
  <a href="https://github.com/CodaD276/ColorPiP/releases"><strong>下载 APK</strong></a> ·
  <a href="#兼容性">兼容性</a> ·
  <a href="#安装与使用">安装</a> ·
  <a href="#从源码编译">编译</a> ·
  <a href="README.md">English</a>
</p>

## 小窗能做什么

| 功能 | 使用方式 |
| --- | --- |
| **窗口尺寸** | 按视频比例缩放横片和竖片。想贴边放大时，把「贴边安全边距」设为 0 dp。 |
| **菜单外观** | 可选经典或玻璃样式。控件的浅色、深色和跟随系统独立于设置页主题。 |
| **播放手势** | 长按进度条可相对拖动，也可以快进、快退。开启播完关窗后，已知下一集正在加载时仍会保留小窗。 |
| **B 站适配** | 小窗支持字幕、弹幕布局和返回原播放器。 |

## 兼容性

| 系统 | 1.9.0 公测状态 |
| --- | --- |
| **ColorOS 17** | 已在一台 OPPO 手机上验证 PiP2、配置读取、内置沙盒和 B 站 SDR／HDR 小窗。 |
| **ColorOS 16** | 已适配传统 PiP 与 PiP2 共用接口，待补真机验证。 |
| **其他机型与固件** | 国际固件、折叠屏及更多机型待验证。 |

部分旋转、拖动动画及播放器适配依赖 PiP2。玻璃取样和 HDR 表现也取决于固件、播放器和片源。「诊断与修复中心」会显示实际引擎、配置可读性和硬件圆角支持。

## 安装与使用

1. 从 [GitHub Releases](https://github.com/CodaD276/ColorPiP/releases) 下载并安装 APK，在 LSPosed（Xposed API 93 或更高）中启用模块。
2. 勾选 **系统界面（SystemUI）** 启用窗口增强，勾选目标视频 App 启用播放器适配。按需勾选系统框架、系统桌面或 ColorPiP 本身，以启用对应功能或自身检查。
3. 重启手机并试用内置沙盒。在系统设置中为目标 App 开启画中画权限。

> **从内部测试版迁移**
>
> 先导出配置 JSON，再卸载内部版、安装公开版并导回配置。两个版本使用不同签名，迁移后请重新核对 LSPosed 作用域。

欢迎在 [Issues](https://github.com/CodaD276/ColorPiP/issues) 反馈。提供机型、ColorOS 版本、播放器版本和复现步骤即可。公开截图和日志前，请遮盖账号、通知、序列号及私人路径。

## 从源码编译

使用 Python 3、JDK 17+、Android SDK Platform 36 和 Build Tools 36.0.0。通过环境变量 `JAVA_HOME`、`ANDROID_HOME` 指定安装位置，也可在本机 `local.properties` 中设置 `jdk.dir` 和 `sdk.dir`。

```sh
python build.py
```

开发 APK 输出到 `dist/ColorPiP-v1.9.0-dev.apk`。使用自己的发布密钥时，设置 `COLORPIP_KEYSTORE`、`COLORPIP_KEYSTORE_PASS` 和 `COLORPIP_KEY_ALIAS`，然后运行 `python build.py --release`。可用 `COLORPIP_KEY_PASS` 提供不同的密钥口令。

## 开源许可

Copyright © 2026 ColorPiP contributors。项目按 **GNU GPL 第 3 版（GPL-3.0-only）** 发布。分发 APK 或修改版二进制时，请按许可证条款向接收者提供对应源码。GPL 允许商业使用和收费分发，分发时仍须履行 GPL 条款。 [许可证全文](LICENSE)
