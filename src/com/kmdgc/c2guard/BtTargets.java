package com.kmdgc.c2guard;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** 蓝牙音箱目标解析：优先按设置中保存的 MAC 匹配；未指定时自动找已配对的音频类设备，不写死任何 MAC。 */
final class BtTargets {
    static String getSavedMac(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences("shield_guard_cfg", Context.MODE_PRIVATE);
        String m = sp.getString("SPEAKER_MAC", "");
        return m == null ? "" : m.trim();
    }

    static List<BluetoothDevice> bondedSorted(BluetoothAdapter adapter) {
        List<BluetoothDevice> list = new ArrayList<>();
        try {
            if (adapter != null) {
                Set<BluetoothDevice> s = adapter.getBondedDevices();
                if (s != null) list.addAll(s);
            }
        } catch (Throwable ignored) {}
        Collections.sort(list, new Comparator<BluetoothDevice>() {
            @Override public int compare(BluetoothDevice a, BluetoothDevice b) {
                return label(a).compareToIgnoreCase(label(b));
            }
        });
        return list;
    }

    static BluetoothDevice resolve(Context ctx, BluetoothAdapter adapter) {
        String mac = getSavedMac(ctx);
        List<BluetoothDevice> all = bondedSorted(adapter);
        if (mac.length() > 0) {
            for (BluetoothDevice d : all) if (mac.equalsIgnoreCase(d.getAddress())) return d;
            return null;
        }
        for (BluetoothDevice d : all) if (looksLikeAudio(d)) return d;
        return null;
    }

    static String label(BluetoothDevice d) {
        if (d == null) return "";
        try {
            String n = d.getName();
            return (n != null && n.trim().length() > 0) ? n.trim() : d.getAddress();
        } catch (Throwable t) { return d.getAddress(); }
    }

    private static boolean looksLikeAudio(BluetoothDevice d) {
        try {
            BluetoothClass bc = d.getBluetoothClass();
            // Major device class = 0x0400 (Audio/Video，音箱/耳机/音响)
            if (bc != null && bc.getMajorDeviceClass() == 0x0400) return true;
        } catch (Throwable ignored) {}
        String n = label(d).toLowerCase(Locale.US);
        return n.contains("音箱") || n.contains("音响") || n.contains("小爱") || n.contains("speaker")
                || n.contains("soundbar") || n.contains("xiaoai") || n.contains("echo") || n.contains("audio");
    }

    private BtTargets() {}
}
