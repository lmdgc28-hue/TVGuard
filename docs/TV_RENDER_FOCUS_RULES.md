# TV 渲染与遥控器焦点规则

## 1. Design Tokens（`DesignTokens.java`）

- 颜色语义：背景 `BACKGROUND`、卡片 `CARD`、正文 `TEXT`、次要说明 `MUTED`、强调描边 `ACCENT`、成功 `OK`、警告 `WARN`、危险 `DANGER`，不在业务代码里散落硬编码焦点色。
- 缩放与动效常量：`FOCUS_SCALE = 1.05f`（落在 1.04~1.06 区间）、`PRESS_SCALE = 0.98f`、`MOTION_MAX_FUNCTIONAL_MS = 150`。
- 尺寸：`MIN_TOUCH_DP = 46`、`FOCUS_RING_DP = 2`、`HALO_RING_DP = 5`，圆角统一 `CARD_RADIUS` / `PILL_RADIUS`。

## 2. 三层焦点反馈

1. **聚焦层**：`Button` 聚焦时缩放至 `1.05`，背景为双层 `LayerDrawable`：外层半透明青色辉光晕圈 + 内层深色填充配 2dp `ACCENT` 描边。使用普通 `View` 背景绘制，**不启用 `LAYER_TYPE_SOFTWARE` 离屏层**、不创建离屏 Bitmap。若「焦点柔和辉光」开关关闭，退化为单层 2dp 描边。
2. **按下层**：触摸 `ACTION_DOWN` 或遥控器方向键中心键 / Enter `ACTION_DOWN` 缩放至 `0.98`；抬起恢复 `1.05`（仍聚焦）或 `1.0`。
3. **过渡时长**：统一由 `RenderPolicy.durationMs(reducedOrPerfLow, decorative)` 计算：
   - 省电 / 低档 / 低动态模式：装饰动画完全关闭（时长 `0ms`），功能性反馈过渡缩短为 `80ms`；
   - 普通模式：功能过渡 `110ms`、装饰过渡 `140ms`，**始终不超过 150ms**。

## 3. 焦点出屏滚动跟随

- `FocusFollowScrollView` 设置 `smoothScrollingEnabled = false`，并重写 `requestChildFocus` / `requestChildRectangleOnScreen`：
  - 遥控器移动焦点时立即（0ms）将聚焦控件连同上下半行余量滚入可视区域，不会出现默认 `smoothScrollTo` 200~250ms 的迟滞；
  - `onFocusChange` 同时通过 `post` 触发 `requestChildRectangleOnScreen` 二次确认，避免缩放到 `1.05` 后边缘被裁切。
- 异步刷新结果只更新状态 `TextView` 文本或局部列表容器，**不销毁当前获得焦点的按钮**（双路径页 Root/回退/只读按钮原地更新文案）。

## 4. 列表与 `onDraw` 规则

- **列表只绑定可视项并回收 `convertView`**：
  - 使用 `BaseAdapter.getView(position, convertView, parent)` 复用传入的 `TextView`；
  - 所有嵌入在 `ScrollView` 内的 `ListView` 都给出**固定高度**（如 `320dp` / `300dp`），绝不用 `wrap_content`——否则 `ScrollView` 会迫使 `ListView` 展开成全部条目，导致一次性创建/绑定全部 item、彻底失去回收；
  - 单行点击弹详情 `AlertDialog`，避免在行内嵌套多个按钮造成遥控器焦点迷航。
- **高危操作二次确认默认焦点在取消**：所有 `AlertDialog` 通过 `setOnShowListener` 将焦点请求到 `BUTTON_NEGATIVE`，防止遥控器连按误确认 Root、去臃肿、Stage C 或紧急恢复。

## 5. `onDraw` 零分配与空数据占位

- `Sparkline` 预分配并复用 `Paint paint`、`Paint placeholderPaint`、`Path path` 和构造时传入的 `String placeholder`（来自字符串资源 `R.string.diag_sparkline_empty`）。
- `onDraw` 内只执行数值比较、`path.reset()`、`moveTo/lineTo`、`drawPath`、`drawCircle` 与 `drawText(placeholder, ...)`，**没有任何 `new` 对象、`String.format` 或临时集合分配**（已通过 Lint `DrawAllocation` 检查）。
- 无有效样本时直接绘制占位文字，而不是留空白画布；设备不提供的指标文字显示“暂无数据”。

## 6. 极简 HUD 约束

- 默认关闭（`ff_minimal_hud=false`）。
- 仅作为应用内 `MainActivity` 非焦点 `FrameLayout` 浮层存在，不申请悬浮窗权限；`focusable=false`、`clickable=false`、`importantForAccessibility=NO`，绝不拦截遥控器按键。
- 内存与上次清理信息在工作线程读取；ADB 等级读取主进程写入的 `ui/status.json` 快照，不在 `:ui` 另起 Shizuku 管道。
