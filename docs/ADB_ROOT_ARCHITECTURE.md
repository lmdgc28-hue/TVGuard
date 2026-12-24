# 双路径（ADB 主 / Root 辅）架构说明

## 1. 总体原则

- **包名、签名、权限模型不变**：`com.kmdgc.c2guard`，不引入第三方依赖，不新建 Gradle 工程，不申请 `SYSTEM_ALERT_WINDOW`、`SCHEDULE_EXACT_ALARM` 等新权限。
- **ADB 为主、Root 为辅**：ADB 复用现有 Shizuku UID 2000（或授权后的 shell 身份）常驻 `/system/bin/sh` 管道（`ShizukuBridge`），业务层通过 `CommandExecutor.execute(CommandRequest)` 调用，不感知底层是 `adb_shizuku_shell` 还是 `root_su`。
- **Root 默认关闭且绝不越权**：
  - `FeatureFlags.ROOT_ENABLED` 默认 `false`。
  - Root 总开关关闭时，`RootBackend.probe()` 直接返回 `disabledCaps()`（只做 `File.isFile` 文件存在性判断），**绝不启动、探测或执行 `su`**，`RootBackend.execute()` 直接拒绝。
  - 只有用户显式二次确认开启 Root 总开关，且 `ROOT_FALLBACK`（回退子开关）也开启时，选择器 `BackendSelector` 才允许在 ADB 通道失败或能力缺口时回退到 Root。
  - **L2 降级策略拦截绝不回退 Root**：L2 下禁止 Stage B `force-stop`、`pm disable-user`、`pm trim-caches` 和配置写入（Private DNS / AFR / AppOps 修改）。这类拦截由 `BackendSelector` 与 `AdbBackend` 返回 `ErrorClass.SAFETY_GATE`，不在 Root 回退白名单（`TIMEOUT` / `CHANNEL_UNAVAILABLE` / `CAPABILITY_MISSING` / `COMMAND_MISSING` / `PERMISSION_DENIED` / `READ_ONLY`）内，杜绝“ADB 被策略拦截后借 Root 绕过”。
  - **关闭 Root 立即生效并取消进行中任务**：
    - 关闭动作写入跨进程一致存储 `runtime_flags.properties`（`KeyValueFile`），并投递 `sync_backend` 给主进程 `ShieldEngine`。
    - `BackendSelector.setRootEnabled(false)` 触发 `root.cancelActive()`（递增 epoch + 销毁进行中的 `Process`），清除回退状态。
    - 若关闭的是 ADB 通道或进入只读，也会取消对应活动句柄。
  - **回退 UI 可见、可解释、可关闭**：每次回退记录 `fallbackBanner`（原因 + 后端），诊断面板「双路径」页显示提示横幅并提供“清除回退提示横幅”和 Root 总开关。

## 2. ADB 能力矩阵与 L1 / L2 / L3 状态机

`BackendStateMachine` 纯 Java 实现，便于桌面 JVM 做确定性故障注入测试：

| 状态 | 进入条件 | 允许操作 | 恢复条件 |
| --- | --- | --- | --- |
| **L1_FULL** | 首次健康探测通过（binder 就绪、Shizuku 已授权、`id -u` 为 2000/0、`am/pm/dumpsys` 可用） | 全部白名单操作（仍受只读开关、应用护栏与确认约束） | 一次真实 shell 超时或 IO 错误 → L2 |
| **L2_DEGRADED** | L1 超时/IO 错误；或部分 shell 二进制缺失 | 只读探测（dumpsys、package 查询、ping、logcat、settings get、appops get、thermal）与 `am kill`（Stage A） | 连续 2 次成功命令或连续 2 次健康探测 → L1；再次真实超时（连续失败累计 ≥2 且处于 L2）→ L3 |
| **L3_READ_ONLY** | binder 不可用、权限撤销、断链、L2 连续第二次超时；或内存模拟断链 | 本地只读状态展示与清理报告/快照查询；修改类命令在本地被拒绝（`READ_ONLY`） | 显式“清除模拟并重连探测”：连续 2 次健康探测确认后恢复 L1（单次探测不会自动抹掉 L3/L2） |

- **真实超时 vs 内存模拟**：诊断面板「模拟真实超时进 L2」在主进程真实执行白名单 `sleep 6`、超时设 `900ms`，由看门狗销毁远端进程并触发真实状态机迁移到 L2；「模拟断链 L3」仅在内存标记模拟窗口（60s），不关闭 Wi-Fi、不杀 Shizuku 服务，可一键清除并显式重连探测。
- **命令白名单与防注入**：`CommandPolicy` 只生成固定 `argv`（如 `pm disable-user --user 0 <pkg>`），每个 token 必须通过 `TOKEN_RE=[A-Za-z0-9_./:=+-]+` 且以 `-` 开头的 token 必须在 `FLAGS` 白名单内；shell 元字符、`;`、`&&`、`|`、`$()`、反引号、引号、空格、换行一律拒绝。Root 侧使用 `ProcessBuilder([su, "-c", safeLine])`，不经外层 sh 解释拼接字符串。

## 3. 跨进程一致性（`:ui` 与主进程）

- `MainActivity` 运行在 `:ui` 进程，Shizuku Provider 为 `multiprocess="false"`，因此 **Shizuku 常驻 shell 绑定在主进程**。
- 面板中的后端动作统一通过 `UiBridgeService`（`StateRepository.sendCommand`）投递给主进程 `ShieldEngine` 引擎线程执行；`ShieldEngine` 将结果原子写入 `files/diagnostics/ui/*.json`（先写临时文件再 rename），`:ui` 面板在工作线程轮询新 `ts` 并回主线程更新 UI。
- 开关状态使用 `KeyValueFile`（`files/diagnostics/runtime_flags.properties` + `.lock` 文件锁 + 临时文件原子替换）作为跨进程真值源，规避 Android `SharedPreferences` 跨进程内存缓存陈旧问题。
- `CommandAudit`、`CleanReportStore`、`SnapshotStore`、`WatchdogStore` 均使用 `CrossProcessLock`（进程内 monitor + `FileChannel.lock()`）保护读-改-写，防止多进程覆盖。
- `DiagnosticExporter` 不在 `:ui` 探测 `su` 或创建临时 shell 后端：导出前由主进程准备 `backend_capabilities.json`、`logcat.txt`、`system_log_summary.json` 等快照文件，`:ui` 只读取最近 3 分钟内的主进程产物。

## 4. 快照、安全门与紧急恢复

- **去臃肿安全门 `SafetyGate`**：强制保护 TVGuard 自身、Shizuku、当前默认 Launcher（并保证至少一个可用 HOME）、当前输入法、系统/框架 `android.*`、`com.android.*`、Wi-Fi/网络栈/连接服务、HAL/vendor、权限控制器/安装器、投屏接收器（AirPlay/Cast/乐播等）以及用户自定义禁止清单和白名单 `PROTECT_EXTRA`。网络不可用时拒绝一切停用。
- **先快照后执行**：`pm disable-user`、AppOps 后台限制、Private DNS 修改前先把原值写入 `state_snapshots.tsv`（`restorable()` 可查）。
- **失败回滚与快照保留**：停用失败或后置安全门失败自动执行 `pm enable` 回滚；只有回滚成功才关闭快照。若立即回滚也失败，快照保持 `restorable` 供用户在面板单项重试或一键全部恢复。
- **恢复命令受限通道**：`executeRecovery` 只豁免 `ENABLE_PACKAGE` / `APPOPS_SET` / `SET_PRIVATE_DNS` / `SET_AFR_MODE` 四种恢复操作绕过只读选择器，其余命令仍按普通只读规则拒绝；L2 等级策略在恢复通道中依然生效。
- **紧急恢复 `emergencyRecovery()` 顺序**：
  1. 写入只读与 `auto_paused_override` 覆盖标记，持久化 `paused=true`、`AUTO_CACHE_CLEAN=false`；
  2. 关闭定时维护与待机维护开关并取消闹钟（不申请精确闹钟权限）；
  3. 关闭 Root 总开关并取消 ADB / Root 进行中操作；
  4. 通过 `executeRecovery` 恢复所有可恢复快照；
  5. 最后正式开启只读模式并记录看门狗/恢复事件日志。
- **退出只读**：二次确认后清除只读与 `auto_paused_override`、`paused` 标记；`AUTO_CACHE_CLEAN` 保持关闭，避免退出只读后未经用户决定自动强停。
