package com.kmdgc.c2guard;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;

import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 壁纸库目录与解码缓存：
 * - 分组 0 / 1：20 张苹果官方原生壁纸（iPadOS 18 / macOS Sequoia 与 macOS 27 / iPadOS 27 Celosia，1280×720 原图）
 * - 分组 2：经典流光（程序实时生成的 10 款柔光渐变壁纸，无需图片文件）
 * - 分组 3：用户通过局域网扫码上传的自定义壁纸（保存在应用私有目录）
 * 缩略图使用有界 LRU 缓存（最多 30 张），大图按需采样解码，内存占用有界。
 */
final class Wallpapers {
    /** 分组 0：iPadOS 18 / macOS Sequoia 官方原生壁纸 10 张 */
    static final String[][] G18 = {
            {"o18_01", "o18_01.jpg", "iPadOS 18 粉紫彩浪"},
            {"o18_02", "o18_02.jpg", "iPadOS 18 深青蓝波"},
            {"o18_03", "o18_03.jpg", "iPadOS 18 墨绿幽紫"},
            {"o18_04", "o18_04.jpg", "iPadOS 18 青黄撞色"},
            {"o18_05", "o18_05.jpg", "iPadOS 18 晴蓝柔紫"},
            {"o18_06", "o18_06.jpg", "iPadOS 18 薄荷蓝浪"},
            {"o18_07", "o18_07.jpg", "iPadOS 18 暮色酒红"},
            {"o18_08", "o18_08.jpg", "iPadOS 18 深海蓝浪"},
            {"o18_09", "o18_09.jpg", "macOS Sequoia 霞光射线"},
            {"o18_10", "o18_10.jpg", "macOS Sequoia 红杉林海"},
    };

    /** 分组 1：macOS 27 / iPadOS 27 官方原生壁纸 10 张 */
    static final String[][] G27 = {
            {"o27_01", "o27_01.jpg", "macOS 27 金门流光（浅）"},
            {"o27_02", "o27_02.jpg", "macOS 27 金门流光（深）"},
            {"o27_03", "o27_03.jpg", "macOS 27 金门日落"},
            {"o27_04", "o27_04.jpg", "macOS 27 金门夜色"},
            {"o27_05", "o27_05.jpg", "macOS 27 金门晴空"},
            {"o27_06", "o27_06.jpg", "macOS 27 金门薄暮"},
            {"o27_07", "o27_07.jpg", "iPadOS 27 Celosia 暖沙金"},
            {"o27_08", "o27_08.jpg", "iPadOS 27 Celosia 深靛蓝"},
            {"o27_09", "o27_09.jpg", "iPadOS 27 Celosia 玫瑰绯粉"},
            {"o27_10", "o27_10.jpg", "iPadOS 27 Celosia 经典蓝"},
    };

    static final String[] GROUP_NAMES = {"苹果 18 官方", "苹果 27 官方", "经典流光", "自定义"};

    private static volatile String[] customFiles = new String[0]; // file names under files/custom_wps, newest first
    private static volatile long lastCustomScanAt = 0L;

    static void refreshCustom(Context ctx) {
        long now = System.currentTimeMillis();
        if (now - lastCustomScanAt < 1500L) return;
        refreshCustomNow(ctx);
    }

    static void refreshCustomNow(Context ctx) {
        if (ctx == null) return;
        lastCustomScanAt = System.currentTimeMillis();
        java.io.File dir = new java.io.File(ctx.getFilesDir(), "custom_wps");
        java.io.File[] fs = dir.listFiles((d, name) -> name.startsWith("cw_") && name.endsWith(".jpg"));
        if (fs == null || fs.length == 0) { customFiles = new String[0]; return; }
        java.util.Arrays.sort(fs, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        String[] names = new String[fs.length];
        for (int i = 0; i < fs.length; i++) names[i] = fs[i].getName();
        customFiles = names;
    }

    static boolean isCustom(String wpId) { return wpId != null && wpId.startsWith("cw:"); }

    private static java.io.File customFile(Context ctx, String wpId) {
        if (ctx == null || !isCustom(wpId)) return null;
        String name = wpId.substring(3);
        if (name.contains("/") || name.contains("\\") || name.contains("..")) return null;
        return new java.io.File(ctx.getFilesDir(), "custom_wps/" + name);
    }

    static int countOf(int group) { return group == 3 ? customFiles.length : 10; }

    static String idAt(int group, int idx) {
        if (group == 0) return G18[idx][0];
        if (group == 1) return G27[idx][0];
        if (group == 3) {
            if (idx >= 0 && idx < customFiles.length) return "cw:" + customFiles[idx];
            return "cw:";
        }
        return Themes.WP_IDS[idx];
    }

    /** 返回 {group, index} 定位某壁纸 ID 所在分组（默认回退 group 0 index 0）。 */
    static int[] locate(String wpId) {
        if (wpId != null) {
            if (isCustom(wpId)) {
                String name = wpId.substring(3);
                for (int i = 0; i < customFiles.length; i++) if (customFiles[i].equals(name)) return new int[]{3, i};
                return new int[]{3, 0};
            }
            for (int i = 0; i < G18.length; i++) if (G18[i][0].equals(wpId)) return new int[]{0, i};
            for (int i = 0; i < G27.length; i++) if (G27[i][0].equals(wpId)) return new int[]{1, i};
            for (int i = 0; i < Themes.WP_IDS.length; i++) if (Themes.WP_IDS[i].equals(wpId)) return new int[]{2, i};
        }
        return new int[]{0, 0};
    }

    static String labelOf(String wpId) {
        if (wpId != null) {
            if (isCustom(wpId)) {
                String name = wpId.substring(3);
                for (int i = 0; i < customFiles.length; i++) if (customFiles[i].equals(name)) return "自定义壁纸 " + (i + 1);
                return "自定义壁纸";
            }
            for (String[] r : G18) if (r[0].equals(wpId)) return r[2];
            for (String[] r : G27) if (r[0].equals(wpId)) return r[2];
            for (int i = 0; i < Themes.WP_IDS.length; i++) if (Themes.WP_IDS[i].equals(wpId)) return Themes.WP_NAMES[i];
        }
        return wpId == null ? "默认壁纸" : wpId;
    }

    static boolean isOfficial(String wpId) {
        if (wpId == null) return false;
        for (String[] r : G18) if (r[0].equals(wpId)) return true;
        for (String[] r : G27) if (r[0].equals(wpId)) return true;
        return false;
    }

    private static String assetPathFor(String wpId) {
        for (String[] r : G18) if (r[0].equals(wpId)) return "wallpapers/" + r[1];
        for (String[] r : G27) if (r[0].equals(wpId)) return "wallpapers/" + r[1];
        return null;
    }

    // Bounded LRU thumbnail cache (~5MB max at 30 slots) + off-main-thread decode
    private static final Object THUMB_LOCK = new Object();
    private static final LinkedHashMap<String, Bitmap> thumbCache = new LinkedHashMap<String, Bitmap>(24, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Bitmap> eldest) { return size() > 30; }
    };
    private static final java.util.Set<String> thumbPending = new java.util.HashSet<>();
    private static final java.util.Set<String> thumbFailed = new java.util.HashSet<>();
    private static final java.util.concurrent.ExecutorService thumbPool = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "c2-thumb-decode") { public void run() { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); super.run(); } }; t.setDaemon(true); return t;
    });
    private static final android.os.Handler mainHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    static volatile Runnable onThumbBatch = null;

    /** Non-blocking cache lookup for onDraw; procedural thumbs render inline (cheap). */
    static Bitmap peekThumb(Context ctx, String wpId, int w, int h) {
        String key = wpId + "_" + w + "x" + h;
        synchronized (THUMB_LOCK) {
            Bitmap cached = thumbCache.get(key);
            if (cached != null && !cached.isRecycled()) return cached;
        }
        if (!isOfficial(wpId) && !isCustom(wpId)) {
            Bitmap out = makeProceduralThumb(wpId, w, h);
            synchronized (THUMB_LOCK) { thumbCache.put(key, out); }
            return out;
        }
        return null;
    }

    static void requestThumbsAsync(Context ctx, String[] ids, int w, int h) {
        if (ctx == null || ids == null || ids.length == 0) return;
        final java.util.ArrayList<String> todo = new java.util.ArrayList<>();
        synchronized (THUMB_LOCK) {
            for (String id : ids) {
                if (id == null || (!isOfficial(id) && !isCustom(id))) continue;
                String key = id + "_" + w + "x" + h;
                Bitmap c = thumbCache.get(key);
                if (c != null && !c.isRecycled()) continue;
                if (thumbFailed.contains(key)) continue;
                if (thumbPending.add(key)) todo.add(id);
            }
        }
        if (todo.isEmpty()) return;
        final Context app = ctx != null ? ctx.getApplicationContext() : null;
        thumbPool.execute(() -> {
            boolean anyLoaded = false;
            for (String id : todo) {
                String key = id + "_" + w + "x" + h;
                Bitmap bm = null;
                try { bm = decodeThumb(app, id, w, h); } catch (Throwable ignored) {}
                synchronized (THUMB_LOCK) {
                    thumbPending.remove(key);
                    if (bm != null && !bm.isRecycled()) { thumbCache.put(key, bm); anyLoaded = true; }
                    else if (thumbFailed.size() < 128) thumbFailed.add(key);
                }
            }
            // 只有真正新增缓存才唤醒重绘：解码失败时不会陷入「重绘→重新请求→再失败」的死循环。
            if (anyLoaded) mainHandler.post(() -> { Runnable r = onThumbBatch; if (r != null) r.run(); });
        });
    }

    static void trimMemory() {
        synchronized (THUMB_LOCK) {
            thumbFailed.clear();
            for (Bitmap b : thumbCache.values()) {
                if (b != null && !b.isRecycled()) b.recycle();
            }
            thumbCache.clear();
        }
    }

    private static Bitmap decodeThumb(Context ctx, String wpId, int w, int h) {
        Bitmap raw = null;
        if (isOfficial(wpId)) {
            InputStream in = null;
            try {
                String ap = assetPathFor(wpId);
                BitmapFactory.Options bnd = new BitmapFactory.Options();
                bnd.inJustDecodeBounds = true;
                in = ctx.getAssets().open(ap);
                BitmapFactory.decodeStream(in, null, bnd);
                in.close(); in = null;
                int sample = 1;
                while (bnd.outWidth / (sample * 2) >= w) sample *= 2;
                BitmapFactory.Options opt = new BitmapFactory.Options();
                opt.inSampleSize = sample; opt.inPreferredConfig = Bitmap.Config.ARGB_8888;
                in = ctx.getAssets().open(ap);
                raw = BitmapFactory.decodeStream(in, null, opt);
            } catch (Throwable ignored) {
            } finally { if (in != null) try { in.close(); } catch (Exception ignored) {} }
        } else if (isCustom(wpId)) {
            java.io.File f = customFile(ctx, wpId);
            if (f != null && f.exists()) raw = decodeSampledFile(f.getAbsolutePath(), w, h);
        }
        if (raw == null) return null;
        Bitmap out = centerCropScale(raw, w, h);
        if (raw != out && !raw.isRecycled()) raw.recycle();
        return out;
    }

    private static Bitmap decodeSampledFile(String path, int targetW, int targetH) {
        try {
            BitmapFactory.Options bnd = new BitmapFactory.Options();
            bnd.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, bnd);
            int sample = 1;
            while (bnd.outWidth / (sample * 2) >= targetW || bnd.outHeight / (sample * 2) >= targetH) sample *= 2;
            BitmapFactory.Options opt = new BitmapFactory.Options();
            opt.inSampleSize = sample; opt.inPreferredConfig = Bitmap.Config.ARGB_8888;
            return BitmapFactory.decodeFile(path, opt);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 轻量采样解码壁纸底图（目标约 reqW×reqH），避免 1280 原图 inSampleSize=1 全量解码再缩放。 */
    static Bitmap decodeAssetSampled(Context ctx, String wpId, int reqW, int reqH) {
        if (isCustom(wpId)) {
            java.io.File cf = customFile(ctx, wpId);
            return cf != null && cf.exists() ? decodeSampledFile(cf.getAbsolutePath(), reqW, reqH) : null;
        }
        if (!isOfficial(wpId) || ctx == null) return null;
        String ap = assetPathFor(wpId);
        InputStream in = null;
        try {
            BitmapFactory.Options bnd = new BitmapFactory.Options();
            bnd.inJustDecodeBounds = true;
            in = ctx.getAssets().open(ap);
            BitmapFactory.decodeStream(in, null, bnd);
            in.close(); in = null;
            int sample = 1;
            while (bnd.outWidth / (sample * 2) >= reqW) sample *= 2;
            BitmapFactory.Options opt = new BitmapFactory.Options();
            opt.inSampleSize = sample;
            opt.inPreferredConfig = Bitmap.Config.ARGB_8888;
            in = ctx.getAssets().open(ap);
            return BitmapFactory.decodeStream(in, null, opt);
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Exception ignored) {}
        }
    }

    /** 解码官方或自定义壁纸用于背景底图：只需约 960x540 源像素。 */
    static Bitmap decodeFullAsset(Context ctx, String wpId) {
        if (isCustom(wpId)) {
            java.io.File cf = customFile(ctx, wpId);
            return cf != null ? decodeSampledFile(cf.getAbsolutePath(), 960, 540) : null;
        }
        if (!isOfficial(wpId) || ctx == null) return null;
        String ap = assetPathFor(wpId);
        InputStream in = null;
        try {
            BitmapFactory.Options bnd = new BitmapFactory.Options();
            bnd.inJustDecodeBounds = true;
            in = ctx.getAssets().open(ap);
            BitmapFactory.decodeStream(in, null, bnd);
            in.close(); in = null;
            int sample = 1;
            while (bnd.outWidth / (sample * 2) >= 960) sample *= 2;
            BitmapFactory.Options opt = new BitmapFactory.Options();
            opt.inSampleSize = sample;
            opt.inPreferredConfig = Bitmap.Config.ARGB_8888;
            in = ctx.getAssets().open(ap);
            Bitmap b = BitmapFactory.decodeStream(in, null, opt);
            in.close(); in = null;
            return b;
        } catch (Throwable t) {
            return null;
        } finally { if (in != null) try { in.close(); } catch (Exception ignored) {} }
    }

    private static Bitmap centerCropScale(Bitmap src, int w, int h) {
        Bitmap dst = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(dst);
        drawCenterCrop(c, src, 0f, 0f, (float) w, (float) h);
        return dst;
    }

    private static final android.graphics.Paint CROP_PAINT = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG | android.graphics.Paint.FILTER_BITMAP_FLAG);
    private static final Rect CROP_SRC = new Rect();
    private static final android.graphics.RectF CROP_DST = new android.graphics.RectF();

    static void drawCenterCrop(Canvas c, Bitmap src, float l, float t, float r, float b) {
        synchronized (CROP_PAINT) {
            int sw = src.getWidth(), sh = src.getHeight();
            float targetR = (r - l) / (b - t), srcR = (float) sw / (float) sh;
            int cw = sw, ch = sh, cx0 = 0, cy0 = 0;
            if (srcR > targetR) { cw = (int) Math.round(sh * targetR); cx0 = (sw - cw) / 2; }
            else { ch = (int) Math.round(sw / targetR); cy0 = (int) Math.round((sh - ch) * 0.42f); }
            CROP_SRC.set(cx0, cy0, cx0 + cw, cy0 + ch);
            CROP_DST.set(l, t, r, b);
            c.drawBitmap(src, CROP_SRC, CROP_DST, CROP_PAINT);
        }
    }

    private static Bitmap makeProceduralThumb(String wpId, int w, int h) {
        Bitmap dst = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(dst);
        int[] stops = Themes.wpGradient(wpId, true);
        PaintHolder.drawStops(c, w, h, stops);
        int[] orbs = Themes.wpOrbs(wpId, true);
        float[] gx = {0.12f * w, 0.8f * w, 0.5f * w}, gy = {0.15f * h, 0.25f * h, 0.9f * h};
        for (int i = 0; i < 3; i++) {
            PaintHolder.drawOrb(c, w, h, gx[i], gy[i], w * 0.5f, orbs[i % orbs.length]);
        }
        return dst;
    }

    private static final class PaintHolder {
        static final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG | android.graphics.Paint.DITHER_FLAG);
        static void drawStops(Canvas c, int w, int h, int[] stops) {
            p.setShader(new LinearGradient(0, 0, w, h, stops, null, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p);
            p.setShader(null);
        }
        static void drawOrb(Canvas c, int w, int h, float cx, float cy, float r, int color) {
            p.setShader(new RadialGradient(cx, cy, r, new int[]{color, Colors.withAlpha(color, 0)}, null, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, p);
            p.setShader(null);
        }
    }

    private Wallpapers() {}
}
