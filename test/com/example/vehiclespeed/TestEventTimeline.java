package com.example.vehiclespeed;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** host JVM 单测：C5 统一用车事件时间线 */
public final class TestEventTimeline {
    private static int pass = 0;
    private static int fail = 0;

    private static void eq(String name, Object got, Object want) {
        boolean ok = want == null ? got == null : want.equals(got);
        if (ok) {
            pass++;
        } else {
            fail++;
            System.out.println("FAIL " + name + ": got=[" + got + "] want=[" + want + "]");
        }
    }

    public static void main(String[] args) {
        long t = 1_700_000_000_000L;
        List<EventTimeline.Entry> a = Arrays.asList(
                new EventTimeline.Entry(t + 1000, "trip", "行程开始", "0.0km"),
                new EventTimeline.Entry(t + 9000, "trip", "行程结束", "12.3km")
        );
        List<EventTimeline.Entry> b = Arrays.asList(
                new EventTimeline.Entry(t + 5000, "energy", "行驶跳水", "40→35%"),
                new EventTimeline.Entry(-1, "bad", "忽略", "无效时间")
        );
        List<EventTimeline.Entry> all = EventTimeline.merge(a, b, null);
        eq("合并条数", all.size(), 3);
        eq("倒序最新在前", all.get(0).title, "行程结束");
        eq("中间事件", all.get(1).type, "energy");

        eq("按类型筛选", EventTimeline.filter(all, "trip", 0, 0).size(), 2);
        eq("时间窗筛选", EventTimeline.filter(all, null, t + 4000, t + 6000).size(), 1);
        eq("无匹配类型", EventTimeline.filter(all, "sentry", 0, 0).size(), 0);

        List<EventTimeline.Entry> p1 = EventTimeline.page(all, 0, 2);
        eq("分页首页", p1.size(), 2);
        eq("分页首页首条", p1.get(0).title, "行程结束");
        eq("分页第二页", EventTimeline.page(all, 2, 2).size(), 1);
        eq("越界页", EventTimeline.page(all, 10, 2).size(), 0);
        eq("默认页大小", EventTimeline.PAGE_SIZE, 30);

        String txt = EventTimeline.render(p1);
        eq("渲染含标题", txt.contains("行程结束"), true);
        eq("渲染含详情", txt.contains("12.3km"), true);
        eq("空列表文案", EventTimeline.render(Collections.emptyList()), "暂无事件记录");
        eq("类型清单", EventTimeline.types().size(), 3);

        System.out.println("TestEventTimeline pass=" + pass + " fail=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
