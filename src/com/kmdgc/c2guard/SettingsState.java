package com.kmdgc.c2guard;

import android.view.KeyEvent;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 设置中心状态机（纯状态，不直接碰 Canvas）：
 * PAGE_SETTINGS(两级设置) / PAGE_EDIT(参数编辑器) / PAGE_WL(保护名单) / PAGE_REPORT(诊断报告)
 * / PAGE_WALL(连续平滑滚动壁纸画廊) / PAGE_CARDS(主页卡片自定义) / PAGE_UPLOAD(扫码传壁纸)。
 */
final class SettingsState {
    static final int PAGE_MAIN = 0, PAGE_SETTINGS = 1, PAGE_EDIT = 2, PAGE_WL = 3, PAGE_REPORT = 4,
            PAGE_WALL = 5, PAGE_CARDS = 6, PAGE_UPLOAD = 7, PAGE_DIAG = 8;
    static final int VISIBLE_ITEMS = 5;
    static final int VISIBLE_WL = 6;
    static final int VISIBLE_CHOICES = 5;
    static final int VISIBLE_REPORT = 14;

    interface Host {
        GuardState state();
        AppSettings prefs();
        long sendCmd(String cmd);
        long sendSetCfg(String key, String value);
        void snack(String msg);
        void clickSound();
        void changedLocal();
        void previewLocal(String key, String value);
        void restorePreview();
        void openConfirm(int kind, String title, String msg, String cmd, int defaultBtn);
        void ensureApps();
        void openDiagnostics();
        void openDiagnosticsPage(int page);
        void openSettingsSearch();
        void requestReport();
        void openUpdateChecker();
        void wakeFrame();
        float animSpeedMul(); // 1000 = 基础档瞬时吸附；否则为速度倍率（慢0.6 / 中1.0 / 快1.8）
        android.content.Context context();
    }

    int page = PAGE_MAIN;

    // Two-pane state
    int setCat = 0;
    int setZone = 0;
    int itemIdx = 0, itemScroll = 0;
    private final int[] catItemMem = new int[Params.CAT_NAMES.length];

    // Level 3 editor
    Params.Spec editParam = null;
    int editIntVal = 0;
    int editH = 205, editS = 70, editV = 65, colorZone = 0, editPresetIdx = 0;
    String editColorVal = "def";
    int choiceIdx = 0, choiceScroll = 0;
    boolean saving = false;
    String editError = "";
    long editReqId = 0L;
    String editSavingVal = "";
    // Optimistic display values while guard hot-applies set_cfg in the background (cleared when real state catches up)
    final java.util.Map<String, String> pendingVals = new java.util.HashMap<>();
    final java.util.Map<String, Long> pendingExp = new java.util.HashMap<>();

    // Whitelist page
    List<String[]> wlApps = new ArrayList<>();
    boolean wlLoaded = false;
    int wlFocus = 0, wlScroll = 0;
    final Set<String> wlExtra = new HashSet<>();
    boolean wlDirty = false, wlSyncing = false, wlRetryNeeded = false, wlLoadFailed = false;
    String wlLastError = "", wlSentValue = "";
    long wlLastToggleAt = 0L;

    // Report page
    String reportText = "";
    int reportScroll = 0;
    boolean awaitingReport = false;
    long reportRequestedAt = 0L;

    // Wallpaper gallery: wpZone 0 = 顶部分组标签, 1 = 缩略图网格, 2 = 右上「扫码上传」按钮
    int wpGroup = 0, wpIdx = 0, wpZone = 1;
    int wpFirstRow = 0;

    // Card customizer page
    int cardSlot = 0;
    int cardsReturnPage = PAGE_MAIN;

    // Upload page: upBtn 0 = 去自定义壁纸挑选, 1 = 返回上级
    int upBtn = 0, upSessionCount = 0, upReturnPage = PAGE_SETTINGS, wallReturnPage = PAGE_SETTINGS;
    boolean forceServerRetry = false;
    int reportCol = 0;

    // Global unified selection & scroll animations (ticked in tick(), drawn by SettingsRenderer)
    float itemSelY = -1f, catSelY = -1f, wpFocusCx = -1f, wpFocusCy = -1f, wpTabX = -1f;
    float choiceSelY = -1f, wlSelY = -1f, editValAnim = -999f, itemScrollAnim = -1f, cardFocusX = -1f, upBtnAnim = -1f;
    float layoutGroupTop = 222f, layoutRowH = 64f, layoutStep = 64f;
    final float[] toggleAnims = new float[40];
    final DiagCenter diag = new DiagCenter();
    private int lastDiagAnimRoute = -1;
    private DiagCenter.Wake diagWakeRunnable;
    private long lastAnimMs = 0L, lastRepeatAt = 0L;
    private int lastAnimKey = -1, lastChoiceScroll = -1, lastWlScroll = -1, lastWpGroup = -1, lastWpZone = -1;
    private boolean toggleInit = false;

    // Shared geometry helpers used by both animation tick and renderer (single source of truth)
    static float wpTabLeft(int g) { return 128f + g * 212f; }
    static final float WP_TAB_W = 200f;
    static float cardEditorLeft(int s) { return 108f + s * 272f; }
    static final float CARD_ED_W = 250f;

    void resetGalleryAnims() {
        lastWpGroup = -1; lastWpZone = -1; wpFocusCx = -1f; wpFocusCy = -1f; wpTabX = -1f; wpRowOffset = -1f;
    }

    void openWallpaperGallery(Host h) { openWallpaperGallery(h, PAGE_SETTINGS); }

    void openWallpaperGallery(Host h, int returnPage) {
        Wallpapers.refreshCustom(h.context());
        wallReturnPage = returnPage;
        int[] loc = Wallpapers.locate(h.prefs().glassWallpaper);
        wpGroup = loc[0]; wpIdx = loc[1]; wpZone = 1;
        wpFirstRow = 0;
        resetGalleryAnims();
        page = PAGE_WALL;
        h.clickSound();
    }



    void openCards(int returnPage, int initialSlot, Host h) {
        cardsReturnPage = returnPage;
        cardSlot = Math.max(0, Math.min(3, initialSlot));
        cardFocusX = -1f;
        page = PAGE_CARDS;
        h.clickSound();
    }

    void openUpload(Host h) { openUpload(h, PAGE_SETTINGS); }

    void openUpload(Host h, int returnPage) {
        upBtn = 0; upBtnAnim = -1f; upSessionCount = 0;
        upReturnPage = returnPage;
        page = PAGE_UPLOAD;
        h.clickSound();
    }

    void open() {
        page = PAGE_SETTINGS;
        setZone = 0;
        itemIdx = catItemMem[setCat];
        itemScroll = 0;
    }

    void navigateTo(int category, int item) {
        if (category < 0 || category >= Params.ITEMS.length) return;
        setCat = category; setZone = 1; itemIdx = item; itemScroll = 0;
        adjustItemScroll(); page = PAGE_SETTINGS; lastAnimKey = -1;
    }

    Params.Spec[] curItems() { return Params.ITEMS[setCat]; }

    void openDiagnosticPage(int diagPage, Host h) {
        android.content.Context ctx = h.context();
        if (ctx instanceof MainActivity) {
            if (diagWakeRunnable == null) diagWakeRunnable = h::wakeFrame;
            diag.attach((MainActivity) ctx, diagWakeRunnable);
        }
        diag.bindState(this);
        if (page != PAGE_DIAG) diagReturnPage = page;
        setZone = 1;
        diag.openFromPage(diagPage, this);
        lastDiagAnimRoute = -1;
        page = PAGE_DIAG;
        h.clickSound();
    }

    int diagReturnPage = PAGE_MAIN;
    int diagNavRank() { return diag.routeKey(); }

    void adjustDiagScroll() {
        int n = diag.rows.size();
        if (n <= 0) { itemIdx = 0; itemScroll = 0; return; }
        if (itemIdx < 0) itemIdx = 0;
        if (itemIdx >= n) itemIdx = n - 1;
        if (itemIdx < itemScroll) itemScroll = itemIdx;
        if (itemIdx >= itemScroll + VISIBLE_ITEMS) itemScroll = itemIdx - VISIBLE_ITEMS + 1;
        diag.rightLabel = "第 " + (itemIdx + 1) + " / " + n + " 项";
    }

    private int findItemIdx(String key) {
        Params.Spec[] items = curItems();
        for (int i = 0; i < items.length; i++) if (key.equals(items[i].key)) return i;
        return 0;
    }

    private void goBackToAppearanceItem(String key, Host h) {
        setCat = 4; setZone = 1;
        itemIdx = findItemIdx(key);
        adjustItemScroll();
        page = PAGE_SETTINGS;
        lastAnimKey = -1;
        h.clickSound();
    }

    /** Tick timers and global unified selection/scroll/toggle animations. Returns true if animation still active. */
    boolean tick(long nowMs, Host h) {
        if (wlDirty && !wlSyncing && !wlRetryNeeded && nowMs - wlLastToggleAt > 600L) flushWhitelist(h);
        if (awaitingReport && nowMs - reportRequestedAt > 30000L) {
            awaitingReport = false;
            h.snack("报告生成超时，返回后重进即可刷新");
        }
        if (page == PAGE_REPORT && !awaitingReport && nowMs - reportRequestedAt > 15000L) {
            awaitingReport = true; reportRequestedAt = nowMs;
            h.requestReport();
        }

        float dt = lastAnimMs == 0L ? 0.016f : (nowMs - lastAnimMs) / 1000f;
        if (dt < 0f || dt > 0.1f) dt = 0.016f;
        lastAnimMs = nowMs;
        float sm = h.animSpeedMul();
        boolean instant = sm > 500f;
        boolean active = false;

        // 1. Settings L1/L2 selection highlight + smooth list scroll + switch toggle
        int animKey = page * 1000 + setCat * 100 + setZone;
        if (page == PAGE_DIAG) {
            diag.tickStatus();
            int dKey = diag.routeKey();
            boolean routeJustChanged = lastDiagAnimRoute != dKey;
            float sa = itemScrollAnim;
            if (sa < 0f || instant || lastDiagAnimRoute != dKey) itemScrollAnim = itemScroll;
            else {
                itemScrollAnim = approachPx(itemScrollAnim, itemScroll, UiTokens.RATE_OVERLAY * sm, dt, 0.002f);
                if (Math.abs(itemScrollAnim - itemScroll) > 0.002f) active = true;
            }
            float targetI = layoutGroupTop + (itemIdx - itemScrollAnim) * layoutStep + layoutRowH * 0.5f;
            if (itemSelY < 0f || instant || lastDiagAnimRoute != dKey) itemSelY = targetI;
            else itemSelY = approachPx(itemSelY, targetI, UiTokens.RATE_OVERLAY * sm, dt);
            if (Math.abs(itemSelY - targetI) > 0.3f) active = true;
            lastDiagAnimRoute = dKey;
            for (int i = 0; i < diag.rows.size() && i < toggleAnims.length; i++) {
                if (!diag.rows.get(i).isBool) continue;
                float target = diag.rows.get(i).boolOn ? 1f : 0f;
                if (instant || routeJustChanged) toggleAnims[i] = target;
                else {
                    toggleAnims[i] = approachPx(toggleAnims[i], target, instant ? 1000f : (UiTokens.RATE_OVERLAY * sm), dt, 0.004f);
                    if (Math.abs(toggleAnims[i] - target) > 0.004f) active = true;
                }
            }
            lastAnimKey = page;
        } else if (page == PAGE_SETTINGS && setZone == 1) {
            if (itemScrollAnim < 0f || animKey != lastAnimKey || instant) itemScrollAnim = itemScroll;
            else {
                itemScrollAnim = approachPx(itemScrollAnim, itemScroll, UiTokens.RATE_OVERLAY * sm, dt, 0.002f);
                if (Math.abs(itemScrollAnim - itemScroll) > 0.002f) active = true;
            }
            float targetI = layoutGroupTop + (itemIdx - itemScrollAnim) * layoutStep + layoutRowH * 0.5f;
            if (itemSelY < 0f || instant || (lastAnimKey / 1000) != page || (lastAnimKey % 100) != setZone || (lastAnimKey % 1000) / 100 != setCat) {
                itemSelY = targetI;
            } else {
                itemSelY = approachPx(itemSelY, targetI, UiTokens.RATE_OVERLAY * sm, dt);
            }
            if (Math.abs(itemSelY - targetI) > 0.3f) active = true;

            Params.Spec[] items = curItems();
            for (int i = 0; i < items.length && i < 16; i++) {
                if (items[i].type != Params.T_BOOL) continue;
                float target = valInt(items[i], h.state(), h.prefs()) == 1 ? 1f : 0f;
                if (!toggleInit || instant) toggleAnims[i] = target;
                else {
                    toggleAnims[i] = approachPx(toggleAnims[i], target, instant ? 1000f : (UiTokens.RATE_OVERLAY * sm), dt, 0.004f);
                    if (Math.abs(toggleAnims[i] - target) > 0.004f) active = true;
                }
            }
            toggleInit = true;
        } else {
            itemScrollAnim = -1f;
            toggleInit = false;
            if (page == PAGE_SETTINGS && setZone == 0) {
                float targetC = layoutGroupTop + setCat * layoutStep + layoutRowH * 0.5f;
                if ((lastAnimKey / 1000) != page || (lastAnimKey % 100) != setZone || instant || catSelY < 0f) catSelY = targetC;
                else catSelY = approachPx(catSelY, targetC, 18f * sm, dt);
                if (Math.abs(catSelY - targetC) > 0.3f) active = true;
            }
        }
        lastAnimKey = animKey;

        // 2. Editor choice list & int slider
        if (page == PAGE_EDIT && editParam != null) {
            if (editParam.type == Params.T_CHOICE) {
                float tcy = layoutGroupTop + Math.max(0, choiceIdx - choiceScroll) * layoutStep + layoutRowH * 0.5f;
                if (choiceScroll != lastChoiceScroll || choiceSelY < 0f || instant) choiceSelY = tcy;
                else choiceSelY = approachPx(choiceSelY, tcy, 18f * sm, dt);
                if (Math.abs(choiceSelY - tcy) > 0.3f) active = true;
                lastChoiceScroll = choiceScroll;
            } else if (editParam.type == Params.T_INT || editParam.type == Params.T_FSIZE) {
                if (editValAnim < -900f || instant) editValAnim = editIntVal;
                else editValAnim = approachPx(editValAnim, editIntVal, 22f * sm, dt, 0.02f);
                if (Math.abs(editValAnim - editIntVal) > 0.02f) active = true;
            }
        } else {
            choiceSelY = -1f; editValAnim = -999f; lastChoiceScroll = -1;
        }

        // 3. Whitelist
        if (page == PAGE_WL) {
            float twl = 220f + Math.max(0, wlFocus - wlScroll) * 56f + 28f;
            if (wlScroll != lastWlScroll || wlSelY < 0f || instant) wlSelY = twl;
            else wlSelY = approachPx(wlSelY, twl, 18f * sm, dt);
            if (Math.abs(wlSelY - twl) > 0.3f) active = true;
            lastWlScroll = wlScroll;
        } else { wlSelY = -1f; lastWlScroll = -1; }

        // 4. Wallpaper gallery continuous vertical scroll + horizontal focus glide + tab pill slide
        if (page == PAGE_WALL) {
            int count = Wallpapers.countOf(wpGroup);
            int rows = Math.max(1, (count + 2) / 3);
            int fr = wpFirstRow, fRow = wpIdx / 3;
            if (fRow < fr) fr = fRow;
            else if (fRow >= fr + 2) fr = fRow - 1;
            fr = Math.max(0, Math.min(fr, Math.max(0, rows - 2)));
            wpFirstRow = fr;

            int col = wpIdx % 3;
            float tx = 124f + col * 356f + 160f;
            float ty = 132f + (wpIdx / 3 - wpRowOffset) * 238f + 90f;
            boolean groupOrZoneChanged = lastWpGroup != wpGroup || wpZone != lastWpZone;
            if (groupOrZoneChanged || wpRowOffset < 0f || instant) {
                wpRowOffset = fr;
            } else {
                wpRowOffset = approachPx(wpRowOffset, fr, UiTokens.RATE_OVERLAY * sm, dt);
                if (Math.abs(wpRowOffset - fr) > 0.002f) active = true;
            }
            float targetFy = 132f + (wpIdx / 3 - wpRowOffset) * 238f + 90f;
            if (groupOrZoneChanged || instant || wpFocusCx < 0f) {
                wpFocusCx = tx; wpFocusCy = targetFy;
            } else {
                wpFocusCx = approachPx(wpFocusCx, tx, UiTokens.RATE_OVERLAY * sm, dt);
                wpFocusCy = approachPx(wpFocusCy, targetFy, UiTokens.RATE_OVERLAY * sm, dt);
                if (Math.abs(wpFocusCx - tx) > 0.3f || Math.abs(wpFocusCy - targetFy) > 0.3f) active = true;
            }
            float ttab = wpTabLeft(wpGroup);
            if (wpTabX < 0f || instant) wpTabX = ttab;
            else wpTabX = approachPx(wpTabX, ttab, UiTokens.RATE_OVERLAY * sm, dt);
            if (Math.abs(wpTabX - ttab) > 0.3f) active = true;
            lastWpGroup = wpGroup; lastWpZone = wpZone;
        } else { wpTabX = -1f; wpRowOffset = -1f; wpFocusCx = -1f; lastWpGroup = -1; }

        // 5. Card editor & upload button smooth positions
        if (page == PAGE_CARDS) {
            float tx = cardEditorLeft(cardSlot) + CARD_ED_W * 0.5f;
            if (cardFocusX < 0f || instant) cardFocusX = tx;
            else cardFocusX = approachPx(cardFocusX, tx, UiTokens.RATE_OVERLAY * sm, dt);
            if (Math.abs(cardFocusX - tx) > 0.3f) active = true;
        } else cardFocusX = -1f;

        if (page == PAGE_UPLOAD) {
            if (upBtnAnim < 0f || instant) upBtnAnim = upBtn;
            else upBtnAnim = approachPx(upBtnAnim, upBtn, UiTokens.RATE_OVERLAY * sm, dt);
            if (Math.abs(upBtnAnim - upBtn) > 0.002f) active = true;
        } else upBtnAnim = -1f;

        return active;
    }

    /** Next wall-clock timer that can change state/pixels; lets DashboardView sleep (zero idle redraw). */
    long nextTimerDelayMs(long nowMs) {
        long best = Long.MAX_VALUE;
        if (wlDirty && !wlSyncing && !wlRetryNeeded) best = Math.min(best, Math.max(0L, 650L - (nowMs - wlLastToggleAt)));
        if (awaitingReport) best = Math.min(best, Math.max(0L, 30100L - (nowMs - reportRequestedAt)));
        else if (page == PAGE_REPORT) best = Math.min(best, Math.max(0L, 15100L - (nowMs - reportRequestedAt)));
        long now = System.currentTimeMillis();
        for (Long exp : pendingExp.values()) {
            if (exp != null) best = Math.min(best, Math.max(0L, exp - now + 50L));
        }
        return best == Long.MAX_VALUE ? -1L : best;
    }

    private float wpRowOffset = -1f;
    float currentWpRowOffset() { return wpRowOffset < 0f ? wpFirstRow : wpRowOffset; }

    private static float approachPx(float cur, float target, float rate, float dt) {
        if (rate > 500f || cur < 0f) return target;
        float v = cur + (target - cur) * (1f - (float) Math.exp(-rate * dt));
        return Math.abs(target - v) < 0.4f ? target : v;
    }

    private static float approachPx(float cur, float target, float rate, float dt, float eps) {
        if (rate > 500f) return target;
        float v = cur + (target - cur) * (1f - (float) Math.exp(-rate * dt));
        return Math.abs(target - v) < eps ? target : v;
    }

    private void adjustItemScroll() {
        int n = curItems().length;
        if (itemIdx < 0) itemIdx = 0;
        if (itemIdx >= n) itemIdx = n - 1;
        if (itemIdx < itemScroll) itemScroll = itemIdx;
        if (itemIdx >= itemScroll + VISIBLE_ITEMS) itemScroll = itemIdx - VISIBLE_ITEMS + 1;
        catItemMem[setCat] = itemIdx;
    }

    // ---- Touch helpers (phone / touch TV): select rows directly without a remote ---- 
    void touchEnterCategory() {
        itemIdx = catItemMem[setCat]; itemScroll = 0; adjustItemScroll(); setZone = 1;
    }

    void touchSelectItem(int idx) {
        Params.Spec[] items = curItems();
        if (idx < 0 || idx >= items.length) return;
        itemIdx = idx; adjustItemScroll();
    }

    void touchSelectChoice(int idx) {
        Params.Spec p = editParam;
        if (p == null || p.choices == null) return;
        if (idx < 0 || idx >= p.choices.length) return;
        choiceIdx = idx; adjustChoiceScroll(p);
    }

    private void adjustChoiceScroll(Params.Spec p) {
        if (p == null || p.choices == null) { choiceScroll = 0; return; }
        int n = p.choices.length;
        if (choiceIdx < 0) choiceIdx = 0;
        if (choiceIdx >= n) choiceIdx = n - 1;
        if (choiceIdx < choiceScroll) choiceScroll = choiceIdx;
        if (choiceIdx >= choiceScroll + VISIBLE_CHOICES) choiceScroll = choiceIdx - VISIBLE_CHOICES + 1;
        int maxScroll = Math.max(0, n - VISIBLE_CHOICES);
        if (choiceScroll > maxScroll) choiceScroll = maxScroll;
        if (choiceScroll < 0) choiceScroll = 0;
    }

    private void adjustWlScroll() {
        int n = wlApps.size();
        if (n == 0) { wlFocus = 0; wlScroll = 0; return; }
        if (wlFocus < 0) wlFocus = 0;
        if (wlFocus >= n) wlFocus = n - 1;
        if (wlFocus < wlScroll) wlScroll = wlFocus;
        if (wlFocus >= wlScroll + VISIBLE_WL) wlScroll = wlFocus - VISIBLE_WL + 1;
    }

    void onInstalledApps(List<String[]> apps, Host h) {
        String focusedPkg = (wlFocus >= 0 && wlFocus < wlApps.size()) ? wlApps.get(wlFocus)[0] : null;
        wlApps = apps == null ? new ArrayList<String[]>() : new ArrayList<>(apps);
        wlLoaded = !wlApps.isEmpty();
        wlLoadFailed = !wlLoaded;
        if (focusedPkg != null) {
            for (int i = 0; i < wlApps.size(); i++) if (focusedPkg.equals(wlApps.get(i)[0])) { wlFocus = i; break; }
        }
        adjustWlScroll();
        h.changedLocal();
    }

    void onReport(String content, Host h) {
        awaitingReport = false;
        reportRequestedAt = System.currentTimeMillis();
        reportText = content == null ? "" : content;
        if (page != PAGE_REPORT) { reportScroll = 0; reportCol = 0; }
        if (page == PAGE_SETTINGS || page == PAGE_REPORT) {
            h.restorePreview();
            page = PAGE_REPORT;
            h.clickSound();
        } else {
            h.snack("诊断报告已生成，在安全与诊断页查看运行报告");
        }
        h.changedLocal();
    }

    void onParamResult(long reqId, String key, boolean ok, String msg, Host h) {
        if ("PROTECT_EXTRA".equals(key)) {
            wlSyncing = false;
            if (ok) {
                wlLastError = "";
                if (currentWlString().equals(wlSentValue)) {
                    wlDirty = false; wlRetryNeeded = false;
                    h.snack("保护名单已保存并生效");
                } else {
                    wlDirty = true; wlRetryNeeded = false; wlLastToggleAt = System.currentTimeMillis();
                    h.snack("名单有新改动，继续同步中…");
                }
            } else {
                wlLastError = GuardState.cfgErrorLabel(msg);
                wlRetryNeeded = true; wlDirty = true;
                h.snack("名单保存失败，" + wlLastError);
            }
            h.changedLocal();
            return;
        }

        if (editReqId != 0L && reqId == editReqId && editParam != null && editParam.key.equals(key)) {
            editReqId = 0L;
            saving = false;
            if (ok) {
                putPending(key, editSavingVal);
                if ("PERF_MODE".equals(key)) putPending("INTERVAL", String.valueOf(profileInterval(editSavingVal)));
                editParam = null; editError = ""; page = PAGE_SETTINGS; setZone = 1;
                h.snack("已保存并立即生效"); h.changedLocal();
            } else {
                editError = GuardState.cfgErrorLabel(msg);
                h.snack(editError); h.changedLocal();
            }
            return;
        }

        // List toggle or superseded/cancelled editor request
        if (!ok) {
            pendingVals.remove(key); pendingExp.remove(key);
            h.snack("未保存，" + GuardState.cfgErrorLabel(msg));
        }
        h.changedLocal();
    }

    private static int profileInterval(String mode) {
        if ("eco".equals(mode)) return 120;
        if ("turbo".equals(mode)) return 30;
        return 60;
    }

    private String currentWlString() {
        StringBuilder sb = new StringBuilder();
        for (String s : new java.util.TreeSet<>(wlExtra)) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(s);
        }
        return sb.toString();
    }

    private boolean flushWhitelist(Host h) {
        if (wlSyncing) return true;
        String val = currentWlString();
        if (val.length() > 1200 || !val.matches("[A-Za-z0-9_. ]*")) {
            wlLastError = "白名单超长（" + val.length() + "/1200 字符）或含非法字符，请减少勾选";
            wlRetryNeeded = true; wlDirty = true; wlSyncing = false;
            h.snack(wlLastError);
            return false;
        }
        wlLastError = ""; wlSentValue = val;
        wlDirty = false; wlRetryNeeded = false; wlSyncing = true;
        h.sendSetCfg("PROTECT_EXTRA", val);
        return true;
    }

    private boolean throttleRepeat(boolean repeat, long now) {
        if (!repeat) { lastRepeatAt = now; return false; }
        if (now - lastRepeatAt < 90L) return true;
        lastRepeatAt = now;
        return false;
    }

    boolean handleKey(int keyCode, KeyEvent ev, Host h) {
        if (page == PAGE_MAIN) return false;
        if (page == PAGE_DIAG) { diag.handleKey(keyCode, ev, this, h); return true; }
        boolean repeat = ev.getRepeatCount() > 0;
        long now = System.currentTimeMillis();

        if (page == PAGE_SETTINGS) {
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                if (setZone == 1) { setZone = 0; h.clickSound(); return true; }
                page = PAGE_MAIN;
                h.clickSound();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_MENU) {
                setZone = 1 - setZone;
                h.clickSound();
                return true;
            }
            if (setZone == 0) {
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (throttleRepeat(repeat, now)) return true;
                    int d = keyCode == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1;
                    int next = Math.max(0, Math.min(Params.CAT_NAMES.length - 1, setCat + d));
                    if (next != setCat) {
                        setCat = next; itemIdx = catItemMem[setCat]; itemScroll = 0;
                        adjustItemScroll(); h.clickSound();
                    }
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || isOk(keyCode)) {
                    if (repeat) return true;
                    setZone = 1; itemIdx = catItemMem[setCat]; adjustItemScroll();
                    h.clickSound();
                    return true;
                }
                return true;
            } else {
                Params.Spec[] items = curItems();
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    setZone = 0; h.clickSound(); return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (throttleRepeat(repeat, now)) return true;
                    int d = keyCode == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1;
                    int next = Math.max(0, Math.min(items.length - 1, itemIdx + d));
                    if (next != itemIdx) {
                        itemIdx = next; adjustItemScroll(); h.clickSound();
                    }
                    return true;
                }
                if (isOk(keyCode)) {
                    if (repeat) return true;
                    activateItem(items[itemIdx], h);
                    return true;
                }
                return true;
            }
        }

        if (page == PAGE_EDIT) {
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                boolean wasSaving = saving;
                editReqId = 0L; // ignore late UI side effects of this session
                h.restorePreview();
                editParam = null; editError = ""; saving = false;
                page = PAGE_SETTINGS; setZone = 1;
                h.clickSound();
                if (wasSaving) h.snack("已返回列表，已提交的值以守护最终执行为准");
                return true;
            }
            if (saving) return true; // only BACK allowed while save is in flight
            if (editParam == null) return true;
            Params.Spec p = editParam;
            if (p.type == Params.T_INT) {
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    int delta = keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ? p.step : -p.step;
                    editIntVal = clamp(editIntVal + delta, p.min, p.max);
                    editError = ""; h.previewLocal(p.key, String.valueOf(editIntVal)); h.clickSound();
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    int delta = keyCode == KeyEvent.KEYCODE_DPAD_UP ? p.coarse : -p.coarse;
                    editIntVal = clamp(editIntVal + delta, p.min, p.max);
                    editError = ""; h.previewLocal(p.key, String.valueOf(editIntVal)); h.clickSound();
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_MENU) {
                    editIntVal = clamp(p.defInt, p.min, p.max);
                    editError = ""; h.previewLocal(p.key, String.valueOf(editIntVal)); h.clickSound();
                    h.snack("已填入推荐值 " + editIntVal + "，按 OK 保存生效");
                    return true;
                }
                if (isOk(keyCode) && !repeat) {
                    if (saving) return true;
                    editError = "";
                    if (p.appPref) {
                        h.prefs().setInt(p.key, editIntVal);
                        editParam = null; page = PAGE_SETTINGS; setZone = 1;
                        h.changedLocal(); h.snack("已保存并立即生效");
                    } else {
                        String rawVal = String.valueOf((long) editIntVal * p.scale);
                        editSavingVal = rawVal; editError = "";
                        editReqId = h.sendSetCfg(p.key, rawVal);
                        saving = true;
                    }
                    h.clickSound();
                    return true;
                }
            } else if (p.type == Params.T_FSIZE) {
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    int delta = keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ? p.step : -p.step;
                    editIntVal = clamp(editIntVal + delta, p.min, p.max);
                    editError = ""; h.previewLocal(p.key, String.valueOf(editIntVal)); h.clickSound();
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    int delta = keyCode == KeyEvent.KEYCODE_DPAD_UP ? p.coarse : -p.coarse;
                    editIntVal = clamp(editIntVal + delta, p.min, p.max);
                    editError = ""; h.previewLocal(p.key, String.valueOf(editIntVal)); h.clickSound();
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_MENU) {
                    editIntVal = 0;
                    editError = ""; h.previewLocal(p.key, "0"); h.clickSound();
                    h.snack("已填入标准字号偏移 0，按 OK 保存");
                    return true;
                }
                if (isOk(keyCode) && !repeat) {
                    h.prefs().setString(p.key, String.valueOf(editIntVal));
                    FontStyle.clearPreviewValues();
                    editParam = null; editError = ""; page = PAGE_SETTINGS; setZone = 1;
                    h.changedLocal(); h.clickSound(); h.snack("已保存并立即生效");
                    return true;
                }
            } else if (p.type == Params.T_FCOLOR) {
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    int d = keyCode == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1;
                    int nz = Math.max(0, Math.min(3, colorZone + d));
                    if (nz != colorZone) { colorZone = nz; h.clickSound(); }
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    int d = keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1;
                    if (colorZone == 3) {
                        int n = FontStyle.PALETTE_PRESETS.length;
                        editPresetIdx = ((editPresetIdx + d) % n + n) % n;
                        editColorVal = FontStyle.PALETTE_PRESETS[editPresetIdx];
                        if (editColorVal.startsWith("#")) {
                            float[] hsv = FontStyle.initialHsv(editColorVal, FontStyle.isLight(h.context()));
                            editH = Math.round(hsv[0]); editS = Math.round(hsv[1]); editV = Math.round(hsv[2]);
                        }
                    } else {
                        if (colorZone == 0) editH = ((editH + d * 4) % 360 + 360) % 360;
                        else if (colorZone == 1) editS = clamp(editS + d * 5, 0, 100);
                        else editV = clamp(editV + d * 5, 20, 100);
                        int rgb = android.graphics.Color.HSVToColor(new float[]{editH, editS / 100f, editV / 100f});
                        editColorVal = String.format(java.util.Locale.US, "#%06X", rgb & 0xFFFFFF);
                        int pi = FontStyle.paletteIndexOf(editColorVal);
                        if (pi >= 0) editPresetIdx = pi;
                    }
                    h.previewLocal(p.key, editColorVal); h.clickSound();
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_MENU) {
                    editColorVal = "def"; editPresetIdx = 0;
                    h.previewLocal(p.key, "def"); h.clickSound();
                    h.snack("已预览主题默认色，按 OK 保存生效");
                    return true;
                }
                if (isOk(keyCode) && !repeat) {
                    h.prefs().setString(p.key, editColorVal);
                    FontStyle.clearPreviewValues();
                    editParam = null; editError = ""; page = PAGE_SETTINGS; setZone = 1;
                    h.changedLocal(); h.clickSound(); h.snack("字体颜色已保存并生效");
                    return true;
                }
            } else if (p.type == Params.T_CHOICE) {
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    int n = p.choices.length;
                    int next = Math.max(0, Math.min(n - 1, choiceIdx + (keyCode == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1)));
                    if (next != choiceIdx) { choiceIdx = next; adjustChoiceScroll(p); h.previewLocal(p.key, p.choices[choiceIdx]); h.clickSound(); }
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_MENU) {
                    choiceIdx = defaultChoiceIdx(p); adjustChoiceScroll(p);
                    h.previewLocal(p.key, p.choices[choiceIdx]); h.clickSound();
                    return true;
                }
                if (isOk(keyCode) && !repeat) {
                    if (saving) return true;
                    String val = p.choices[choiceIdx];
                    editError = "";
                    if (p.appPref) {
                        saveAppChoice(p.key, val, h);
                        editParam = null; page = PAGE_SETTINGS; setZone = 1;
                        h.clickSound(); h.snack(p.key != null && p.key.startsWith("fs_") ? "字体偏好已保存并生效" : "外观偏好已保存");
                    } else {
                        editSavingVal = val; editError = "";
                        editReqId = h.sendSetCfg(p.key, val);
                        saving = true;
                    }
                    return true;
                }
            }
            return true;
        }

        if (page == PAGE_CARDS) {
            AppSettings prefs = h.prefs();
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                int rp = cardsReturnPage;
                if (rp == PAGE_SETTINGS) goBackToAppearanceItem("custom_cards", h);
                else { page = PAGE_MAIN; h.clickSound(); }
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_MENU) {
                prefs.resetCards(); h.changedLocal(); h.clickSound();
                h.snack("已恢复默认 4 张卡片组合");
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (throttleRepeat(repeat, now)) return true;
                int d = keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1;
                cardSlot = (cardSlot + d + 4) % 4;
                h.clickSound();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (throttleRepeat(repeat, now)) return true;
                int d = keyCode == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1;
                int next = (prefs.homeCards[cardSlot] + d + ScreenModel.CARD_TYPES) % ScreenModel.CARD_TYPES;
                prefs.setCardType(cardSlot, next);
                h.changedLocal(); h.clickSound();
                return true;
            }
            if (isOk(keyCode) && !repeat) {
                int next = (prefs.homeCards[cardSlot] + 1) % ScreenModel.CARD_TYPES;
                prefs.setCardType(cardSlot, next);
                h.changedLocal(); h.clickSound();
                return true;
            }
            return true;
        }

        if (page == PAGE_UPLOAD) {
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                page = upReturnPage == PAGE_MAIN ? PAGE_MAIN : PAGE_SETTINGS;
                h.clickSound();
                return true;
            }
            if ((keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_DPAD_UP) && !repeat) {
                forceServerRetry = true;
                h.snack("正在重新开启上传服务…");
                h.clickSound();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (upBtn != 1 - upBtn) { upBtn = 1 - upBtn; h.clickSound(); }
                return true;
            }
            if (isOk(keyCode) && !repeat) {
                h.clickSound();
                if (upBtn == 0) {
                    Wallpapers.refreshCustomNow(h.context());
                    wallReturnPage = PAGE_UPLOAD;
                    page = PAGE_WALL; wpGroup = 3; wpIdx = 0; wpZone = 1; wpFirstRow = 0;
                    resetGalleryAnims();
                    h.snack(Wallpapers.countOf(3) > 0 ? "自定义壁纸组（按 OK 应用所选壁纸）" : "还没有自定义壁纸，用手机扫码上传后自动加入这里");
                } else {
                    page = upReturnPage == PAGE_MAIN ? PAGE_MAIN : PAGE_SETTINGS;
                    if (upSessionCount > 0) h.snack("本次 " + upSessionCount + " 张壁纸已保存到自定义组");
                }
            }
            return true;
        }

        if (page == PAGE_WL) {
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                if (wlDirty && !flushWhitelist(h)) return true; // stay so user can fix over-limit list
                page = PAGE_SETTINGS; setZone = 1;
                h.clickSound();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_MENU && !repeat) {
                if (wlDirty || wlRetryNeeded) { wlRetryNeeded = false; flushWhitelist(h); }
                else h.snack("保护名单与守护配置一致");
                h.clickSound();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (throttleRepeat(repeat, now)) return true;
                int d = keyCode == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1;
                wlFocus += d; adjustWlScroll(); h.clickSound();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (throttleRepeat(repeat, now)) return true;
                int step = (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1) * VISIBLE_WL;
                wlFocus += step; adjustWlScroll(); h.clickSound();
                return true;
            }
            if (isOk(keyCode) && !repeat) {
                if (!wlLoaded || wlApps.size() == 0) {
                    h.ensureApps();
                    h.snack(wlLoadFailed ? "正在重试加载应用列表…" : "应用列表加载中，请稍候…");
                    return true;
                }
                adjustWlScroll();
                String pkg = wlApps.get(wlFocus)[0];
                if (wlExtra.contains(pkg)) wlExtra.remove(pkg); else wlExtra.add(pkg);
                wlDirty = true; wlRetryNeeded = false; wlLastError = ""; wlLastToggleAt = now;
                h.clickSound();
                return true;
            }
            return true;
        }

        if (page == PAGE_WALL) {
            int count = Wallpapers.countOf(wpGroup);
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                if (wallReturnPage == PAGE_MAIN) { page = PAGE_MAIN; h.clickSound(); }
                else if (wallReturnPage == PAGE_UPLOAD) { page = PAGE_UPLOAD; h.clickSound(); }
                else goBackToAppearanceItem("glass_wallpaper", h);
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_MENU) {
                wpGroup = (wpGroup + 1) % Wallpapers.GROUP_NAMES.length;
                wpIdx = 0; wpFirstRow = 0; wpZone = 1;
                lastWpGroup = -1; wpRowOffset = 0f; wpFocusCx = -1f;
                h.clickSound();
                return true;
            }
            if (wpZone == 2) { // top-right 扫码上传 button
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN || keyCode == KeyEvent.KEYCODE_DPAD_UP
                        || keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    wpZone = 0; h.clickSound(); return true;
                }
                if (isOk(keyCode) && !repeat) { openUpload(h); }
                return true;
            }
            if (wpZone == 0) { // group tab bar
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (repeat) return true;
                    int d = keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1;
                    wpGroup = (wpGroup + (d > 0 ? 1 : Wallpapers.GROUP_NAMES.length - 1)) % Wallpapers.GROUP_NAMES.length;
                    wpIdx = 0; wpFirstRow = 0; wpRowOffset = 0f;
                    h.clickSound();
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN || isOk(keyCode)) {
                    if (isOk(keyCode) && count == 0) { openUpload(h); return true; }
                    wpZone = 1; h.clickSound();
                    return true;
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    wpZone = 2; h.clickSound(); return true;
                }
                return true;
            }
            // wpZone == 1: continuous smooth-scrolling 3-column grid (all 10 items reachable, never stuck on first 6)
            if (count == 0) {
                if (isOk(keyCode) && !repeat) { openUpload(h); return true; }
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP) { wpZone = 0; h.clickSound(); }
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                if (wpIdx >= 3) wpIdx -= 3; else wpZone = 0;
                h.clickSound();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                int r = wpIdx / 3, col = wpIdx % 3, rows = (count + 2) / 3;
                if (r + 1 < rows) {
                    int target = (r + 1) * 3 + col;
                    if (target >= count) target = count - 1;
                    wpIdx = target;
                    h.clickSound();
                }
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (wpIdx % 3 > 0) { wpIdx--; h.clickSound(); }
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (wpIdx % 3 < 2 && wpIdx + 1 < count) { wpIdx++; h.clickSound(); }
                return true;
            }
            if (isOk(keyCode) && !repeat) {
                String id = Wallpapers.idAt(wpGroup, wpIdx);
                h.prefs().setString("glass_wallpaper", id);
                h.changedLocal();
                h.snack("壁纸已应用：" + Wallpapers.labelOf(id));
                h.clickSound();
                return true;
            }
            return true;
        }

        if (page == PAGE_REPORT) {
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                page = PAGE_SETTINGS; setZone = 1; adjustItemScroll();
                h.clickSound();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_MENU && !repeat) {
                awaitingReport = true; reportRequestedAt = now;
                h.requestReport(); h.clickSound();
                h.snack("正在重新生成报告…");
                return true;
            }
            int lines = lineCount(reportText);
            int maxScroll = Math.max(0, lines - VISIBLE_REPORT);
            int maxCol = Math.max(0, maxReportLineLen(reportText) - 80);
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (throttleRepeat(repeat, now)) return true;
                int d = (keyCode == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1);
                reportScroll = Math.max(0, Math.min(maxScroll, reportScroll + d));
                h.clickSound();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (throttleRepeat(repeat, now)) return true;
                int d = (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ? 12 : -12);
                reportCol = Math.max(0, Math.min(maxCol, reportCol + d));
                h.clickSound();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                if (!repeat) { reportScroll = reportScroll + 10 > maxScroll ? 0 : reportScroll + 10; h.clickSound(); }
                return true;
            }
            return true;
        }

        return false;
    }

    private void activateItem(Params.Spec p, Host h) {
        switch (p.type) {
            case Params.T_FSIZE:
                editParam = p;
                editIntVal = clamp(Math.round(FontStyle.deltaForSizeValue(valStr(p, h.state(), h.prefs()))), p.min, p.max);
                editValAnim = editIntVal;
                editError = ""; saving = false; page = PAGE_EDIT;
                h.previewLocal(p.key, String.valueOf(editIntVal));
                h.clickSound();
                break;
            case Params.T_FCOLOR:
                editParam = p;
                String curFc = valStr(p, h.state(), h.prefs());
                editColorVal = (curFc == null || curFc.length() == 0) ? "def" : curFc;
                float[] ih = FontStyle.initialHsv(editColorVal, FontStyle.isLight(h.context()));
                editH = Math.round(ih[0]); editS = Math.round(ih[1]); editV = Math.round(ih[2]);
                int pi0 = FontStyle.paletteIndexOf(editColorVal);
                editPresetIdx = pi0 >= 0 ? pi0 : 0;
                colorZone = 0;
                editError = ""; saving = false; page = PAGE_EDIT;
                h.previewLocal(p.key, editColorVal);
                h.clickSound();
                break;
            case Params.T_INT:
                editParam = p;
                editIntVal = clamp(valInt(p, h.state(), h.prefs()), p.min, p.max);
                editValAnim = editIntVal;
                editError = ""; saving = false; page = PAGE_EDIT;
                h.clickSound();
                break;
            case Params.T_CHOICE:
                editParam = p;
                String cur = valStr(p, h.state(), h.prefs());
                choiceIdx = Params.choiceIndex(p, cur); choiceScroll = 0;
                adjustChoiceScroll(p);
                editError = ""; saving = false; page = PAGE_EDIT;
                h.clickSound();
                break;
            case Params.T_BOOL:
                h.clickSound();
                if (p.appPref) {
                    boolean boolCur = Params.intValue(p, h.state(), h.prefs()) == 1;
                    if (!boolCur && (FeatureFlags.ROOT_ENABLED.equals(p.key) || FeatureFlags.SCHED_MAINT.equals(p.key) || FeatureFlags.STANDBY_MAINT.equals(p.key))) {
                        String title = FeatureFlags.ROOT_ENABLED.equals(p.key) ? "开启 Root 辅路径？" : "开启自动维护？";
                        String msg = FeatureFlags.ROOT_ENABLED.equals(p.key)
                                ? "仅在 ADB 能力缺口或断链且回退开关开启时尝试 su，回退会在界面可见，可随时关闭并立即终止。"
                                : "开启后由系统非精确闹钟/待机窗口触发，遇到播放、投屏、只读或暂停会自动跳过。";
                        h.openConfirm(4, title, msg, "confirm_ff_" + p.key, 0);
                        break;
                    }
                    h.prefs().setBool(p.key, !boolCur);
                    if (FeatureFlags.isKnown(p.key)) {
                        if (FeatureFlags.SCHED_MAINT.equals(p.key) || FeatureFlags.STANDBY_MAINT.equals(p.key))
                            MaintenanceScheduler.sync(h.context());
                        h.sendCmd("sync_backend");
                    }
                    h.changedLocal();
                } else {
                    int intCur = valInt(p, h.state(), h.prefs());
                    String nv = intCur == 1 ? "0" : "1";
                    putPending(p.key, nv);
                    h.sendSetCfg(p.key, nv); h.changedLocal();
                }
                break;
            case Params.T_ACTION:
                h.clickSound();
                switch (p.key) {
                    case "check_update": h.openUpdateChecker(); break;
                    case "diagnostics": h.openDiagnostics(); break;
                    case "diag_overview": h.openDiagnosticsPage(DiagCenter.OVERVIEW); break;
                    case "diag_paths": h.openDiagnosticsPage(DiagCenter.PATHS); break;
                    case "diag_quick": h.openDiagnosticsPage(DiagCenter.QUICK); break;
                    case "diag_debloat": h.openDiagnosticsPage(DiagCenter.DEBLOAT); break;
                    case "diag_profile": h.openDiagnosticsPage(DiagCenter.PROFILE); break;
                    case "diag_health": h.openDiagnosticsPage(DiagCenter.HEALTH); break;
                    case "diag_crashes": h.openDiagnosticsPage(DiagCenter.CRASHES); break;
                    case "diag_usage": h.openDiagnosticsPage(DiagCenter.USAGE); break;
                    case "emergency_recovery":
                        h.openConfirm(4, "执行紧急恢复？", "立即停止自动清理并进入只读模式，恢复最近可恢复快照\n不会重启电视，也不会改变分辨率或刷新率", "emergency_recovery", 0);
                        break;
                    case "exit_read_only":
                        h.openConfirm(4, "退出只读并恢复监控？", "退出只读模式并解除暂停；自动清理总开关保持关闭，由你决定是否重新开启", "exit_read_only", 0);
                        break;
                    case "settings_search": h.openSettingsSearch(); break;
                    case "font_style_reset":
                        FontStyle.resetToDefaults(h.prefs().sp);
                        h.snack("字体字号、颜色与样式已恢复默认");
                        h.changedLocal();
                        break;
                    case "glass_wallpaper":
                        openWallpaperGallery(h);
                        break;
                    case "custom_cards":
                        openCards(PAGE_SETTINGS, 0, h);
                        break;
                    case "upload_wallpaper":
                        openUpload(h);
                        break;
                    case "whitelist":
                        if (!wlDirty && !wlSyncing) {
                            wlExtra.clear();
                            for (String s : h.state().get("extra_protect", "").trim().split("\\s+")) {
                                if (s.length() > 0) wlExtra.add(s);
                            }
                        }
                        wlLastError = ""; wlRetryNeeded = false;
                        wlFocus = 0; wlScroll = 0;
                        page = PAGE_WL;
                        if (!wlLoaded || wlApps.isEmpty()) h.ensureApps();
                        break;
                    case "bt_connect": h.sendCmd("bt_connect"); break;
                    case "bt_pick": h.sendCmd("bt_pick"); break;
                    case "shz_auth": h.sendCmd("shz_auth"); break;
                    case "shz_selftest":
                        if (h.state().num("shz_granted", 0L) == 1L) {
                            h.snack("正在自检 Shizuku 管道与超时恢复（约 2 秒）…");
                            h.sendCmd("shz_selftest");
                        } else {
                            h.snack("请先开启 Shizuku 并授予权限再自检");
                        }
                        break;
                    case "shz_clean_now":
                        if (h.state().num("shz_granted", 0L) == 1L) {
                            h.openConfirm(0, "立即深度清理非保护后台？",
                                    "通过 Shizuku 结束非保护后台进程，并强停顽固大占存应用\n前台、媒体/投屏会话、输入法与白名单均不受影响",
                                    "shz_clean_now", 0);
                        } else {
                            h.sendCmd("shz_clean_now");
                        }
                        break;
                    case "refresh": h.sendCmd("refresh"); break;
                    case "reload": h.sendCmd("reload"); break;
                    case "report":
                        awaitingReport = true; reportRequestedAt = System.currentTimeMillis();
                        h.snack("正在生成诊断报告…");
                        h.requestReport();
                        break;
                    case "restart_guard":
                        h.openConfirm(9, "重载后台巡检服务？",
                                "重置并重启应用内轻量巡检循环\n不重启电视，也不影响正在播放的内容",
                                "restart_guard", 0);
                        break;
                    default: break;
                }
                break;
            default:
                h.clickSound();
                h.snack(p.title + "：" + p.sub);
                break;
        }
    }

    private void putPending(String key, String rawVal) {
        pendingVals.put(key, rawVal);
        pendingExp.put(key, System.currentTimeMillis() + 20000L);
    }

    private String pendingVal(Params.Spec p, GuardState st, AppSettings prefs) {
        String ov = pendingVals.get(p.key);
        if (ov == null) return null;
        Long exp = pendingExp.get(p.key);
        if (exp != null && System.currentTimeMillis() > exp) { pendingVals.remove(p.key); pendingExp.remove(p.key); return null; }
        try {
            if (p.type == Params.T_CHOICE) {
                if (ov.equals(Params.strValue(p, st, prefs))) { pendingVals.remove(p.key); pendingExp.remove(p.key); return null; }
            } else {
                long raw = Long.parseLong(ov);
                int mine = p.type == Params.T_BOOL ? (raw == 1L ? 1 : 0) : (int) (raw / p.scale);
                if (mine == Params.intValue(p, st, prefs)) { pendingVals.remove(p.key); pendingExp.remove(p.key); return null; }
            }
        } catch (Exception ignored) {}
        return ov;
    }

    int valInt(Params.Spec p, GuardState st, AppSettings prefs) {
        String ov = pendingVal(p, st, prefs);
        if (ov != null) {
            try { long raw = Long.parseLong(ov); return p.type == Params.T_BOOL ? (raw == 1L ? 1 : 0) : (int) (raw / p.scale); } catch (Exception ignored) {}
        }
        return Params.intValue(p, st, prefs);
    }

    String valStr(Params.Spec p, GuardState st, AppSettings prefs) {
        String ov = pendingVal(p, st, prefs);
        return ov != null ? ov : Params.strValue(p, st, prefs);
    }

    String valDisplay(Params.Spec p, GuardState st, AppSettings prefs) {
        String ov = pendingVal(p, st, prefs);
        if (ov != null) {
            if (p.type == Params.T_CHOICE) return p.choiceLabels[Params.choiceIndex(p, ov)];
            if (p.type == Params.T_BOOL) return "1".equals(ov) ? "开" : "关";
        }
        return Params.displayValue(p, st, prefs);
    }

    private void saveAppChoice(String key, String val, Host h) {
        AppSettings prefs = h.prefs();
        if ("appearance_mode".equals(key)) prefs.setString("appearance_mode", val);
        else if ("theme_style".equals(key)) prefs.setString("ui_style", val);
        else if ("glass_wallpaper".equals(key)) prefs.setString("glass_wallpaper", val);
        else if ("anim_speed".equals(key)) prefs.setString("anim_speed", val);
        else if ("anim_level".equals(key)) prefs.setString("anim_level", val);
        else if ("frame_pref".equals(key)) prefs.setString("frame_pref", val);
        else if (key.startsWith("fs_")) prefs.setString(key, val);
        else if ("trend_window".equals(key)) {
            try { prefs.setInt("trend_minutes", Integer.parseInt(val)); } catch (Exception ignored) {}
        }
        h.changedLocal();
    }

    static int defaultChoiceIdx(Params.Spec p) {
        if ("PERF_MODE".equals(p.key)) return Params.choiceIndex(p, "balanced");
        if ("appearance_mode".equals(p.key)) return Params.choiceIndex(p, "auto");
        if ("theme_style".equals(p.key)) return Params.choiceIndex(p, "ios27");
        if ("anim_speed".equals(p.key)) return Params.choiceIndex(p, "medium");
        if ("anim_level".equals(p.key)) return Params.choiceIndex(p, "standard");
        if ("trend_window".equals(p.key)) return Params.choiceIndex(p, "80");
        return 0;
    }

    private static int clamp(int v, int lo, int hi) { return v < lo ? lo : v > hi ? hi : v; }

    private static boolean isOk(int keyCode) {
        return keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER
                || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER || keyCode == KeyEvent.KEYCODE_BUTTON_A
                || keyCode == KeyEvent.KEYCODE_SPACE;
    }

    static int lineCount(String s) {
        if (s == null || s.length() == 0) return 1;
        int end = s.length();
        while (end > 0 && s.charAt(end - 1) == '\n') end--;
        if (end == 0) return 1;
        int n = 1;
        for (int i = 0; i < end; i++) if (s.charAt(i) == '\n') n++;
        return n;
    }

    static int maxReportLineLen(String s) {
        if (s == null || s.length() == 0) return 0;
        int best = 0, cur = 0;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '\n') { if (cur > best) best = cur; cur = 0; }
            else cur++;
        }
        return Math.max(best, cur);
    }
}
