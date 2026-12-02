package com.example.vehiclespeed;

import org.json.JSONArray;
import org.json.JSONObject;

/** v3.56 行车记录仪「P 档自动停录」开关（AppCore 常驻层，与 Activity 生死无关）。
 *
 * 场景：纯手动开记录仪的用户（不开档位联动），挂 P 后常忘记关 → 本开关兜底：
 * 检测到 P 档（HZ_GEAR_STATUS=1）→ 自动停止行车记录仪。**只停不开**——
 * 非 P 档绝不自动起录，这是与档位联动的本质区别。
 *
 * 与档位联动互斥：联动已含「P 停录」（且非 P 自动开录），两者同开语义冲突，
 * 任一开启时自动关闭另一个（DcPStop.setEnabled / GearLink.setEnabled 双向把关）。
 *
 * 边界（沿用 GearLink v3.46 经验）：
 * - 255 / 负值 / 越界(>15) 无效值忽略（CAN 失效防误判）
 * - 边缘触发（同值不动作）+ 3s 冷却，防档位抖动
 * - 只停行车记录仪（DashcamPage.isOn()），不碰哨兵/单路录制
 */
public final class DcPStop {

    private static final long P_GEAR = 557844012L; // HZ_GEAR_STATUS：1=P
    private static final long COOLDOWN_MS = 3000L;

    private static volatile boolean enabled;
    private static volatile int lastGear = -1;  // -1=未知
    private static volatile long lastActTs;

    private DcPStop() {
    }

    public static boolean isEnabled() {
        return enabled;
    }

    /** AppCore.init 恢复：prefs 开 → 常驻登记订阅（连接就绪后自动重放 + 补读初值） */
    public static void init(android.content.Context c) {
        if (!SentryPrefs.dcPStop(c)) {
            return;
        }
        enabled = true;
        AppCore.subAdd("dcpstop", new long[]{P_GEAR});
        AppCore.log("[P档自动停录] 已恢复（手动录制 · 回P自动结束）");
    }

    /** 设置开关（记录页按钮）。与档位联动互斥：开启时自动关闭联动。 */
    public static void setEnabled(android.content.Context c, boolean on) {
        if (enabled == on) {
            return;
        }
        SentryPrefs.setDcPStop(c, on);
        enabled = on;
        if (on) {
            GearLink.setEnabled(c, false); // v3.56 互斥：联动含「非P自动开录」，语义冲突
            AppCore.subAdd("dcpstop", new long[]{P_GEAR});
            AppCore.log("[P档自动停录] 已开启（手动录制 · 回P自动结束），读取当前档位…");
            syncOnce();
        } else {
            AppCore.subRemove("dcpstop");
            AppCore.log("[P档自动停录] 已关闭");
            lastGear = -1;
        }
    }

    /** 主动读一次档位（开关开启时校准基线，订阅只有变化沿） */
    private static void syncOnce() {
        AppCore.exe.execute(() -> {
            try {
                IVehicleBridge b = AppCore.bridge;
                if (b == null) {
                    AppCore.log("[P档自动停录] 引擎未连接，待连接就绪后自动补读");
                    return;
                }
                String r = b.getRawProp(P_GEAR, 0);
                JSONObject o = new JSONObject(r);
                JSONArray a = o.optJSONArray("int32Values");
                if (a == null) {
                    a = o.optJSONArray("int32");
                }
                if (a != null && a.length() > 0) {
                    final int v = a.optInt(0, 255);
                    AppCore.ui.post(() -> applyGear(AppCore.ctx(), v));
                }
            } catch (Throwable t) {
                AppCore.log("[P档自动停录] 读档位失败: " + t.getMessage());
            }
        });
    }

    /** AppCore 事件层直调（binder 线程，不经 UI sink）：只取 gear prop，切主线程应用 */
    public static void onGearEvent(String json) {
        if (!enabled) {
            return;
        }
        try {
            JSONObject o = new JSONObject(json);
            if (o.optLong("prop", -1) != P_GEAR) {
                return;
            }
            JSONArray a = o.optJSONArray("int32Values");
            if (a == null) {
                a = o.optJSONArray("int32");
            }
            if (a == null || a.length() == 0) {
                return;
            }
            final int v = a.optInt(0, 255);
            AppCore.ui.post(() -> applyGear(AppCore.ctx(), v));
        } catch (Throwable ignore) {
        }
    }

    /** 档位应用（主线程）：无效值过滤 + 边缘触发 + 冷却 + 只停不开 */
    private static void applyGear(android.content.Context c, int gear) {
        if (!enabled || gear == 255 || gear == Integer.MIN_VALUE
                || gear < 0 || gear > 15) {
            return; // 无效值
        }
        int prev = lastGear;
        lastGear = gear;
        if (gear == prev) {
            return; // 非变化沿
        }
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastActTs < COOLDOWN_MS) {
            return;
        }
        lastActTs = now;
        if (gear == 1 && DashcamPage.isOn()) {
            AppCore.log("[P档自动停录] P 档 → 停止行车记录仪（防忘关）");
            DashcamPage.stopEngine(c);
        }
        // 非 P：不动作——绝不自动开录（与档位联动的本质区别）
    }
}
