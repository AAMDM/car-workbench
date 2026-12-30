package com.example.vehiclespeed;

/**
 * v3.144：工作流「同值重复事件」沿过滤与统计口径（纯 Java，无 Android 依赖）。
 *
 * 同一 (prop, area, value) 连续重复到达的 ON_CHANGE 事件视为无新增信息，
 * 不再反复触发规则；只有值发生变化的「新增事件/沿」才进入规则评估。
 * 按键域（HW_KEY_INPUT）每次按下都是离散事件，不做同值去重，保持连按语义。
 */
public final class EdgeFilter {

    private boolean hasLast;
    private long lastProp = -1;
    private int lastArea;
    private int lastVal;
    private long eventTotal;
    private long edgePass;
    private long dupSkipped;

    /** @return true=沿变化（进入规则评估）；false=同值重复（过滤） */
    public synchronized boolean accept(long prop, int area, int val, boolean keyEvent) {
        eventTotal++;
        if (!keyEvent && hasLast && lastProp == prop && lastArea == area && lastVal == val) {
            dupSkipped++;
            return false;
        }
        hasLast = true;
        lastProp = prop;
        lastArea = area;
        lastVal = val;
        edgePass++;
        return true;
    }

    public synchronized void reset() {
        hasLast = false;
        lastProp = -1;
        lastArea = 0;
        lastVal = 0;
        eventTotal = 0;
        edgePass = 0;
        dupSkipped = 0;
    }

    public synchronized String statsJson() {
        return "\"events\":" + eventTotal + ",\"edge\":" + edgePass + ",\"dup\":" + dupSkipped;
    }

    /** 统计口径说明（供日志/诊断展示） */
    public static String statNote() {
        return "events=新增事件(非回声总数) / edge=沿通过(进入评估) / dup=同值重复过滤";
    }
}
