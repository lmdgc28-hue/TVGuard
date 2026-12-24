# 隐私说明（TVGuard）

TVGuard 是一款完全本地运行的 Android TV 工具。核心原则：**零云端遥测、零广告/统计 SDK、零账号体系、数据只留在电视本机**。

## 1. 网络行为清单

| 网络行为 | 何时发生 | 说明 |
| --- | --- | --- |
| 局域网壁纸上传 HTTP 服务 | **仅**在你打开「外观主题 → 局域网扫码传壁纸」页面期间 | 监听本机局域网 IP 的临时端口（默认 17890，占用时顺延至 17895）。离开页面、按 HOME 或界面退到后台立即停止监听并关闭端口 |
| 公网 HTTP/HTTPS 请求 | **从不主动发起** | App 内不含任何云端上报、崩溃收集、广告、统计或自动更新检查代码 |

壁纸上传服务的安全边界（v6.2 增强）：
- **会话级随机 token**：每次开启服务生成 8 字节（64 位）`SecureRandom` 随机 token，拼在二维码 URL 的 `?t=` 参数中；`/`、`/index.html`、`/health`、`/upload` 全部强制校验 token，不一致直接返回 `403 Forbidden`（常量时间比较）。离开页面即销毁 token。
- **屏幕文字不暴露 token**：电视屏幕二维码下方显示的文本 URL 只显示 `http://<电视IP>:<端口>/` 前缀，降低旁人扫屏/拍照获得可用直链的风险；手机扫码得到的二维码本身带完整 token。
- **禁止跨域网页蹭传**：响应头**不包含** `Access-Control-Allow-Origin: *`，并返回 `Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'`、`X-Frame-Options: DENY`、`Referrer-Policy: no-referrer`、`X-Content-Type-Options: nosniff`。同一 Wi-Fi 下其他网页无法通过浏览器跨域脚本向电视塞图。
- **文件安全处理**：上传限制 40 MiB 以内，解码校验真实图片尺寸（超 2 亿像素拒绝，防解压炸弹），重新缩放编码为 1920×1080 JPEG 后才写入应用私有目录；最多保留 24 张并豁免当前正在使用的壁纸。文件名完全由本机时间戳生成，不使用客户端传来的文件名，不存在路径穿越。

## 2. 权限与使用时机

- `INTERACT_ACROSS_USERS_FULL`（Shizuku Provider 声明）：这是 Shizuku 官方客户端与 Shizuku 服务端 binder 通信要求的协议权限声明，不会因此授予 TVGuard 跨用户系统权限；TVGuard 的实际能力来自用户在 Shizuku 中授予的 `shell (UID 2000)` 身份。
- `android.permission.DUMP` 与 `PACKAGE_USAGE_STATS`（可选）：用于读取进程 `dumpsys activity oom` / 使用统计以展示内存大户排行。不授予也能运行；若 Shizuku 已授权，`DUMP` 未授予时会自动走 Shizuku shell 读取。
- `BLUETOOTH` / `BLUETOOTH_ADMIN` / `BLUETOOTH_CONNECT`（按需）：只在点击「连接音箱」「蓝牙设备选择」「自动回连开关」时检查并申请 `BLUETOOTH_CONNECT`（Android 12+）；开屏不弹权限框，拒绝授权只影响音箱回连功能，不影响内存守护。音箱目标 MAC 只保存在电视本机私有 `SharedPreferences` 中，不写死在源码里。
- `RECEIVE_BOOT_COMPLETED`：用于开机或覆盖安装后拉起本机 `GuardService` 前台巡检服务，不读取也不广播任何数据。
- `FOREGROUND_SERVICE`：保持守护进程不被系统当作普通缓存回收，通知渠道为最低重要性（`IMPORTANCE_MIN`）静音通知。

## 3. 本机存储的数据

以下数据仅保存在电视应用私有目录 `/data/data/com.kmdgc.c2guard/` 中（卸载 App 即清除）：
- `shared_prefs/`：阈值、性能档位、冷却时间、白名单、蓝牙音箱 MAC、壁纸选择与自定义卡片布局。
- `files/custom_wps/`：你通过局域网或壁纸中心添加的自定义壁纸 JPEG。
- 运行报告（设置中心 → 安全与诊断）：仅在你点击生成时保存在内存中并显示在电视屏幕上，包含设备型号、阈值与最近巡检日志，**不会自动上传或写公网**。如果你主动提 Issue 附报告，建议先扫一眼设备名等字段。

## 4. 开源仓库与发布隐私规范

本仓库遵循以下分发边界：
- 不含任何签名私钥（`*.jks`、`*.keystore`、密码文件）——发布私钥由作者离线保管，`.gitignore` 已强制忽略相关文件。
- 不包含任何真机测试截图日志、内网真实 IP 固定配置、个人应用列表 dump。仓库内 4 张 `screenshots/*.jpg` 与 20 张 `assets/wallpapers/*.jpg` 均为无 EXIF 元数据的公开安全图片。
- `release/` 中的预编译 APK 仅作为 GitHub Release 附件分发，不进入源码 Git 历史。
- 包名保留 `com.kmdgc.c2guard` 仅为了老用户覆盖升级保留配置与授权，其中的字符串不代表收集任何个人标识。

## 5. 使用环境建议

- 局域网 5555 网络 ADB 本身由 Android 系统提供，非 TVGuard 开启；开启期间建议仅在可信家庭局域网使用，用完可在开发者选项关闭网络调试。
- Shizuku 的「始终允许」权限等价于把 ADB shell 能力借给对应 App，请只给 TVGuard 等你信任的 App 授权；不需要时可在 Shizuku 管理器「已授权的应用」里随时撤销。
