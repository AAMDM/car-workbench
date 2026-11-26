package com.example.vehiclespeed;

import android.os.RemoteException;

/**
 * v2.91 属性页按钮逻辑（自 MainActivity 机械迁出，逻辑零改动）。
 * curEntry/firstArrayVal 留宿主（多页共用）。
 */
public final class PropPage {

    private PropPage() {
    }

static void doRead(MainActivity act) {
        if (!act.ensure()) return;
        final PropCatalog.Entry en = act.curEntry();
        if (en.isAudio()) {
            if (en.audioGet == null) {
                act.log(en.label + "：HAL 未提供读取（只写属性），当前值以最后一次写入为准");
                act.setDisplay(en.label + "（只写）");
                return;
            }
            act.log("读取 " + en.label + "（audio." + en.audioGet + "）：请求中…");
            act.executor.execute(() -> {
                try {
                    final String r = act.bridge.audioExec("get", en.audioGet);
                    act.ui.post(() -> {
                        act.log("read[" + en.name + "] -> " + r);
                        if (r != null && r.contains("\"error\"")) {
                            act.setDisplay("读取失败");
                            return;
                        }
                        String val = act.jsonNum(r == null ? "" : r, "value");
                        String el = PropCatalog.enumLabel(en, val);
                        act.setDisplay((el != null ? el + " (" + val + ")"
                                : (val == null ? "--" : val)));
                    });
                } catch (RemoteException e) {
                    act.ui.post(() -> act.log("读取失败：" + e.getMessage()));
                }
            });
            return;
        }
        act.log("读取 " + en.label + "（" + en.hex() + " area=" + en.areaId + "）：请求中…");
        act.executor.execute(() -> {
            try {
                final String r = act.bridge.getRawProp(en.propId, en.areaId);
                act.ui.post(() -> {
                    act.log("read[" + en.name + "] -> " + r);
                    if (r != null && r.contains("\"error\"")) {
                        act.setDisplay("读取失败");
                        return;
                    }
                    String val = act.firstArrayVal(r, en.isFloat ? "floatValues" : "int32Values");
                    String el = PropCatalog.enumLabel(en, val);
                    act.setDisplay((el != null ? el + " (" + val + ")"
                            : (val == null ? "--" : val)));
                });
            } catch (RemoteException e) {
                act.ui.post(() -> act.log("读取失败：" + e.getMessage()));
            }
        });
    }

    static void doWrite(MainActivity act) {
        if (!act.ensure()) return;
        final PropCatalog.Entry en = act.curEntry();
        final String txt = act.etSet.getText().toString().trim();
        if (txt.isEmpty()) {
            String hint = PropCatalog.enumHint(en);
            act.log("请输入要写入的值" + (hint != null ? "（可用枚举：" + hint + "）" : ""));
            return;
        }
        // 按属性类型校验（音频域与车控域同为 INT32 整数值）
        final int intVal;
        try {
            intVal = Integer.parseInt(txt);
        } catch (Exception e) {
            String hint = PropCatalog.enumHint(en);
            act.log("值格式错误：" + en.label + " 需要 "
                    + (en.isFloat && !en.isAudio() ? "浮点数" : "整数")
                    + (hint != null ? "，可用枚举：" + hint : ""));
            return;
        }
        if (en.isAudio()) {
            act.log("写入 " + en.label + " = " + intVal + "（audio." + en.audioSet + "）：请求中…");
            act.executor.execute(() -> {
                try {
                    final String r = act.bridge.audioExec("set", en.audioSet + ":" + intVal);
                    act.ui.post(() -> act.log("write[" + en.name + "] -> " + r));
                    // 成功后自动回读（有 get 方法的属性）；PersonalAVAS 只写，靠 result 码确认
                    if (r != null && r.contains("\"ok\":true") && en.audioGet != null) {
                        Thread.sleep(500);
                        doRead(act);
                    }
                } catch (InterruptedException e) {
                    // 退出中
                } catch (Throwable t) {
                    act.ui.post(() -> act.log("写入失败：" + t.getMessage()));
                }
            });
            return;
        }
        final String valuesJson = en.isFloat
                ? "{\"float\":[" + txt + "]}"
                : "{\"int32\":[" + txt + "]}";
        act.log("写入 " + en.label + " = " + txt + "：请求中…");
        act.executor.execute(() -> {
            try {
                final String r = act.bridge.writeProp(en.propId, en.areaId, valuesJson);
                act.ui.post(() -> act.log("write[" + en.name + "] -> " + r));
                // 写入成功后延迟一点自动回读，确认车机状态
                if (r != null && r.contains("\"ok\":true")) {
                    Thread.sleep(500);
                    doRead(act);
                }
            } catch (InterruptedException e) {
                // 退出中
            } catch (Throwable t) {
                act.ui.post(() -> act.log("写入失败：" + t.getMessage()));
            }
        });
    }

    static void doRaw(MainActivity act) {
        if (!act.ensure()) return;
        final PropCatalog.Entry en = act.curEntry();
        if (en.isAudio()) {
            act.log("「原始JSON」仅适用于车控域属性；音频域走 IHzAudioControl 方法直调（无 propId），请用「读取/写入」");
            return;
        }
        act.log("读取原始属性 " + en.hex() + " area=" + en.areaId + "：请求中…");
        act.executor.execute(() -> {
            try {
                final String r = act.bridge.getRawProp(en.propId, en.areaId);
                act.ui.post(() -> {
                    act.log("getRawProp -> " + r);
                    act.setDisplay(r);
                });
            } catch (RemoteException e) {
                act.ui.post(() -> act.log("读取原始属性失败：" + e.getMessage()));
            }
        });
    }
}
