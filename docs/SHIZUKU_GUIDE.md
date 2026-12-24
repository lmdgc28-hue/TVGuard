# Shizuku 安装、拉起与故障排查指南（电视端）

## 为什么需要 Shizuku？

普通第三方 Android TV App 调用 `ActivityManager.killBackgroundProcesses()` 会被现代固件拒绝（常见于自定义 ROM 报 `Invalid packageName`），而强停应用属于 `FORCE_STOP_PACKAGES`（仅系统签名/ADB shell 持有）。

[Shizuku](https://github.com/RikkaApps/Shizuku) 能在无 Root 的机器上通过一个由 ADB（`shell`，UID 2000）拉起的中间服务进程，把高权限能力安全地借给普通 App。TVGuard 通过官方 Shizuku 客户端 API 获得授权后，直接在该身份下执行 `am kill` 和 `am force-stop`。

## 1. 安装 Shizuku 管理器

从官方 GitHub Releases 下载：<https://github.com/RikkaApps/Shizuku/releases>

按电视 CPU 架构选择：
- **arm64-v8a**：近年主流 Android TV / 盒子（含 NVIDIA SHIELD 2017/2019）；
- **armeabi-v7a**：只支持 32 位系统的旧盒子/电视；
- **x86 / x86_64**：部分模拟器或 x86 电视盒子。

如果官方提供 universal 包且你不确定架构，直接用 universal 包最稳。

安装命令：
```bash
adb connect <电视IP>:5555
adb -s <电视IP>:5555 install /path/to/shizuku-release.apk
```

## 2. 启动 Shizuku（无 Root 方式）

仓库自带两个脚本（放在 `tools/`）：
- `start-shizuku-windows.bat`（Windows 10/11，命令行执行或改好默认 IP 后双击）
- `start-shizuku-unix.sh`（macOS / Linux，需系统已装 `adb`）

它们做的事情只有一件：在电视上执行已安装 Shizuku APK 自带原生库 `libshizuku.so`：
```sh
APK=$(pm path moe.shizuku.privileged.api | head -n 1 | cut -d: -f2)
BASE=$(dirname "$APK")
SO=$(ls "$BASE"/lib/*/libshizuku.so 2>/dev/null | head -n 1)
nohup "$SO" --apk="$APK" >/data/local/tmp/sz_start.log 2>&1 &
```

- `lib/*/libshizuku.so` 通配写法自动匹配 `lib/arm64/`、`lib/arm/`、`lib/x86_64/` 等目录，兼容不同 CPU 架构的电视；
- 如果 Shizuku 已在运行（`pidof shizuku_server` 存在），脚本直接退出，不会重复启动。

### 其他拉起方式
- **手机拉电视**：手机安装甲壳虫 ADB 助手 / LADB 等局域网 ADB 客户端，连接电视 IP:5555，在自定义 shell 命令里执行上面的命令（或直接把 `.bat` 里 `adb shell` 后面的那串命令粘贴进去执行）。
- **电视本机自启（进阶）**：电视本机若装有支持本机 127.0.0.1:5555 回环 ADB 的工具（需开启网络调试并首次确认授权弹窗），也可在开机完成后调用上述 shell 命令实现本机拉起。稳定性受厂商自启策略影响，通常不如电脑任务计划程序可靠。
- **有 Root 的电视**：直接在电视 Shizuku App 里点「通过 Root 启动」并勾选开机自启即可，不受重启影响。

## 3. 授权 TVGuard

1. 电视桌面打开「TV 流畅守护」，底部 Dock 按右移到「设置中心」。
2. 进入「回收策略」分类，查看第一行 `Shizuku 增强通道`：
   - 显示 `服务未运行（需拉起）`：说明 `shizuku_server` 还没启动（或电视刚重启过），先用上面的脚本拉起；
   - 显示 `未授权 · 点下方申请`：选中第二行「申请 / 检测 Shizuku 授权」按 OK；
3. 在 Shizuku 弹出的权限窗口选中「始终允许」，按遥控器 OK。TVGuard 支持 D-pad 焦点导航。
4. 授权成功后首行变为 `已授权 · 真实清理可用`。
5. **推荐做一次管道自检（v6.2 新增）**：选中第三行「Shizuku 管道与超时自检」按 OK（只读检查，不杀应用、不改设置）。正常约 1 秒内弹出提示：`自检全部通过：UID 2000、逐条退出码、超时自动重连正常`。若提示具体失败步骤，可据此判断是 Shizuku 服务假死还是授权丢失。

## 4. 常见问题排查

| 现象 | 排查方法 |
| --- | --- |
| `.bat` 运行提示找不到 `adb` | 电脑没把 platform-tools 加进 PATH。在 `.bat` 前执行 `set ADB=C:\你的路径\adb.exe` 再运行，或用 Git Bash 直接跑脚本命令。 |
| `.bat` 连不上 `192.168.x.x:5555` | 确认电脑与电视同一局域网；确认电视「开发者选项 → 网络调试 / 远程调试 / USB调试(含网络)」已开；SHIELD 等部分机器首次连接需在电视上确认「允许此电脑调试」。 |
| 拉起后几秒内 `shizuku_server` 又消失 | 查看日志：`adb -s <电视IP>:5555 shell cat /data/local/tmp/sz_start.log`。若 `/data/local/tmp` 被某些定制系统策略限制执行，可改用 Root 模式或报告 Issue。 |
| App 内授权弹窗没弹出来 | 检查 Shizuku 管理器是否在运行；打开 Shizuku App →「已授权的应用」，若存在旧的同名灰色条目先移除，再回 TVGuard 重新点「申请 / 检测 Shizuku 授权」。 |
| 授权状态重启 App 后丢失 | 「始终允许」是存在 Shizuku 服务端侧的（非 Root 下保存在 Shizuku 私有目录）。若每次都丢，检查是否每次重启电视后 Shizuku 运行身份变了（例如从 ADB 模式换到了 Root 模式），服务模式变更需要重新授权。 |
| 点了清理但显示「本次未结束目标进程」 | 这是诚实反馈：目标 App 可能在扫描后被系统先行回收，或受系统固件保护拒绝强停。可在「安全与诊断 → 生成并查看运行报告」查看 `SHZ CLEAN` 日志行中的 `gonePkgs`、`procsKilled` 和 `rcA` 返回码。 |
