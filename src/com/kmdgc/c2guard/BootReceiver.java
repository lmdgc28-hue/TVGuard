package com.kmdgc.c2guard;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 开机与覆盖升级后自启轻量巡检服务（不拉起界面，不打断电视体验）。
 * MY_PACKAGE_REPLACED 是系统专门发给应用自身、允许更新后自恢复的后台豁免广播。
 */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String a = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(a)
                || "android.intent.action.QUICKBOOT_POWERON".equals(a)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) {
            GuardService.start(context);
            MaintenanceScheduler.sync(context);
        }
    }
}
