package com.kmdgc.c2guard;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;

/**
 * 官方外观调色板与液态玻璃光学引擎（v5.3 光效升级版）：
 * - 双层磨砂模糊插值：浓度越低背景越清澈（中模糊为主），浓度越高叠加重磨砂模糊越浓，连续过渡。
 * - 四层柔和漫射阴影（无外硬边）+ 顶部内透光渐变带（sheen）+ 左上主光折射亮弧（key light）+
 *   右下反弹光（bounce light）+ 基础斜向高光描边 + 外圈折射细线。
 * - 所有 Shader 与 Matrix 均在参数变化时预建、绘制时用单位矩阵映射到卡片矩形，绘制循环零对象分配。
 */
final class Palette {
    boolean glass = false;
    boolean light = false;
    String uiStyle = Themes.IOS18;
    int glassDensity = 65;
    int glassHighlight = 70;
    /** 主页背景壁纸实时模糊百分比：0% = 清晰壁纸原图，100% = 重度模糊（仅影响背景壁纸，不影响玻璃卡片磨砂浓度）。 */
    int wallpaperBlur = 20;

    int bg, card, card2, segTrack, segSel, sep, label, label2, label3;
    int accent, green, orange, red, purple, pink, teal, indigo, yellow;
    int accentSoft, greenSoft, orangeSoft, redSoft, cardStroke, specularTop, trackOff, modalScrim;
    int chevron, valueLabel, rowHi;
    int groupBg, groupCard, groupSep;
    int focusRing;

    Typeface tfLight = UiTokens.typeface(0);
    Typeface tfRegular = UiTokens.typeface(0);
    Typeface tfMedium = UiTokens.typeface(1);
    Typeface tfSemi = UiTokens.typeface(4);
    Typeface tfBold = UiTokens.typeface(2);

    android.content.Context appContext = null;

    private static final int BW = 640, BH = 360, FW = 1280, FH = 720;
    private final Bitmap glassBg = Bitmap.createBitmap(BW, BH, Bitmap.Config.ARGB_8888);
    private final Bitmap wallSharp = Bitmap.createBitmap(FW, FH, Bitmap.Config.ARGB_8888);
    private final Bitmap wallSharpPrev = Bitmap.createBitmap(FW, FH, Bitmap.Config.ARGB_8888);
    private final Canvas wallSharpPrevCanvas = new Canvas(wallSharpPrev);
    private final Bitmap[] bgBlurLv = {
            Bitmap.createBitmap(BW, BH, Bitmap.Config.ARGB_8888),
            Bitmap.createBitmap(BW, BH, Bitmap.Config.ARGB_8888),
            Bitmap.createBitmap(BW, BH, Bitmap.Config.ARGB_8888)
    };
    private final Paint bgLayerPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Bitmap glassBgPrev = Bitmap.createBitmap(BW, BH, Bitmap.Config.ARGB_8888);
    private final Canvas glassBgPrevCanvas = new Canvas(glassBgPrev);
    final Bitmap glassBgBlur = Bitmap.createBitmap(BW, BH, Bitmap.Config.ARGB_8888);
    private String glassBgKey = "";

    // Wallpaper crossfade (1 = settled on current wallpaper) & smoothed glass density for 60fps slider morph
    float wpFade = 1f;
    float densAnim = -1f;

    private android.graphics.BitmapShader blurShader;
    private Paint blurShaderPaint;
    private final Matrix shaderMat = new Matrix();

    // Lazily allocated O(N) blur buffers (reused across wallpaper switches, no per-frame allocation)
    private int[] blurA = null, blurB = null;
    private final long[] blurPR = new long[BW + 1], blurPG = new long[BW + 1], blurPB = new long[BW + 1];
    private final long[] blurVR = new long[BH + 1], blurVG = new long[BH + 1], blurVB = new long[BH + 1];

    private Bitmap sampleBg = null, sampleBgBlur = null, sampleBgBlurHeavy = null;

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
    private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    // 半透明 tint 直接通过 ColorMatrix 合进模糊底采样 Paint：少一次同面积 SRC_OVER 混合，4K 满载动画明显更轻
    private final Paint bgBlurPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final ColorMatrix tintMatrix = new ColorMatrix();
    private final ColorMatrix bgMatrix = new ColorMatrix();
    private int tintFilterKey = -1, bgFilterKey = -1;
    private final Paint heavyPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint tintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rf = new RectF();
    private final RectF glintRf = new RectF();
    private final Rect srcInt = new Rect();
    private final Path clipPath = new Path();
    private final Matrix unitMat = new Matrix();

    /** 供壁纸画廊缩略图直接取官方壁纸模糊/清晰底图不需要；此处仅预留。 */

    private Shader rimShader, sheenShader, tlKeyShader, brBounceShader, chromaRimShader;
    private Shader areaFillBlueShader, areaFillTealShader;
    private float densTNorm = 0.6f;
    private float rimStrokeW = 2f, keyStrokeW = 2.4f, bounceStrokeW = 1.8f;

    void configure(String style, boolean lightMode, int density, int highlight) {
        if (appContext != null) UiTokens.initTypefaces(appContext);
        tfLight = UiTokens.typeface(0); tfRegular = UiTokens.typeface(0); tfMedium = UiTokens.typeface(1);
        tfSemi = UiTokens.typeface(4); tfBold = UiTokens.typeface(2);
        uiStyle = Themes.IOS27.equals(style) ? Themes.IOS27 : Themes.IOS18;
        glass = Themes.IOS27.equals(uiStyle);
        light = lightMode;
        glassDensity = Math.max(20, Math.min(95, density));
        glassHighlight = Math.max(0, Math.min(100, highlight));
        densTNorm = (glassDensity - 20f) / 75f;

        accent = Themes.sysBlue(light);
        green = Themes.sysGreen(light); orange = Themes.sysOrange(light); red = Themes.sysRed(light);
        purple = Themes.sysPurple(light); pink = Themes.sysPink(light); teal = Themes.sysTeal(light);
        indigo = Themes.sysIndigo(light); yellow = Themes.sysYellow(light);
        focusRing = accent;
        trackOff = light ? 0xFFE5E5EA : 0xFF39393D;
        chevron = light ? 0xFF86868B : 0xFF98989F;
        valueLabel = light ? 0xFF52525A : 0xFFD0D3DC;
        rowHi = light ? 0xFFE9E9EE : 0xFF2C2C2E;

        if (!glass) {
            bg = light ? Themes.L_GROUPED_BG : Themes.D_GROUPED_BG;
            card = light ? Themes.L_CARD : Themes.D_CARD;
            card2 = light ? Themes.L_CARD2 : Themes.D_CARD2;
            segTrack = light ? 0xFFE9E9EB : 0xFF1C1C1E;
            segSel = light ? 0xFFFFFFFF : 0xFF636366;
            sep = light ? Themes.L_SEP : Themes.D_SEP;
            label = light ? Themes.L_LABEL : Themes.D_LABEL;
            label2 = light ? Themes.L_LABEL2 : Themes.D_LABEL2;
            label3 = light ? Themes.L_LABEL3 : Themes.D_LABEL3;
            cardStroke = 0;
            specularTop = 0;
            modalScrim = light ? 0x52000000 : 0x8C000000;
            accentSoft = light ? 0x1A007AFF : 0x330A84FF;
            greenSoft = light ? 0x1F34C759 : 0x3030D158;
            orangeSoft = light ? 0x1FFF9500 : 0x30FF9F0A;
            redSoft = light ? 0x1FFF3B30 : 0x30FF453A;
            groupBg = bg;
            groupCard = card;
            groupSep = sep;
        } else {
            float densT = densTNorm;
            float cardTintAlpha = glassTintAlpha(densT, light);
            float card2TintAlpha = cardTintAlpha * 0.62f;
            card = (light ? 0x00FFFFFF : 0x001A1E2B) | (alphaByte(cardTintAlpha) << 24);
            card2 = (light ? 0x00FFFFFF : 0x002A3040) | (alphaByte(card2TintAlpha) << 24);
            bg = light ? Themes.L_GROUPED_BG_27 : Themes.D_GROUPED_BG;
            segTrack = light ? 0x38FFFFFF : 0x2EFFFFFF;
            segSel = light ? 0xF2FFFFFF : 0xCC5A5E6E;
            sep = light ? 0x2E3C3C43 : 0x26FFFFFF;
            label = light ? 0xFF101014 : 0xFFFFFFFF;
            label2 = light ? 0xFF3C3C43 : 0xFFE1E4EC;
            label3 = light ? 0xFF5A5A62 : 0xFFB8BCC8;
            trackOff = light ? 0x40FFFFFF : 0x36FFFFFF;

            float hf = glassHighlight / 100f;
            int rimA = (int) (hf * (light ? 195f : 180f) + 0.5f);
            cardStroke = Colors.withAlpha(0xFFFFFFFF, rimA);
            specularTop = Colors.withAlpha(0xFFFFFFFF, (int) (hf * 240f + 0.5f));
            modalScrim = light ? 0x66080814 : 0x8C02060E;
            accentSoft = light ? 0x2E007AFF : 0x380A84FF;
            greenSoft = light ? 0x2E34C759 : 0x3830D158;
            orangeSoft = light ? 0x2EFF9500 : 0x38FF9F0A;
            redSoft = light ? 0x2EFF3B30 : 0x38FF453A;
            groupBg = light ? Themes.L_GROUPED_BG_27 : 0xFF000000;
            groupCard = light ? Themes.L_CARD_27 : 0xFF1C1C1E;
            groupSep = light ? Themes.L_SEP_27 : 0x2A545458;

            rimShader = new LinearGradient(0f, 0f, 1280f, 720f,
                    new int[]{Colors.withAlpha(0xFFFFFFFF, Math.min(255, rimA + 20)),
                            Colors.withAlpha(0xFFFFFFFF, (int) (rimA * 0.45f)),
                            Colors.withAlpha(0xFFFFFFFF, (int) (rimA * 0.70f))},
                    new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP);
        }
        if (blurShaderPaint == null) {
            blurShader = new android.graphics.BitmapShader(glassBgBlur, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            blurShaderPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            blurShaderPaint.setShader(blurShader);
        }

        if (densAnim < 0f) densAnim = densTNorm;
        int chromaA = (int) (glassHighlight / 100f * 58f);
        chromaRimShader = new LinearGradient(0f, 1f, 1f, 0.72f,
                new int[]{Colors.withAlpha(light ? 0xFF3B9EFF : 0xFF5AC8FA, chromaA),
                        Colors.withAlpha(0xFFFFFFFF, (int) (chromaA * 0.4f)),
                        Colors.withAlpha(0xFFFF9F5A, (int) (chromaA * 0.75f))},
                new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP);

        // Unit-square optical shaders (mapped to any card rect via unitMat, zero allocation per draw)
        float hf = glassHighlight / 100f;
        sheenShader = new LinearGradient(0f, 0f, 0f, 1f,
                new int[]{Colors.withAlpha(0xFFFFFFFF, (int) ((0.09f + 0.20f * hf) * 255f)),
                        Colors.withAlpha(0xFFFFFFFF, (int) ((0.02f + 0.06f * hf) * 255f)), 0x00FFFFFF},
                new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP);
        tlKeyShader = new LinearGradient(0f, 0f, 0.88f, 0.88f,
                new int[]{Colors.withAlpha(0xFFFFFFFF, (int) (hf * 250f)),
                        Colors.withAlpha(0xFFFFFFFF, (int) (hf * 100f)), 0x00FFFFFF},
                new float[]{0f, 0.4f, 1f}, Shader.TileMode.CLAMP);
        brBounceShader = new LinearGradient(0.12f, 0.12f, 1f, 1f,
                new int[]{0x00FFFFFF, Colors.withAlpha(0xFFFFFFFF, (int) (hf * 60f)),
                        Colors.withAlpha(0xFFFFFFFF, (int) (hf * 175f))},
                new float[]{0f, 0.68f, 1f}, Shader.TileMode.CLAMP);
        rimStrokeW = 1.1f + 1.1f * hf;
        keyStrokeW = 1.5f + 1.6f * hf;
        bounceStrokeW = 1.0f + 1.2f * hf;

        // Area chart soft vertical fade shaders (unit 0..1 mapped to chart rect via Matrix, zero alloc per frame)
        int blueTop = Colors.withAlpha(accent, light ? 42 : 52);
        int tealTop = Colors.withAlpha(0xFF32ADE6, light ? 34 : 42);
        areaFillBlueShader = new LinearGradient(0f, 0f, 0f, 1f, new int[]{blueTop, Colors.withAlpha(accent, 0)},
                null, Shader.TileMode.CLAMP);
        areaFillTealShader = new LinearGradient(0f, 0f, 0f, 1f, new int[]{tealTop, Colors.withAlpha(0xFF32ADE6, 0)},
                null, Shader.TileMode.CLAMP);

        // 文字色阶与 UiTokens 对齐：主页、设置页、Canvas 浮层共用同一套文字色板，消除两套灰色并存
        UiTokens.Scheme ts = UiTokens.scheme(light);
        label = ts.textPrimary;
        label2 = ts.textSecondary;
        label3 = ts.textTertiary;
        valueLabel = ts.textSecondary;
        chevron = ts.textTertiary;
    }

    Bitmap glassBlurBitmap() { return glassBgBlur; }
    float cardTintAlpha() { return glassTintAlpha(densTNorm < 0f ? 0.6f : densTNorm, light); }

    private static float glassTintAlpha(float densT, boolean light) {
        // tvOS-style vibrant frosted material: bright/calm enough for 10-foot legibility, still translucent
        return (light ? 0.34f : 0.30f) + densT * (light ? 0.30f : 0.34f);
    }

    private static int alphaByte(float a) {
        int v = (int) (a * 255f + 0.5f);
        return v < 0 ? 0 : v > 255 ? 255 : v;
    }

    private static void setUnitRectShader(Paint paint, Shader shader, float l, float t, float r, float b, Matrix mat) {
        mat.reset();
        mat.postScale(r - l, b - t);
        mat.postTranslate(l, t);
        shader.setLocalMatrix(mat);
        paint.setShader(shader);
    }

    /** 驱动壁纸交叉淡化与玻璃浓度平滑过渡；返回是否仍有动画在跑。 */
    boolean tickGlassMotion(float dt, float sm, boolean basic) {
        if (basic || sm > 500f) {
            boolean had = wpFade < 1f || Math.abs(densAnim - densTNorm) > 0.0008f;
            wpFade = 1f; densAnim = densTNorm;
            return had;
        }
        boolean active = false;
        if (wpFade < 1f) {
            wpFade = Math.min(1f, wpFade + dt * 2.8f * sm);
            active = true;
        }
        if (Math.abs(densAnim - densTNorm) > 0.0008f) {
            densAnim += (densTNorm - densAnim) * (1f - (float) Math.exp(-14f * sm * dt));
            if (Math.abs(densAnim - densTNorm) < 0.0008f) densAnim = densTNorm;
            active = true;
        }
        return active;
    }

    void ensureWallpaper(String wpId) {
        String key = (wpId == null ? "sunrise" : wpId) + "_" + (light ? "L" : "D");
        if (key.equals(glassBgKey)) return;
        if (glassBgKey.length() > 0) {
            // Snapshot current wallpaper for smooth cross-dissolve into the new one
            glassBgPrevCanvas.drawBitmap(glassBg, 0f, 0f, null);
            wallSharpPrevCanvas.drawBitmap(wallSharp, 0f, 0f, null);
            wpFade = 0f;
        }
        glassBgKey = key;
        Canvas bc = new Canvas(glassBg);
        Canvas sc = new Canvas(wallSharp);

        Bitmap next = null;
        if ((Wallpapers.isOfficial(wpId) || Wallpapers.isCustom(wpId)) && appContext != null) {
            // 清晰壁纸底图用 1280×720 采样解码：0% 模糊时在 4K 电视上也保留原图细节
            next = Wallpapers.decodeAssetSampled(appContext, wpId, FW, FH);
        }
        if (next != null) {
            Wallpapers.drawCenterCrop(sc, next, 0f, 0f, (float) FW, (float) FH);
            Wallpapers.drawCenterCrop(bc, next, 0f, 0f, (float) BW, (float) BH);
            next.recycle();
        } else {
            drawProceduralInto(bc, wpId, BW, BH);
            drawProceduralInto(sc, wpId, FW, FH);
        }

        // 玻璃卡片用的模糊采样底（带轻微提亮/压暗），保持原有磨砂材质不变
        blurInto(glassBg, glassBgBlur, 15);
        blurInto(glassBgBlur, glassBgBlur, 15);
        int lift = light ? 0x38FFFFFF : 0x18000000;
        blurShaderPaintLift(glassBgBlur, lift);

        // 背景壁纸专用三级模糊金字塔（不带卡片 tint，仅换壁纸时预算一次；滑条拖动时只做 alpha 合成，零模糊重算）
        Canvas c0 = new Canvas(bgBlurLv[0]);
        c0.drawBitmap(glassBg, 0f, 0f, null);
        blurInto(bgBlurLv[0], bgBlurLv[0], 3);
        Canvas c1 = new Canvas(bgBlurLv[1]);
        c1.drawBitmap(glassBg, 0f, 0f, null);
        blurInto(bgBlurLv[1], bgBlurLv[1], 8);
        blurInto(bgBlurLv[1], bgBlurLv[1], 8);
        Canvas c2 = new Canvas(bgBlurLv[2]);
        c2.drawBitmap(bgBlurLv[1], 0f, 0f, null);
        blurInto(bgBlurLv[2], bgBlurLv[2], 16);
        blurInto(bgBlurLv[2], bgBlurLv[2], 12);
    }

    private void drawProceduralInto(Canvas bc, String wpId, int w, int h) {
        int[] stops = Themes.wpGradient(wpId, light);
        int[] orbs = Themes.wpOrbs(wpId, light);
        bgPaint.setShader(new LinearGradient(0, 0, w, h, stops, new float[]{0f, 0.36f, 0.7f, 1f}, Shader.TileMode.CLAMP));
        bc.drawRect(0f, 0f, w, h, bgPaint);
        float sx = w / 640f, sy = h / 360f;
        float[] gx = {110f, 520f, 320f, 560f, 40f, 250f};
        float[] gy = {45f, 75f, 310f, 285f, 220f, 160f};
        float[] gr = {250f, 270f, 250f, 230f, 210f, 220f};
        bgPaint.setShader(null);
        for (int i = 0; i < 6; i++) {
            int oc = orbs[i % orbs.length];
            bgPaint.setShader(new RadialGradient(gx[i] * sx, gy[i] * sy, gr[i] * sx,
                    new int[]{oc, Colors.withAlpha(oc, (int) (((oc >>> 24) & 0xFF) * 0.45f)), Colors.withAlpha(oc, 0)},
                    new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
            bc.drawRect(0f, 0f, BW, BH, bgPaint);
        }
        bgPaint.setShader(null);
    }

    /** O(N) exact prefix-sum box blur (separable two passes), zero heap allocation. */
    private void blurInto(Bitmap src, Bitmap dst, int radius) {
        if (blurA == null || blurB == null) { blurA = new int[BW * BH]; blurB = new int[BW * BH]; }
        int w = src.getWidth(), h = src.getHeight();
        int[] a = blurA, b = blurB;
        long[] pr = blurPR, pg = blurPG, pb = blurPB;
        src.getPixels(a, 0, w, 0, 0, w, h);
        for (int y = 0; y < h; y++) {
            int row = y * w;
            pr[0] = pg[0] = pb[0] = 0L;
            for (int x = 0; x < w; x++) {
                int c = a[row + x];
                pr[x + 1] = pr[x] + ((c >> 16) & 0xFF);
                pg[x + 1] = pg[x] + ((c >> 8) & 0xFF);
                pb[x + 1] = pb[x] + (c & 0xFF);
            }
            for (int x = 0; x < w; x++) {
                int x0 = Math.max(0, x - radius), x1 = Math.min(w, x + radius + 1);
                long n = x1 - x0;
                int r = (int) ((pr[x1] - pr[x0]) / n), g = (int) ((pg[x1] - pg[x0]) / n), bl = (int) ((pb[x1] - pb[x0]) / n);
                b[row + x] = 0xFF000000 | (r << 16) | (g << 8) | bl;
            }
        }
        long[] vr = blurVR, vg = blurVG, vb = blurVB;
        for (int x = 0; x < w; x++) {
            vr[0] = vg[0] = vb[0] = 0L;
            for (int y = 0; y < h; y++) {
                int c = b[y * w + x];
                vr[y + 1] = vr[y] + ((c >> 16) & 0xFF);
                vg[y + 1] = vg[y] + ((c >> 8) & 0xFF);
                vb[y + 1] = vb[y] + (c & 0xFF);
            }
            for (int y = 0; y < h; y++) {
                int y0 = Math.max(0, y - radius), y1 = Math.min(h, y + radius + 1);
                long n = y1 - y0;
                int r = (int) ((vr[y1] - vr[y0]) / n), g = (int) ((vg[y1] - vg[y0]) / n), bl = (int) ((vb[y1] - vb[y0]) / n);
                a[y * w + x] = 0xFF000000 | (r << 16) | (g << 8) | bl;
            }
        }
        dst.setPixels(a, 0, w, 0, 0, w, h);
    }

    private final Canvas blurLiftCanvasA = new Canvas(glassBgBlur);
    private void blurShaderPaintLift(Bitmap bmp, int color) {
        Canvas bc = blurLiftCanvasA;
        tintPaint.setColor(color);
        bc.drawRect(0f, 0f, BW, BH, tintPaint);
    }

    /** 用渐变面积填充绘制平滑折线下方区域（Apple 健康/股票风），零分配。 */
    void fillChartArea(Canvas c, Path linePath, float l, float t, float r, float b, boolean secondary, Path scratchPath) {
        if (linePath.isEmpty()) return;
        scratchPath.set(linePath);
        scratchPath.lineTo(r, b);
        scratchPath.lineTo(l, b);
        scratchPath.close();
        Paint p = tintPaint; // reuse simple fill paint (restored color after)
        Shader s = secondary ? areaFillTealShader : areaFillBlueShader;
        Matrix m = unitMat;
        m.reset(); m.postScale(r - l, b - t); m.postTranslate(l, t);
        s.setLocalMatrix(m);
        p.setShader(s);
        p.setStyle(Paint.Style.FILL);
        c.drawPath(scratchPath, p);
        p.setShader(null);
    }

    void drawBackground(Canvas c, float driftX, float driftY) {
        drawWallpaperBackdrop(c, wallpaperBlur, driftX, driftY);
    }

    /**
     * 主页/壁纸背景绘制：先铺清晰壁纸原图（iOS 18、iOS 27 与自定义壁纸一视同仁），再按 blurPct 叠加三级预计算模糊层，
     * 0% 完全清晰、100% 重度模糊；仅加极轻 veil 保证文字可读，不再用浓白/浓黑蒙层把壁纸盖成一片模糊色块。
     */
    void drawWallpaperBackdrop(Canvas c, float blurPct, float driftX, float driftY) {
        float m = 18f;
        rf.set(-m + driftX, -m + driftY, 1280f + m + driftX, 720f + m + driftY);
        bgLayerPaint.setAlpha(255);
        bgLayerPaint.setColorFilter(null);
        c.drawBitmap(wallSharp, null, rf, bgLayerPaint);
        if (wpFade < 1f && !wallSharpPrev.isRecycled()) {
            float inv = 1f - wpFade;
            bgLayerPaint.setAlpha((int) (inv * inv * inv * 255f));
            c.drawBitmap(wallSharpPrev, null, rf, bgLayerPaint);
            bgLayerPaint.setAlpha(255);
        }
        float b = Math.max(0f, Math.min(100f, blurPct)) / 100f;
        if (b > 0.001f) {
            drawBlurStage(c, bgBlurLv[0], rf, Math.min(1f, b / 0.30f));
            if (b > 0.30f) drawBlurStage(c, bgBlurLv[1], rf, Math.min(1f, (b - 0.30f) / 0.35f));
            if (b > 0.65f) drawBlurStage(c, bgBlurLv[2], rf, Math.min(1f, (b - 0.65f) / 0.35f));
        }
        int veilA = Math.round(((light ? 0.04f : 0.07f) + b * (light ? 0.18f : 0.20f)) * 255f);
        tintPaint.setShader(null);
        tintPaint.setColor(((veilA & 255) << 24) | (light ? 0xF8F8FC : 0x101420));
        c.drawRect(0f, 0f, 1280f, 720f, tintPaint);
    }

    /** 编辑器样片底：把当前壁纸（含指定模糊度）按 center-crop 铺满给定圆角区域，模拟卡片直接叠在真实壁纸背景上。 */
    void drawWallpaperSampleStage(Canvas c, float l, float t, float r, float b, float blurPct) {
        Path p = clipPath;
        p.reset();
        p.addRoundRect(l, t, r, b, UiTokens.R_LG, UiTokens.R_LG, Path.Direction.CW);
        int sc = c.save();
        c.clipPath(p);
        android.graphics.RectF dst = new android.graphics.RectF(l, t, r, b);
        bgLayerPaint.setColorFilter(null);
        bgLayerPaint.setAlpha(255);
        Wallpapers.drawCenterCrop(c, wallSharp, l, t, r, b);
        float bf = Math.max(0f, Math.min(100f, blurPct)) / 100f;
        if (bf > 0.001f) {
            drawBlurStage(c, bgBlurLv[0], dst, Math.min(1f, bf / 0.30f));
            if (bf > 0.30f) drawBlurStage(c, bgBlurLv[1], dst, Math.min(1f, (bf - 0.30f) / 0.35f));
            if (bf > 0.65f) drawBlurStage(c, bgBlurLv[2], dst, Math.min(1f, (bf - 0.65f) / 0.35f));
        }
        int veilA = Math.round(((light ? 0.04f : 0.07f) + bf * (light ? 0.18f : 0.20f)) * 255f);
        tintPaint.setShader(null);
        tintPaint.setColor(((veilA & 255) << 24) | (light ? 0xF8F8FC : 0x101420));
        c.drawRect(l, t, r, b, tintPaint);
        c.restoreToCount(sc);
    }

    private void drawBlurStage(Canvas c, Bitmap bm, android.graphics.RectF dst, float alpha) {
        if (alpha <= 0.002f || bm == null || bm.isRecycled()) return;
        bgLayerPaint.setAlpha(Math.round(alpha * 255f));
        c.drawBitmap(bm, null, dst, bgLayerPaint);
        bgLayerPaint.setAlpha(255);
    }

    void drawWallpaperVeil(Canvas c, float driftX, float driftY, int veilArgb) {
        float m = 18f;
        rf.set(-m + driftX, -m + driftY, 1280f + m + driftX, 720f + m + driftY);
        c.drawBitmap(glassBg, null, rf, bmpPaint);
        if (wpFade < 1f) {
            float inv = 1f - wpFade;
            float e = inv * inv * inv;
            bmpPaint.setAlpha((int) (e * 255f));
            c.drawBitmap(glassBgPrev, null, rf, bmpPaint);
            bmpPaint.setAlpha(255);
        }
        if ((veilArgb >>> 24) != 0) {
            tintPaint.setColor(veilArgb);
            c.drawRect(0f, 0f, 1280f, 720f, tintPaint);
        }
    }

    /** 多层柔和漫射阴影（无硬边条带感）。 */
    private Shader softShadowShader;
    private boolean shadowLightCached;
    private void drawSoftShadow(Canvas c, float l, float t, float r, float b, float rad) {
        // 柔和漫射环境阴影：单位渐变预建一次、矩阵映射，零逐帧分配；横向略内收，纵向渐隐无硬边
        if (softShadowShader == null || shadowLightCached != light) {
            shadowLightCached = light;
            softShadowShader = new LinearGradient(0f, 0f, 0f, 1f,
                    new int[]{light ? 0x14000000 : 0x28000000, light ? 0x0A000000 : 0x18000000, 0x00000000},
                    new float[]{0f, 0.38f, 1f}, Shader.TileMode.CLAMP);
        }
        setUnitRectShader(shadowPaint, softShadowShader, l, b - 6f, r, b + 16f, unitMat);
        rf.set(l + 6f, t + 4f, r - 6f, b + 16f);
        c.drawRoundRect(rf, rad, rad, shadowPaint);
        shadowPaint.setShader(null);
    }

    private void applyBlurShaderMatrix(Paint paint, float l, float t, float r, float b) {
        float cw = r - l, ch = b - t;
        float sw = cw * 1.04f / 1280f * BW, sh = ch * 1.04f / 720f * BH;
        float sl = (l - cw * 0.02f) / 1280f * BW, st = (t - ch * 0.02f) / 720f * BH;
        shaderMat.reset();
        shaderMat.postScale(cw / Math.max(1f, sw), ch / Math.max(1f, sh));
        shaderMat.postTranslate(l - sl * (cw / Math.max(1f, sw)), t - st * (ch / Math.max(1f, sh)));
        Shader bsh = paint.getShader();
        if (bsh != null) bsh.setLocalMatrix(shaderMat);
    }

    private void applyGlassTintFilter(float tintA) {
        int aByte = alphaByte(tintA);
        if (aByte < 0) aByte = 0; if (aByte > 255) aByte = 255;
        int rgb = light ? 0xFFFFFF : 0x1A1E2B;
        int key = (aByte << 1) | (light ? 1 : 0);
        if (key == tintFilterKey) return;
        tintFilterKey = key;
        float a = aByte / 255f, inv = 1f - a;
        float r = (rgb >>> 16) & 255, g = (rgb >>> 8) & 255, bl = rgb & 255;
        tintMatrix.set(new float[]{
                inv, 0f, 0f, 0f, a * r,
                0f, inv, 0f, 0f, a * g,
                0f, 0f, inv, 0f, a * bl,
                0f, 0f, 0f, 1f, 0f
        });
        blurShaderPaint.setColorFilter(new ColorMatrixColorFilter(tintMatrix));
    }

    private void applyBgFilter() {
        int key = light ? 1 : 0;
        if (key == bgFilterKey) return;
        bgFilterKey = key;
        int tint = light ? 0x40F5F5FA : 0x38101820;
        float a = ((tint >>> 24) & 255) / 255f, inv = 1f - a;
        float r = (tint >>> 16) & 255, g = (tint >>> 8) & 255, bl = tint & 255;
        bgMatrix.set(new float[]{
                inv, 0f, 0f, 0f, a * r,
                0f, inv, 0f, 0f, a * g,
                0f, 0f, inv, 0f, a * bl,
                0f, 0f, 0f, 1f, 0f
        });
        bgBlurPaint.setColorFilter(new ColorMatrixColorFilter(bgMatrix));
    }

    void drawGlassSurface(Canvas c, float l, float t, float r, float b, float rad, float intensity) {
        if (!c.isHardwareAccelerated()) {
            // 软件快照 Canvas（切页过渡 / 模糊底快照）走极速 Blit 路径：避免 BitmapShader + 多层渐变在 CPU 逐像素光栅化
            drawGlassSurfaceSnapshot(c, l, t, r, b, rad);
            return;
        }
        drawSoftShadow(c, l, t, r, b, rad);

        rf.set(l, t, r, b);
        // 单次绘制同时完成模糊底采样 + 浓度 tint（ColorMatrix 合批），省一层同面积圆角混合
        float curDens = densAnim < 0f ? densTNorm : densAnim;
        applyGlassTintFilter(glassTintAlpha(curDens, light));
        applyBlurShaderMatrix(blurShaderPaint, l, t, r, b);
        c.drawRoundRect(rf, rad, rad, blurShaderPaint);

        // Single clean refractive rim + delicate top sheen (cuts ~6 translucent overdraw passes per card)
        if (glassHighlight > 0) {
            setUnitRectShader(sheenPaint, sheenShader, l, t, r, b, unitMat);
            c.drawRoundRect(rf, rad, rad, sheenPaint);
            sheenPaint.setShader(null);

            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setShader(rimShader);
            rimPaint.setStrokeWidth(1.2f + 0.8f * (glassHighlight / 100f));
            c.drawRoundRect(rf, rad, rad, rimPaint);
            rimPaint.setShader(null);
            rimPaint.setStyle(Paint.Style.FILL);
        }
    }

    void drawGlassSurfaceSnapshot(Canvas c, float l, float t, float r, float b, float rad) {
        rf.set(l, t, r, b);
        float curDens = densAnim < 0f ? densTNorm : densAnim;
        if (glass && !glassBgBlur.isRecycled() && blurShaderPaint != null) {
            // 必须走同一圆角形状采样模糊底（且 tint 合进同一 Paint，避免圆角外漏方角）
            applyGlassTintFilter(glassTintAlpha(curDens, light));
            applyBlurShaderMatrix(blurShaderPaint, l, t, r, b);
            c.drawRoundRect(rf, rad, rad, blurShaderPaint);
        }
        rimPaint.setStyle(Paint.Style.STROKE);
        rimPaint.setShader(null);
        rimPaint.setStrokeWidth(1.4f);
        rimPaint.setColor(light ? 0x8AFFFFFF : 0x3AFFFFFF);
        c.drawRoundRect(rf, rad, rad, rimPaint);
        rimPaint.setStyle(Paint.Style.FILL);
    }

    /** 正圆形真液态玻璃镜头（用于 iOS 27 悬浮返回按钮）。 */
    void drawGlassCircle(Canvas c, float cx, float cy, float r) {
        float hf = glassHighlight / 100f;
        shadowPaint.setColor(light ? 0x1A101018 : 0x38101018);
        c.drawCircle(cx, cy + r * 0.16f, r + 2f, shadowPaint);
        shadowPaint.setColor(light ? 0x12101018 : 0x22101018);
        c.drawCircle(cx, cy + r * 0.28f, r + 4f, shadowPaint);

        float curDens = densAnim < 0f ? densTNorm : densAnim;
        applyGlassTintFilter(glassTintAlpha(curDens, light) + 0.08f);
        applyBlurShaderMatrix(blurShaderPaint, cx - r, cy - r, cx + r, cy + r);
        c.drawCircle(cx, cy, r, blurShaderPaint);

        setUnitRectShader(sheenPaint, sheenShader, cx - r, cy - r, cx + r, cy + r, unitMat);
        c.drawCircle(cx, cy, r, sheenPaint);
        sheenPaint.setShader(null);

        if (glassHighlight > 0) {
            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setShader(null);
            rimPaint.setColor(Colors.withAlpha(0xFFFFFFFF, (int) (hf * 220f)));
            rimPaint.setStrokeWidth(1.6f + hf * 1.2f);
            c.drawCircle(cx, cy, r - 0.8f, rimPaint);
            rimPaint.setStyle(Paint.Style.FILL);
            tintPaint.setColor(Colors.withAlpha(0xFFFFFFFF, (int) (hf * 245f)));
            glintRf.set(cx - r * 0.52f, cy - r + 2.2f, cx + r * 0.52f, cy - r + 4f);
            c.drawRoundRect(glintRf, 0.9f, 0.9f, tintPaint);
        }
        rimPaint.setStyle(Paint.Style.STROKE);
        rimPaint.setStrokeWidth(1f);
        rimPaint.setColor(light ? 0x1E000000 : 0x22FFFFFF);
        c.drawCircle(cx, cy, r + 0.4f, rimPaint);
        rimPaint.setStyle(Paint.Style.FILL);
    }

    private boolean sampleBaked = false;
    void drawGlassSamplePreview(Canvas c, CanvasKit k, float x, float y, float w, float h, int densityPct, int highlightPct) {
        if (!sampleBaked) {
            sampleBg = Bitmap.createBitmap(BW, BH, Bitmap.Config.ARGB_8888);
            sampleBgBlur = Bitmap.createBitmap(BW, BH, Bitmap.Config.ARGB_8888);
            sampleBgBlurHeavy = Bitmap.createBitmap(BW, BH, Bitmap.Config.ARGB_8888);
            Canvas sc = new Canvas(sampleBg);
            sc.save();
            sc.scale(BW / 640f, BH / 360f);
            bgPaint.setShader(new LinearGradient(0, 0, 640, 360,
                    new int[]{0xFF4F8CFF, 0xFF8B5CF6, 0xFFF59E0B, 0xFFEC4899}, new float[]{0f, 0.35f, 0.7f, 1f}, Shader.TileMode.CLAMP));
            sc.drawRect(0, 0, BW, BH, bgPaint);
            bgPaint.setShader(null);
            bgPaint.setColor(0xFF10B981); sc.drawCircle(110f, 170f, 85f, bgPaint);
            bgPaint.setColor(0xFFFB7185); sc.drawCircle(255f, 120f, 78f, bgPaint);
            bgPaint.setColor(0xFFFDE047); sc.drawRoundRect(330f, 60f, 490f, 215f, 24f, 24f, bgPaint);
            bgPaint.setColor(0xFF1E3A8A); sc.drawCircle(520f, 235f, 92f, bgPaint);
            bgPaint.setColor(0xFFFFFFFF);
            sc.drawRoundRect(40f, 265f, 600f, 292f, 13f, 13f, bgPaint);
            sc.restore();
            bgPaint.setShader(null);
            blurInto(sampleBg, sampleBgBlur, 10);
            blurInto(sampleBg, sampleBgBlurHeavy, 22);
            sampleBaked = true;
        }

        sampleShowX = x; sampleShowY = y; sampleShowW = w; sampleShowH = h;
        int os = c.save();
        rf.set(x, y, x + w, y + h);
        clipPath.reset();
        clipPath.addRoundRect(rf, 22f, 22f, Path.Direction.CW);
        c.clipPath(clipPath);
        rf.set(x, y, x + w, y + h);
        c.drawBitmap(sampleBg, null, rf, bmpPaint);

        float densT = (densityPct - 20f) / 75f;
        // 预览浓度曲线与实际卡片 glassTintAlpha 保持一致，所见即所得
        float tintA = glassTintAlpha(densT, light);
        int tintCol = (light ? 0x00FFFFFF : 0x001A1E2B) | (alphaByte(tintA) << 24);
        int heavyA = (int) (densT * 245f);

        drawSampleGlassRect(c, x + 24f, y + 24f, x + w * 0.56f, y + h - 24f, 26f, tintCol, highlightPct, heavyA);

        float colCx = (x + w * 0.56f + x + w - 24f) * 0.5f;
        drawSampleGlassCircle(c, colCx, y + h * 0.38f, Math.min(46f, h * 0.25f), tintCol, highlightPct, heavyA);

        float px0 = x + w * 0.56f + 22f, px1 = x + w - 28f, py0 = y + h * 0.66f, py1 = py0 + 42f;
        drawSampleGlassRect(c, px0, py0, px1, py1, 21f, tintCol, highlightPct, heavyA);

        c.restoreToCount(os);
        k.strokeRound(c, x, y, x + w, y + h, 22f, light ? 0x22000000 : 0x22FFFFFF, 1f);
    }

    private float sampleShowX, sampleShowY, sampleShowW, sampleShowH;
    private final RectF sampleSrc = new RectF();

    private void mapSampleSrc(float l, float t, float r, float b) {
        float sx = sampleShowW == 0f ? 1f : BW / sampleShowW;
        float sy = sampleShowH == 0f ? 1f : BH / sampleShowH;
        sampleSrc.set((l - sampleShowX) * sx, (t - sampleShowY) * sy, (r - sampleShowX) * sx, (b - sampleShowY) * sy);
    }

    private void drawSampleGlassRect(Canvas c, float l, float t, float r, float b, float rad, int tintCol, int hpct, int heavyA) {
        int save = c.save();
        rf.set(l, t, r, b);
        clipPath.reset();
        clipPath.addRoundRect(rf, rad, rad, Path.Direction.CW);
        c.clipPath(clipPath);
        mapSampleSrc(l, t, r, b);
        srcInt.set((int) sampleSrc.left, (int) sampleSrc.top, (int) sampleSrc.right, (int) sampleSrc.bottom);
        c.drawBitmap(sampleBgBlur, srcInt, rf, bmpPaint);
        heavyPaint.setAlpha(heavyA);
        c.drawBitmap(sampleBgBlurHeavy, srcInt, rf, heavyPaint);
        heavyPaint.setAlpha(255);
        tintPaint.setColor(tintCol);
        c.drawRect(l, t, r, b, tintPaint);
        setUnitRectShader(sheenPaint, sheenShader, l, t, r, b, unitMat);
        c.drawRect(l, t, r, b, sheenPaint);
        sheenPaint.setShader(null);
        c.restoreToCount(save);
        drawSampleRim(c, l, t, r, b, rad, hpct);
    }

    private void drawSampleGlassCircle(Canvas c, float cx, float cy, float rad, int tintCol, int hpct, int heavyA) {
        int save = c.save();
        clipPath.reset();
        clipPath.addCircle(cx, cy, rad, Path.Direction.CW);
        c.clipPath(clipPath);
        mapSampleSrc(cx - rad, cy - rad, cx + rad, cy + rad);
        srcInt.set((int) sampleSrc.left, (int) sampleSrc.top, (int) sampleSrc.right, (int) sampleSrc.bottom);
        rf.set(cx - rad, cy - rad, cx + rad, cy + rad);
        c.drawBitmap(sampleBgBlur, srcInt, rf, bmpPaint);
        heavyPaint.setAlpha(heavyA);
        c.drawBitmap(sampleBgBlurHeavy, srcInt, rf, heavyPaint);
        heavyPaint.setAlpha(255);
        tintPaint.setColor(tintCol);
        c.drawRect(cx - rad, cy - rad, cx + rad, cy + rad, tintPaint);
        c.restoreToCount(save);
        if (hpct > 0) {
            float hf = hpct / 100f;
            rimPaint.setStyle(Paint.Style.STROKE);
            rimPaint.setColor(Colors.withAlpha(0xFFFFFFFF, (int) (hf * 235f)));
            rimPaint.setStrokeWidth(1.5f + hf * 2.5f);
            c.drawCircle(cx, cy, rad, rimPaint);
            rimPaint.setStyle(Paint.Style.FILL);
        }
    }

    private void drawSampleRim(Canvas c, float l, float t, float r, float b, float rad, int hpct) {
        if (hpct <= 0) return;
        float hf = hpct / 100f;
        rimPaint.setShader(null);
        rimPaint.setStyle(Paint.Style.STROKE);
        rimPaint.setColor(Colors.withAlpha(0xFFFFFFFF, (int) (hf * 225f)));
        rimPaint.setStrokeWidth(1.4f + hf * 1.8f);
        rf.set(l, t, r, b);
        c.drawRoundRect(rf, rad, rad, rimPaint);
        rimPaint.setStyle(Paint.Style.FILL);
        tintPaint.setColor(Colors.withAlpha(0xFFFFFFFF, (int) (hf * 245f)));
        glintRf.set(l + rad * 0.7f, t + 2f, r - rad * 0.7f, t + 4.2f);
        c.drawRoundRect(glintRf, 1.1f, 1.1f, tintPaint);
    }

    void release() {
        if (!glassBg.isRecycled()) glassBg.recycle();
        if (!glassBgPrev.isRecycled()) glassBgPrev.recycle();
        if (!glassBgBlur.isRecycled()) glassBgBlur.recycle();
        if (sampleBg != null && !sampleBg.isRecycled()) sampleBg.recycle();
        if (sampleBgBlur != null && !sampleBgBlur.isRecycled()) sampleBgBlur.recycle();
        if (sampleBgBlurHeavy != null && !sampleBgBlurHeavy.isRecycled()) sampleBgBlurHeavy.recycle();
        blurA = null; blurB = null;
    }
}
