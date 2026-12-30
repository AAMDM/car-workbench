package com.example.vehiclespeed;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * C5：统一用车事件时间线（纯 Java，无 Android 依赖，可 host JVM 单测）。
 *
 * 只读聚合已有的行程起止、能量异常告警、配置快照等落盘记录，按时间倒序、
 * 类型/时间窗筛选与分页；不新增采集、不新增存储、不改动任何既有模块。
 */
public final class EventTimeline {

    public static final String TYPE_TRIP = "trip";
    public static final String TYPE_ENERGY = "energy";
    public static final String TYPE_CONFIG = "config";
    public static final int PAGE_SIZE = 30;

    private static final SimpleDateFormat FMT =
            new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US);

    public static final class Entry {
        public final long wall;
        public final String type;
        public final String title;
        public final String detail;

        public Entry(long wall, String type, String title, String detail) {
            this.wall = wall;
            this.type = type == null ? "" : type;
            this.title = title == null ? "" : title;
            this.detail = detail == null ? "" : detail;
        }

        public String line() {
            String ts = wall > 0 ? FMT.format(new Date(wall)) : "--";
            return ts + " [" + type + "] " + title
                    + (detail.isEmpty() ? "" : " · " + detail);
        }
    }

    private EventTimeline() {
    }

    /** 合并多个来源并按时间倒序（最新在前；同时间稳定） */
    public static List<Entry> merge(List<Entry>... sources) {
        List<Entry> out = new ArrayList<>();
        if (sources != null) {
            for (List<Entry> src : sources) {
                if (src != null) {
                    for (Entry e : src) {
                        if (e != null && e.wall > 0) {
                            out.add(e);
                        }
                    }
                }
            }
        }
        out.sort(Comparator.comparingLong((Entry e) -> e.wall).reversed());
        return out;
    }

    /** 类型与时间窗筛选（type 为 null/空 表示全部；from/to 为 0 表示不限） */
    public static List<Entry> filter(List<Entry> src, String type, long fromWall, long toWall) {
        List<Entry> out = new ArrayList<>();
        if (src == null) {
            return out;
        }
        for (Entry e : src) {
            if (e == null) {
                continue;
            }
            if (type != null && !type.isEmpty() && !type.equals(e.type)) {
                continue;
            }
            if (fromWall > 0 && e.wall < fromWall) {
                continue;
            }
            if (toWall > 0 && e.wall > toWall) {
                continue;
            }
            out.add(e);
        }
        return out;
    }

    /** 分页（offset 从 0 起；limit<=0 用 PAGE_SIZE） */
    public static List<Entry> page(List<Entry> src, int offset, int limit) {
        List<Entry> out = new ArrayList<>();
        if (src == null || offset >= src.size()) {
            return out;
        }
        int start = Math.max(0, offset);
        int end = Math.min(src.size(), start + (limit > 0 ? limit : PAGE_SIZE));
        for (int i = start; i < end; i++) {
            if (src.get(i) != null) {
                out.add(src.get(i));
            }
        }
        return out;
    }

    /** 渲染为可读文本（无 HTML，直接 setText） */
    public static String render(List<Entry> src) {
        if (src == null || src.isEmpty()) {
            return "暂无事件记录";
        }
        StringBuilder sb = new StringBuilder();
        for (Entry e : src) {
            if (e != null) {
                sb.append(e.line()).append('\n');
            }
        }
        return sb.toString();
    }

    public static List<String> types() {
        List<String> t = new ArrayList<>();
        t.add(TYPE_TRIP);
        t.add(TYPE_ENERGY);
        t.add(TYPE_CONFIG);
        return Collections.unmodifiableList(t);
    }
}
