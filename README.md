# TVGuard（TV 流畅守护）

面向 **Android TV / 电视盒子** 的无 Root 内存守护工具。实时监控可用内存、ZRAM 交换与后台进程占存，接入 **Shizuku** 后可执行**真实的两段式后台清理**，并针对 **1G / 2–3G / 4G+ 内存** 与 **低 / 中 / 强三档芯片** 自动匹配巡检节奏与回收参数。

> 一句话定位：不 Root、不改分辨率、不重启系统解码服务、不弹窗打断观影和屏保，把赖在后台吃内存的第三方 App 及时清掉。不开 Shizuku 也能当实时内存仪表盘和大户体检工具用。

[English Overview](README_EN.md) · [性能三档详解](docs/PERFORMANCE_TIERS.md) · [Shizuku 配置与故障排查](docs/SHIZUKU_GUIDE.md) · [架构说明](docs/ARCHITECTURE.md) · [隐私说明](docs/PRIVACY.md)

![License](https://img.shields.io/badge/license-Apache--2.0-blue) ![Min SDK](https://img.shields.io/badge/minSdk-21-green) ![Language](https://img.shields.io/badge/language-Java%208-orange)

---

## 界面预览

| 实时主面板 | 硬件性能分档 |
| --- | --- |
| ![主界面](screenshots/01-home.jpg) | ![性能分档](screenshots/02-performance-tier.jpg) |

| Shizuku 回收策略 | 官方壁纸与自定义传图 |
| --- | --- |
| ![回收策略](screenshots/03-shizuku-settings.jpg) | ![壁纸中心](screenshots/04-wallpaper-gallery.jpg) |

---

## 核心功能

- **Shizuku 真实清理（免 Root）**：通过 Shizuku 以系统 `shell`（UID 2000）身份执行官方 `am kill` + `am force-stop`：
  - **Stage A（`am kill`）**：批量回收 `adj >= 900` 等后台缓存进程，走系统 ActivityManager 安全回收；
  - **Stage B（`am force-stop`）**：对清理后仍占用超过门限、挂着后台服务赖着不走的顽固大户执行强停，释放其解码缓冲（可开关，默认开）。
  - 实测（NVIDIA SHIELD 2019，3GB 内存）：一次手动清理用 PID 对比核实结束 Netflix、当贝市场等后台进程，回收约 **153 MiB** 进程 PSS、可用内存净增约 **+96 MiB**，耗时约 **2.6 秒**，全程不弹界面、不切画面。清理反馈同时展示真实杀进程数与可用内存前后差值，没杀掉就如实说没杀掉。
- **低 / 中 / 强三档硬件自适应**（设置中心 → `性能分档`）：
  - **内存档**：按内核可见物理内存分为 约 1G 级 / 2–3G 级 / 4G+ 级；
  - **芯片档**：识别常见电视 SoC（Amlogic、MediaTek、Rockchip、Allwinner、NVIDIA Tegra 等），未收录型号按 `/proc/cpuinfo` ARM 架构代号（A7/A35/A53/A55/A72/A73/A76/A77/A78）+ 最高主频 + 核数兜底；
  - **综合档**取两者较低者：避免「4G 内存配低频 A53 弱芯片」或「2G 内存配高性能芯片」被过度调度；
  - 自动识别或手动锁定档位。切档自动填入该档推荐的阈值、巡检周期、冷却与单次清理批量，之后仍可单独微调。
- **观影 / 投屏 / 屏保体验护栏**：
  - 永不清理对象：当前前台 App、当前系统屏保（自动读取系统 `screensaver_components`，不限定某一个屏保 App）、自身与 Shizuku、系统核心与厂商 HAL 包、输入法、安装器、活跃/暂停媒体会话、投屏接收包与自定义白名单；
  - 免打扰三模式：`体验优先`（播放/投屏时不动，屏保前台允许静默清后台）、`均衡流畅`（播放中仅破紧急线才清）、`积极流畅`（播放中也清非保护后台，仍严守上述黑名单）。
- **ZRAM 联动防误报与无 ZRAM 兼容**：
  - 仅当「ZRAM 占用超警戒线 **且** 可用内存同步跌破承压线 1.5 倍」才判承压，避免内存明明充足却因 ZRAM 塞满冷页而反复误报、无效清理；
  - 没有开启 ZRAM 交换的老电视自动忽略交换阈值，界面显示「未启用 ZRAM」。
- **自身极省内存（独立 `:ui` 进程）**：界面运行在独立进程，按 HOME 或切到其他 App 时自动销毁并退出 `:ui` 进程，原生渲染/Skia/驱动缓存 100% 归还系统；后台只剩主进程里的轻量守护，实测后台 `TOTAL PSS` 约 **9–14 MiB**。
- **无 Shizuku 也能用（降级不造假）**：未装 Shizuku 或未启动时，仍可查看可用内存/交换/CPU 温度趋势、做纯只读「内存体检」定位非保护大户、自动/手动跳转系统「应用详情」页让用户点「强行停止」，绝不虚报释放量。
- **v6.2 稳定性与隐私增强**：
  - **守护自愈与防“假存活”**：新增 `GuardApplication` 与覆盖安装广播自愈，覆盖安装/异常拉起后自动恢复前台守护服务并持续巡检；若后台服务未运行，主界面状态胶囊直接显示「后台守护未运行」，不再只靠空进程假装在线；
  - **Shizuku 管道重构 + 一键自检**：读写锁与生命周期锁分离，超时立即销毁远端 shell 进程解除阻塞、毫秒级自动重连；批量命令逐条回传退出码（不再被最后一条命令的 `$?` 掩盖）；新增只读按钮 **「Shizuku 管道与超时自检」**（设置中心 → 回收策略），验证 UID 2000、逐条退出码和超时重连，不杀任何应用、不改系统设置；
  - **清理数据新鲜度门禁**：进程快照读取受限或为空时立即标记失效，清理前与强停前都会校验新鲜度并核对真实应用 UID，拒绝按过期列表盲杀；强停成功名单只统计退出码为 0 的包，复核受限时如实说明；
  - **多用户与温度解析修正**：正确解析 `u0a158` 等多用户 UID；修复 `Thermal Status` 正则，温度状态读取恢复正常；
  - **权限最小化与按需申请**：开屏不再弹蓝牙权限框，只在点击连接音箱/自动回连时申请 `BLUETOOTH_CONNECT`，拒绝不影响内存守护。
- **v6.3 界面统一与交互体验重构**：
  - **诊断中心与设置中心同引擎**：诊断中心从原生弹窗列表彻底重构为设置中心同款 Canvas 全屏页面，选上选下平滑胶囊、列表滚动、开关动画与 1/2/3 级页面推入/推出 100% 复用设置中心同一套代码（统一 240ms 过渡曲线与速度），消除切页加载条闪烁与落位跳变；
  - **背景壁纸回归清晰原图 + 实时模糊度调节**：iOS 18 与 iOS 27 两种风格、官方与自定义壁纸均先铺清晰壁纸原图；设置中心 → 外观主题新增 **「背景模糊度」** 滑块（0%–100%，默认 20%），带整页壁纸与模拟卡片实时预览，拖动零重算模糊、跟手不卡；
  - **壁纸中心所见即所得**：壁纸中心背景直接铺当前选中壁纸，20 张官方壁纸缩略图恢复显示（修复打包索引问题），缩略图解码加入负缓存防死循环重绘；
  - **动画与 GPU 流畅度优化**：烘焙弹层遮罩色调省去全屏混合层，玻璃 tint 单趟绘制合并，字体样式与文本截断测量缓存化，电视 4K 高刷屏切页帧率显著提升；三级编辑保存、壁纸上传入口等遥控 OK 切页补齐过渡快照；
  - **字体与触屏一致性**：恢复内置 NotoSansSC 字重加载，诊断中心与设置中心统一字号、字重与中英混排规则；补齐手机触屏点分类、编辑保存与壁纸操作的切页过渡快照。
- **其他实用细节**：
  - 壁纸中心内置 **20 张 iPadOS 18 / macOS 官方风格壁纸**（苹果商标与壁纸版权归原权利人所有，仅作桌面美化展示）与经典柔光壁纸 + 手机扫码局域网传自定义壁纸（退出该页面即关闭本地 HTTP 服务，每次会话随机 token 鉴权、禁止跨域调用）；
  - 可选**蓝牙音箱自动回连**（默认关闭，不写死任何 MAC，遥控器按 OK 在已配对设备间循环选择目标）；
  - 低芯片档位自动降低温度采集频率，温度优先走轻量系统接口，拿不到权限时显示 `--` 而不是假数据。

---

## 性能三档速览

| 参数项 | 低档（约 1G 级内存 / 弱芯片） | 中档（约 2–3G 级内存 / 主流芯片） | 强档（4G+ 级内存 / 强芯片） |
| --- | --- | --- | --- |
| 承压提醒线 `MEM_TH` | 220 MiB | 450 MiB | 700 MiB |
| 紧急线 `EMERG_TH` | 120 MiB | 240 MiB | 360 MiB |
| ZRAM 联动线 `SWAP_TH` | 80% | 88% | 92% |
| 最小回收收益 `MIN_GAIN_MB` | 40 MiB | 72 MiB | 120 MiB |
| 自动动作冷却 `COOLDOWN` | 150 秒 | 180 秒 | 210 秒 |
| 完整巡检间隔 `INTERVAL` | 90 秒 | 60 秒 | 45 秒 |
| 单次 `am kill` 目标包上限 | 12 个 | 20 个 | 28 个 |
| 单次 `force-stop` 上限 / 最低门限 | 5 个 / 28 MiB | 8 个 / 40 MiB | 12 个 / 56 MiB |
| 后台 `PERF_MODE` / 面板动画 | `eco`（低帧省电） | `balanced` | `balanced` |

> 芯片分档细节与边界示例见 [docs/PERFORMANCE_TIERS.md](docs/PERFORMANCE_TIERS.md)。手动切换档位只覆盖一次推荐参数，**重启 App 不会把你后来手调的滑块改回去**。

---

## 安装与使用

### 1. 安装 APK

- **直接用编译好的安装包**：在仓库的 **GitHub Releases** 页面下载 `c2guard-v6.3-universal-release.apk`。
- **或用 ADB 安装**（把 `<电视IP>` 换成你电视的局域网 IP）：

  ```bash
  adb connect <电视IP>:5555
  adb -s <电视IP>:5555 install c2guard-v6.3-universal-release.apk
  # 已安装 v6.1 / v6.2 Release 版可用 -r 覆盖升级，白名单、阈值与 Shizuku 授权全部保留：
  adb -s <电视IP>:5555 install -r c2guard-v6.3-universal-release.apk
  ```

- 兼容 Android 5.1+（`minSdk 21`），推荐 Android 8.0+ 的电视/盒子使用；支持遥控器焦点操作（方向键 + OK + 返回键）。不依赖 Google Play 服务。
- **签名说明**：Releases 中的预编译包使用作者专用发布签名。若你自行用源码编译，默认使用你电脑本地的 `~/.android/debug.keystore`，**与 Releases 签名不同，互相覆盖安装会报 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`**。解决办法：使用同一 keystore 编译（通过 `KEYSTORE` 环境变量指定），或先卸载旧版再装（卸载会清空白名单与 Shizuku 授权，需重新授权）。
- 应用包名保留为 `com.kmdgc.c2guard`，以保证老用户从早期专机版本升级时配置与白名单不丢失。

### 2. 开启真实清理：安装并启动 Shizuku（强烈推荐）

无 Shizuku 时 App 是只读监控 + 跳转系统页；**接上 Shizuku 才能自动杀后台**。Shizuku 管理器 APK **不包含在本仓库中**，请从官方获取：

1. **下载官方 Shizuku**：访问 <https://github.com/RikkaApps/Shizuku/releases>，选择对应电视 CPU 架构的安装包（大多数近年的电视选 `arm64-v8a`；老 32 位盒子选 `armeabi-v7a`；不清楚时优先 universal 包）。
2. **装到电视**：
   ```bash
   adb connect <电视IP>:5555
   adb -s <电视IP>:5555 install shizuku-v13.x.x.apk
   ```
3. **启动 Shizuku 服务（无 Root 必须走一次 ADB 身份）**：
   - **Windows 电脑**：把 `tools/start-shizuku-windows.bat` 拷到电脑，执行（或直接双击前改文件顶部的 `DEV`）：
     ```bat
     start-shizuku-windows.bat 192.168.1.50:5555
     ```
     脚本会自动适配 `arm64` / `arm` / `x86_64` 原生启动库路径，不写死 `arm64`；已在运行则直接退出。
     若电脑 `adb` 不在 PATH，可设置环境变量 `set ADB=C:\platform-tools\adb.exe` 后再运行。
   - **macOS / Linux 电脑**：运行
     ```bash
     chmod +x tools/start-shizuku-unix.sh
     ./tools/start-shizuku-unix.sh 192.168.1.50:5555
     ```
   - **手机也能拉**：在手机上用局域网 ADB 工具连接电视 `5555` 端口，执行同样的启动命令（详见 [Shizuku 指南](docs/SHIZUKU_GUIDE.md)）。
4. **给本 App 授权**：打开电视桌面 **「TV 流畅守护」→「设置中心」→「回收策略」→「申请 / 检测 Shizuku 授权」**，在弹窗中选 **「始终允许」**。完成后首行显示 `已授权 · 真实清理可用`。

### 3. 电视重启后怎么办？

- **无 Root 下 Shizuku 服务在电视重启后会退出**，这是 Android 安全机制决定的，任何无 Root Shizuku 都一样。
- 重启电视后**只需重新执行一次上面的启动脚本**（3 秒完成），无需重新授权：App 会自动检测到 binder 恢复，几秒内自动连上并恢复清理，不用打开 App 界面。
- 想彻底省事：在电脑 Windows「任务计划程序」中新建每 5–10 分钟触发一次的任务，运行 `start-shizuku-windows.bat`——它自带幂等检查，Shizuku 活着时不会重复拉起；电视没开机时静默失败，下次再试即可。
- **有 Root 的电视**：可在官方 Shizuku 管理器里选择「通过 Root 启动」并开启开机自启，重启后完全免电脑。

### 4. 可选：不装 Shizuku 但想看到完整进程大户排行

部分固件默认拒绝普通 App 读取 `dumpsys activity oom`。给 App 授予以下两个开发级权限即可（不需要 Root）：

```bash
adb -s <电视IP>:5555 shell pm grant com.kmdgc.c2guard android.permission.DUMP
adb -s <电视IP>:5555 shell pm grant com.kmdgc.c2guard android.permission.PACKAGE_USAGE_STATS
```

如果已接入 Shizuku 且已授权，App 会在 `DUMP` 未授予时**自动改走 Shizuku shell 读取 `dumpsys`**，这两个权限就不是必须的。

---

## 隐私与联网边界

- **不上传任何数据**：App 没有任何云端统计、埋点或广告 SDK，不会把你的内存、进程列表或应用列表发送到任何外部服务器。
- **唯一的本地网络监听**：只有你主动点进「外观主题 → 局域网扫码传壁纸」页面时，App 才会在局域网临时开启一个本地 HTTP 端口用于接收你手机传的 JPG/PNG 图片；**退出该页面立即停止服务**。除此之外 App 不监听任何端口。
- **上传接口防同 Wi-Fi 蹭传**：每次进入上传页生成独立的 64 位随机 token（编码在二维码里，电视屏幕文字只显示不含 token 的基础地址）；无 token 或 token 错误的请求一律返回 `403`，同时去掉了跨域放行头并加上 `X-Frame-Options: DENY` 与严格 `Content-Security-Policy`，避免同一 Wi-Fi 下的恶意网页偷偷向电视塞图。
- **局域网 ADB 使用提示**：开启 5555 网络 ADB 会暴露局域网调试端口，建议只在家庭可信局域网开启；Shizuku 的管理器权限仅授予你信任的 App。
- 自定义壁纸仅保存在电视本机应用私有目录 `/data/data/com.kmdgc.c2guard/files/custom_wps/`。
- 完整权限清单与联网说明见 [docs/PRIVACY.md](docs/PRIVACY.md)。

## 从源码编译（无 Gradle，纯脚本一键构建）

项目刻意保持 **纯 `javac` + `d8` + `aapt2` 构建**，无需下载庞大的 Gradle/Android Studio 依赖，离线也能编译。

### 环境准备
1. **JDK 17**（JDK 11+ 也可），设置 `JAVA_HOME`（或确保 `javac` 在 PATH 中）。
2. **Android SDK**：安装 Platform（API 30 或更高）与 **Build-Tools**（含 `aapt2`、`d8`、`zipalign`、`apksigner`）。设置环境变量：
   - Windows（PowerShell 示例）：`$env:ANDROID_SDK_ROOT="D:\Android\Sdk"`
   - macOS / Linux：`export ANDROID_SDK_ROOT=$HOME/Android/Sdk`
   - 或在项目根目录新建 `local.properties`，写一行 `sdk.dir=/你的/SDK路径`（该文件已被 `.gitignore` 忽略）。
3. **Shizuku 客户端库**：仓库 `libs/` 已附带官方 Maven `dev.rikka.shizuku` `13.1.5` 的 4 个 jar（`api`、`shared`、`aidl`、`provider`，Apache-2.0）。如需升级版本，可从 Maven Central 下载同名 `.aar` 解压出 `classes.jar` 替换。

### 构建命令（Windows 请用 Git Bash 运行）
```bash
# 默认读取 AndroidManifest.xml 的 versionName，使用 ~/.android/debug.keystore 签名
bash build.sh

# 指定自定义发布签名（示例）
KEYSTORE=/path/to/my-release.jks KEYSTORE_PASS=你的密码 KEY_ALIAS=你的别名 KEY_PASS=你的密码 VER=6.2.1 bash build.sh

# 把产物输出到仓库外的目录，避免根目录残留 APK（也支持 OUTPUT_NAME 指定文件名、DEBUGGABLE=1 便于 run-as 调试）
OUT_DIR=/path/to/out DEBUGGABLE=1 bash build.sh
```

默认产物为仓库根目录下的 `c2guard-v<版本号>.apk`（指定 `OUT_DIR` 时输出到该目录）。临时目录会在构建结束自动清理。

## 项目结构速览

```
AndroidManifest.xml            # 清单（ShizukuProvider 权限与 :ui 进程声明在此）
build.sh                       # 跨平台一键构建脚本（Git Bash / macOS / Linux）
libs/                          # Shizuku 客户端 13.1.5 jar（4 个）
res/  assets/                  # 布局样式与 20 张原创生成壁纸
tools/                         # Shizuku 一键拉起脚本（Windows .bat / macOS·Linux .sh）
docs/                          # 分档依据、Shizuku 教程、双进程架构说明
src/com/kmdgc/c2guard/
  GuardApplication.java        # 进程入口自检守护存活（覆盖安装/Provider 拉起后自愈）
  GuardService.java            # 前台服务保活与状态标记（前台启动失败即销毁不留半死态）
  BootReceiver.java            # 开机与 MY_PACKAGE_REPLACED 覆盖升级后拉起守护
  ShieldEngine.java            # 核心巡检、阈值评估、两段清理与保护名单
  ShizukuBridge.java           # Shizuku 授权与常驻 shell 管道（execLock/doneLock 分离、看门狗立即销毁会话）
  ShellBatch.java / ProcParse.java  # 纯 Java 批量退出码协议与 oom/温度正则解析（可桌面 JVM 单测）
  HardwareTier.java            # 内存与 SoC 三档识别（遍历全部 CPU part）与推荐参数表
  UiBridgeService.java         # 主进程内的 Messenger 桥服务
  StateRepository.java         # :ui 进程的跨进程客户端仓库
  MainActivity.java            # :ui 进程入口，退后台自动 finish 并释放原生缓存
  Params.java                  # 设置中心全部条目定义（数据驱动）
  Dashboard*.java / Palette.java / Settings*.java ...  # 自绘 UI 与遥控器焦点逻辑
```

## 已知边界（诚实说明）

1. 它**不能**重启系统底层的 `media.codec` / `vendor.media.omx` 解码器服务，**不能**突破物理内存上限；它的作用是及时回收第三方后台 App 占用的内存和缓冲，缓解 ZRAM 换页抖动。
2. 无 Root 时 **Shizuku 重启后必须重新拉起**（可用脚本自动化）；有 Root 的机器才能完全开机自启。
3. Android TV 的 `am force-stop` 会清除目标 App 的后台服务状态，某些不健康的定制固件可能让被强停 App 下次冷启动稍慢 1–2 秒——因此默认保护媒体会话与白名单，并提供「顽固后台强制停止」总开关。
4. 国产深度定制 TV 固件差异很大（例如禁止第三方应用自启、冻结后台策略激进、遥控器键码差异），遇到问题欢迎提 Issue 并附上「安全与诊断 → 生成并查看运行报告」的文本。

## 开源许可

本项目代码与内置壁纸在 **[Apache License 2.0](LICENSE)** 下开源。第三方组件声明见 [NOTICE](NOTICE)。

本项目使用了 [Shizuku](https://github.com/RikkaApps/Shizuku) 的官方客户端库（Apache-2.0），不包含、不修改也不重新分发 Shizuku 服务端或安装包，也不使用 Shizuku 的图标文件。
