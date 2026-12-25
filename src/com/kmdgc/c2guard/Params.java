package com.kmdgc.c2guard;

/**
 * TV 流畅守护参数注册表（数据驱动设置中心）：6 个一级分类，兼容 1G / 2–3G / 4G+ 内存与低中强芯片。
 * type: 0 数值(进三级滑块编辑器), 1 开关(列表内直接切换), 2 枚举选择(进三级选项页), 3 动作/子页面, 4 只读说明。
 */
final class Params {
    static final int T_INT = 0, T_BOOL = 1, T_CHOICE = 2, T_ACTION = 3, T_INFO = 4, T_FSIZE = 5, T_FCOLOR = 6;

    static final class Spec {
        final String key;
        final String stateKey;
        final String title, sub, longDesc, unit;
        final int type, defInt, min, max, step, coarse, scale;
        final boolean appPref;
        final String[] choices, choiceLabels, choiceDescs;

        Spec(String key, String stateKey, String title, String sub, String longDesc, String unit,
             int type, int defInt, int min, int max, int step, int coarse, int scale,
             boolean appPref, String[] choices, String[] choiceLabels, String[] choiceDescs) {
            this.key = key; this.stateKey = stateKey; this.title = title; this.sub = sub; this.longDesc = longDesc;
            this.unit = unit; this.type = type; this.defInt = defInt; this.min = min; this.max = max;
            this.step = step; this.coarse = coarse; this.scale = scale; this.appPref = appPref;
            this.choices = choices; this.choiceLabels = choiceLabels; this.choiceDescs = choiceDescs;
        }
    }

    private static Spec num(String k, String sk, String title, String sub, String desc, String unit,
                            int def, int min, int max, int step, int coarse, int scale) {
        return new Spec(k, sk, title, sub, desc, unit, T_INT, def, min, max, step, coarse, scale, false, null, null, null);
    }
    private static Spec appNum(String k, String title, String sub, String desc, String unit,
                               int def, int min, int max, int step, int coarse) {
        return new Spec(k, null, title, sub, desc, unit, T_INT, def, min, max, step, coarse, 1, true, null, null, null);
    }
    private static Spec dbool(String k, String sk, String title, String sub, String desc, int def) {
        return new Spec(k, sk, title, sub, desc, "", T_BOOL, def, 0, 1, 1, 1, 1, false, null, null, null);
    }
    private static Spec abool(String k, String title, String sub, String desc, boolean def) {
        return new Spec(k, null, title, sub, desc, "", T_BOOL, def ? 1 : 0, 0, 1, 1, 1, 1, true, null, null, null);
    }
    private static Spec choice(String k, String sk, String title, String sub, String desc, boolean app,
                               String[] vals, String[] labels, String[] cdescs) {
        return new Spec(k, sk, title, sub, desc, "", T_CHOICE, 0, 0, vals.length - 1, 1, 1, 1, app, vals, labels, cdescs);
    }
    private static Spec act(String k, String title, String sub) {
        return new Spec(k, null, title, sub, "", "", T_ACTION, 0, 0, 0, 1, 1, 1, false, null, null, null);
    }
    private static Spec fsize(String k, String title, String sub, String desc) {
        return new Spec(k, null, title, sub, desc, "", T_FSIZE, 0, -4, 8, 1, 2, 1, true, null, null, null);
    }
    private static Spec fcolor(String k, String title, String sub, String desc) {
        return new Spec(k, null, title, sub, desc, "", T_FCOLOR, 0, 0, 0, 1, 1, 1, true, null, null, null);
    }
    private static Spec info(String k, String title, String sub, String rightText) {
        return new Spec(k, null, title, sub, "", rightText, T_INFO, 0, 0, 0, 1, 1, 1, false, null, null, null);
    }

    static final String[] CAT_NAMES = {"内存阈值", "回收策略", "性能分档", "蓝牙音箱", "外观主题", "安全与诊断", "字体颜色"};
    static final String[] CAT_DESC = {
            "按机型内存与交换压力触发的门槛线（切换性能档位会自动填入推荐值）",
            "Shizuku 真实回收、体验免打扰模式与冷却护栏",
            "按内存大小与芯片算力自动分低 / 中 / 强档，联动巡检与动画开销",
            "可选功能：让已配对蓝牙音箱在播放时自动回连（默认关闭）",
            "iOS 18 / iOS 27 视觉风格、玻璃调节与主页卡片",
            "保护白名单、权限自检与运行诊断报告",
            "按主页、二级菜单、三级菜单调整中/英文字号（滑条实时预览）、调色盘颜色与字体样式"
    };
    static final int[] CAT_GLYPH = {Icons.GAUGE, Icons.SHIELD, Icons.SPEED, Icons.BT, Icons.PALETTE, Icons.LOCK, Icons.SLIDERS};

    static final Spec[][] ITEMS = buildItems();

    private static Spec[][] buildItems() {
        Spec[][] raw = {
        {
            act("settings_search", "", ""),
            num("MEM_TH", "memth", "承压提醒线（可用内存）", "可用内存低于此线主页状态胶囊变为「内存承压」",
                    "可用内存低于该线说明系统内存开始吃紧。1G 档默认 220 MiB、中档默认 450 MiB、强档默认 700 MiB（按物理内存比例推荐）。\n主页状态胶囊会实时变橙色提示「内存承压」，连续两轮且满足最小收益门限时才动作。\n调高：更早提醒；调低：更少提醒，必须始终大于紧急线。", "MiB",
                    450, 128, 2048, 16, 64, 1024),
            num("EMERG_TH", "emergth", "紧急可用内存线", "跌破此线视为告急，免两轮确认直接动作",
                    "可用内存跌破紧急线说明系统接近 LMK 低内存杀进程边缘。\n会跳过两轮等待直接动作，但仍遵守冷却时间与观影/投屏免打扰模式。\n必须小于承压提醒线。", "MiB",
                    240, 64, 1024, 16, 32, 1024),
            num("SWAP_TH", "swapth", "ZRAM 交换警戒线", "交换占满且可用内存同步偏低才触发（0% 关闭）",
                    "有 ZRAM 交换分区的机型：当交换已用占比达到此百分比，且可用内存低于承压线的 1.5 倍时，才判定为内存承压。\n这样可避免「内存还很充足但 ZRAM 塞满冷页」造成的误报和无效清理。\n无交换分区的电视自动忽略此项；设为 0% 也可手动关闭。", "%",
                    88, 0, 95, 1, 5, 1),
            num("MIN_GAIN_MB", "min_gain_mb", "最小回收收益门限", "非保护缓存合计达到此量才值得动手清理",
                    "避免后台已经很干净时越清越卡、导致下次打开应用重新加载。\n只有当非保护缓存进程 PSS 合计达到该值时，才触发自动清理或提醒。", "MiB",
                    72, 16, 400, 8, 24, 1),
            info("info_safe_guard", "播放与投屏免打扰护栏", "当前前台 / 系统核心 / 当前屏保 / 输入法 / 白名单永不清理", "始终开启")
        },
        {
            info("info_shizuku", "Shizuku 增强通道", "授权后可自动或一键真实结束非保护后台进程", "未运行"),
            act("shz_auth", "申请 / 检测 Shizuku 授权", "Shizuku 运行中时点此弹出授权框；未运行会提示用 ADB 拉起"),
            act("shz_selftest", "Shizuku 管道与超时自检", "只读自检 UID、逐条退出码与超时重连，不杀应用不改设置"),
            dbool("AUTO_CACHE_CLEAN", "auto_cache", "自动清理后台（无 Shizuku 时仅提醒）", "满足阈值与冷却时自动回收非保护后台",
                    "已授予 Shizuku 时：满足承压确认条件后，自动执行 am kill 回收非保护后台，并对顽固大占存应用执行 force-stop。\n未授予 Shizuku 时：因 Android TV 固件禁止普通 App 跨应用杀后台，仅记录承压提醒并在主页提示你去清后台，绝不假清。\n关闭后只保留实时指标监控与手动清理按钮。", 1),
            dbool("SHZ_FORCE_STOP", "shz_fs", "顽固后台强制停止", "允许对 am kill 后仍占大内存的应用执行 force-stop",
                    "部分播放器退到后台后仍挂起视频解码缓冲（可达数百 MiB），普通 am kill 杀不掉。\n开启此项后：对经过 am kill 仍占用超过门限的非保护后台大户执行 am force-stop 彻底释放。\n当前前台、当前屏保、活跃/暂停媒体会话、投屏包、输入法与白名单永远排除在外。", 1),
            act("shz_clean_now", "立即深度清理一次", "立即通过 Shizuku 执行一次非保护后台清理（需 Shizuku 授权）"),
            choice("EXP_MODE", "exp_mode", "体验免打扰模式", "决定在观影、投屏期间允许多大力度自动动作",
                    "体验优先（默认）：正在播放媒体或投屏时不自动清理，零打扰（当前屏保前台不弹窗清理后台也不打断屏保，且屏保自身受保护）。\n均衡流畅：观影/投屏中平时不动，仅可用内存跌破紧急线时自动清理一次非保护后台。\n积极流畅：播放中也允许自动清理非保护后台（仍绝不碰当前前台、屏保、媒体会话、白名单与系统核心）。",
                    false, new String[]{"protect", "balanced", "active"},
                    new String[]{"体验优先（推荐）", "均衡流畅", "积极流畅"},
                    new String[]{"体验优先：观影 / 投屏播放中不自动清理；屏保时静默清后台",
                            "均衡流畅：平时保护，跌到紧急内存线时才自动清非保护后台",
                            "积极流畅：播放中也清非保护后台，但绝不碰前台、屏保、媒体会话与白名单"}),
            num("COOLDOWN", "cooldown", "自动动作冷却时间", "两次自动清理/提醒之间的最短间隔",
                    "防止内存波动导致频繁清理后台。\n冷却期内即使触发条件满足也不会重复动作，保证系统与应用切换安静稳定。", "秒",
                    180, 30, 900, 15, 60, 1),
            info("info_zram_note", "当前交换分区压力", "实时 ZRAM 交换已用占比（无交换分区显示未启用）", "0%")
        },
        {
            info("info_hw_detect", "本机硬件自动档位", "综合档位取内存档与芯片算力档中较低者（不受手动指定影响）", "自动"),
            choice("HW_TIER", "hw_tier", "性能档位", "自动按内存与芯片定档，也可手动指定低 / 中 / 强",
                    "自动识别（默认）：读取物理内存大小（约 1G / 2–3G / 4G+）与芯片型号、CPU 架构与最高主频分低、中、强三档，取两者较低者。\n选择任一档位并保存时，会自动写入该档推荐的承压线、紧急线、交换线、最小收益、冷却时间、巡检间隔和清理批量上限；之后仍可单独微调滑块。\n低档（1G 内存级 / 低频四小核）：更重保护内存，减少后台巡检开销与清理冲击。\n中档（2–3G 内存级 / A55、A53 高频或 Tegra X1）：均衡日常流畅。\n强档（4G+ 内存级 / 含 A73、A76 等多核芯片）：更灵敏监控与更大吞吐清理。",
                    false, new String[]{"auto", "low", "mid", "high"},
                    new String[]{"自动识别（推荐）", "低档（1G 级 / 弱芯片）", "中档（2–3G 级 / 中芯片）", "强档（4G+ 级 / 强芯片）"},
                    new String[]{"按本机物理内存与 SoC 芯片自动匹配低/中/强档",
                            "适合 1G~1.5G 内存电视或低频 A53/A7 芯片盒子",
                            "适合 2G~3G 内存电视或主流中端电视芯片",
                            "适合 4G 及以上内存、A73/A76 级或更强芯片"}),
            info("info_tier_detail", "当前档位联动参数", "当前生效的可用内存线、巡检间隔与单次清理上限", ""),
            choice("PERF_MODE", "perf_mode", "面板与巡检模式", "联动后台巡检间隔与面板动画帧率",
                    "选择整体性能策略，切换会自动设定推荐的巡检间隔（之后仍可单独修改）。\n省电：每 120 秒巡检一次；均衡：每 60 秒；流畅灵敏：每 30 秒巡检。",
                    false, new String[]{"eco", "balanced", "turbo"},
                    new String[]{"省电", "均衡", "流畅灵敏"},
                    new String[]{"省电：巡检间隔自动 120 秒，面板低帧省电",
                            "均衡：巡检间隔自动 60 秒",
                            "流畅灵敏：巡检间隔自动 30 秒，状态反馈更快"}),
            num("INTERVAL", "interval", "后台巡检间隔", "后台定时采集完整指标与评估承压的周期",
                    "数值越小发现内存吃紧越快，但每次完整采集需执行几次轻量 dumpsys（合计约百毫秒 CPU）。\n已优化：界面内 5 秒级轻刷新只读 /proc/meminfo 与 /proc/stat，不执行 dumpsys，几乎零开销。",
                    "秒", 60, 30, 300, 10, 30, 1),
            choice("frame_pref", null, "面板帧率上限偏好", "单独微调面板帧率上限（默认跟随性能模式）",
                    "跟随性能模式：省电走低帧、均衡走标准、流畅灵敏走高帧。",
                    true, new String[]{"auto", "eco", "smooth"},
                    new String[]{"跟随性能模式", "省电低帧", "高帧率优先"},
                    new String[]{"跟随当前性能模式自动匹配面板帧率",
                            "限制动画帧率以降低 GPU 占用",
                            "优先保证遥控器操作时的跟手流畅度"}),
        },
        {
            dbool("BT_AUTO", "bt_auto", "播放时自动回连音箱", "检测到正在播放且所选音箱未连接时自动连接（默认关）",
                    "开启后：音箱空闲断开没关系，一旦检测到媒体播放自动回连到下方选定的音箱。\n关闭后（默认）：只有手动按「立即连接音箱」才会连接，适合平时用电视自带喇叭或回音壁的用户。", 0),
            act("bt_pick", "目标音箱 / 音响", "按 OK 在电视已配对的蓝牙设备中循环切换"),
            num("BT_RETRY_CD", "bt_retry_cd", "回连重试间隔", "自动回连失败或尝试后的最短重试间隔",
                    "防止音箱不在范围内时频繁发起连接请求造成蓝牙频繁唤醒。\n调短：回连更执着；调长：更省电安静。", "秒",
                    120, 60, 600, 30, 60, 1),
            num("BT_MAX_FAIL", "bt_max_fail", "最大连续尝试次数", "同一轮断连周期内最多尝试几次",
                    "达到次数后暂停自动尝试，直到音箱恢复连接后自动重置计数。\n避免对不在家的音箱无限重试。", "次",
                    3, 1, 10, 1, 2, 1),
            act("bt_connect", "立即连接音箱", "手动连接所选蓝牙音箱（未配对会提示）")
        },
        {
            choice("theme_style", null, "主题风格", "iOS 风格扁平 或 iOS 风格液态玻璃",
                    "两种风格都支持浅色 / 深色 / 自动模式。\n主页 Dock「外观壁纸」可随时快捷更换。",
                    true, new String[]{"ios18", "ios27"},
                    new String[]{"iOS 18 扁平", "iOS 27 玻璃"},
                    new String[]{"iOS 18 扁平：纯平分组底色、纯色卡片、发丝细边",
                            "iOS 27 液态玻璃：彩色壁纸底、半透明磨砂玻璃卡片与折射亮边"}),
            choice("appearance_mode", null, "外观模式（浅色/深色/自动）", "浅色 / 深色 / 按时间自动切换",
                    "自动模式每天 7:00–19:00 用浅色，其余时段用深色。",
                    true, new String[]{"light", "dark", "auto"},
                    new String[]{"浅色", "深色", "自动"},
                    new String[]{"清爽浅色配色", "沉稳深色配色", "按时间自动切换"}),
            appNum("glass_density", "玻璃浓度（磨砂遮挡）", "iOS 27 玻璃卡片的磨砂浓度，越大越实、越小越透",
                    "作用于 iOS 27 玻璃卡片的不透明度与磨砂感（iOS 18 扁平不受影响）。",
                    "%", 72, 20, 95, 5, 15),
            appNum("glass_highlight", "玻璃边缘高光", "iOS 27 玻璃边缘亮边与顶部折射线强度",
                    "调节 iOS 27 玻璃边缘亮边与顶部高光线亮度。",
                    "%", 55, 0, 100, 5, 20),
            appNum("wallpaper_blur", "背景模糊度", "主页壁纸的模糊程度（0% 为清晰原图）",
                    "调节主页背景壁纸的实时模糊百分比：0% 显示官方 iOS 18/27 或自定义壁纸清晰原图，100% 为重度模糊。调整时全屏实时预览，OK 保存。与上方「玻璃浓度」（玻璃卡片磨砂遮挡）相互独立。",
                    "%", 20, 0, 100, 5, 20),
            act("glass_wallpaper", "壁纸中心", "苹果官方原生壁纸、经典柔光与自定义壁纸"),
            act("custom_cards", "自定义主页卡片", "更换主页 4 张指标卡（后台占存、交换占用、CPU/GPU 温度等）"),
            act("upload_wallpaper", "局域网扫码传壁纸", "手机扫码直连电视上传照片做壁纸，无需电脑"),
            choice("anim_level", null, "动效模式", "过渡动画与省电策略档位",
                    "精简模式瞬时完成过渡，最省电；标准模式保留平滑过渡，静止即停帧；完整模式保留全部平滑过渡。",
                    true, new String[]{"basic", "standard", "full"},
                    new String[]{"精简", "标准", "完整"},
                    new String[]{"精简：过渡瞬时完成，最省电", "标准：平滑过渡，静止即停帧", "完整：保留全部平滑过渡"}),
            choice("trend_window", null, "趋势图时间窗口", "按真实时间跨度展示最近多少分钟",
                    "趋势图按样本时间戳严格过滤最近 N 分钟，蓝线为可用内存、青线为交换占用。",
                    true, new String[]{"20", "40", "80"},
                    new String[]{"最近 20 分钟", "最近 40 分钟", "最近 80 分钟"},
                    new String[]{"聚焦最近 20 分钟变化", "展示最近 40 分钟走势", "展示最近 80 分钟长趋势"}),
            abool("app_sound", "遥控器按键音效", "方向键与确认键的系统点击反馈声",
                    "开启后遥控器操作有清脆提示音；关闭则完全静音。", true)
        },
        {
            act("diag_overview", "安全诊断面板", "体检、分级清理、能力状态与诊断导出"),
            act("emergency_recovery", "紧急恢复（只读+快照恢复）", "立即停止自动清理、进入只读并恢复最近可恢复快照，需二次确认"),
            act("exit_read_only", "退出只读并恢复监控", "手动确认退出只读模式；自动清理总开关保持关闭由你决定"),
            info("info_core_protect", "内置核心保护名单", "自身、Shizuku、系统核心、当前前台与当前屏保永不清理", "始终保护"),
            act("whitelist", "自定义保护名单", "勾选永不参与清理与大户定位的应用（默认含 Aerial、AirPlay 等）"),
            act("report", "生成并查看运行报告", "包含硬件分档、权限自检、实时指标、内存排行与引擎日志"),
            info("info_perm", "权限状态", "未授权时使用只读基础监测，或授权 Shizuku", "已授权"),
            act("restart_guard", "重载后台巡检服务", "重置并重启应用内轻量巡检循环，不重启电视"),
            act("check_update", "检查更新", "连接 GitHub 仓库 lmdgc28-hue/TVGuard 检查最新 Release 与更新说明")
        },
        fontItems()
        };
        // 高级 FeatureFlag 开关统一由诊断面板内的分组开关页管理，设置列表不再平铺重复 16 项
        return raw;
    }

    /** 生成「字体颜色」分类参数：主页(1)/二级菜单(2)/三级菜单(3)，各含中/英文滑条字号、调色盘颜色、样式与英文字体 */
    private static Spec[] fontItems() {
        String[] scopeNames = {"主页", "二级菜单", "三级菜单"};
        String[] scopeSubs = {
            "作用于主页卡片、数值与主页快捷弹窗",
            "作用于设置分类列表与壁纸中心",
            "作用于参数编辑详情页、报告/白名单页与诊断面板弹窗"
        };
        java.util.List<Spec> list = new java.util.ArrayList<>();
        for (int l = 1; l <= 3; l++) {
            String p = "fs_l" + l + "_";
            String nm = scopeNames[l - 1];
            list.add(fsize(p + "cjk_size", nm + "中文字号", nm + "中文滑条字号（实时预览条）",
                    "左右微调 ±1、上下快调 ±2（范围 -4～+8），上方样张实时预览中文大小。OK 保存写盘，返回放弃不保存。"));
            list.add(fsize(p + "lat_size", nm + "英文大小", nm + "英文与数字滑条字号（实时预览条）",
                    "左右微调 ±1、上下快调 ±2（范围 -4～+8），上方样张实时预览英文与数字大小，不影响中文。"));
            list.add(fcolor(p + "cjk_color", nm + "中文颜色", "调色盘 HSV 精调 + 16 色精选色板（实时预览）",
                    "上下切换色相、饱和度、明度与预设色板，左右调节数值。支持主题默认色与深色模式对比度保护，OK 保存。"));
            list.add(fcolor(p + "lat_color", nm + "英文颜色", "英文与数字调色盘 + 精选色板（实时预览）",
                    "为英文与数字单独调色，调色盘与 2D 色板实时联动，深色模式自动提亮过暗颜色。"));
            list.add(choice(p + "cjk_style", null, nm + "中文字体样式", "跟随字重 / 半粗 / 加粗 / 斜体",
                    "调整中文字体笔画字重或斜体倾斜样式，立即作用于该层级所有中文文字。",
                    true, FontStyle.CJK_STYLE_VALUES, FontStyle.CJK_STYLE_LABELS, null));
            list.add(choice(p + "lat_font", null, nm + "英文字体", "6 种英文字体家族风格",
                    "选择英文与数字的字体家族：粗黑体、系统黑体、等宽代码、衬线罗马、等宽衬线、窄体黑体。",
                    true, FontStyle.LATIN_FONT_VALUES, FontStyle.LATIN_FONT_LABELS, null));
            list.add(choice(p + "lat_style", null, nm + "英文样式", "常规 / 斜体 / 加粗 / 加粗斜体",
                    "调整英文字体样式（斜体、加粗或加粗斜体），与英文字体家族叠加生效。",
                    true, FontStyle.LAT_STYLE_VALUES, FontStyle.LAT_STYLE_LABELS, null));
        }
        list.add(act("font_style_reset", "恢复默认字体设置", "一键恢复主页、二级、三级的中英文字号、颜色与字体样式为默认"));
        return list.toArray(new Spec[0]);
    }

    static void localizeDiagnostics(android.content.Context context) {
        for (Spec[] category : ITEMS) for (int i = 0; i < category.length; i++) {
            String key = category[i].key;
            if ("diagnostics".equals(key)) {
                category[i] = act("diagnostics", context.getString(R.string.diag_title), context.getString(R.string.diag_subtitle));
            } else if ("diag_overview".equals(key)) {
                category[i] = act(key, "安全诊断面板", context.getString(R.string.diag_l2_overview_sub));
            } else if ("diag_paths".equals(key)) {
                category[i] = act(key, context.getString(R.string.diag_l2_paths_title), context.getString(R.string.diag_l2_paths_sub));
            } else if ("diag_quick".equals(key)) {
                category[i] = act(key, context.getString(R.string.diag_l2_quick_title), context.getString(R.string.diag_l2_quick_sub));
            } else if ("diag_debloat".equals(key)) {
                category[i] = act(key, context.getString(R.string.diag_l2_debloat_title), context.getString(R.string.diag_l2_debloat_sub));
            } else if ("diag_profile".equals(key)) {
                category[i] = act(key, context.getString(R.string.diag_l2_profile_title), context.getString(R.string.diag_l2_profile_sub));
            } else if ("diag_health".equals(key)) {
                category[i] = act(key, context.getString(R.string.diag_l2_health_title), context.getString(R.string.diag_l2_health_sub));
            } else if ("diag_crashes".equals(key)) {
                category[i] = act(key, context.getString(R.string.diag_l2_crashes_title), context.getString(R.string.diag_l2_crashes_sub));
            } else if ("diag_usage".equals(key)) {
                category[i] = act(key, context.getString(R.string.diag_l2_usage_title), context.getString(R.string.diag_l2_usage_sub));
            } else if ("settings_search".equals(key)) {
                category[i] = act("settings_search", context.getString(R.string.diag_search), context.getString(R.string.diag_search_all_desc));
            }
        }
    }

    static int choiceIndex(Spec p, String val) {
        if (p.choices == null || val == null) return 0;
        for (int i = 0; i < p.choices.length; i++) if (p.choices[i].equals(val)) return i;
        return 0;
    }

    static int intValue(Spec p, GuardState st, AppSettings prefs) {
        if (p.type == T_FSIZE) return Math.round(FontStyle.deltaForSizeValue(prefs.sp.getString(p.key, "0")));
        if (p.type == T_FCOLOR) return 0;
        if (p.appPref) {
            if (FeatureFlags.isKnown(p.key)) return FeatureFlags.get(prefs.appContext, p.key) ? 1 : 0;
            if ("glass_density".equals(p.key)) return prefs.glassDensity;
            if ("glass_highlight".equals(p.key)) return prefs.glassHighlight;
            if ("wallpaper_blur".equals(p.key)) return prefs.wallpaperBlur;
            if ("app_sound".equals(p.key)) return prefs.soundOn ? 1 : 0;
        }
        long raw = st.num(p.stateKey, (long) p.defInt * p.scale);
        return (int) (raw / p.scale);
    }

    static String strValue(Spec p, GuardState st, AppSettings prefs) {
        if (p.type == T_FSIZE) return prefs.sp.getString(p.key, "0");
        if (p.type == T_FCOLOR) return prefs.sp.getString(p.key, "def");
        if (p.appPref) {
            if ("theme_style".equals(p.key)) return prefs.uiStyle;
            if ("appearance_mode".equals(p.key)) return prefs.appearanceMode;
            if ("glass_wallpaper".equals(p.key)) return prefs.glassWallpaper;
            if ("anim_speed".equals(p.key)) return prefs.animSpeed;
            if ("anim_level".equals(p.key)) return prefs.animLevel;
            if (p.key.startsWith("fs_")) return prefs.sp.getString(p.key, p.choices[0]);
            if ("frame_pref".equals(p.key)) return prefs.framePref;
            if ("trend_window".equals(p.key)) return String.valueOf(prefs.trendMinutes);
        }
        return st.get(p.stateKey, p.choices[0]);
    }

    private static String tierLabel(long t) {
        return t <= 0L ? "低档" : (t >= 2L ? "强档" : "中档");
    }

    static String displayValue(Spec p, GuardState st, AppSettings prefs) {
        switch (p.type) {
            case T_INT:
                int v = intValue(p, st, prefs);
                return p.unit.length() > 0 ? (v + " " + p.unit) : String.valueOf(v);
            case T_BOOL:
                return intValue(p, st, prefs) == 1 ? "开" : "关";
            case T_CHOICE:
                String sv = strValue(p, st, prefs);
                return p.choiceLabels[choiceIndex(p, sv)];
            case T_FSIZE:
                int off = Math.round(FontStyle.deltaForSizeValue(strValue(p, st, prefs)));
                return off == 0 ? "标准" : (off > 0 ? "+" + off : String.valueOf(off));
            case T_FCOLOR:
                String fc = strValue(p, st, prefs);
                return (fc == null || "def".equals(fc)) ? "主题默认" : fc.toUpperCase(java.util.Locale.ROOT);
            case T_INFO:
                if ("info_shizuku".equals(p.key)) {
                    if (st.num("shz_granted", 0L) == 1L) return "已授权，真实清理可用";
                    if (st.num("shz_binder", 0L) == 1L) return "未授权，点下方申请";
                    return "未运行（需拉起）";
                }
                if ("info_zram_note".equals(p.key)) {
                    return st.num("swap_total_mb", 0L) > 0L ? st.num("zram_pct", 0) + "% 已用" : "未启用 ZRAM";
                }
                if ("info_hw_detect".equals(p.key)) {
                    return tierLabel(st.num("auto_hw_tier", 1L)) + "，" + st.get("soc_name", "SoC");
                }
                if ("info_tier_detail".equals(p.key)) {
                    return "阈值 " + (st.num("memth", 460800L) / 1024L) +"M，批 " + st.num("tier_batch", 20L) + " 个";
                }
                if ("info_perm".equals(p.key)) {
                    if (st.num("shz_granted", 0L) == 1L) return "Shizuku 已接管";
                    return st.num("perm_dump", 0) == 1 ? "DUMP 已授权" : "基础只读（可选授权）";
                }
                if ("info_bt".equals(p.key)) return st.get("bt_state", "UNKNOWN");
                return p.unit;
            case T_ACTION:
                if ("check_update".equals(p.key)) return prefs.sp.getBoolean("update_available", false) ? "有新版本" : "去检查";
                if ("shz_auth".equals(p.key)) return st.num("shz_granted", 0L) == 1L ? "已授权" : "去授权";
                if ("shz_clean_now".equals(p.key)) return st.num("shz_granted", 0L) == 1L ? "立即清理" : "未授权";
                if ("bt_pick".equals(p.key)) {
                    String spk = st.get("speaker_name", "");
                    return spk.length() > 0 ? spk : "自动（音频设备）";
                }
                if ("glass_wallpaper".equals(p.key)) return Wallpapers.labelOf(prefs.glassWallpaper);
                if ("custom_cards".equals(p.key)) return "去定制";
                if ("upload_wallpaper".equals(p.key)) return "去扫码";
                if ("whitelist".equals(p.key)) return "已加 " + countWords(st.get("extra_protect", "")) + " 个";
                return "";
            default: return "";
        }
    }

    static int countWords(String s) {
        if (s == null) return 0;
        String t = s.trim();
        if (t.length() == 0) return 0;
        int n = 1;
        for (int i = 0; i < t.length(); i++) if (t.charAt(i) == ' ') n++;
        return n;
    }

    private Params() {}
}
