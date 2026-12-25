package com.kmdgc.c2guard;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * App 本地官方外观与动画偏好（SharedPreferences 持久化，立即生效）。
 * 彩色自定义主题已舍弃；仅 iOS 18 / iOS 27 官方风格 + 浅色/深色/自动。
 */
final class AppSettings {
    final SharedPreferences sp;
    final Context appContext;

    String uiStyle;           // ios18 / ios27
    String appearanceMode;    // light / dark / auto
    int glassDensity;         // 20..95 %
    int glassHighlight;       // 0..100 %
    int wallpaperBlur;        // 0..100 % 背景壁纸模糊度（0% = 清晰原图）
    String glassWallpaper;    // aurora / sunrise / ocean / graphite

    String animSpeed;         // slow / medium / fast（慢 / 中 / 快）
    String animLevel;         // basic / standard / full（基础 / 适中 / 完整）
    boolean soundOn;
    String framePref;         // auto / eco / smooth
    int trendMinutes;         // 20 / 40 / 80
    final int[] homeCards = new int[]{0, 1, 2, 3}; // 4 home card slots (0..7 metric types)

    AppSettings(Context c) {
        appContext = c.getApplicationContext();
        sp = appContext.getSharedPreferences(UiConfig.PREFS_NAME, Context.MODE_PRIVATE);
        load();
    }

    void load() {
        uiStyle = sp.getString("ui_style", Themes.IOS27);
        if (!Themes.IOS18.equals(uiStyle) && !Themes.IOS27.equals(uiStyle)) uiStyle = Themes.IOS27;
        appearanceMode = sp.getString("appearance_mode", "light");
        if (!"light".equals(appearanceMode) && !"dark".equals(appearanceMode) && !"auto".equals(appearanceMode)) {
            appearanceMode = "auto";
        }
        glassDensity = Math.max(20, Math.min(95, sp.getInt("glass_density", 72)));
        glassHighlight = Math.max(0, Math.min(100, sp.getInt("glass_highlight", 55)));
        wallpaperBlur = Math.max(0, Math.min(100, sp.getInt("wallpaper_blur", 20)));
        glassWallpaper = sp.getString("glass_wallpaper", "o18_01"); // 默认官方原生壁纸 iPadOS 18 粉紫彩浪

        animSpeed = sp.getString("anim_speed", "medium");
        if (!"slow".equals(animSpeed) && !"medium".equals(animSpeed) && !"fast".equals(animSpeed)) animSpeed = "medium";
        animLevel = sp.getString("anim_level", "standard");
        if (!"basic".equals(animLevel) && !"standard".equals(animLevel) && !"full".equals(animLevel)) animLevel = "standard";

        soundOn = sp.getBoolean("app_sound", true);
        framePref = sp.getString("frame_pref", "auto");
        trendMinutes = sp.getInt("trend_minutes", 80);
        String hc = sp.getString("home_cards", "0,5,1,2");
        String[] parts = hc == null ? new String[0] : hc.split(",");
        for (int i = 0; i < 4 && i < parts.length; i++) {
            try {
                int v = Integer.parseInt(parts[i].trim());
                if (v >= 0 && v < 8) homeCards[i] = v;
            } catch (Exception ignored) {}
        }
    }

    void setCardType(int slot, int type) {
        if (slot < 0 || slot >= 4 || type < 0 || type >= 8) return;
        homeCards[slot] = type;
        saveCards();
    }

    void resetCards() {
        homeCards[0] = 0; homeCards[1] = 1; homeCards[2] = 2; homeCards[3] = 3;
        saveCards();
    }

    private void saveCards() {
        sp.edit().putString("home_cards", homeCards[0] + "," + homeCards[1] + "," + homeCards[2] + "," + homeCards[3]).apply();
    }

    void setString(String key, String val) {
        sp.edit().putString(key, val).apply();
        if ("ui_style".equals(key)) uiStyle = val;
        else if ("appearance_mode".equals(key)) appearanceMode = val;
        else if ("glass_wallpaper".equals(key)) glassWallpaper = val;
        else if ("anim_speed".equals(key)) animSpeed = val;
        else if ("anim_level".equals(key)) animLevel = val;
        else if ("frame_pref".equals(key)) framePref = val;
    }

    void setBool(String key, boolean val) {
        sp.edit().putBoolean(key, val).apply();
        if ("app_sound".equals(key)) soundOn = val;
        if (FeatureFlags.isKnown(key) || FeatureFlags.READ_ONLY_KEY.equals(key)) FeatureFlags.set(appContext, key, val);
    }

    void setInt(String key, int val) {
        sp.edit().putInt(key, val).apply();
        if ("glass_density".equals(key)) glassDensity = val;
        else if ("glass_highlight".equals(key)) glassHighlight = val;
        else if ("wallpaper_blur".equals(key)) wallpaperBlur = Math.max(0, Math.min(100, val));
        else if ("trend_minutes".equals(key)) trendMinutes = val;
    }

    /** 实时预览只改内存字段、不落盘，按 OK 才写盘。 */
    void setIntPreview(String key, int val) {
        if ("glass_density".equals(key)) glassDensity = val;
        else if ("glass_highlight".equals(key)) glassHighlight = val;
        else if ("wallpaper_blur".equals(key)) wallpaperBlur = Math.max(0, Math.min(100, val));
    }

    void setStringPreview(String key, String val) {
        if ("glass_wallpaper".equals(key)) glassWallpaper = val;
    }

    /** 取消预览时从已持久化的偏好还原。 */
    void reloadSavedGlass() {
        glassDensity = sp.getInt("glass_density", 72);
        glassHighlight = sp.getInt("glass_highlight", 55);
        wallpaperBlur = Math.max(0, Math.min(100, sp.getInt("wallpaper_blur", 20)));
        glassWallpaper = sp.getString("glass_wallpaper", "o18_01"); // 默认官方原生壁纸 iPadOS 18 粉紫彩浪
    }
}
