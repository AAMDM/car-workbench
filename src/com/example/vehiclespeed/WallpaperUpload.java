package com.example.vehiclespeed;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * v3.145 互传壁纸落盘规则（纯 Java，host JVM 可测）。
 *
 * 口径：
 *  - 目标目录固定为车机 {@link #DIR}（/sdcard/Download/Bizhi）；不存在时自动递归创建
 *  - 仅接受图片扩展名 jpg/jpeg/png/webp/gif（与 AppearancePage 背景选图口径一致）
 *  - 重名自动加序号：name.jpg → name(1).jpg → name(2).jpg …（大小写不敏感比较）
 *  - 手机传来的文件名先剥路径、去控制字符，防目录穿越
 */
public final class WallpaperUpload {

    /** 手机上传壁纸的落盘目录（与 AppearancePage.pickBackground 扫描目录一致） */
    public static final String DIR = "/sdcard/Download/Bizhi";

    /** 支持的壁纸扩展名（小写，含点） */
    public static final String[] EXTS = {".jpg", ".jpeg", ".png", ".webp", ".gif"};

    private static final int MAX_NAME = 120;

    private WallpaperUpload() {
    }

    /** 目录不存在时自动新建（递归）；目录已存在或创建成功返回 true */
    public static boolean ensureDir(File dir) {
        if (dir == null) {
            return false;
        }
        return dir.isDirectory() || dir.mkdirs() || dir.isDirectory();
    }

    /** 文件名净化：取最后一个路径分隔符之后、去控制字符、去首尾空白；非法返回 null */
    public static String sanitize(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw;
        int cut = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        if (cut >= 0) {
            s = s.substring(cut + 1);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 32 && c != 127) {
                sb.append(c);
            }
        }
        s = sb.toString().trim();
        if (s.isEmpty() || ".".equals(s) || "..".equals(s)) {
            return null;
        }
        if (s.length() > MAX_NAME) {
            String ext = extOf(s);
            String base = baseOf(s);
            int keep = MAX_NAME - ext.length();
            if (keep < 1) {
                keep = 1;
            }
            s = clipBase(base, keep) + ext;
        }
        return s;
    }

    /** 扩展名（含点，保留原大小写）；无有效扩展名返回空串（隐藏文件 .xxx 不算） */
    public static String extOf(String name) {
        if (name == null) {
            return "";
        }
        int dot = name.lastIndexOf('.');
        if (dot <= 0 || dot == name.length() - 1) {
            return "";
        }
        return name.substring(dot);
    }

    /** 去掉扩展名的主体（无扩展名时返回原名） */
    public static String baseOf(String name) {
        String ext = extOf(name);
        return ext.isEmpty() ? name : name.substring(0, name.length() - ext.length());
    }

    /** 是否允许的图片扩展名 */
    public static boolean isImage(String name) {
        String ext = extOf(name).toLowerCase(Locale.ROOT);
        if (ext.isEmpty()) {
            return false;
        }
        for (String e : EXTS) {
            if (e.equals(ext)) {
                return true;
            }
        }
        return false;
    }

    /** 重名序号命名：idx<=0 原名，否则 base(idx).ext */
    public static String numbered(String name, int idx) {
        if (name == null || idx <= 0) {
            return name;
        }
        return baseOf(name) + "(" + idx + ")" + extOf(name);
    }

    /**
     * 在给定目录现有文件名集合中求不冲突的落盘名。
     * 重名规则：name.jpg → name(1).jpg → name(2).jpg …（忽略大小写）
     */
    public static String uniqueName(Collection<String> existing, String rawName) {
        String name = sanitize(rawName);
        if (name == null) {
            return null;
        }
        Set<String> lower = new HashSet<>();
        if (existing != null) {
            for (String e : existing) {
                if (e != null) {
                    lower.add(e.toLowerCase(Locale.ROOT));
                }
            }
        }
        if (!lower.contains(name.toLowerCase(Locale.ROOT))) {
            return name;
        }
        for (int i = 1; i < 100000; i++) {
            String cand = numbered(name, i);
            if (!lower.contains(cand.toLowerCase(Locale.ROOT))) {
                return cand;
            }
        }
        return numbered(name, (int) (System.currentTimeMillis() & 0x7fffffff));
    }

    /** 结合目录实际文件列表求不冲突的目标 File；rawName 非法返回 null */
    public static File resolveUnique(File dir, String rawName) {
        List<String> names = new ArrayList<>();
        if (dir != null) {
            String[] arr = dir.list();
            if (arr != null) {
                for (String n : arr) {
                    names.add(n);
                }
            }
        }
        String unique = uniqueName(names, rawName);
        return unique == null ? null : new File(dir, unique);
    }

    /** 按码点截断主体，避免截断在代理对中间 */
    private static String clipBase(String base, int max) {
        if (base.length() <= max) {
            return base;
        }
        int end = 0;
        int i = 0;
        while (i < base.length()) {
            int n = Character.charCount(base.codePointAt(i));
            if (end + n > max) {
                break;
            }
            end += n;
            i += n;
        }
        if (end == 0) {
            int n = Character.charCount(base.codePointAt(0));
            end = Math.min(n, base.length());
        }
        return base.substring(0, end);
    }
}
