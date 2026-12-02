package com.example.vehiclespeed;

import org.json.JSONArray;
import org.json.JSONObject;

/** v3.46 行车记录仪「档位联动」控制器（AppCore 常驻层，与 Activity 生死无关）。
 *
 * 行为：非 P 档自动开行车记录仪、P 档停录（联动优先：P 档一律停，手动开的也停）。
 * 数据源：合并订阅 HZ_GEAR_STATUS(557844012, 1=P)，owner="gearlink" 常驻登记；
 * 连接就绪 / 开关开启时主动 getRawProp 补读一次当前档位（订阅只有变化沿）。
 *
 * 边界与互斥：
 * - 255 / INT32_MIN / 越界(>15) 无效值忽略（沿用哨兵 v2.39 防误判经验）
 * - 边缘触发（同值不动作）+ 3s 冷却，防档位抖动乒乓
 * - 哨兵/单路在录不抢相机；哨兵退录后 notifyCameraFreed() 延迟兜底补开
 *   （档位事件只有变化沿，哨兵退出时档位早已离开 P，必须有这条通知）
 * - 盲区窗开着 → blindReleaseFor 让位（与哨兵预览同款仲裁，总开关保持），
 *   记录仪起录后由 requestBorrowFrame 切借帧接管
 */
public final class GearLink {

    private static final long P_GEAR = 557844012L; // HZ_GEAR_STATUS：1=P
    private static final long COOLDOWN_MS = 3000L;

    private static volatile boolean enabled;
    private static volatile int lastGear = -1;  // -1=未知
    private static volatile long lastActTs;

    private GearLink() {
    }

    public static boolean isEnabled() {
        return enabled;
    }

    /** AppCore.init 恢复：prefs 开 → 常驻登记订阅（连接就绪后自动重放 + 补读初值） */
    public static void init(android.content.Context c) {
        if (!SentryPrefs.dcGearLink(c)) {
            return;
        }
        enabled = true;
        AppCore.subAdd("gearlink", new long[]{P_GEAR});
        AppCore.log("[档位联动] 已恢复（非P开录 · P停录）");
    }

    /** 设置开关（记录页按钮）。开启即登记订阅 + 补读当前档位；关闭即撤需求。 */
    public static void setEnabled(android.content.Context c, boolean on) {
        if (enabled == on) {
            return;
        }
        SentryPrefs.setDcGearLink(c, on);
        enabled = on;
        if (on) {
            DcPStop.setEnabled(c, false); // v3.56 互斥：P档自动停录（只停不开）与联动语义冲突
            AppCore.subAdd("gearlink", new long[]{P_GEAR});
            AppCore.log("[档位联动] 已开启（非P开录 · P停录），读取当前档位…");
            syncOnce();
        } else {
            AppCore.subRemove("gearlink");
            AppCore.log("[档位联动] 已关闭");
        }
    }

    /** 主动读一次档位并应用（引擎连接就绪 / 开关开启时调用） */
    public static void syncOnce() {
        AppCore.exe.execute(() -> {
            try {
                IVehicleBridge b = AppCore.bridge;
                if (b == null) {
                    AppCore.log("[档位联动] 引擎未连接，待连接就绪后自动补读");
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
                AppCore.log("[档位联动] 读档位失败: " + t.getMessage());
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

    /** 档位应用（主线程）：边缘触发 + 冷却 + 互斥仲裁 */
    private static void applyGear(android.content.Context c, int gear) {
        if (!enabled || gear == 255 || gear == Integer.MIN_VALUE
                || gear < 0 || gear > 15) {
            return; // 无效值（CAN 失效 0x80000000 / 255 同族）
        }
        int prev = lastGear;
        lastGear = gear;
        if (gear == prev) {
            return; // 非变化沿
        }
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastActTs < COOLDOWN_MS) {
            AppCore.log("[档位联动] 冷却窗口内忽略（档位=" + gear + "）");
            return;
        }
        lastActTs = now;
        if (gear == 1) {
            if (DashcamPage.isOn()
                    || (AppCore.quadRec != null && AppCore.quadRec.isRecording())) {
                AppCore.log("[档位联动] P 档 → 停止行车记录仪");
                DashcamPage.stopEngine(c);
            }
        } else {
            tryAutoStart(c, "档位离开 P（=" + gear + "）");
        }
    }

    /** 哨兵退录后兜底补开（相机已空但不会再有档位变化沿） */
    public static void notifyCameraFreed() {
        if (!enabled || lastGear == 1 || lastGear == -1) {
            return;
        }
        AppCore.ui.postDelayed(() -> tryAutoStart(AppCore.ctx(),
                "哨兵已退录、档位非P（=" + lastGear + "）"), 2000); // 再给收文件留 2s
    }

    private static void tryAutoStart(android.content.Context c, String why) {
        if (!enabled || lastGear == 1) {
            return;
        }
        if ((AppCore.quadRec != null && AppCore.quadRec.isRecording())
                || AppCore.countRecording() > 0) {
            AppCore.log("[档位联动] " + why + "，但录制引擎被占用 → 不抢");
            return;
        }
        if (QuadPage.demoRunning()) {
            AppCore.log("[档位联动] " + why + "，四向测试运行中 → 不抢");
            return;
        }
        BlindPage.blindReleaseFor(c, "档位联动开录");
        AppCore.log("[档位联动] " + why + " → 自动开启行车记录仪");
        DashcamPage.start(c);
    }
}
