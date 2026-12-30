package com.example.vehiclespeed;

import java.io.UnsupportedEncodingException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * C3：配置快照序列化、校验与差异对比（纯 Java，无 Android 依赖，可 host JVM 单测）。
 *
 * 格式：#CWCFG / v=1 / ts=... / sha=... 四行头 + 有序 key\tvalue 行（值做反斜杠转义）。
 * 采用 SHA-256 校验和防止编辑错误或截断配置被误回滚；Android 层只收集明确白名单键，
 * 本类的 isSensitiveKey 作为二次防线。
 */
public final class ConfigSnapshot {

    public static final int FORMAT_VERSION = 1;
    private static final String HEAD = "#CWCFG";

    public static final class Snapshot {
        public int version = FORMAT_VERSION;
        public long createdAt;
        public String checksum = "";
        public final Map<String, String> entries = new LinkedHashMap<>();
    }

    public static final class Diff {
        public final List<String> added = new ArrayList<>();
        public final List<String> removed = new ArrayList<>();
        public final List<String[]> changed = new ArrayList<>(); // key, old, new

        public boolean isEmpty() {
            return added.isEmpty() && removed.isEmpty() && changed.isEmpty();
        }

        public String brief() {
            return "新增 " + added.size() + " / 删除 " + removed.size()
                    + " / 修改 " + changed.size();
        }
    }

    private ConfigSnapshot() {
    }

    /** 敏感键检测（含凭据/路径/口令字样一律拒绝） */
    public static boolean isSensitiveKey(String key) {
        if (key == null || key.trim().isEmpty()) {
            return true;
        }
        String low = key.toLowerCase(Locale.US);
        return low.contains("pass") || low.contains("token") || low.contains("secret")
                || low.contains("cred") || low.contains("path") || low.contains("dir")
                || low.contains("url") || low.contains("share");
    }

    /** 规范化校验和：按 key 升序拼接 key=value\n 后取 SHA-256 */
    public static String checksum(Map<String, String> entries) {
        List<String> keys = new ArrayList<>(entries.keySet());
        Collections.sort(keys);
        StringBuilder sb = new StringBuilder();
        for (String k : keys) {
            if (isSensitiveKey(k)) {
                continue;
            }
            sb.append(escape(k)).append('=').append(escape(entries.get(k))).append('\n');
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(sb.toString().getBytes("UTF-8"));
            StringBuilder hex = new StringBuilder();
            for (byte b : digest) {
                hex.append(String.format(Locale.US, "%02x", b & 0xff));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException | UnsupportedEncodingException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    /** 序列化为文本；自动重算校验和（忽略入参 checksum） */
    public static String serialize(Snapshot s) {
        String sha = checksum(s.entries);
        s.checksum = sha;
        StringBuilder sb = new StringBuilder();
        sb.append(HEAD).append('\n')
                .append("v=").append(FORMAT_VERSION).append('\n')
                .append("ts=").append(s.createdAt).append('\n')
                .append("sha=").append(sha).append('\n');
        List<String> keys = new ArrayList<>(s.entries.keySet());
        Collections.sort(keys);
        for (String k : keys) {
            if (isSensitiveKey(k)) {
                continue;
            }
            sb.append(escape(k)).append('\t').append(escape(s.entries.get(k))).append('\n');
        }
        return sb.toString();
    }

    /** 解析并校验；格式或校验和不符抛 IllegalArgumentException */
    public static Snapshot parse(String text) {
        if (text == null) {
            throw new IllegalArgumentException("快照为空");
        }
        String[] lines = text.split("\n", -1);
        if (lines.length < 4 || !HEAD.equals(lines[0].trim())) {
            throw new IllegalArgumentException("快照头无效");
        }
        Snapshot s = new Snapshot();
        String wantSha = null;
        for (int i = 1; i < lines.length; i++) {
            String ln = lines[i];
            if (ln.isEmpty()) {
                continue;
            }
            if (ln.startsWith("v=")) {
                s.version = Integer.parseInt(ln.substring(2).trim());
            } else if (ln.startsWith("ts=")) {
                s.createdAt = Long.parseLong(ln.substring(3).trim());
            } else if (ln.startsWith("sha=")) {
                wantSha = ln.substring(4).trim();
            } else {
                int tab = ln.indexOf('\t');
                if (tab < 0) {
                    throw new IllegalArgumentException("快照行格式错误: " + i);
                }
                String k = unescape(ln.substring(0, tab));
                String v = unescape(ln.substring(tab + 1).replaceFirst("\r$", ""));
                if (isSensitiveKey(k)) {
                    throw new IllegalArgumentException("快照含敏感键: " + k);
                }
                s.entries.put(k, v);
            }
        }
        if (s.version != FORMAT_VERSION) {
            throw new IllegalArgumentException("不支持的快照版本: " + s.version);
        }
        String actual = checksum(s.entries);
        if (wantSha == null || !wantSha.equals(actual)) {
            throw new IllegalArgumentException("快照校验和不匹配（文件已损坏或被篡改）");
        }
        s.checksum = actual;
        return s;
    }

    /** 对比基线（from）与目标（to）的差异 */
    public static Diff diff(Snapshot from, Snapshot to) {
        Diff d = new Diff();
        if (from == null || to == null) {
            return d;
        }
        for (Map.Entry<String, String> e : to.entries.entrySet()) {
            if (!from.entries.containsKey(e.getKey())) {
                d.added.add(e.getKey());
            } else {
                String old = from.entries.get(e.getKey());
                if (old == null ? e.getValue() != null : !old.equals(e.getValue())) {
                    d.changed.add(new String[]{e.getKey(), old == null ? "" : old,
                            e.getValue() == null ? "" : e.getValue()});
                }
            }
        }
        for (String k : from.entries.keySet()) {
            if (!to.entries.containsKey(k)) {
                d.removed.add(k);
            }
        }
        Collections.sort(d.added);
        Collections.sort(d.removed);
        return d;
    }

    private static String escape(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\").replace("\n", "\\n")
                .replace("\r", "\\r").replace("\t", "\\t");
    }

    private static String unescape(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                if (n == 'n') sb.append('\n');
                else if (n == 'r') sb.append('\r');
                else if (n == 't') sb.append('\t');
                else if (n == '\\') sb.append('\\');
                else sb.append(n);
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
