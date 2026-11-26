package com.example.vehiclespeed;

import android.app.AlertDialog;
import java.util.ArrayList;

/**
 * v2.93 引擎控制/状态（自 MainActivity 机械迁出，逻辑零改动）。
 * 启停二合一按钮/状态行/能耗卡/长按状态详情。
 */
public final class EngineCtl {

    private EngineCtl() {
    }

// ---------------- 自动化引擎启停（v1.26 P1，与「退出App」语义分离） ----------------
    //
    // 「停止自动化」= stopEngine：root 进程内引擎退订阅+清规则，进程保留，可秒级再启动；
    // 「退出 App」   = 仅退出本 App，引擎继续在 root 进程运行（daemon=true 常驻语义）。

    static void toggleEngine(MainActivity act) {
        if (!act.ensure()) return;
        act.executor.execute(() -> {
            try {
                // 以服务端真实状态为准（不信任本地缓存；同一按钮 start/stop 二合一）
                final String st = act.bridge.engineStatus();
                if (st == null || st.contains("\"error\"")) {
                    act.ui.post(() -> act.log("【自动化】引擎不可用: " + st));
                    return;
                }
                if (st.contains("\"state\":\"running\"")) {
                    final String r = act.bridge.stopEngine();
                    act.ui.post(() -> {
                        act.log("⏹ 停止自动化 -> " + r);
                        setEngineBtn(act, false);
                        setEngineLine(act, r);
                    });
                } else {
                    final String r = act.bridge.startEngine();
                    act.ui.post(() -> {
                        act.log("▶ 启动自动化 -> " + r);
                        setEngineBtn(act, !r.contains("\"ok\":false"));
                        setEngineLine(act, r);
                    });
                }
            } catch (Throwable t) {
                act.ui.post(() -> act.log("【自动化】操作失败: " + t.getMessage()));
            }
        });
    }

    static void setEngineBtn(MainActivity act, boolean running) {
        act.btnEngine.setText(running ? R.string.btn_engine_stop : R.string.btn_engine_start);
    }

    /** UI-2 状态面板：引擎行文案（engineStatus/start/stop 返回 JSON 均可解析） */
    static void setEngineLine(MainActivity act, String es) {
        if (act.tvSvcEngine == null || es == null || es.contains("\"error\"")) {
            return;
        }
        String state = act.jsonStr(es, "state");
        String rules = act.jsonNum(es, "rules");
        if ("running".equals(state)) {
            act.tvSvcEngine.setText("引擎：运行中 · 规则 " + (rules == null ? "?" : rules) + " 条");
        } else if ("stopped".equals(state)) {
            act.tvSvcEngine.setText("引擎：已停止");
        } else if (state != null) {
            act.tvSvcEngine.setText("引擎：异常");
        }
    }

    /**
     * UI-2 设备信息卡：读取能量状态（HZ_BMS8_STATEOFENERGY，FLOAT 属性取 floatValues[0]）。
     * 仅两个触发时机：引擎就绪后首次 + 点击卡片重读；从不主动刷新。
     */
    static void readEnergy(MainActivity act) {
        if (!act.ensure() || act.tvEnergy == null) return;
        act.ui.post(() -> act.tvEnergy.setText("…"));
        act.executor.execute(() -> {
            String r;
            try {
                r = act.bridge.getRawProp(559941213L, 0); // HZ_BMS8_STATEOFENERGY
            } catch (Throwable t) {
                act.ui.post(() -> {
                    act.tvEnergy.setText("--");
                    act.log("能量状态读取失败: " + t.getMessage());
                });
                return;
            }
            final String txt;
            if (r == null || r.contains("\"error\"")) {
                txt = "--";
                act.log("能量状态读取失败: " + r);
            } else {
                String val = act.firstArrayVal(r, "floatValues");
                String t = "--";
                if (val != null) {
                    try {
                        t = String.format("%.1f kWh", Double.parseDouble(val));
                    } catch (Exception ignore) {
                        t = val;
                    }
                }
                txt = t;
            }
            // v3.31：读蓝牙钥匙电量（HZ_BEC_BLE_SMART_KEY_BATTERY_LEVEL，实测 floatValues 40.0=40%）
            // 独立显示在能量状态卡右上角小字，不再拼进车电能量文本
            String key = "--";
            try {
                String kr = act.bridge.getRawProp(559940943L, 0);
                if (kr != null && !kr.contains("\"error\"")) {
                    String kv = act.firstArrayVal(kr, "floatValues");
                    if (kv == null) {
                        kv = act.firstArrayVal(kr, "int32Values"); // 兼容 int 返回
                    }
                    if (kv != null) {
                        try {
                            key = String.format("%.0f%%", Double.parseDouble(kv));
                        } catch (Exception ignore) {
                            key = kv;
                        }
                    }
                }
            } catch (Throwable ignore) {
            }
            final String fkey = key;
            act.ui.post(() -> {
                act.tvEnergy.setText(txt);
                if (act.tvKeyBatt != null) {
                    act.tvKeyBatt.setText("钥匙 " + fkey);
                }
            });
        });
    }

/**
     * P6 状态回显：长按「启停自动化」弹出引擎状态详情。
     * 除计数摘要外，把引擎侧最近 8 条记录（触发/跳过/写入结果/重试）回显到对话框，
     * 补齐「引擎在 root 进程里干了什么 App 看不见」的信息断层。
     */
    static void showEngineStatus(MainActivity act) {
        if (!act.ensure()) return;
        act.executor.execute(() -> {
            String st;
            try {
                st = act.bridge.engineStatus();
            } catch (Throwable t) {
                st = "{\"error\":\"" + t.getMessage() + "\"}";
            }
            final String s = st;
            act.ui.post(() -> {
                if (s == null || s.contains("\"error\"")) {
                    act.log("【自动化】状态获取失败: " + s);
                    return;
                }
                act.log("【引擎状态】" + s);
                StringBuilder sb = new StringBuilder();
                String state = act.jsonStr(s, "state");
                if ("running".equals(state)) sb.append("运行中");
                else if ("stopped".equals(state)) sb.append("已停止");
                else if ("error".equals(state)) sb.append("异常");
                else sb.append(state == null ? "?" : state);
                sb.append(" · 规则").append(act.jsonNum(s, "rules"));
                sb.append(" · 事件评估").append(act.jsonNum(s, "evals"));
                sb.append(" · 规则命中").append(act.jsonNum(s, "hits"));
                sb.append(" · 冷却跳过").append(act.jsonNum(s, "skips"));
                String err = act.jsonStr(s, "err");
                if (err != null) {
                    sb.append("\n错误: ").append(err);
                }
                ArrayList<String> recent = jarrStrings(s, "recent");
                if (!recent.isEmpty()) {
                    sb.append("\n\n最近记录（新→旧）：");
                    for (String r : recent) {
                        sb.append("\n· ").append(r);
                    }
                }
                new AlertDialog.Builder(act)
                        .setTitle("引擎状态")
                        .setMessage(sb.toString())
                        .setPositiveButton("关闭", null)
                        .show();
            });
        });
    }

    /** 取 "key":["a","b",..] 字符串数组内容（处理 \" 转义；status 的 recent 为末字段，扫到 ] 为止） */
    static ArrayList<String> jarrStrings(String json, String key) {
        ArrayList<String> out = new ArrayList<>();
        int i = json.indexOf("\"" + key + "\":[");
        if (i < 0) return out;
        int open = json.indexOf('[', i);
        int close = json.lastIndexOf(']');
        if (open < 0 || close <= open) return out;
        int s = open + 1;
        while (s < close) {
            int q = json.indexOf('"', s);
            if (q < 0 || q >= close) break;
            StringBuilder sb = new StringBuilder();
            int p = q + 1;
            while (p < close) {
                char c = json.charAt(p);
                if (c == '\\' && p + 1 < close) {
                    sb.append(json.charAt(p + 1));
                    p += 2;
                } else if (c == '"') {
                    break;
                } else {
                    sb.append(c);
                    p++;
                }
            }
            out.add(sb.toString());
            s = p + 1;
        }
        return out;
    }
}
