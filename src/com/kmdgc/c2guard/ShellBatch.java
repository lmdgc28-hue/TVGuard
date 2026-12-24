package com.kmdgc.c2guard;

import java.util.List;

/**
 * Shizuku 常驻 shell 批量命令协议（纯 Java，无 Android 依赖，便于离线测试）。
 * 每条命令后紧跟一行 echo，回传该条命令的真实退出码；最后回传 END 标记。
 * 单轮交互即可拿到逐条退出码，避免「最后一条成功掩盖前面失败」。
 */
final class ShellBatch {
    static final int UNSET = Integer.MIN_VALUE;

    static String build(List<String> commands, String prefix) {
        if (commands == null || commands.isEmpty()) throw new IllegalArgumentException("empty commands");
        StringBuilder sb = new StringBuilder(commands.size() * 40 + 64);
        for (int i = 0; i < commands.size(); i++) {
            String c = commands.get(i);
            if (c == null || c.trim().isEmpty()) throw new IllegalArgumentException("empty command at " + i);
            if (c.indexOf('\n') >= 0 || c.indexOf('\r') >= 0) throw new IllegalArgumentException("multiline command at " + i);
            sb.append(c).append('\n');
            sb.append("echo ").append(prefix).append('R').append(i).append("_$?\n");
        }
        sb.append("echo ").append(prefix).append("END\n");
        return sb.toString();
    }

    /** @return true 表示该行是协议标记（调用方不应把它放进业务 stdout） */
    static boolean accept(String line, String prefix, int[] codes, int[] endFlag) {
        if (line == null) return false;
        if (line.equals(prefix + "END")) {
            if (endFlag != null && endFlag.length > 0) endFlag[0] = 1;
            return true;
        }
        String head = prefix + "R";
        if (!line.startsWith(head)) return false;
        int us = line.lastIndexOf('_');
        if (us <= head.length() || us >= line.length() - 1) return true;
        try {
            int idx = Integer.parseInt(line.substring(head.length(), us));
            int rc = Integer.parseInt(line.substring(us + 1).trim());
            if (codes != null && idx >= 0 && idx < codes.length) codes[idx] = rc;
        } catch (Exception ignored) {
            // 仍是协议前缀行，吞掉避免污染 stdout
        }
        return true;
    }

    static int okCount(int[] codes) {
        if (codes == null) return 0;
        int n = 0;
        for (int c : codes) if (c == 0) n++;
        return n;
    }

    private ShellBatch() {}
}
