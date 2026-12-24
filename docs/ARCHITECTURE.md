# 架构说明（供二次开发参考）

## 1. 双进程结构：为什么要把 UI 拆到 `:ui`？

Android 应用的 HWUI / Skia / GPU 驱动原生内存（EGL 上下文、渲染缓冲、字体光栅缓存）一旦初始化过，即使销毁 Activity 也往往留在 `RenderThread` 与 native 堆中，加上进程有前台服务不会被系统判定为后台缓存而收到 `TRIM_MEMORY_UI_HIDDEN`，最终表现为「界面关了，进程还背着上百 MiB PSS」。

TVGuard 的方案：
- `MainActivity` 在 `AndroidManifest.xml` 中声明 `android:process=":ui"`，`android:launchMode="singleTask"`；
- 当界面完全不可见时（`onStop()` 且 `!isFinishing()`，例如用户按 HOME 或切去视频/屏保）调用 `finish()`；
- `onDestroy()` 中先释放 `StateRepository`、`DashboardView` 与静态缩略图缓存（注意 `Bitmap.recycle()` 立即释放 native 像素，不能只 `clear()` Map），调用 `super.onDestroy()` 后执行 `Process.killProcess(Process.myPid())` 退出 `:ui` 进程，让 OS 一次性回收全部原生堆、Skia 和驱动缓存；
- **蓝牙权限弹窗例外（v6.2）**：系统蓝牙权限弹窗会导致 `onStop()`，若此时照常销毁会杀掉 `:ui` 并丢失授权回调。因此 `MainActivity` 只在用户主动点击音箱相关按钮时才申请 `BLUETOOTH_CONNECT`（开屏不申请），并用 `pendingBtCommand` 标记挂起操作；等待权限结果期间 `onStop()`/`onDestroy()` 不主动结束进程，回调到达后继续原命令或给出拒绝提示。

守护引擎、Shizuku 通信和 `GuardService` 都在默认主进程 `com.kmdgc.c2guard` 中。实测退到后台后 `:ui` 进程消失，主进程 PSS 约 9–14 MiB。

## 1.1 守护服务自愈与“假存活”防线（v6.2）

早期版本在 `adb install -r` 覆盖安装时，AMS 广播拉起与 `ShizukuProvider` 绑定可能撞车（`Timeout waiting for provider`），最终只恢复出一个仅含 Provider 的空缓存进程（`cch-empty`），没有 `GuardService`、也没有周期巡检，但界面胶囊仍可能因 IPC 或缓存状态误判。

v6.2 多层加固：
- `BootReceiver` 同时监听 `BOOT_COMPLETED`、`QUICKBOOT_POWERON` 与 `MY_PACKAGE_REPLACED`；
- `GuardApplication.onCreate()` 在非 `:ui` 主进程启动后按 0.8s / 8s / 30s 三次自检 `GuardService.isServiceRunning()`，未运行则重新 `start()`；
- `GuardService` 只有 `startForeground()` 成功才置位运行标志，失败立即 `stopSelf()` 不留半死状态；
- `StateRepository` / `buildKv` 上报真实 `bg_active` 字段，`ScreenModel` 在 `bg_active != 1` 时把状态胶囊直接显示为「后台守护未运行」，运行报告同样写明守护服务存活状态与上次后台完整巡检时间。

守护引擎、Shizuku 通信和 `GuardService` 都在默认主进程 `com.kmdgc.c2guard` 中。实测退到后台后 `:ui` 进程消失，主进程 PSS 约 9–14 MiB。

## 2. 跨进程通信（无 AIDL 编译步骤）

由于构建脚本不运行 AIDL 编译器，跨进程采用 Android 框架自带的 `Messenger` + `Bundle`：

```
:ui 进程 (MainActivity)
  └─ StateRepository ── Messenger(bind UiBridgeService) ──► UiBridgeService (默认主进程)
                                                          │  EngineListener
                                                          ▼
                                                   ShieldEngine (h 线程串行)
```
- `UiBridgeService` 消息类型：
  - `MSG_ATTACH`（附带 `replyTo` 客户端 Messenger）/ `MSG_DETACH`：绑定与解绑引擎监听器；
  - `MSG_CMD`（`reqId` + `cmd`）与 `MSG_CFG`（`reqId` + `key` + `value`）：命令与参数修改；
  - 服务端回推 `EVT_STATE`（`GuardState` 实现 `Serializable`，内含 `kv` 与 `history`）、`EVT_FEEDBACK`、`EVT_PARAM`、`EVT_REPORT`。
- 关键细节：
  - `ShizukuProvider` 声明了 `android:multiprocess="false"` 且未指定 `android:process`，因此只在默认主进程实例化；`:ui` 进程不会持有第二份 Shizuku binder。
  - `reload` 命令或重连时重新 `attachUi`，引擎会推送一次完整快照并回放 20 秒内的最近反馈提示，界面不会白屏等待下一轮巡检。
  - `UiBridgeService` 对客户端 Binder 注册 `linkToDeath`（v6.2）：即使 `:ui` 被 `killProcess` 直接结束，主进程也能立即感知并清理回调监听，而不只靠 `onUnbind`。
  - `StateRepository` 对绑定尚未完成时发出的命令/配置放入最多 16 条的有界队列，`onServiceConnected` 完成 `MSG_ATTACH` 后统一补发；离开页面 `stop()` 清空队列，避免退出后过时清理命令延时执行。

## 3. Shizuku 调用与常驻 shell 管道

`ShizukuBridge.java`（v6.2 重写管道并发与看门狗）：
- 通过 `ShizukuProvider`（Manifest 权限 `android.permission.INTERACT_ACROSS_USERS_FULL`）接收 Shizuku 服务端 binder；同时声明 meta-data `moe.shizuku.client.V3_SUPPORT=true`。
- 通过 `IShizukuService.newProcess(["/system/bin/sh"], null, null)` 打开常驻 `/system/bin/sh`：
  - `IRemoteProcess.getInputStream()` / `getOutputStream()` 包装成 `ParcelFileDescriptor.AutoCloseInputStream/OutputStream`；
  - 单独守护线程持续排空 `getErrorStream()`，防止 stderr 管道缓冲写满导致死锁；
  - **锁分离**：`execLock` 仅串行化“一批命令的执行”与“会话新建”，阻塞 `readLine()` 时不持有锁；`doneLock` 只保护“收尾完成标志 + 看门狗关闭动作”的毫秒级临界区，杜绝旧实现“阻塞读持有锁导致看门狗拿不到锁、永远无法超时”的死锁；
  - **立即销毁远端进程**：看门狗触发或会话关闭时，先 `irp.destroy()` 再关闭流，远端 shell 一死亡，阻塞在 `readLine()` 上的读取端立刻收到 EOF 退出；
  - **逐条退出码协议（`ShellBatch`）**：`execBatch(commands, timeoutMs)` 在每条命令后输出 `echo <prefix>R<i>_$?`、末尾输出 `echo <prefix>END`，一轮交互返回 `int[] codes` 并过滤协议行，不再用末尾一个 `$?` 掩盖中间命令失败；`exec()` 兼容接口复用同一 `execBatch`；
  - 会话在 `__SZREADY__` 握手阻塞读之前就发布到 `volatile session`，握手阶段超时同样能被看门狗终止；超时后下一次调用立即新建 shell 会话；
  - 服务端被杀/重启时通过 `OnBinderDeadListener` / `OnBinderReceivedListenerSticky` 回调自动感知与重连，授权保存在 Shizuku 管理器中，无需重新弹窗。

内置自检（设置中心 → 回收策略 → `Shizuku 管道与超时自检`）依次验证：`id -u` 返回 `2000`；`execBatch` 跑 `echo SZ_OK_A`、`sh -c 'exit 7'`、`echo SZ_OK_B` 期望退出码恰为 `[0, 7, 0]` 且标准输出完整；以 600ms 超时跑 `sleep 3` 期望在 2.5s 内返回 `TIMEOUT`；随后立即 `id -u` 验证自动重连恢复。

## 4. 两段清理与保护顺序

`ShieldEngine.runRealCleanup()` 执行顺序（v6.2 加入新鲜度门禁）：
1. 先 `collect()` 拉取最新 `/proc/meminfo`、`dumpsys activity activities`、`dumpsys media_session`、`dumpsys activity oom`；`scanProcesses` 解析失败/权限拒绝/结果为空时调用 `markProcessSnapshotInvalid()` 清空旧列表并置 `procSnapshotFresh=false`（不再保留过期进程表冒充现状）。前置快照不新鲜直接中止本次清理，绝不按旧数据盲杀；
2. 候选包筛选：`adj >= 200` 且通过 `cleanTargetAllowed()` 的包按 PSS 汇总降序，取前 `maxTargetsFor(effTier)` 个（单包 PSS ≥ 12 MiB）；
3. **Stage A**：用 `ShellBatch` 批量下发 `am kill <pkg>` 一次性执行（逐条记录退出码），等待 1s 后重新采集；
4. **Stage B**（`SHZ_FORCE_STOP` 开启时）：再次检查进程快照新鲜度，基于 Stage A 后的最新列表，对仍超过 `fsThresholdMb` 且 `200 <= minAdj < 9999` 且**再次**通过 `cleanTargetAllowed()` 的包，用 `pkgUidForClean()` 解析真实 UID（多用户 `uXaY` → `X*100000+10000+Y`）执行 `am force-stop`，最多 `maxForceStopFor(effTier)` 个，仅把退出码为 0 的包计入强停成功列表，等待 1.3s 后重扫；
5. 统计：对比前后 PID 集合计算 `killedProcs`，对比目标包存活情况计算 `gonePkgs` 与 PSS 差值 `freedPssMb`，并记录整机 `MemAvailable` 前后差值；若复核时进程快照受限失效，如实反馈「结果复核读取受限」，不虚报释放量。

`cleanTargetAllowed()` 的保护清单：
- `isPkgProtected`：当前 `topApp`、自身包名、Shizuku 包名、当前系统屏保包（`screensaver_components` 解析）、`uid < 10000`、`HARD_PROTECT_PREFIX`（`com.android.`、`com.google.android.gms`、`com.nvidia.`、Amlogic/MediaTek/Realtek/MStar 等中间件前缀）、用户 `PROTECT_EXTRA` 白名单；
- 额外排除 `activeSessionPkgs`（媒体会话活跃/暂停包）、`isCastPkg`（投屏接收包）、输入法、包安装器、权限弹窗包。

## 5. 为什么包名仍是 `com.kmdgc.c2guard`？

项目从早期单机专版演进为通用开源版时保留了原包名，以便老用户覆盖升级不丢失配置与白名单。若你要 fork 后作为自己的独立应用发布到应用商店，建议全局重命名包名并同步修改：
- `AndroidManifest.xml` 的 `package` 与 `ShizukuProvider` 的 `android:authorities`（改为 `${你的新包名}.shizuku`）；
- `ShieldEngine.SELF_PKG`、`src/com/kmdgc/c2guard` 目录路径与 `package` 声明、`build.sh` 中 `SOURCES` 的 glob 路径；
- 注意重命名包名等于一个新 App，老用户无法覆盖安装，且 Shizuku 授权需要重新申请。
