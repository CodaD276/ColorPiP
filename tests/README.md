# ColorPiP 本地验证

在仓库根目录使用 Python 3.11 或更高版本，JDK 21 置于 PATH，ANDROID_HOME 指向已有 Android SDK 36 和 Build Tools 36。开发构建沿用本地开发签名。另一台电脑首次构建会自动生成新开发签名，不能覆盖已安装的另一签名包。此工具不会连接手机。

```powershell
python -X utf8 tests/verify.py --out build/qa
```

默认执行干净编译、13 组 JVM 校验、关窗模拟和四个 Android API。需要先准备好 Robolectric 依赖缓存。脚本按本机的 Gradle 模块缓存、Kotlin 2.4.20 和 Maven 的 android-all-instrumented i7 查找，缺少依赖时会报错。用 `--apis 36` 可只测一个版本。单独给出 `--apis` 只跑 JVM 和关窗测试。除非刚对当前源码进行了构建，请勿传 `--built`。构建采取离线模式，未附带 Android SDK、Gradle 缓存、证书和私钥。

完整离屏对照在 Windows 上另需 R3 的解包源码目录、ANGLE 的 libEGL.dll 与 libGLESv2.dll 所在目录、JNA JAR。R3 路径应直接包含 app 文件夹。可以使用私有备份中的 ColorPiP 子目录，不需要 private 目录。建议给每次对照指定新目录。

```powershell
python -X utf8 tests/verify.py --out build/compare --gpu "R3/ColorPiP" "ANGLE" "jna.jar"
```

- tests 根目录 Java 检查直接引用 build/app-classes.jar 内的生产实现。PipOpticsCheck 校验传递特性、拒绝取样、异步代次、暂停调度、原生接续和局部滤波范围。PipWindowCheck、PipBridgeCheck 和 ChronosPairCheck 验证宿主入口、生命周期及脚本失效恢复。
- window/close.py 从当前源码编译 PipClose 和 PipSoftExit。模拟系统事务、时间和媒体接口，保留产品的归属、暂停、动画和收尾判断。模拟无法验证真实 SurfaceFlinger 时间线。
- robo.py 使用 APK 的资源表和应用类包。StudioCheck 使用合成配置。ProfileContrast 在 R3 上应检出两个旧缺陷。ProfileUiCheck、WindowStyleCheck、BridgeMediaTest 和 OpticsTest 覆盖持久化、控件恢复、媒体和 Skia。仅在隔离环境设置 COLORPIP_TEST_PROFILE 可换用同结构的 R3 样本，运行目录可能产生含个人数据的截图，请勿外传。
- 对原生着色器先运行最小 shader.eval 探针。若输出 UNSUPPORTED，必须通过产品静态回退断言，该 API 的动态路径仍为未测。支持时用独立探针读取 F16 输入，再对六控件测轮廓和内部像素。模糊测试比对 Skia 蒙版和实际滤波核，RenderNode 测试验证录制。两者都无法还原手机硬件合成。
- gpu/bench.py 将 R3 原绘制段及派生着色器单独编译，以同一输入运行当前 SdrLensPass。GLES20 文件只桥接桌面库。负对照把透镜透明度设为零，若与正常模式无明显差异则测试失败。图表使用模拟外部纹理，数据不能推算手机的帧率或功耗。
- lens.csv 每行首列表示类别。diff 随后是宽、高、场景、模糊参数、全图平均绝对误差、峰值、内部均值、边缘均值和外部变化像素。time 随后是宽、高、版本（0 为 R3）、轮次、提交均时、含 glFinish 均时，单位为毫秒。area 记录工作纹理尺寸。negative 记录关闭效果后的峰值及内部均值。

## 语言和客户端兼容性

CompatibilityCheck 验证中英文入口、简体中文回退、应用版本与架构、回收列表项及反馈信息。ReviewTest 覆盖 Ijk 返回类型和输出接口。以上测试使用模拟的包信息和播放器，不能代替目标应用实播。

Android 12 和 12L 的补充测试可分别运行 `python tests/robo.py 31 work/android12 StudioCheck CompatibilityCheck ReviewTest` 和 `python tests/robo.py 32 work/android12 StudioCheck CompatibilityCheck ReviewTest`。可通过 `COLORPIP_ROBO_SDK` 指向含有对应 `12-robolectric-*-i7` 与 `12.1-robolectric-*-i7` 子目录的离线依赖目录。

## 1.10.1 维护回归

先运行 verify.py 生成当前生产类，再用独立的模拟宿主验证各项故障。不要把多个宿主的同名类合并到同一个 classpath。

```powershell
python -X utf8 tests/verify.py --out build/qa --apis 31 32 33 34 35 36 37
python -X utf8 tests/regression.py build/qa/hosts 31 32 33 34 35 36 37
python -X utf8 tools/generate_motion.py --check
```

每个 API 需要对应的本地 android-all-instrumented 缓存。单独运行 robo.py 时可通过 COLORPIP_ROBO_SDK 指定缓存根目录。regression.py 也接受 CP_CACHE_31 至 CP_CACHE_37 分别指定缓存。各版本均验证接口、播放器归属、焦点、延迟关窗、菜单、系统配置、备份和图标请求合并。API 36、37 另测失效取样和输出色彩变化。模拟接口和本地绘制不代表具体 ROM、视频平台、硬件解码或 HDR 输出已通过实机验证。

## 候选版升级验证

使用可信的历史公开 APK 作为基线。构建签名候选包后运行以下命令，依次传入候选包和一个或多个旧版。

```powershell
python -X utf8 tests/upgrade.py candidate.apk previous.apk
```

核对包名、签名、递增版本代码、最低 SDK、发布标记、安装权限、对齐及旧版控件资源 ID。每次发布还应在隔离环境覆盖安装，比较首次安装时间和配置，并在有对应系统的手机上确认 LSPosed 作用域及进程回执。

`tests/regression.py` 自动发现 menu 和 launcher 测试。菜单组检查五参数和六参数入口、部分挂接撤销、关窗与圆角。桌面组检查首尾帧、裁切、取消和动画替换。
