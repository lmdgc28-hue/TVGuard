package com.kmdgc.c2guard;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;

/**
 * 双官方风格设置页渲染器（v5.5）：
 * - iOS 27：整套设置页都是液态玻璃——柔和壁纸底 + 真磨砂玻璃卡片（Hero卡/分组卡/编辑器/选择列表/底部胶囊条）
 *   + 蓝玻璃选中态 + 平滑滑动选择框与开关过渡。与 iOS 18 一眼就是两套系统。
 * - iOS 18：官方扁平 Large Title 大标题 + #F2F2F7 纯平分组底 + 纯白/深灰不透明卡片（15px 圆角）+ 蓝色 < 返回。
 * 另含壁纸缩略图画廊页（PAGE_WALL）。
 */
final class SettingsRenderer {
    private float CL = 60f, CR = 1220f, CW = CR - CL; // per-style horizontal bounds set in draw()
    android.content.Context appCtx;
    android.graphics.Bitmap frostedParent = null; // 上级页面的磨砂模糊快照（由 DashboardView 在跳转前更新）

    private final RectF rf = new RectF();
    private final Path clip = new Path();
    private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint thumbShaderPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final android.graphics.Matrix thumbMat = new android.graphics.Matrix();
    private final java.util.HashMap<Bitmap, android.graphics.BitmapShader> thumbShaders = new java.util.HashMap<>();
    private final Paint previewPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint barShaderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final android.graphics.Matrix barMat = new android.graphics.Matrix();
    private android.graphics.LinearGradient hueGrad = null, satGrad = null, valGrad = null;
    private int lastGradHue = -1, lastGradSat = -1, lastGradVal = -1;
    private Bitmap paletteBmp = null;
    private final int[] palettePx = new int[160 * 100];
    private android.graphics.BitmapShader paletteShader = null;
    private int lastPaletteHue = -1;

    String lanUrl = "";
    boolean lanRunning = false;
    String lanStatusText = "服务开启中…";
    private String[] reqIdsBuf = new String[32];
    private final ScreenModel.CardData[] cachedEditCards = new ScreenModel.CardData[4];
    private final int[] lastEditTypes = new int[]{-1, -1, -1, -1};
    private ScreenModel lastEditModel = null;
    private boolean[][] qrCache = null;
    private String qrCacheUrl = "";

    void draw(CanvasKit k, Canvas c, SettingsState s, GuardState st, AppSettings prefs, Palette pal, ScreenModel model, float bgDriftX, float bgDriftY) {
        // iOS 27 wider floating margins reveal wallpaper around glass; iOS 18 classic 60px grouped sheet
        CL = pal.glass ? 84f : 60f;
        CR = pal.glass ? 1196f : 1220f;
        CW = CR - CL;

        // 按菜单层级应用中英文自定义：设置分类/壁纸中心为二级，参数编辑/白名单/报告等为三级
        k.fontLevel = (s.page == SettingsState.PAGE_SETTINGS || s.page == SettingsState.PAGE_WALL || s.page == SettingsState.PAGE_CARDS || s.page == SettingsState.PAGE_DIAG) ? 2 : 3;
        boolean bgBlurEdit = s.page == SettingsState.PAGE_EDIT && s.editParam != null && "wallpaper_blur".equals(s.editParam.key);
        if (bgBlurEdit) {
            // 「背景模糊度」滑块编辑页：整页背景直接用当前滑块值的实时壁纸（不再铺上级磨砂截图），拖到哪看到哪
            float bv = s.editValAnim > -900f ? s.editValAnim : s.editIntVal;
            pal.drawWallpaperBackdrop(c, bv, 0f, 0f);
        } else if (s.page == SettingsState.PAGE_WALL) {
            // 壁纸中心直接铺当前选中的壁纸（含所选模糊度），选壁纸所见即所得，不再只显示上级模糊截图
            pal.drawWallpaperBackdrop(c, pal.wallpaperBlur, 0f, 0f);
            k.p.setShader(null); k.p.setStyle(Paint.Style.FILL); k.p.setAlpha(255);
            k.p.setColor(pal.light ? 0x30FFFFFF : 0x3C000000);
            c.drawRect(0f, 0f, 1280f, 720f, k.p);
        } else if (s.page != SettingsState.PAGE_MAIN && frostedParent != null) {
            // 二三级菜单铺上级页面的磨砂玻璃模糊快照
            k.p.setShader(null); k.p.setStyle(Paint.Style.FILL); k.p.setAlpha(255);
            c.drawBitmap(frostedParent, null, fullRect(), bmpPaint);
            k.p.setColor(pal.glass ? (pal.light ? 0x3EF8F2E9 : 0x48141821) : (pal.light ? 0xB8F2F2F7 : 0xB8141821));
            c.drawRect(0f, 0f, 1280f, 720f, k.p);
        } else if (pal.glass) {
            pal.drawBackground(c, 0f, 0f);
        } else {
            c.drawColor(pal.groupBg);
        }

        switch (s.page) {
            case SettingsState.PAGE_SETTINGS:
                if (s.setZone == 0) drawRoot(k, c, s, st, prefs, pal);
                else drawCategory(k, c, s, st, prefs, pal);
                break;
            case SettingsState.PAGE_DIAG:
                drawDiagPage(k, c, s, pal);
                break;
            case SettingsState.PAGE_EDIT: drawEditor(k, c, s, st, prefs, pal, bgDriftX, bgDriftY); break;
            case SettingsState.PAGE_WL: drawWhitelist(k, c, s, st, pal); break;
            case SettingsState.PAGE_REPORT: drawReport(k, c, s, pal); break;
            case SettingsState.PAGE_WALL: drawWallpaperGallery(k, c, s, prefs, pal); break;
            case SettingsState.PAGE_CARDS: drawCardsEditor(k, c, s, prefs, pal, model); break;
            case SettingsState.PAGE_UPLOAD: drawUploadPage(k, c, s, prefs, pal); break;
            default: break;
        }
    }

    private final android.graphics.RectF backdropRect = new android.graphics.RectF();
    private android.graphics.RectF fullRect() { backdropRect.set(0f, 0f, 1280f, 720f); return backdropRect; }

    // ---------- Shared chrome ----------

    private float groupRadius(Palette pal) { return pal.glass ? UiTokens.R_LG : 15f; }

    private void drawGroupCard(CanvasKit k, Canvas c, Palette pal, float l, float t, float r, float b) {
        drawGroupCard(k, c, pal, l, t, r, b, groupRadius(pal));
    }

    private void drawGroupCard(CanvasKit k, Canvas c, Palette pal, float l, float t, float r, float b, float rad) {
        if (pal.glass) {
            k.card(c, l, t, r, b, rad); // pure frosted glass surface: no flat white glaze on top
        } else {
            k.round(c, l, t, r, b, rad, pal.groupCard);
        }
    }

    private int sepCol(Palette pal) { return pal.glass ? (pal.light ? 0x2A3C3C43 : 0x30FFFFFF) : pal.groupSep; }
    private int valCol(Palette pal) { return pal.light ? 0xFF484852 : 0xFFD5D9E3; }

    private void drawSeparator(CanvasKit k, Canvas c, Palette pal, float textLeft, float rowBottomY) {
        k.line(c, textLeft, rowBottomY, CR, rowBottomY, sepCol(pal), 1.1f);
    }

    private int focusFill(Palette pal) {
        return pal.light ? 0xFFECECF1 : 0xFF2C2C2E;
    }

    private final RectF selGradRf = new RectF();
    private final android.graphics.Matrix selGradMat = new android.graphics.Matrix();
    private android.graphics.LinearGradient selGradShader = null;

    /** 中性磨砂透镜选中胶囊：细炭/白外框 + 半透明渐变，无蓝色框。画在分割线之上、文字之下。 */
    /** 与主页一致的选择焦点：半透明磨砂高亮胶囊 + 统一 focusRing（不再画孤立蓝框）。 */
    private void drawSelPill(CanvasKit k, Canvas c, Palette pal, float cy, float rowH, float inset) {
        float l = CL + inset, r = CR - inset, rad = pal.glass ? UiTokens.R_MD : 10f;
        float t = cy - rowH / 2f + 6f, b = cy + rowH / 2f - 6f;
        int fill = pal.glass ? (pal.light ? 0xB8FFFFFF : 0x2EFFFFFF) : pal.accentSoft;
        k.round(c, l, t, r, b, rad, fill);
        k.focusRing(c, l, t, r, b, rad, 1f);
    }

    private void drawBackChrome(CanvasKit k, Canvas c, Palette pal, String breadcrumb, String positionText) {
        if (pal.glass) {
            k.backCircle(c, CL + 28f, 46f, 29f, false);
            if (breadcrumb != null && breadcrumb.length() > 0) {
                k.txt(c, breadcrumb, CL + 68f, 53f, UiTokens.FS_TITLE, pal.label, 2);
            }
        } else {
            k.p.setShader(null); k.p.setStyle(Paint.Style.STROKE);
            k.p.setStrokeWidth(2.6f); k.p.setStrokeCap(Paint.Cap.ROUND); k.p.setStrokeJoin(Paint.Join.ROUND);
            k.p.setColor(pal.accent);
            k.path.reset(); k.path.moveTo(68f, 36f); k.path.lineTo(59f, 45f); k.path.lineTo(68f, 54f);
            c.drawPath(k.path, k.p);
            k.p.setStrokeCap(Paint.Cap.BUTT); k.p.setStrokeJoin(Paint.Join.MITER); k.p.setStyle(Paint.Style.FILL);
            k.txt(c, breadcrumb != null && breadcrumb.length() > 0 ? breadcrumb : "返回", 74f, 51f, 16f, pal.accent, 1);
        }
        if (positionText != null && positionText.length() > 0) {
            k.txtBoxR(c, positionText, CR - (pal.glass ? 4f : 0f), 50f, 300f, UiTokens.FS_CAPTION, pal.label2, 0);
        }
    }

    private void drawBottomBar(CanvasKit k, Canvas c, Palette pal, String leftHint, String rightLabel, boolean onWallpaper) {
        if (pal.glass || onWallpaper) {
            k.card(c, CL, 650f, CR, 698f, UiTokens.R_LG);
        }
        int hintCol = (pal.glass || onWallpaper) ? pal.label2 : pal.valueLabel;
        int rCol = (pal.glass || onWallpaper) ? pal.label : pal.valueLabel;
        k.txtBoxL(c, leftHint, CL + 22f, 678f, CW - 390f, UiTokens.FS_CAPTION, hintCol, 0);
        k.txtBoxR(c, rightLabel, CR - 22f, 678f, 350f, UiTokens.FS_CAPTION, rCol, 1);
    }

    private void drawHero(CanvasKit k, Canvas c, Palette pal, float top, float bottom, int iconColor, int glyph, String title, String desc) {
        drawGroupCard(k, c, pal, CL, top, CR, bottom, groupRadius(pal));
        float iconSz = 56f, ix = CL + 24f, icy = (top + bottom) * 0.5f;
        Icons.iconSquare(k, c, ix + iconSz / 2f, icy, iconSz, iconColor, glyph, pal.glass);

        float tx = ix + iconSz + 22f;
        float maxTextW = CR - 40f - tx;
        k.txtBoxL(c, title, tx, top + 37f, maxTextW, UiTokens.FS_HEADLINE, pal.label, 2);
        String[] dl = k.wrapLines(desc, maxTextW, UiTokens.FS_BODY, 0, 2);
        float y1 = top + 67f;
        for (int i = 0; i < dl.length && i < 2; i++) {
            k.txtBoxL(c, dl[i], tx, y1 + i * 21f, maxTextW, UiTokens.FS_BODY, pal.label2, 0);
        }
    }

    private void drawIos18LargeTitle(CanvasKit k, Canvas c, Palette pal, String title, String subtitle) {
        k.txtBoxL(c, title, CL, 100f, CW, UiTokens.FS_HEADLINE, pal.label, 2);
        k.txtBoxL(c, subtitle, CL, 128f, CW, UiTokens.FS_BODY, pal.label2, 0);
    }

    // ---------- Icons & colors ----------

    private int catColor(Palette pal, int i) {
        switch (i) {
            case 0: return pal.accent;
            case 1: return pal.green;
            case 2: return pal.orange;
            case 3: return pal.teal;
            case 4: return pal.purple;
            case 5: return pal.indigo;
            default: return pal.pink;
        }
    }

    private int paramColor(String key, int cat, Palette pal) {
        if (key == null) return 0xFF8E8E93;
        if (key.startsWith("fs_")) return key.contains("color") ? pal.pink : (key.endsWith("size") ? pal.indigo : (key.endsWith("style") ? pal.teal : pal.purple));
        if (key.equals("font_style_reset")) return pal.orange;
        if (key.equals("restart_guard")) return pal.accent;
        if (key.equals("custom_cards")) return pal.indigo;
        if (key.equals("upload_wallpaper")) return pal.teal;
        if (key.contains("EMERG")) return pal.orange;
        if (key.equals("whitelist") || key.equals("info_core_protect") || key.equals("AUTO_CACHE_CLEAN")) return pal.green;
        if (key.equals("PERF_MODE") || key.equals("anim_speed") || key.equals("anim_level")) return pal.orange;
        if (key.equals("MEM_TH") || key.equals("info_safe_guard")) return pal.accent;
        if (key.equals("EMERG_TH")) return pal.red;
        if (key.equals("SWAP_TH")) return pal.teal;
        if (key.equals("MIN_GAIN_MB")) return pal.green;
        if (key.equals("INTERVAL") || key.equals("COOLDOWN")) return pal.orange;
        if (key.equals("settings_search")) return pal.indigo;
        if (key.startsWith("diag_quick") || key.equals("diag_health")) return pal.green;
        if (key.startsWith("diag_debloat") || key.startsWith("diag_crashes")) return pal.orange;
        if (key.startsWith("diag_")) return pal.accent;
        if (key.startsWith("BT_") || key.equals("bt_connect") || key.equals("theme_style") || key.equals("appearance_mode") || key.equals("report") || key.equals("glass_wallpaper")) return pal.accent;
        return (cat == 0 || cat == 3) ? pal.accent : 0xFF8E8E93;
    }

    private int paramGlyph(Params.Spec p, int cat) {
        if (p.key != null && p.key.startsWith("fs_")) {
            if (p.key.endsWith("cjk_color") || p.key.endsWith("lat_color")) return Icons.PALETTE;
            if (p.key.endsWith("size")) return Icons.SLIDERS;
            return Icons.DOC;
        }
        switch (p.key) {
            case "font_style_reset": return Icons.REFRESH;
            case "glass_wallpaper": return Icons.PALETTE;
            case "custom_cards": return Icons.SLIDERS;
            case "upload_wallpaper": return Icons.PALETTE;
            case "theme_style": return Icons.PALETTE;
            case "appearance_mode": return Icons.EYE;
            case "glass_density":
            case "glass_highlight": return Icons.SLIDERS;
            case "anim_speed": return Icons.SPEED;
            case "anim_level": return Icons.GAUGE;
            case "app_sound": return Icons.SPEAKER;
            case "BT_AUTO":
            case "bt_connect": return Icons.BT;
            case "INTERVAL":
            case "CACHE_AUTO_CD":
            case "COOLDOWN":
            case "DEFER_MAX":
            case "BT_RETRY_CD":
            case "BT_POLL_SEC": return Icons.CLOCK;
            case "whitelist": return Icons.SHIELD;
            case "report": return Icons.DOC;
            case "reload":
            case "refresh": return Icons.REFRESH;
            case "restart_guard": return Icons.PAUSE;
            case "frame_pref": return Icons.SLIDERS;
            case "MEM_TH": return Icons.SHIELD;
            case "EMERG_TH": return Icons.BOLT;
            case "SWAP_TH": return Icons.CHIP;
            case "MIN_GAIN_MB": return Icons.CLEAN;
            case "settings_search": return Icons.EYE;
            case "diag_overview": return Icons.GAUGE;
            case "diag_paths": return Icons.SHIELD;
            case "diag_quick": return Icons.CLEAN;
            case "diag_debloat": return Icons.SLIDERS;
            case "diag_profile": return Icons.CHIP;
            case "diag_health": return Icons.SPEED;
            case "diag_crashes": return Icons.DOC;
            case "diag_usage": return Icons.CLOCK;
            default:
                if (p.key.startsWith("fs_")) return p.key.contains("color") ? Icons.PALETTE : Icons.SLIDERS;
                if (p.type == Params.T_INFO) return Icons.DOC;
                return Params.CAT_GLYPH[cat];
        }
    }

    // ---------- Level 1 & Level 2 ----------

    private void drawRoot(CanvasKit k, Canvas c, SettingsState s, GuardState st, AppSettings prefs, Palette pal) {
        int n = Params.CAT_NAMES.length;
        drawBackChrome(k, c, pal, pal.glass ? null : "返回", pal.glass ? (n + " 大分类") : ("第 1 级，共 " + n + " 类"));
        if (pal.glass) {
            drawHero(k, c, pal, 88f, 182f, pal.accent, Icons.GEAR, "设置", "选择下方分类进入参数设置，修改后自动保存生效");
            float groupTop = 196f, cardH = 56f, step = cardH;
            s.layoutGroupTop = groupTop; s.layoutRowH = cardH; s.layoutStep = step;
            drawGroupCard(k, c, pal, CL, groupTop, CR, groupTop + n * cardH, UiTokens.R_LG);
            float pillCy = (s.catSelY > 0f) ? s.catSelY : (groupTop + s.setCat * step + cardH / 2f);
            drawSelPill(k, c, pal, pillCy, cardH, 10f);
            int cs = c.save();
            c.clipRect(CL, groupTop, CR, groupTop + n * cardH);
            for (int i = 0; i < n; i++) {
                float y = groupTop + i * step, cy = y + cardH / 2f;
                if (i > 0) drawSeparator(k, c, pal, CL + 72f, y);
                float iconSz = 34f, iconLeft = CL + 20f;
                Icons.iconSquare(k, c, iconLeft + iconSz / 2f, cy, iconSz, catColor(pal, i), Params.CAT_GLYPH[i], true);
                float textLeft = CL + 70f;
                k.txtBoxL(c, Params.CAT_NAMES[i], textLeft, cy + 6f, 560f, UiTokens.FS_TITLE, pal.label, 1);
                k.txtBoxR(c, Params.ITEMS[i].length + " 项", CR - 58f, cy + 5f, 180f, UiTokens.FS_BODY, valCol(pal), 0);
                k.chevronR(c, CR - 32f, cy, pal.chevron);
            }
            c.restoreToCount(cs);
            k.txtBoxL(c, Params.CAT_DESC[s.setCat], CL + 4f, groupTop + n * cardH + 30f, CW - 8f, UiTokens.FS_CAPTION, pal.label2, 0);
            drawBottomBar(k, c, pal, "上下键 选择分类   OK 键 进入分类   返回键 回主界面", "iOS 27 玻璃", false);
        } else {
            drawIos18LargeTitle(k, c, pal, "设置", "TV 流畅守护参数中心，保存后立即生效");
            float groupTop = 158f, rowH = 64f;
            s.layoutGroupTop = groupTop; s.layoutRowH = rowH; s.layoutStep = rowH;
            drawGroupCard(k, c, pal, CL, groupTop, CR, groupTop + n * rowH);
            for (int i = 0; i < n - 1; i++) drawSeparator(k, c, pal, CL + 75f, groupTop + (i + 1) * rowH);
            float pillCy = (s.catSelY > 0f) ? s.catSelY : (groupTop + s.setCat * rowH + rowH / 2f);
            drawSelPill(k, c, pal, pillCy, rowH, 8f);
            for (int i = 0; i < n; i++) {
                float y = groupTop + i * rowH, cy = y + rowH / 2f;
                boolean focus = i == s.setCat;
                float iconSz = 34f, iconLeft = CL + 22f;
                Icons.iconSquare(k, c, iconLeft + iconSz / 2f, cy, iconSz, catColor(pal, i), Params.CAT_GLYPH[i], false);
                float textLeft = CL + 75f;
                k.txtBoxL(c, Params.CAT_NAMES[i], textLeft, cy + 6f, 560f, UiTokens.FS_TITLE, pal.label, 1);
                k.txtBoxR(c, Params.ITEMS[i].length + " 项", CR - 58f, cy + 6.5f, 180f, 16f, pal.valueLabel, 0);
                k.chevronR(c, CR - 32f, cy, pal.chevron);
            }
            float footY18 = groupTop + n * rowH;
            k.txtBoxL(c, Params.CAT_DESC[s.setCat], CL + 22f, footY18 + 30f, CW - 44f, 13f, pal.label2, 0);
            drawBottomBar(k, c, pal, "上下键 选择分类   OK 键 进入分类   返回键 回主界面", "iOS 18", false);
        }
    }

    private void drawCategory(CanvasKit k, Canvas c, SettingsState s, GuardState st, AppSettings prefs, Palette pal) {
        drawBackChrome(k, c, pal, null, null);
        float groupTop;
        if (pal.glass) {
            drawHero(k, c, pal, 88f, 186f, catColor(pal, s.setCat), Params.CAT_GLYPH[s.setCat],
                    Params.CAT_NAMES[s.setCat], Params.CAT_DESC[s.setCat]);
            groupTop = 204f;
        } else {
            drawIos18LargeTitle(k, c, pal, Params.CAT_NAMES[s.setCat], Params.CAT_DESC[s.setCat]);
            groupTop = 154f;
        }

        Params.Spec[] items = s.curItems();
        int vis = SettingsState.VISIBLE_ITEMS;
        float rowH = pal.glass ? 62f : 68f;
        s.layoutGroupTop = groupTop; s.layoutRowH = rowH; s.layoutStep = rowH;
        float cardBottom = groupTop + vis * rowH;
        drawGroupCard(k, c, pal, CL, groupTop, CR, cardBottom, pal.glass ? UiTokens.R_LG : groupRadius(pal));

        float sa = s.itemScrollAnim >= 0f ? s.itemScrollAnim : s.itemScroll;
        int lo = Math.max(0, (int) Math.floor(sa) - 1), hi = Math.min(items.length - 1, (int) Math.ceil(sa) + vis);
        float pillCy = (s.itemSelY > 0f) ? s.itemSelY : (groupTop + (s.itemIdx - sa) * rowH + rowH / 2f);

        // Axis-aligned scissor clip is cheap on HWUI (no offscreen FBO); rows scroll smoothly under the card edge
        int cs = c.save();
        c.clipRect(CL + 1f, groupTop + 1f, CR - 1f, cardBottom - 1f);
        for (int idx = lo; idx <= hi; idx++) {
            if (idx + 1 < items.length) {
                float y = groupTop + (idx - sa) * rowH;
                drawSeparator(k, c, pal, CL + 74f, y + rowH);
            }
        }
        drawSelPill(k, c, pal, pillCy, rowH, 10f);

        for (int idx = lo; idx <= hi; idx++) {
            Params.Spec p = items[idx];
            float y = groupTop + (idx - sa) * rowH, cy = y + rowH / 2f;
            boolean focus = (s.itemIdx == idx);

            float iconSz = pal.glass ? 34f : 36f, iconLeft = CL + 20f;
            Icons.iconSquare(k, c, iconLeft + iconSz / 2f, cy, iconSz,
                    paramColor(p.key, s.setCat, pal), paramGlyph(p, s.setCat), pal.glass);
            float textLeft = CL + 70f;

            boolean isBool = p.type == Params.T_BOOL;
            float valRight = CR - 58f;
            float valMaxW = 230f;
            float titleMaxRight = isBool ? (CR - 98f) : (valRight - valMaxW);
            float titleMaxW = titleMaxRight - textLeft - 24f;

            k.txtBoxL(c, p.title, textLeft, cy + 6.5f, titleMaxW, UiTokens.FS_TITLE, pal.label, 0);
            if (isBool) {
                int on = s.valInt(p, st, prefs);
                float ta = (idx >= 0 && idx < s.toggleAnims.length) ? s.toggleAnims[idx] : (on == 1 ? 1f : 0f);
                if (ta < 0f) ta = on == 1 ? 1f : 0f;
                k.toggle(c, CR - 86f, cy, on == 1, ta);
            } else {
                String val = s.valDisplay(p, st, prefs);
                int vcol = valCol(pal);
                if (p.type == Params.T_ACTION) {
                    if ("restart_guard".equals(p.key)) { val = "重载"; vcol = pal.accent; }
                    else if ("glass_wallpaper".equals(p.key) || "custom_cards".equals(p.key) || "upload_wallpaper".equals(p.key)) {
                        vcol = pal.label;
                    } else if (val.length() == 0) val = "";
                }
                if (p.type == Params.T_FCOLOR) {
                    String cv = s.valStr(p, st, prefs);
                    int dotC = FontStyle.swatchColor(cv, pal.light);
                    if (dotC == 0) dotC = pal.label2;
                    float vwNow = k.measure(val, UiTokens.FS_BODY, pal.glass ? 1 : 0);
                    float dotCx = valRight - Math.min(vwNow, valMaxW) - 28f;
                    k.circle(c, dotCx, cy, 9.5f, dotC);
                    k.ring(c, dotCx, cy, 9.5f, 1.2f, pal.light ? 0x33000000 : 0x44FFFFFF);
                }
                k.txtBoxR(c, val, valRight, cy + 5f, valMaxW, UiTokens.FS_BODY, vcol, pal.glass ? 1 : 0);
                if (p.type != Params.T_INFO) k.chevronR(c, CR - 32f, cy, pal.chevron);
            }
        }
        c.restoreToCount(cs);

        // Footnote：分组列表下方纯文本说明（不再额外套一层不透明白卡遮住玻璃底）
        if (s.itemIdx >= 0 && s.itemIdx < items.length) {
            String[] fl = k.wrapLines(items[s.itemIdx].sub, CW - 44f, UiTokens.FS_CAPTION, 0, 2);
            float fTop = cardBottom + 12f;
            float fy0 = fl.length > 1 ? (fTop + 18f) : (fTop + 26f);
            for (int i = 0; i < fl.length && i < 2; i++) {
                k.txtBoxL(c, fl[i], CL + 6f, fy0 + i * 22f, CW - 44f, UiTokens.FS_CAPTION, pal.label2, 0);
            }
        }

        drawBottomBar(k, c, pal, "上下键 选择参数   OK 键 调整或进入   返回键 回上级",
                "第 " + (s.itemIdx + 1) + " / " + items.length + " 项", false);
    }

    private int diagColor(Palette pal, int tag) {
        switch (tag) {
            case DiagCenter.C_GREEN: return pal.green;
            case DiagCenter.C_ORANGE: return pal.orange;
            case DiagCenter.C_PURPLE: return pal.purple;
            case DiagCenter.C_INDIGO: return pal.indigo;
            case DiagCenter.C_TEAL: return pal.teal;
            case DiagCenter.C_RED: return pal.red;
            case DiagCenter.C_MUTED: return pal.label2;
            default: return pal.accent;
        }
    }

    /**
     * 诊断中心页面：与设置中心分类列表 drawCategory 完全同一套组件与坐标（返回圆钮、Hero/大标题、分组卡、
     * 同一 drawSelPill 平滑选中胶囊、分割线、开关 toggleAnims、右侧值、chevron、选中行说明脚注、底部提示条）。
     */
    private void drawDiagPage(CanvasKit k, Canvas c, SettingsState s, Palette pal) {
        DiagCenter d = s.diag;
        drawBackChrome(k, c, pal, null, null);
        float groupTop;
        if (pal.glass) {
            drawHero(k, c, pal, 88f, 186f, diagColor(pal, d.heroColorTag), d.heroGlyph, d.heroTitle, d.heroDesc);
            groupTop = 204f;
        } else {
            drawIos18LargeTitle(k, c, pal, d.heroTitle, d.heroDesc);
            groupTop = 154f;
        }

        int n = d.rows.size();
        int vis = SettingsState.VISIBLE_ITEMS;
        float rowH = pal.glass ? 62f : 68f;
        s.layoutGroupTop = groupTop; s.layoutRowH = rowH; s.layoutStep = rowH;
        float cardBottom = groupTop + vis * rowH;
        drawGroupCard(k, c, pal, CL, groupTop, CR, cardBottom, pal.glass ? UiTokens.R_LG : groupRadius(pal));

        float sa = s.itemScrollAnim >= 0f ? s.itemScrollAnim : s.itemScroll;
        int lo = Math.max(0, (int) Math.floor(sa) - 1), hi = Math.min(n - 1, (int) Math.ceil(sa) + vis);
        float pillCy = (s.itemSelY > 0f) ? s.itemSelY : (groupTop + (s.itemIdx - sa) * rowH + rowH / 2f);

        int cs = c.save();
        c.clipRect(CL + 1f, groupTop + 1f, CR - 1f, cardBottom - 1f);
        for (int idx = lo; idx <= hi; idx++) {
            if (idx + 1 < n) {
                float y = groupTop + (idx - sa) * rowH;
                drawSeparator(k, c, pal, CL + 74f, y + rowH);
            }
        }
        drawSelPill(k, c, pal, pillCy, rowH, 10f);

        for (int idx = lo; idx <= hi; idx++) {
            DiagCenter.Row r = d.rows.get(idx);
            float y = groupTop + (idx - sa) * rowH, cy = y + rowH / 2f;
            float iconSz = pal.glass ? 34f : 36f, iconLeft = CL + 20f;
            Icons.iconSquare(k, c, iconLeft + iconSz / 2f, cy, iconSz, diagColor(pal, r.colorTag), r.glyph, pal.glass);
            float textLeft = CL + 70f;
            float valRight = CR - 58f, valMaxW = 270f;
            float titleMaxRight = r.isBool ? (CR - 98f) : (r.chevron ? (valRight - valMaxW) : (CR - 36f));
            float titleMaxW = Math.max(80f, titleMaxRight - textLeft - 24f);
            k.txtBoxL(c, r.title, textLeft, cy + 6.5f, titleMaxW, UiTokens.FS_TITLE, pal.label, 0);
            if (r.isBool) {
                float ta = (idx >= 0 && idx < s.toggleAnims.length) ? s.toggleAnims[idx] : (r.boolOn ? 1f : 0f);
                if (ta < 0f) ta = r.boolOn ? 1f : 0f;
                k.toggle(c, CR - 86f, cy, r.boolOn, ta);
            } else if (r.value != null && !r.value.isEmpty()) {
                k.txtBoxR(c, r.value, valRight, cy + 5f, valMaxW, UiTokens.FS_BODY, valCol(pal), pal.glass ? 1 : 0);
            }
            if (r.chevron && !r.isBool) k.chevronR(c, CR - 32f, cy, pal.chevron);
        }
        c.restoreToCount(cs);

        // Footnote：与设置中心一致优先展示当前选中行的说明，否则展示页面级脚注
        String foot = "";
        if (s.itemIdx >= 0 && s.itemIdx < n) foot = d.rows.get(s.itemIdx).sub;
        if (foot == null || foot.isEmpty()) foot = d.footnote;
        if (foot != null && !foot.isEmpty()) {
            String[] fl = k.wrapLines(foot, CW - 44f, UiTokens.FS_CAPTION, 0, 2);
            float fTop = cardBottom + 12f;
            float fy0 = fl.length > 1 ? (fTop + 18f) : (fTop + 26f);
            for (int i = 0; i < fl.length && i < 2; i++) {
                k.txtBoxL(c, fl[i], CL + 6f, fy0 + i * 22f, CW - 44f, UiTokens.FS_CAPTION, pal.label2, 0);
            }
        }

        drawBottomBar(k, c, pal, d.hintLeft, d.rightLabel, false);
    }

    private int colFootStrong(Palette pal) { return pal.light ? 0xFF34343C : 0xFFE6EAF4; }

    // ---------- Level 3 Editors ----------

    private void drawEditor(CanvasKit k, Canvas c, SettingsState s, GuardState st, AppSettings prefs, Palette pal,
                            float bgDriftX, float bgDriftY) {
        Params.Spec p = s.editParam;
        if (p == null) return;
        String catName = "";
        for (int i = 0; i < Params.ITEMS.length; i++) {
            for (Params.Spec sp : Params.ITEMS[i]) if (sp == p) catName = Params.CAT_NAMES[i];
        }

        boolean glassParam = "glass_density".equals(p.key) || "glass_highlight".equals(p.key);
        boolean liveWallpaperBg = false; // background already drawn once in draw()

        drawBackChrome(k, c, pal, pal.glass ? null : catName, "");
        // iOS nav-bar style save capsule (glass on iOS 27)
        if (pal.glass) {
            k.card(c, 1116f, 20f, 1220f, 68f, 24f);
        } else {
            k.round(c, 1116f, 20f, 1220f, 68f, 20f, pal.accentSoft);
        }
        k.txtBoxC(c, s.saving ? "保存中…" : "保存", 1168f, 51f, 90f, 15.5f, pal.accent, 4);

        if (p.type == Params.T_INT) drawIntEditor(k, c, s, st, prefs, pal, catName, glassParam, liveWallpaperBg);
        else if (p.type == Params.T_FSIZE) drawFontSizeEditor(k, c, s, st, prefs, pal);
        else if (p.type == Params.T_FCOLOR) drawFontColorEditor(k, c, s, st, prefs, pal);
        else drawChoiceEditor(k, c, s, pal, catName, glassParam, liveWallpaperBg);
    }

    private void drawEditorSurfaceCard(CanvasKit k, Canvas c, Palette pal, float t, float b) {
        drawGroupCard(k, c, pal, CL, t, CR, b, groupRadius(pal));
    }

    private void drawIntEditor(CanvasKit k, Canvas c, SettingsState s, GuardState st, AppSettings prefs, Palette pal,
                               String catName, boolean glassParam, boolean liveWallpaperBg) {
        Params.Spec p = s.editParam;
        if (p == null) return;
        boolean wallpaperBlurParam = "wallpaper_blur".equals(p.key);
        float groupTop;
        int textPrimary = pal.label;
        if (wallpaperBlurParam) {
            drawGroupCard(k, c, pal, CL, 88f, CR, 204f, 30f);
            k.txtBoxL(c, p.title, CL + 26f, 124f, CW - 52f, UiTokens.FS_TITLE, pal.label, 2);
            k.txtBoxL(c, "0% 显示壁纸清晰原图，数值越大越模糊；本页全屏背景即实时预览", CL + 26f, 156f, CW - 52f, UiTokens.FS_BODY, pal.label2, 0);
            k.txtBoxL(c, "当前值 " + s.editIntVal + "%，推荐 " + p.defInt + "%", CL + 26f, 184f, CW - 52f, UiTokens.FS_CAPTION, pal.label2, 0);
            groupTop = 224f;
        } else if (pal.glass && !glassParam) {
            drawHero(k, c, pal, 92f, 204f, pal.accent, paramGlyph(p, s.setCat), p.title, p.sub);
            groupTop = 224f;
        } else if (pal.glass && glassParam) {
            drawGroupCard(k, c, pal, CL, 88f, CR, 204f, 30f);
            k.txtBoxL(c, p.title, CL + 26f, 124f, CW - 52f, UiTokens.FS_TITLE, pal.label, 2);
            String[] dl = k.wrapLines(firstSentence(p.longDesc), CW - 52f, UiTokens.FS_BODY, 0, 1);
            if (dl.length > 0) k.txtBoxL(c, dl[0], CL + 26f, 156f, CW - 52f, UiTokens.FS_BODY, pal.label2, 0);
            k.txtBoxL(c, "当前值 " + Params.displayValue(p, st, prefs) + "，推荐 " + p.defInt + " " + p.unit, CL + 26f, 184f, CW - 52f, UiTokens.FS_CAPTION, pal.label2, 0);
            groupTop = 224f;
        } else {
            drawIos18LargeTitle(k, c, pal, p.title, firstSentence(p.longDesc));
            groupTop = 150f;
        }

        drawEditorSurfaceCard(k, c, pal, groupTop, 648f);
        float innerL = CL + 40f, innerR = CR - 40f, innerW = innerR - innerL;

        float animVal = s.editValAnim > -900f ? s.editValAnim : s.editIntVal;
        float valBaseline = groupTop + 88f;
        k.valueUnit(c, String.valueOf(s.editIntVal), p.unit, innerL, valBaseline, UiTokens.FS_METRIC_XL, UiTokens.FS_METRIC, textPrimary, valCol(pal), innerL + 640f);

        float infoR = innerR;
        k.txtBoxR(c, "当前生效：" + Params.displayValue(p, st, prefs), infoR, groupTop + 56f, 360f, UiTokens.FS_BODY, valCol(pal), 0);
        String recStr = "推荐值 " + p.defInt + " " + p.unit;
        float rw = k.measure(recStr, UiTokens.FS_CAPTION, 1) + 28f;
        k.round(c, infoR - rw, groupTop + 68f, infoR, groupTop + 102f, UiTokens.R_FULL, pal.greenSoft);
        k.txtBoxC(c, recStr, infoR - rw / 2f, groupTop + 91f, rw - 14f, UiTokens.FS_CAPTION, pal.green, 1);

        float tl = innerL + 12f, tr = innerR - 12f, ty = groupTop + 148f;
        int trackBgCol = pal.glass ? (pal.light ? 0x38FFFFFF : 0x3AFFFFFF) : pal.trackOff;
        k.round(c, tl, ty - 3.5f, tr, ty + 3.5f, 3.5f, trackBgCol);
        float ratio = (animVal - p.min) / (float) (p.max - p.min);
        float kx = tl + (tr - tl) * Colors.clamp01(ratio);
        k.round(c, tl, ty - 3.5f, Math.max(tl + 3.5f, kx), ty + 3.5f, 3.5f, pal.accent);

        float recX = tl + (tr - tl) * Colors.clamp01((p.defInt - p.min) / (float) (p.max - p.min));
        k.line(c, recX, ty - 17f, recX, ty - 9f, pal.green, 2.5f);
        k.txtBoxC(c, "推荐", recX, ty - 24f, 120f, UiTokens.FS_CAPTION, pal.green, 1);

        k.circle(c, kx, ty + 2.5f, 18.5f, 0x26000000);
        k.circle(c, kx, ty + 1f, 18f, 0x16000000);
        k.circle(c, kx, ty, 17.5f, 0xFFFFFFFF);
        if (!s.saving) k.ring(c, kx, ty, 21.5f, 2.8f, pal.accent);
        if (pal.glass) k.circle(c, kx - 4f, ty - 5f, 5f, 0x99FFFFFF);
        k.ring(c, kx, ty, 17.5f, 1f, 0x14000000);

        k.txtBoxL(c, "最小 " + p.min + (p.unit.length() > 0 ? " " + p.unit : ""), tl - 4f, ty + 32f, 260f, UiTokens.FS_CAPTION, valCol(pal), 0);
        k.txtBoxR(c, "最大 " + p.max + (p.unit.length() > 0 ? " " + p.unit : ""), tr + 4f, ty + 32f, 260f, UiTokens.FS_CAPTION, valCol(pal), 0);

        if (wallpaperBlurParam) {
            int bVal = s.editIntVal;
            float sy = ty + 54f, sh = 166f;
            pal.drawWallpaperSampleStage(c, innerL - 14f, sy - 12f, innerR + 14f, sy + sh + 10f, animVal);
            float gap = 22f, cw = (innerW - gap * 2f) / 3f;
            for (int ci = 0; ci < 3; ci++) {
                float x0 = innerL + ci * (cw + gap), x1 = x0 + cw;
                if (pal.glass) {
                    pal.drawGlassSurface(c, x0, sy, x1, sy + sh, UiTokens.R_LG, 1f);
                } else {
                    k.round(c, x0, sy, x1, sy + sh, 18f, pal.card);
                    k.strokeRound(c, x0, sy, x1, sy + sh, 18f, pal.cardStroke, 1f);
                }
                String label = ci == 0 ? "可用内存" : (ci == 1 ? "交换占用" : "守护状态");
                String big = ci == 0 ? "1.24" : (ci == 1 ? "36" : "流畅");
                String unit = ci == 0 ? " GiB" : (ci == 1 ? " MiB" : " 守护中");
                k.txtBoxL(c, label, x0 + 20f, sy + 38f, cw - 40f, UiTokens.FS_BODY, pal.label2, 0);
                k.txtBoxL(c, big, x0 + 20f, sy + 104f, cw - 40f, UiTokens.FS_METRIC, pal.label, 2);
                if (ci < 2) {
                    float bw = k.measure(big, UiTokens.FS_METRIC, 2);
                    k.txtBoxL(c, unit, x0 + 20f + bw + 6f, sy + 104f, cw - bw - 46f, UiTokens.FS_METRIC_UNIT, pal.label2, 0);
                } else {
                    k.txtBoxL(c, unit, x0 + 20f, sy + 134f, cw - 40f, UiTokens.FS_CAPTION, pal.green, 0);
                }
                k.round(c, x0 + 20f, sy + sh - 20f, x0 + cw * (ci == 0 ? 0.66f : (ci == 1 ? 0.4f : 0.85f)), sy + sh - 14f, 3f, pal.accent);
            }
            k.txtBoxL(c, "实时预览：模拟卡片与整页壁纸背景同步显示（原图 0% → 当前 " + bVal + "%）", innerL, 634f, innerW - 220f, UiTokens.FS_CAPTION, pal.label2, 0);
            k.txtBoxR(c, "背景模糊 " + bVal + "%", innerR, 634f, 220f, UiTokens.FS_BODY, pal.accent, 1);
        } else if (glassParam) {
            int dVal = "glass_density".equals(p.key) ? s.editIntVal : prefs.glassDensity;
            int hVal = "glass_highlight".equals(p.key) ? s.editIntVal : prefs.glassHighlight;
            float sx = innerL, sw = innerW, sy = ty + 54f, sh = 156f;
            k.round(c, sx, sy, sx + sw, sy + sh, 22f, pal.light ? 0x33FFFFFF : 0x33000000);
            pal.drawGlassSamplePreview(c, k, sx, sy, sw, sh, dVal, hVal);

            float cy0 = sy + sh + 10f, cy1 = 636f;
            if (pal.glass) pal.drawGlassSurface(c, sx, cy0, sx + sw, cy1, 18f, 1f);
            else k.round(c, sx, cy0, sx + sw, cy1, 16f, 0xCCFFFFFF);
            k.txtBoxL(c, "实时玻璃样片，随滑块同步预览", sx + 20f, (cy0 + cy1) / 2f + 4.5f, 660f, UiTokens.FS_CAPTION, pal.label, 1);
            k.txtBoxR(c, "浓度 " + dVal + "%   高光 " + hVal + "%", sx + sw - 20f, (cy0 + cy1) / 2f + 4.5f, 340f, UiTokens.FS_CAPTION, pal.accent, 1);
        } else {
            float boxTop = ty + 76f;
            if (s.editError.length() > 0) {
                k.round(c, innerL, boxTop, innerR, boxTop + 48f, 14f, pal.redSoft);
                k.circle(c, innerL + 24f, boxTop + 24f, 10.5f, pal.red);
                k.txtBoxC(c, "!", innerL + 24f, boxTop + 28.5f, 14f, 12f, 0xFFFFFFFF, 2);
                k.txtBoxL(c, s.editError, innerL + 44f, boxTop + 29f, innerW - 70f, 13.5f, pal.red, 4);
                k.txtBoxL(c, "当前生效仍为 " + Params.displayValue(p, st, prefs) + "，左右键调整后重试，返回键放弃", innerL + 6f, boxTop + 74f, innerW - 12f, UiTokens.FS_CAPTION, pal.label2, 0);
            } else if (s.saving) {
                k.round(c, innerL, boxTop, innerR, boxTop + 64f, 14f, pal.accentSoft);
                k.circle(c, innerL + 24f, boxTop + 32f, 10f, pal.accent);
                k.txtBoxC(c, "…", innerL + 24f, boxTop + 31f, 14f, 15f, 0xFFFFFFFF, 2);
                k.txtBoxL(c, "正在提交守护并等待安全校验回执，通过后会自动返回列表…", innerL + 44f, boxTop + 38f, innerW - 70f, 14f, pal.accent, 2);
            } else {
                k.round(c, innerL, boxTop, innerR, boxTop + 64f, 14f, pal.light ? 0x88FFFFFF : 0x881C1E26);
                k.circle(c, innerL + 24f, boxTop + 32f, 10f, pal.accentSoft);
                k.txtBoxC(c, "i", innerL + 24f, boxTop + 36.5f, 14f, 12f, pal.accent, 2);
                String[] hl = k.wrapLines(p.longDesc, innerW - 90f, UiTokens.FS_CAPTION, 0, 2);
                float baseY = hl.length > 1 ? boxTop + 27f : boxTop + 37f;
                for (int i = 0; i < hl.length && i < 2; i++) {
                    k.txtBoxL(c, hl[i], innerL + 44f, baseY + i * 21f, innerW - 90f, UiTokens.FS_CAPTION, pal.label2, 0);
                }
            }
            k.txtBoxL(c, "安全范围 " + p.min + "–" + p.max + (p.unit.length() > 0 ? " " + p.unit : ""),
                    innerL + 4f, 622f, innerW - 8f, UiTokens.FS_CAPTION, valCol(pal), 0);
        }

        drawBottomBar(k, c, pal, "左右 ±" + p.step + "   上下 ±" + p.coarse + "   OK 保存生效   返回放弃",
                s.saving ? "正在保存…" : "左右微调，上下粗调", false);
    }

    private int fontLevelOfKey(String key) {
        if (key != null && key.startsWith("fs_l1_")) return 1;
        if (key != null && key.startsWith("fs_l2_")) return 2;
        return 3;
    }

    /** 第 5 项：字号连续滑条编辑器（-4～+8 实时预览条 + 当前层级样张实时大小预览，不写盘直到 OK）。 */
    private void drawFontSizeEditor(CanvasKit k, Canvas c, SettingsState s, GuardState st, AppSettings prefs, Palette pal) {
        Params.Spec p = s.editParam;
        if (p == null) return;
        int lv = fontLevelOfKey(p.key);
        boolean cjk = p.key.contains("cjk");
        int prevLevel = k.fontLevel;
        k.fontLevel = lv;

        // 上方玻璃实时预览大卡
        drawGroupCard(k, c, pal, CL, 86f, CR, 280f, groupRadius(pal));
        k.txtBoxL(c, p.title + " · 实时预览", CL + 28f, 118f, CW - 340f, UiTokens.FS_BODY, pal.label2, 1);
        int off = s.editIntVal;
        String offTxt = off == 0 ? "标准 0" : (off > 0 ? "+" + off : String.valueOf(off));
        float tagW = k.measure(offTxt, UiTokens.FS_BODY, 2) + 40f;
        k.round(c, CR - 28f - tagW, 98f, CR - 28f, 132f, 17f, pal.accentSoft);
        k.txtBoxC(c, offTxt, CR - 28f - tagW / 2f, 120f, tagW - 12f, UiTokens.FS_BODY, pal.accent, 2);

        // 样张交给 CanvasKit.drawRich 按 previewMap 中的当前偏移绘制（不在 size 里重复加偏移，避免 2 倍偏移）
        String l1 = cjk ? "守护流畅运行" : "Aa 0123 GiB 45%";
        String l2 = cjk ? "当前中文字体大小实时预览 · 观感清晰" : "AaBbCc 012345 · Live Font Size Preview";
        k.txtBoxL(c, l1, CL + 32f, 186f, CW - 64f, 32f, pal.label, 1);
        k.txtBoxL(c, l2, CL + 32f, 238f, CW - 64f, 17f, pal.label2, 0);
        k.fontLevel = prevLevel;

        // 下方滑条玻璃卡
        drawGroupCard(k, c, pal, CL, 298f, CR, 636f, groupRadius(pal));
        float innerL = CL + 40f, innerR = CR - 40f, innerW = innerR - innerL;
        float animVal = s.editValAnim > -900f ? s.editValAnim : s.editIntVal;
        String bigVal = off == 0 ? "标准" : (off > 0 ? "+" + off : String.valueOf(off));
        k.valueUnit(c, bigVal, "偏移量", innerL, 380f, UiTokens.FS_METRIC_XL, UiTokens.FS_BODY, pal.label, valCol(pal), innerL + 420f);
        k.txtBoxR(c, "保存值 " + Params.displayValue(p, st, prefs) + "  ·  预览即见效果", innerR, 372f, 520f, UiTokens.FS_BODY, valCol(pal), 0);

        float tl = innerL + 12f, tr = innerR - 12f, ty = 464f;
        int trackBgCol = pal.glass ? (pal.light ? 0x38FFFFFF : 0x3AFFFFFF) : pal.trackOff;
        k.round(c, tl, ty - 4f, tr, ty + 4f, 4f, trackBgCol);
        float ratio = (animVal - p.min) / (float) (p.max - p.min);
        float kx = tl + (tr - tl) * Colors.clamp01(ratio);
        float zeroX = tl + (tr - tl) * ((0f - p.min) / (float) (p.max - p.min));
        k.round(c, Math.min(zeroX, kx), ty - 4f, Math.max(zeroX + 4f, kx), ty + 4f, 4f, pal.accent);

        // 标准 0 刻度线与标签
        k.line(c, zeroX, ty - 24f, zeroX, ty - 10f, pal.green, 2.6f);
        k.txtBoxC(c, "标准 0", zeroX, ty - 30f, 120f, UiTokens.FS_CAPTION, pal.green, 1);

        k.circle(c, kx, ty + 2.5f, 18.5f, 0x26000000);
        k.circle(c, kx, ty, 17.5f, 0xFFFFFFFF);
        k.ring(c, kx, ty, 21f, 2.8f, pal.accent);
        if (pal.glass) k.circle(c, kx - 4f, ty - 5f, 5f, 0x99FFFFFF);
        k.ring(c, kx, ty, 17.5f, 1f, 0x14000000);

        k.txtBoxL(c, "最小 " + p.min, tl - 4f, ty + 34f, 200f, UiTokens.FS_CAPTION, valCol(pal), 0);
        k.txtBoxR(c, "最大 +" + p.max, tr + 4f, ty + 34f, 200f, UiTokens.FS_CAPTION, valCol(pal), 0);

        float boxTop = ty + 66f;
        k.round(c, innerL, boxTop, innerR, boxTop + 66f, 14f, pal.light ? 0x66FFFFFF : 0x55333B4A);
        k.circle(c, innerL + 24f, boxTop + 33f, 10f, pal.accentSoft);
        k.txtBoxC(c, "i", innerL + 24f, boxTop + 37.5f, 14f, 12f, pal.accent, 2);
        String[] hl = k.wrapLines("预览期间只改内存不落盘：按 BACK 立即还原为该层级原设置；按 OK 才保存并对" + (cjk ? "中文汉字与标点" : "英文、字母与数字") + "生效。MENU 快速回到标准 0。", innerW - 88f, UiTokens.FS_CAPTION, 0, 2);
        float by = hl.length > 1 ? boxTop + 27f : boxTop + 38f;
        for (int i = 0; i < hl.length && i < 2; i++) k.txtBoxL(c, hl[i], innerL + 44f, by + i * 21f, innerW - 88f, UiTokens.FS_CAPTION, pal.label2, 0);

        drawBottomBar(k, c, pal, "左右微调 ±1   上下快调 ±2   MENU 标准 0   OK 保存   返回放弃", "实时预览中 · 未写盘", pal.glass);
    }

    /** 第 5 项：调色盘编辑器（实时预览卡 + 2D 饱和度×明度色板 + HSV 渐变滑条 + 4×4 精选预设色板）。 */
    private void drawFontColorEditor(CanvasKit k, Canvas c, SettingsState s, GuardState st, AppSettings prefs, Palette pal) {
        Params.Spec p = s.editParam;
        if (p == null) return;
        int lv = fontLevelOfKey(p.key);
        boolean cjkParam = p.key.contains("cjk_color");
        float x0 = CL, x1 = CL + 540f;
        float rx = x1 + 24f, rr = CR;

        int defTextCol = cjkParam ? pal.label : pal.label;
        int effColor = FontStyle.colorValue(appCtx != null ? appCtx : k.pal.appContext, lv, cjkParam, defTextCol, pal.light);

        // 1. 左上：实时预览卡（预览色 + 当前字号样式）
        drawGroupCard(k, c, pal, x0, 86f, x1, 246f, groupRadius(pal));
        k.txtBoxL(c, "实时颜色预览", x0 + 26f, 116f, 260f, UiTokens.FS_BODY, pal.label2, 1);
        k.txtBoxR(c, "深色对比保护已开", x1 - 26f, 116f, 240f, UiTokens.FS_CAPTION, pal.green, 1);
        String sample = cjkParam ? "流畅守护字体" : "Aa 0123 58%";
        float fsz = (cjkParam ? 32f : 34f) + FontStyle.sizeDelta(appCtx, lv, cjkParam);
        previewPaint.setShader(null);
        previewPaint.setColor(effColor);
        previewPaint.setTextSize(Math.max(16f, fsz));
        previewPaint.setTypeface(cjkParam ? FontStyle.cjkTypeface(appCtx, lv, 1) : FontStyle.latinTypeface(appCtx, lv, 1));
        previewPaint.setTextSkewX(cjkParam ? FontStyle.cjkSkewX(appCtx, lv) : 0f);
        previewPaint.setTextAlign(Paint.Align.LEFT);
        previewPaint.setStyle(Paint.Style.FILL);
        c.drawText(sample, x0 + 26f, 174f, previewPaint);

        String hexLabel = "def".equals(s.editColorVal) ? "跟随主题默认色" : ("HEX " + s.editColorVal.toUpperCase(java.util.Locale.ROOT));
        // 实际生效色圆点与 hex 文字间距 28px+
        k.circle(c, x0 + 36f, 210f, 10f, effColor);
        k.ring(c, x0 + 36f, 210f, 10f, 1.2f, pal.light ? 0x33000000 : 0x44FFFFFF);
        k.txtBoxL(c, hexLabel + "（样张已应用当前生效色）", x0 + 64f, 215f, x1 - x0 - 90f, UiTokens.FS_CAPTION, pal.label2, 0);

        // 2. 左下：2D 饱和度(横) × 明度(纵) 调色板
        drawGroupCard(k, c, pal, x0, 262f, x1, 518f, groupRadius(pal));
        k.txtBoxL(c, "二维调色板", x0 + 26f, 290f, 220f, UiTokens.FS_BODY, pal.label, 1);
        k.txtBoxR(c, "横轴饱和度 · 纵轴明度", x1 - 26f, 290f, 300f, UiTokens.FS_CAPTION, pal.label2, 0);
        float bx = x0 + 26f, by = 302f, bw = (x1 - x0) - 52f, bh = 192f;
        if (paletteBmp == null) {
            paletteBmp = Bitmap.createBitmap(160, 100, Bitmap.Config.ARGB_8888);
            lastPaletteHue = -1;
        }
        if (lastPaletteHue != s.editH) {
            lastPaletteHue = s.editH;
            for (int py = 0; py < 100; py++) {
                float v = 1f - py / 99f;
                for (int px = 0; px < 160; px++) {
                    float sat = px / 159f;
                    palettePx[py * 160 + px] = android.graphics.Color.HSVToColor(new float[]{s.editH, sat, v});
                }
            }
            paletteBmp.setPixels(palettePx, 0, 160, 0, 0, 160, 100);
        }
        if (paletteShader == null) paletteShader = new android.graphics.BitmapShader(paletteBmp, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP);
        barMat.reset();
        barMat.postScale(bw / 160f, bh / 100f);
        barMat.postTranslate(bx, by);
        paletteShader.setLocalMatrix(barMat);
        barShaderPaint.setShader(paletteShader);
        rf.set(bx, by, bx + bw, by + bh);
        c.drawRoundRect(rf, 14f, 14f, barShaderPaint);
        barShaderPaint.setShader(null);
        k.strokeRound(c, bx, by, bx + bw, by + bh, 14f, pal.light ? 0x22000000 : 0x33FFFFFF, 1.2f);
        float curX = bx + bw * (s.editS / 100f), curY = by + bh * (1f - s.editV / 100f);
        k.circle(c, curX, curY, 12.5f, 0xFFFFFFFF);
        k.circle(c, curX, curY, 9f, android.graphics.Color.HSVToColor(new float[]{s.editH, s.editS / 100f, s.editV / 100f}));
        k.ring(c, curX, curY, 12.5f, 2f, pal.accent);
        if (s.colorZone == 1 || s.colorZone == 2) k.focusRing(c, bx, by, bx + bw, by + bh, 14f, 0.85f);

        // 3. 左下信息卡：当前焦点调节项说明 + 当前预设色名称
        drawGroupCard(k, c, pal, x0, 534f, x1, 636f, groupRadius(pal));
        String[] zoneTips = {
                "当前项：色相 Hue（左右 ±4°，360° 彩虹循环）",
                "当前项：饱和度（左右 ±5%，色越纯越鲜艳）",
                "当前项：明度（左右 ±5%，最低 20% 防黑死）",
                "当前项：精选色板（左右循环选色，含主题默认）"
        };
        k.txtBoxL(c, zoneTips[s.colorZone], x0 + 26f, 570f, x1 - x0 - 52f, UiTokens.FS_BODY, pal.accent, 1);
        String selInfo = s.editPresetIdx == 0 && "def".equals(s.editColorVal) ? "当前色板选中：主题默认（跟随界面配色）"
                : ("HEX " + s.editColorVal.toUpperCase(java.util.Locale.ROOT) + " · 未按 OK 前不影响其他页面");
        k.txtBoxL(c, selInfo, x0 + 26f, 606f, x1 - x0 - 52f, UiTokens.FS_CAPTION, pal.label2, 0);

        // 4. 右上：三条渐变滑条（色相 / 饱和度 / 明度）
        drawGroupCard(k, c, pal, rx, 86f, rr, 392f, groupRadius(pal));
        if (hueGrad == null) {
            hueGrad = new android.graphics.LinearGradient(0f, 0f, 1f, 0f,
                    new int[]{0xFFFF0000, 0xFFFFFF00, 0xFF00FF00, 0xFF00FFFF, 0xFF0000FF, 0xFFFF00FF, 0xFFFF0000},
                    new float[]{0f, 1f/6f, 2f/6f, 3f/6f, 4f/6f, 5f/6f, 1f}, android.graphics.Shader.TileMode.CLAMP);
        }
        if (lastGradHue != s.editH || lastGradSat != s.editS || lastGradVal != s.editV) {
            lastGradHue = s.editH; lastGradSat = s.editS; lastGradVal = s.editV;
            satGrad = new android.graphics.LinearGradient(0f, 0f, 1f, 0f,
                    new int[]{android.graphics.Color.HSVToColor(new float[]{s.editH, 0f, s.editV / 100f}),
                              android.graphics.Color.HSVToColor(new float[]{s.editH, 1f, s.editV / 100f})},
                    null, android.graphics.Shader.TileMode.CLAMP);
            valGrad = new android.graphics.LinearGradient(0f, 0f, 1f, 0f,
                    new int[]{0xFF000000, android.graphics.Color.HSVToColor(new float[]{s.editH, s.editS / 100f, 1f})},
                    null, android.graphics.Shader.TileMode.CLAMP);
        }
        String[] barNames = {"色相 H", "饱和 S", "明度 V"};
        String[] barVals = {s.editH + "°", s.editS + "%", s.editV + "%"};
        android.graphics.LinearGradient[] grads = {hueGrad, satGrad, valGrad};
        float[] positions = {s.editH / 360f, s.editS / 100f, s.editV / 100f};
        float bL = rx + 108f, bR = rr - 30f;
        for (int i = 0; i < 3; i++) {
            float ty = 140f + i * 80f;
            k.txtBoxL(c, barNames[i], rx + 26f, ty + 5f, 80f, UiTokens.FS_BODY, s.colorZone == i ? pal.accent : pal.label, 1);
            k.txtBoxR(c, barVals[i], bR, ty - 23f, 120f, UiTokens.FS_CAPTION, valCol(pal), 0);
            barMat.reset();
            barMat.postScale(bR - bL, 20f);
            barMat.postTranslate(bL, ty - 10f);
            grads[i].setLocalMatrix(barMat);
            barShaderPaint.setShader(grads[i]);
            rf.set(bL, ty - 10f, bR, ty + 10f);
            c.drawRoundRect(rf, 10f, 10f, barShaderPaint);
            barShaderPaint.setShader(null);
            k.strokeRound(c, bL, ty - 10f, bR, ty + 10f, 10f, pal.light ? 0x1A000000 : 0x2EFFFFFF, 1f);
            float kx = bL + (bR - bL) * Colors.clamp01(positions[i]);
            k.circle(c, kx, ty, 14f, 0xFFFFFFFF);
            k.ring(c, kx, ty, 14f, 2.4f, pal.accent);
            k.ring(c, kx, ty, 8f, 1.5f, android.graphics.Color.HSVToColor(new float[]{s.editH, s.editS / 100f, s.editV / 100f}));
            if (s.colorZone == i) k.focusRing(c, bL - 6f, ty - 16f, bR + 6f, ty + 16f, 14f, 1f);
        }

        // 5. 右下：4×4 精选预设色板（第 0 个主题默认）
        drawGroupCard(k, c, pal, rx, 408f, rr, 636f, groupRadius(pal));
        k.txtBoxL(c, "精选色板 · 主题默认", rx + 24f, 436f, 320f, UiTokens.FS_BODY, pal.label, 1);
        k.txtBoxR(c, s.colorZone == 3 ? "左右循环选色中" : "上下切到色板行调节", rr - 24f, 436f, 230f, UiTokens.FS_CAPTION, s.colorZone == 3 ? pal.accent : pal.label2, 0);
        int n = FontStyle.PALETTE_PRESETS.length;
        float gL = rx + 24f, gR = rr - 24f, cellW = (gR - gL) / 4f;
        for (int idx = 0; idx < n; idx++) {
            int row = idx / 4, col = idx % 4;
            float cx = gL + cellW * (col + 0.5f), cy = 472f + row * 40f;
            String val = FontStyle.PALETTE_PRESETS[idx];
            if ("def".equals(val)) {
                k.circle(c, cx, cy, 12f, pal.glass ? (pal.light ? 0x99FFFFFF : 0x553A4254) : pal.card);
                k.ring(c, cx, cy, 12f, 1.6f, pal.accent);
                k.txtBoxC(c, "默", cx, cy + 4.5f, 18f, 11f, pal.accent, 2);
            } else {
                int sc = FontStyle.swatchColor(val, pal.light);
                k.circle(c, cx, cy, 12f, sc);
                k.ring(c, cx, cy, 12f, 1f, pal.light ? 0x24000000 : 0x38FFFFFF);
            }
            if (s.colorZone == 3 && s.editPresetIdx == idx) {
                k.focusRing(c, cx - 15f, cy - 15f, cx + 15f, cy + 15f, 15f, 1f);
            }
        }

        drawBottomBar(k, c, pal, "上下切调节项   左右调色/选色   MENU 默认色   OK 保存   返回放弃",
                "调节：" + new String[]{"色相", "饱和度", "明度", "色板"}[s.colorZone], pal.glass);
    }

    private String firstSentence(String desc) {
        if (desc == null) return "";
        String[] parts = desc.split("\n");
        return parts.length == 0 ? "" : parts[0];
    }

    private void drawChoiceEditor(CanvasKit k, Canvas c, SettingsState s, Palette pal, String catName, boolean glassParam, boolean liveWallpaperBg) {
        Params.Spec p = s.editParam;
        float groupTop;
        if (pal.glass) {
            drawHero(k, c, pal, 88f, 186f, catColor(pal, s.setCat), paramGlyph(p, s.setCat), p.title, p.sub);
            groupTop = 204f;
        } else {
            drawIos18LargeTitle(k, c, pal, p.title, p.sub);
            groupTop = 150f;
        }

        int n = p.choices.length;
        int visRows = Math.min(n, SettingsState.VISIBLE_CHOICES);
        float rowH = pal.glass ? 60f : 62f;
        s.layoutGroupTop = groupTop; s.layoutRowH = rowH; s.layoutStep = rowH;
        float cardBottom = groupTop + visRows * rowH;
        drawGroupCard(k, c, pal, CL, groupTop, CR, cardBottom);

        for (int v = 0; v < visRows - 1; v++) {
            int i = s.choiceScroll + v;
            if (i + 1 < n) drawSeparator(k, c, pal, CL + 32f, groupTop + (v + 1) * rowH);
        }
        float cPillCy = s.choiceSelY > 0f ? s.choiceSelY
                : (groupTop + Math.max(0, s.choiceIdx - s.choiceScroll) * rowH + rowH / 2f);
        drawSelPill(k, c, pal, cPillCy, rowH, 10f);

        for (int v = 0; v < visRows; v++) {
            int i = s.choiceScroll + v;
            if (i >= n) break;
            float y = groupTop + v * rowH, cy = y + rowH / 2f;
            boolean sel = i == s.choiceIdx;
            boolean isColorOpt = p.key.contains("color");
            float textLeft = isColorOpt ? CL + 64f : CL + 38f;
            if (isColorOpt) {
                int sw = FontStyle.swatchColor(p.choices[i], pal.light);
                if (sw == 0) {
                    k.circle(c, CL + 46f, cy, 9f, pal.card);
                    k.ring(c, CL + 46f, cy, 9f, 1.6f, pal.label2);
                    k.circle(c, CL + 46f, cy, 4f, pal.accent);
                } else {
                    k.circle(c, CL + 46f, cy, 9.5f, sw);
                    k.ring(c, CL + 46f, cy, 9.5f, 1f, Colors.withAlpha(0xFF000000, 40));
                }
            }
            float optSize = p.key.endsWith("_size") ? (UiTokens.FS_TITLE + FontStyle.deltaForSizeValue(p.choices[i])) : UiTokens.FS_TITLE;
            k.txtBoxL(c, p.choiceLabels[i], textLeft, cy + 6.5f, CR - 170f - textLeft, optSize, pal.label, 1);
            if (sel) k.checkmark(c, CR - 44f, cy, pal.label);
        }

        String desc = p.choiceDescs != null && s.choiceIdx < p.choiceDescs.length ? p.choiceDescs[s.choiceIdx] : "";
        float textMaxW = CW - (n > SettingsState.VISIBLE_CHOICES ? 210f : 44f);
        String[] fl = k.wrapLines(desc, textMaxW, UiTokens.FS_CAPTION, 0, 2);
        float fyStart = fl.length > 1 ? (cardBottom + 30f) : (cardBottom + 36f);
        for (int i = 0; i < fl.length && i < 2; i++) {
            k.txtBoxL(c, fl[i], CL + 6f, fyStart + i * 22f, textMaxW, UiTokens.FS_CAPTION, pal.label2, 0);
        }
        if (n > SettingsState.VISIBLE_CHOICES) {
            k.txtBoxR(c, "第 " + (s.choiceIdx + 1) + " / " + n + " 个", CR - 20f, fyStart, 170f, UiTokens.FS_CAPTION, valCol(pal), 0);
        }
        drawBottomBar(k, c, pal, "上下键 选择选项   OK 保存选择   返回键 放弃修改", s.saving ? "正在保存…" : "方向键选择", false);
    }

    // ---------- Wallpaper Thumbnail Gallery (PAGE_WALL, continuous smooth scroll) ----------

    private static final float TW_ = 320f, TH_ = 180f;

    /** 用缓存 BitmapShader + drawRoundRect 画圆角缩略图（避免 clipPath 在软件快照 Canvas 上触发蒙版光栅化）。 */
    private void drawRoundedThumb(Canvas c, Bitmap bm, float x, float y, float w, float h, float rad) {
        android.graphics.BitmapShader sh = thumbShaders.get(bm);
        if (sh == null) {
            if (thumbShaders.size() > 48) thumbShaders.clear();
            sh = new android.graphics.BitmapShader(bm, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP);
            thumbShaders.put(bm, sh);
        }
        float scale = Math.max(w / bm.getWidth(), h / bm.getHeight());
        thumbMat.reset();
        thumbMat.postScale(scale, scale);
        thumbMat.postTranslate(x + (w - bm.getWidth() * scale) * 0.5f, y + (h - bm.getHeight() * scale) * 0.5f);
        sh.setLocalMatrix(thumbMat);
        thumbShaderPaint.setShader(sh);
        rf.set(x, y, x + w, y + h);
        c.drawRoundRect(rf, rad, rad, thumbShaderPaint);
        thumbShaderPaint.setShader(null);
    }

    private void drawWallpaperGallery(CanvasKit k, Canvas c, SettingsState s, AppSettings prefs, Palette pal) {
        if (pal.glass) {
            k.backCircle(c, 56f, 41f, 27f, false);
        } else {
            k.p.setShader(null); k.p.setStyle(Paint.Style.STROKE);
            k.p.setStrokeWidth(2.6f); k.p.setStrokeCap(Paint.Cap.ROUND); k.p.setStrokeJoin(Paint.Join.ROUND); k.p.setColor(pal.label);
            k.path.reset(); k.path.moveTo(64f, 34f); k.path.lineTo(55f, 43f); k.path.lineTo(64f, 52f);
            c.drawPath(k.path, k.p);
            k.p.setStrokeCap(Paint.Cap.BUTT); k.p.setStrokeJoin(Paint.Join.MITER); k.p.setStyle(Paint.Style.FILL);
            k.txt(c, "外观", 70f, 49f, 15f, pal.label, 1);
        }

        // 分组切换：iOS 分段控件风格玻璃底轨 + 柔滑浅色选中滑块（去掉突兀深蓝整块胶囊）
        float tabX = s.wpTabX >= 0f ? s.wpTabX : SettingsState.wpTabLeft(s.wpGroup);
        float trackL = SettingsState.wpTabLeft(0) - 4f;
        float trackR = SettingsState.wpTabLeft(Wallpapers.GROUP_NAMES.length - 1) + SettingsState.WP_TAB_W + 4f;
        k.round(c, trackL, 18f, trackR, 64f, UiTokens.R_FULL, pal.glass ? (pal.light ? 0x5CFFFFFF : 0x40262C3A) : pal.segTrack);
        k.round(c, tabX, 21f, tabX + SettingsState.WP_TAB_W, 61f, UiTokens.R_FULL, pal.glass ? (pal.light ? 0xF2FFFFFF : 0xCC5A6275) : pal.segSel);
        for (int g = 0; g < Wallpapers.GROUP_NAMES.length; g++) {
            float tx0 = SettingsState.wpTabLeft(g);
            float near = Colors.clamp01(1f - Math.abs(tabX - tx0) / (SettingsState.WP_TAB_W * 0.9f));
            int tcol = Colors.blend(pal.label2, pal.label, near);
            k.txtBoxC(c, Wallpapers.GROUP_NAMES[g], tx0 + SettingsState.WP_TAB_W / 2f, 47.5f, SettingsState.WP_TAB_W - 20f, UiTokens.FS_BODY, tcol, 1);
        }
        if (s.wpZone == 0) {
            k.focusRing(c, tabX, 21f, tabX + SettingsState.WP_TAB_W, 61f, UiTokens.R_FULL, 1f);
        }

        // Top-right 扫码传壁纸 button (glass capsule instead of heavy black pill)
        float bl = 992f, br = 1216f;
        if (pal.glass) k.card(c, bl, 18f, br, 64f, UiTokens.R_FULL);
        else k.round(c, bl, 18f, br, 64f, UiTokens.R_FULL, pal.groupCard);
        k.txtBoxC(c, "+ 扫码传壁纸", (bl + br) / 2f, 47.5f, br - bl - 24f, UiTokens.FS_BODY, pal.accent, 1);
        if (s.wpZone == 2) k.focusRing(c, bl, 18f, br, 64f, UiTokens.R_FULL, 1f);

        int count = Wallpapers.countOf(s.wpGroup);
        if (count == 0) {
            drawGroupCard(k, c, pal, CL, 150f, CR, 556f);
            k.txtBoxC(c, "「自定义」分组还是空的", 640f, 290f, CW - 120f, 24f, pal.label, 2);
            k.txtBoxC(c, "扫码上传手机里的照片，传完会自动加入这一组，并立即在电视上预览", 640f, 336f, CW - 120f, 15f, valCol(pal), 0);
            k.round(c, 490f, 396f, 790f, 452f, 26f, pal.focusRing);
            k.txtBoxC(c, "OK 打开扫码传壁纸", 640f, 430f, 280f, 16f, pal.light ? 0xFFFFFFFF : 0xFF141418, 1);
            drawBottomBar(k, c, pal, "按 OK 打开扫码上传   左右键在分组标签间切换   返回 " + (s.wallReturnPage == SettingsState.PAGE_MAIN ? "回主界面" : (s.wallReturnPage == SettingsState.PAGE_UPLOAD ? "回扫码页" : "回设置")), "本组 0 张", true);
            return;
        }

        float rowOff = s.currentWpRowOffset();
        // Queue visible thumbnails for background decode (never decode 1920x1080 on UI thread)
        if (reqIdsBuf.length < count + 8) reqIdsBuf = new String[count + 16];
        java.util.Arrays.fill(reqIdsBuf, null);
        for (int i = 0; i < count; i++) reqIdsBuf[i] = Wallpapers.idAt(s.wpGroup, i);
        Wallpapers.requestThumbsAsync(appCtx, reqIdsBuf, (int) TW_, (int) TH_);

        int cs = c.save();
        c.clipRect(108f, 116f, 1172f, 604f);
        for (int idx = 0; idx < count; idx++) {
            int row = idx / 3, col = idx % 3;
            float x = 124f + col * 356f, y = 132f + (row - rowOff) * 238f;
            if (y > 620f || y + 228f < 110f) continue;
            String wpId = Wallpapers.idAt(s.wpGroup, idx);
            boolean active = wpId.equals(prefs.glassWallpaper);
            float rad = pal.glass ? 22f : 14f;

            k.round(c, x + 2f, y + 6f, x + TW_ + 2f, y + TH_ + 10f, rad, 0x12000000);
            Bitmap bm = Wallpapers.peekThumb(appCtx, wpId, (int) TW_, (int) TH_);
            if (bm != null && !bm.isRecycled()) {
                drawRoundedThumb(c, bm, x, y, TW_, TH_, rad);
            } else {
                k.round(c, x, y, x + TW_, y + TH_, rad, pal.light ? 0xD8E8ECF5 : 0xFF2A3040);
                k.txtBoxC(c, "载入中…", cxSafe(x), y + TH_ / 2f + 5f, TW_ - 20f, 12f, pal.label2, 1);
            }
            k.strokeRound(c, x, y, x + TW_, y + TH_, rad, pal.light ? 0x1A000000 : 0x26FFFFFF, 1f);

            // Applied wallpaper: neutral dark check badge only (no extra blue ring)
            if (active) {
                float bx = x + TW_ - 18f, by = y + 18f;
                k.circle(c, bx, by, 13f, 0xF2FFFFFF);
                k.circle(c, bx, by, 11f, pal.focusRing);
                k.checkmark(c, bx - 0.5f, by - 0.5f, pal.light ? 0xFFFFFFFF : 0xFF141418);
            }

            // Name capsule with dark label on clean frosted plate (always high contrast)
            String label = Wallpapers.labelOf(wpId);
            float lw = Math.min(TW_, k.measure(label, UiTokens.FS_CAPTION, 0) + 32f);
            float cx = x + TW_ / 2f;
            float py0 = y + TH_ + 18f, py1 = py0 + 32f; // uniform 18px below thumb -> always clears focus ring outer bottom
            k.round(c, cx - lw / 2f, py0, cx + lw / 2f, py1, UiTokens.R_FULL, pal.light ? 0xD9FFFFFF : 0xD922262E);
            k.txtBoxC(c, label, cx, (py0 + py1) / 2f + 5f, lw - 16f, UiTokens.FS_CAPTION, pal.label, active ? 2 : 0);
        }
        c.restoreToCount(cs);

        // Smooth gliding focus frame: inner white hairline + outer charcoal ring (visible on light & dark thumbs)
        if (s.wpZone == 1) {
            float fx = s.wpFocusCx > 0f ? s.wpFocusCx : (124f + (s.wpIdx % 3) * 356f + TW_ / 2f);
            float fy = s.wpFocusCy > 0f ? s.wpFocusCy : (132f + (s.wpIdx / 3) * 238f + TH_ / 2f);
            float w = TW_ + 12f, h = TH_ + 12f;
            k.focusRing(c, fx - w / 2f, fy - h / 2f, fx + w / 2f, fy + h / 2f, 24f, 1f);
        }

        // Row position dots between grid and bottom bar (shows current scroll band across all 10 items)
        int rows = Math.max(1, (count + 2) / 3);
        for (int r = 0; r < rows; r++) {
            float dx = 640f + (r - (rows - 1) * 0.5f) * 22f;
            boolean on = Math.abs(r - rowOff) < 1.1f;
            k.round(c, dx - (on ? 9f : 3.5f), 626f, dx + (on ? 9f : 3.5f), 632f, 3f,
                    Colors.withAlpha(pal.label, on ? 230 : 70));
        }

        String hint = s.wpZone == 2 ? "按 OK 打开扫码传壁纸   方向键返回分组标签"
                : (s.wpZone == 0 ? "左右键 切换分组   OK/下键 选壁纸   上键 去扫码上传" : "方向键浏览壁纸   OK 应用壁纸   上键回分组标签");
        drawBottomBar(k, c, pal, hint + (s.wallReturnPage != SettingsState.PAGE_SETTINGS ? "  返回回原页" : ""), "本组 " + count + " 张，第 " + (s.wpIdx + 1) + " 张", true);
    }

    private static float cxSafe(float x) { return x + TW_ / 2f; }

    // ---------- Home Cards Customizer (PAGE_CARDS) ----------

    private void drawCardsEditor(CanvasKit k, Canvas c, SettingsState s, AppSettings prefs, Palette pal, ScreenModel model) {
        drawBackChrome(k, c, pal, pal.glass ? null : "返回", "");
        k.txtBoxL(c, "自定义主页卡片", CL, 114f, CW, UiTokens.FS_HEADLINE, pal.label, 2);
        k.txtBoxL(c, "左右键选择卡槽，上下键或 OK 更换该卡片的指标内容，实时预览并保存", CL, 152f, CW, 14f, valCol(pal), 0);

        float t = 184f, h = 188f, w = SettingsState.CARD_ED_W;
        float rad = pal.glass ? 26f : 16f;
        int trackCol = pal.glass ? (pal.light ? 0x2E3C3C43 : 0x38FFFFFF) : pal.trackOff;

        boolean cardsDirty = model != lastEditModel;
        for (int i = 0; i < 4; i++) if (prefs.homeCards[i] != lastEditTypes[i]) cardsDirty = true;
        if (cardsDirty) {
            for (int i = 0; i < 4; i++) { cachedEditCards[i] = model.cardForType(prefs.homeCards[i]); lastEditTypes[i] = prefs.homeCards[i]; }
            lastEditModel = model;
        }

        for (int i = 0; i < 4; i++) {
            float x = SettingsState.cardEditorLeft(i);
            k.card(c, x, t, x + w, t + h, rad);
            ScreenModel.CardData cd = cachedEditCards[i];
            int barCol = cd.barKind == 2 ? pal.orange : pal.accent;
            k.txtBoxL(c, cd.label, x + 20f, t + 32f, 130f, 14f, pal.label2, 1);
            k.txtBoxR(c, cd.rightTop, x + w - 20f, t + 32f, 112f, 12.5f, valCol(pal), 1);
            k.valueUnit(c, cd.val, cd.unit, x + 20f, t + 88f, 38f, 17f, pal.label, pal.label2, x + w - 18f);
            k.round(c, x + 20f, t + 106f, x + w - 20f, t + 112f, 3f, trackCol);
            if (cd.ratio > 0.005f) k.round(c, x + 20f, t + 106f, x + 20f + Math.max(4f, (w - 40f) * cd.ratio), t + 112f, 3f, barCol);
            k.txtBoxL(c, cd.sub, x + 20f, t + 140f, w - 40f, 12.5f, pal.label2, 0);
            k.txtBoxL(c, "卡片槽 " + (i + 1), x + 20f, t + 170f, w - 40f, 12f, valCol(pal), 1);
        }

        float cardFocusX = s.cardFocusX > 0f ? s.cardFocusX : (SettingsState.cardEditorLeft(s.cardSlot) + w / 2f);
        k.focusRing(c, cardFocusX - w / 2f, t, cardFocusX + w / 2f, t + h, rad, 1f);

        // Available metric catalog card (2 rows x 4 chips, highlights the metric currently in edited slot)
        float boxT = 400f, boxB = 624f;
        drawGroupCard(k, c, pal, CL, boxT, CR, boxB, pal.glass ? 28f : 16f);
        int curType = prefs.homeCards[s.cardSlot];
        k.txtBoxL(c, "指标卡片库", CL + 24f, boxT + 34f, 560f, UiTokens.FS_BODY, pal.label, 2);
        k.txtBoxR(c, "当前卡片槽 " + (s.cardSlot + 1) + " 正在显示：" + ScreenModel.CARD_CATALOG[curType],
                CR - 24f, boxT + 34f, 520f, 13.5f, pal.label2, 1);

        for (int m = 0; m < ScreenModel.CARD_TYPES; m++) {
            int col = m % 4, row = m / 4;
            float cw = SettingsState.CARD_ED_W; // exact same columns as top preview cards
            float x = SettingsState.cardEditorLeft(col), y = boxT + 50f + row * 82f;
            boolean on = m == curType;
            if (on) {
                k.round(c, x, y, x + cw, y + 70f, 18f, pal.glass ? (pal.light ? 0xB8FFFFFF : 0x48323846) : 0xFFE9E9EE);
                k.strokeRound(c, x, y, x + cw, y + 70f, 18f, Colors.withAlpha(pal.focusRing, 80), 1.2f);
            } else {
                k.round(c, x, y, x + cw, y + 70f, 18f, pal.glass ? (pal.light ? 0x2EFFFFFF : 0x22FFFFFF) : pal.card2);
            }
            k.txtBoxL(c, ScreenModel.CARD_CATALOG[m], x + 18f, y + 30f, cw - 32f, 16f, pal.label, on ? 4 : 1);
            k.txtBoxL(c, on ? "当前卡片正在显示" : "点按上下键即可换入", x + 18f, y + 54f, cw - 32f, 12f, valCol(pal), 0);
        }

        drawBottomBar(k, c, pal, "左右键 选卡槽   上下键 / OK 换指标   返回键 保存退出", "实时自动保存", pal.glass);
    }

    // ---------- LAN QR Upload Page (PAGE_UPLOAD) ----------

    private final Path qrUnitPath = new Path();
    private final Paint qrPaint = new Paint(); // no anti-alias -> crisp square QR modules

    private void drawUploadPage(CanvasKit k, Canvas c, SettingsState s, AppSettings prefs, Palette pal) {
        boolean validQr = lanRunning && lanUrl.length() > 0 && lanUrl.startsWith("http://") && !lanUrl.contains("<");
        if (validQr && (!lanUrl.equals(qrCacheUrl) || qrCache == null)) {
            qrCache = QrCode.encode(lanUrl);
            qrCacheUrl = lanUrl;
            qrUnitPath.reset();
            for (int y = 0; y < qrCache.length; y++) {
                for (int x = 0; x < qrCache.length; x++) {
                    if (qrCache[y][x]) qrUnitPath.addRect(x, y, x + 1f, y + 1f, Path.Direction.CW);
                }
            }
        }

        drawBackChrome(k, c, pal, pal.glass ? null : "返回上级", "");

        float ql = CL, qr = 548f;
        drawGroupCard(k, c, pal, ql, 96f, qr, 632f, pal.glass ? 32f : 16f);
        float side = 352f, qx = (ql + qr - side) / 2f, qy = 134f;
        if (validQr && qrCache != null) {
            k.round(c, qx, qy, qx + side, qy + side, 22f, 0xFFFFFFFF);
            int n = qrCache.length;
            float totalMods = n + 8f, scalePx = side / totalMods;
            float ox = qx + 4f * scalePx, oy = qy + 4f * scalePx;
            qrPaint.setColor(0xFF111114);
            int sc = c.save();
            c.translate(ox, oy);
            c.scale(scalePx, scalePx);
            c.drawPath(qrUnitPath, qrPaint);
            c.restoreToCount(sc);
            k.txtBoxC(c, "用手机相机 / 微信 扫一扫", (ql + qr) / 2f, qy + side + 44f, side + 20f, 17f, pal.label, 4);
            String displayUrl = lanUrl;
            int qm = displayUrl.indexOf("?t=");
            if (qm > 0) displayUrl = displayUrl.substring(0, qm);
            k.txtBoxC(c, displayUrl, (ql + qr) / 2f, qy + side + 74f, side + 20f, 14f, pal.label2, 1);
        } else {
            k.circle(c, ql + (qr - ql) / 2f, qy + 110f, 42f, pal.orangeSoft);
            k.txtBoxC(c, "!", ql + (qr - ql) / 2f, qy + 125f, 60f, 40f, pal.orange, 4);
            k.txtBoxC(c, "上传服务暂不可用", (ql + qr) / 2f, qy + 205f, side, 22f, pal.label, 4);
            String[] el = k.wrapLines("17890–17895 端口均被占用或未获取到局域网 IP。\n请关闭占用端口的应用，或检查电视网络连接。", side, 14f, 0, 2);
            for (int i = 0; i < el.length; i++) k.txtBoxC(c, el[i], ql + (qr - ql) / 2f, qy + 240f + i * 24f, side, 13.5f, pal.label2, 0);
            k.round(c, qx + 30f, qy + 300f, qx + side - 30f, qy + 352f, 26f, pal.accent);
            k.txtBoxC(c, "按方向键「上」重试开启", ql + (qr - ql) / 2f, qy + 332f, side - 40f, 16f, 0xFFFFFFFF, 4);
        }

        // Right steps & status
        float rx = qr + 32f, rr = CR;
        k.txtBoxL(c, "局域网扫码传壁纸", rx, 128f, rr - rx, 28f, pal.label, 2);
        k.circle(c, rx + 6f, 158f, 4.5f, lanRunning ? pal.green : pal.red);
        k.txtBoxL(c, lanRunning ? (lanStatusText + "，同一局域网直连") : lanStatusText, rx + 20f, 163f, rr - rx - 24f, UiTokens.FS_BODY, lanRunning ? pal.label : pal.red, 0);

        drawGroupCard(k, c, pal, rx, 182f, rr, 384f, pal.glass ? 28f : 16f);
        String[] steps = {
                "手机连接与这台电视相同的 Wi-Fi（不要用流量访问）",
                "用相机或微信扫码，在网页里点击「选择照片」可多选",
                "传完立即在电视上预览，并自动归入「自定义」壁纸组"
        };
        for (int i = 0; i < 3; i++) {
            float cy = 222f + i * 58f;
            k.circle(c, rx + 36f, cy - 5f, 13f, pal.accent);
            k.txtBoxC(c, String.valueOf(i + 1), rx + 36f, cy - 0.5f, 20f, 13f, pal.light ? 0xFFFFFFFF : 0xFF141418, 4);
            k.txtBoxL(c, steps[i], rx + 62f, cy, rr - rx - 86f, 15f, pal.label, 1);
        }

        // Live upload confirmation card (no filesystem list/sort on draw)
        drawGroupCard(k, c, pal, rx, 400f, rr, 536f, pal.glass ? 28f : 16f);
        int cCount = Wallpapers.countOf(3);
        if (cCount > 0) {
            String latest = Wallpapers.idAt(3, 0);
            if (reqIdsBuf.length < 1) reqIdsBuf = new String[8];
            reqIdsBuf[0] = latest;
            for (int i = 1; i < reqIdsBuf.length; i++) reqIdsBuf[i] = null;
            Wallpapers.requestThumbsAsync(appCtx, reqIdsBuf, 172, 96);
            float tx = rx + 20f, ty = 416f, tw = 172f, th = 96f;
            Bitmap bm = Wallpapers.peekThumb(appCtx, latest, (int) tw, (int) th);
            if (bm != null && !bm.isRecycled()) drawRoundedThumb(c, bm, tx, ty, tw, th, 14f);
            k.txtBoxL(c, "最新壁纸已就绪", tx + tw + 20f, ty + 34f, rr - (tx + tw + 20f) - 20f, 17f, pal.label, 4);
            k.txtBoxL(c, "本次已传 " + s.upSessionCount + " 张，自定义组共 " + cCount + " 张", tx + tw + 20f, ty + 64f, rr - (tx + tw + 20f) - 20f, UiTokens.FS_CAPTION, pal.label2, 0);
        } else {
            k.txtBoxL(c, "等待手机扫码上传…", rx + 26f, 456f, rr - rx - 52f, 18f, pal.label, 4);
            k.txtBoxL(c, "上传成功后这里会立刻出现缩略图，电视背景也会实时换新", rx + 26f, 492f, rr - rx - 52f, 13.5f, valCol(pal), 0);
        }

        // Two focusable buttons aligned exactly to the card column width (no right overflow)
        float availW = rr - rx, bw = (availW - 20f) * 0.5f, b0L = rx, b1L = rx + bw + 20f, bt = 560f, bb = 626f;
        k.round(c, b0L, bt, b0L + bw, bb, 22f, pal.focusRing);
        k.txtBoxC(c, "查看自定义壁纸", b0L + bw / 2f, bt + 41f, bw - 24f, 16f, pal.light ? 0xFFFFFFFF : 0xFF141418, 4);
        if (pal.glass) k.card(c, b1L, bt, b1L + bw, bb, 22f);
        else k.round(c, b1L, bt, b1L + bw, bb, 22f, pal.groupCard);
        k.txtBoxC(c, s.upReturnPage == PAGE_MAIN_REF ? "返回主界面" : "返回上级", b1L + bw / 2f, bt + 41f, bw - 24f, 16f, pal.label, 1);

        // Ring color blends white (around dark primary button) -> charcoal (around light secondary button) while sliding
        float uAnim = s.upBtnAnim >= 0f ? s.upBtnAnim : s.upBtn;
        float ringL = b0L + (b1L - b0L) * uAnim - 6f;
        k.strokeRound(c, ringL - 1.5f, bt - 7.5f, ringL + bw + 13.5f, bb + 7.5f, 28.5f,
                Colors.withAlpha(0xFF000000, (int) ((1f - uAnim) * 90f)), 1f);
        int ringCol = Colors.blend(0xFFF5F5F7, pal.focusRing, uAnim);
        k.strokeRound(c, ringL, bt - 6f, ringL + bw + 12f, bb + 6f, 27f, ringCol, 2.8f);

        drawBottomBar(k, c, pal, "左右键切换按钮   OK 执行   上键重试服务   返回键离开（自动关闭端口）",
                "本次已接收 " + s.upSessionCount + " 张", pal.glass);
    }

    private static final int PAGE_MAIN_REF = SettingsState.PAGE_MAIN;

    // ---------- Whitelist & Report ----------

    private void drawWhitelist(CanvasKit k, Canvas c, SettingsState s, GuardState st, Palette pal) {
        drawBackChrome(k, c, pal, pal.glass ? null : "安全与诊断", "第 2 级，多选");
        drawHero(k, c, pal, 92f, 204f, pal.green, Icons.SHIELD, "自定义保护名单",
                "勾选后永不参与 Shizuku 清理与大户定位；默认保护 Aerial、AirPlay 与代理。系统核心、Shizuku 与当前前台始终排除。");

        float groupTop = 220f;
        float rowH = 56f, vis = SettingsState.VISIBLE_WL;
        float cardBottom = groupTop + rowH * vis;
        drawGroupCard(k, c, pal, CL, groupTop, CR, cardBottom);

        if (!s.wlLoaded) {
            k.txtBoxC(c, s.wlLoadFailed ? "未获取到应用列表，按 OK 键重试加载" : "正在后台读取已安装应用列表…", 640f, 360f, CW - 80f, 17f, s.wlLoadFailed ? pal.accent : pal.label2, 1);
        } else if (s.wlApps.size() == 0) {
            k.txtBoxC(c, "暂无可列出的应用，按 OK 键重新加载", 640f, 360f, CW - 80f, 16f, pal.label2, 1);
        } else {
            for (int v = 0; v < vis - 1; v++) {
                if (s.wlScroll + v + 1 < s.wlApps.size()) drawSeparator(k, c, pal, CL + 70f, groupTop + (v + 1) * rowH);
            }
            float wlCy = s.wlSelY > 0f ? s.wlSelY : (groupTop + (s.wlFocus - s.wlScroll) * rowH + rowH / 2f);
            drawSelPill(k, c, pal, wlCy, rowH, 10f);
            for (int v = 0; v < vis; v++) {
                int idx = s.wlScroll + v;
                if (idx >= s.wlApps.size()) break;
                String[] app = s.wlApps.get(idx);
                boolean checked = s.wlExtra.contains(app[0]);
                boolean focus = idx == s.wlFocus;
                float y = groupTop + v * rowH, cy = y + rowH / 2f;

                float iconSz = 30f, iconLeft = CL + 20f;
                Icons.iconSquare(k, c, iconLeft + iconSz / 2f, cy, iconSz, checked ? pal.accent : 0xFF8E8E93, Icons.SHIELD);
                float textLeft = CL + 72f;
                k.txtBoxL(c, app[1], textLeft, cy + 5.5f, 468f, 15.5f, pal.label, focus ? 1 : 0);
                String pkg = app[0] + ("1".equals(app[2]) ? "    系统" : "");
                k.txtBoxL(c, pkg, 616f, cy + 5f, 500f, 12f, valCol(pal), 0);
                if (checked) k.checkmark(c, CR - 44f, cy, pal.accent);
            }
        }

        int fCol = pal.label2;
        boolean hasErr = s.wlLastError != null && s.wlLastError.length() > 0;
        String status = hasErr ? s.wlLastError : (s.wlSyncing ? "正在同步到守护配置…" : (s.wlDirty ? "已修改  停止操作后自动保存" : "改动已保存并生效"));
        int statusCol = hasErr ? pal.red : (s.wlSyncing ? pal.accent : fCol);
        k.txtBoxL(c, status, CL + 10f, cardBottom + 30f, 790f, 13f, statusCol, hasErr ? 2 : 1);
        k.txtBoxR(c, "已勾选 " + s.wlExtra.size() + " 个   第 " + (s.wlApps.size() == 0 ? 0 : s.wlFocus + 1) + " / " + s.wlApps.size() + " 个",
                CR - 8f, cardBottom + 30f, 360f, 12.5f, fCol, 1);

        drawBottomBar(k, c, pal, "OK 勾选/取消   左右翻页   返回自动保存回上级", "自动同步  精确回执", true);
    }

    private void drawReport(CanvasKit k, Canvas c, SettingsState s, Palette pal) {
        int total = SettingsState.lineCount(s.reportText);
        drawBackChrome(k, c, pal, pal.glass ? null : "安全与诊断", "只读报告");
        if (pal.glass) {
            drawHero(k, c, pal, 92f, 180f, pal.accent, Icons.DOC, "运行诊断报告", "包含当前生效阈值、实时指标与最近 25 条守护日志。");
        } else {
            drawIos18LargeTitle(k, c, pal, "运行诊断报告", "包含当前生效阈值、实时指标与最近守护日志");
        }
        float top = pal.glass ? 196f : 150f, bottom = 636f;
        drawGroupCard(k, c, pal, CL, top, CR, bottom);
        String[] lines = s.reportText.split("\n"); // default discards trailing empty tokens -> last real line reachable
        int maxLines = SettingsState.VISIBLE_REPORT;
        float step = (bottom - top - 30f) / maxLines;
        float leftX = CL + 24f, rightX = CR - 24f;
        int cs = c.save();
        c.clipRect(leftX, top + 4f, rightX, bottom - 6f);
        for (int i = 0; i < maxLines; i++) {
            int idx = s.reportScroll + i;
            if (idx >= lines.length) break;
            String ln = lines[idx];
            if (s.reportCol < ln.length()) ln = ln.substring(s.reportCol); else ln = "";
            boolean hdr = ln.startsWith("===") || (ln.startsWith("C2 GUARD") || ln.startsWith("SHIELD GUARD") || ln.startsWith("TV GUARD")) || (s.reportCol == 0 && lines[idx].startsWith("==="));
            k.txtBoxL(c, ln, leftX, top + 26f + i * step, rightX - leftX, hdr ? 13f : 13f, hdr ? pal.accent : pal.label, hdr ? 4 : 0);
        }
        c.restoreToCount(cs);

        drawBottomBar(k, c, pal, "↑↓ 行滚动   ←→ 横向查看长行   OK 翻页（每 15 秒自动刷新）",
                (s.reportCol > 0 ? ("横移 " + s.reportCol + "  ") : "") + "第 " + (total == 0 ? 0 : s.reportScroll + 1) + "–" + Math.min(total, s.reportScroll + maxLines) + " / " + total + " 行", pal.glass);
    }
}
