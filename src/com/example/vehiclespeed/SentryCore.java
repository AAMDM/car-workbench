package com.example.vehiclespeed;

import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import java.io.File;

/**
 * v2.91 哨兵共享层（自 MainActivity 机械迁出，逻辑零改动）。
 * 范围：哨兵页 init/spinner + 四路预览/全屏 + 录制核心（全录全停/uid 保险/分段时钟联动）
 * + 四路自愈 + 媒体/麦克风测试。
 * 全部 UI/状态字段留宿主（PlayPage/QuadPage/SentryPage 经 act.xxx 契约访问不变），
 * 本类方法 static + act 首参读写。
 */
public final class SentryCore {

    private SentryCore() {
    }

// ---------------- 哨兵-P1：单路预览验证 ----------------

    /** 哨兵页初始化：控件绑定 + ID 预填 + 交互接线 */
    static void initSentry(MainActivity act) {
        act.tvSentryStatus = (TextView) act.findViewById(R.id.tvSentryStatus);
        act.tvSentryMem = (TextView) act.findViewById(R.id.tvSentryMem);
        act.btnSentryPreview = (Button) act.findViewById(R.id.btnSentryPreview);
        act.btnSentryRecord = (Button) act.findViewById(R.id.btnSentryRecord);
        act.btnSentryArm = (Button) act.findViewById(R.id.btnSentryArm);
        act.btnSentryArm.setOnClickListener(v -> SentryPage.toggleSentryArm(act));
        StorageLimitUi.bindSentry(act); // v3.144 哨兵独立存储上限
        act.btnMediaPause = (Button) act.findViewById(R.id.btnMediaPause);
        act.btnMicMute = (Button) act.findViewById(R.id.btnMicMute);
        act.btnMediaPause.setOnClickListener(v -> mediaPauseTest(act));
        act.btnMicMute.setOnClickListener(v -> micMuteTest(act));
        act.llSentryRow1 = act.findViewById(R.id.llSentryRow1);
        act.llSentryRow2 = act.findViewById(R.id.llSentryRow2);
        act.cellFront = act.findViewById(R.id.cellFront);
        act.cellRear = act.findViewById(R.id.cellRear);
        act.cellLeft = act.findViewById(R.id.cellLeft);
        act.cellRight = act.findViewById(R.id.cellRight);
        act.tvCamFront = (android.view.TextureView) act.findViewById(R.id.tvCamFront);
        act.tvCamRear = (android.view.TextureView) act.findViewById(R.id.tvCamRear);
        act.tvCamLeft = (android.view.TextureView) act.findViewById(R.id.tvCamLeft);
        act.tvCamRight = (android.view.TextureView) act.findViewById(R.id.tvCamRight);
        act.lbCamFront = (TextView) act.findViewById(R.id.lbCamFront);
        act.lbCamRear = (TextView) act.findViewById(R.id.lbCamRear);
        act.lbCamLeft = (TextView) act.findViewById(R.id.lbCamLeft);
        act.lbCamRight = (TextView) act.findViewById(R.id.lbCamRight);
        act.etCamF = (android.widget.EditText) act.findViewById(R.id.etCamF);
        act.etCamB = (android.widget.EditText) act.findViewById(R.id.etCamB);
        act.etCamL = (android.widget.EditText) act.findViewById(R.id.etCamL);
        act.etCamR = (android.widget.EditText) act.findViewById(R.id.etCamR);
        // v3.146：摄像头 ID 一键预设按钮（哪吒L：前17 后15 左18 右19）
        act.btnCamNezhaL = (Button) act.findViewById(R.id.btnCamNezhaL);
        act.btnCamNezhaL.setOnClickListener(v -> applyCamPreset(act, "哪吒L", "17", "15", "18", "19"));
        // v3.146：保存位置改为下拉选择（自动读取本机存储与已挂载 U 盘，免手写路径）
        initSentryDirSpinner(act);
        initSentrySpinners(act); // P5：分段时长 + 码率；P9a-3：格式 + 四向 码率/分辨率

        String[] ids = SentryPrefs.camIds(act);
        act.etCamF.setText(ids[0]);
        act.etCamB.setText(ids[1]);
        act.etCamL.setText(ids[2]);
        act.etCamR.setText(ids[3]);

        // v3.13：表单实时落库——SentryPrefs 成为配置权威（录制入口与 Activity 表单解耦，
        // Activity 死后点球起录按最后一次编辑的配置执行）
        android.text.TextWatcher camW = new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
                SentryPrefs.setCamIds(act,
                        act.etCamF.getText().toString().trim(),
                        act.etCamB.getText().toString().trim(),
                        act.etCamL.getText().toString().trim(),
                        act.etCamR.getText().toString().trim());
            }
        };
        act.etCamF.addTextChangedListener(camW);
        act.etCamB.addTextChangedListener(camW);
        act.etCamL.addTextChangedListener(camW);
        act.etCamR.addTextChangedListener(camW);

        // 点击格子切全屏（仅对已出流的格子生效；weight 收缩方案零销毁 Surface）
        act.cellFront.setOnClickListener(v -> toggleSentryFull(act, 0));
        act.cellRear.setOnClickListener(v -> toggleSentryFull(act, 1));
        act.cellLeft.setOnClickListener(v -> toggleSentryFull(act, 2));
        act.cellRight.setOnClickListener(v -> toggleSentryFull(act, 3));
        act.btnSentryPreview.setOnClickListener(v -> toggleSentryPreview(act));
        act.btnSentryRecord.setOnClickListener(v -> toggleSentryRecord(act)); // P3：录当前全屏路
        act.btnSentryRecord.setVisibility(android.view.View.VISIBLE); // P6.5：录制不再依赖预览，按钮常驻
        SentryPage.mirrorState(act); // v3.47：重建后按真实 p8State 镜像按钮/状态行 + 重放暂存事件
    }

    /** v3.146：摄像头 ID 一键预设（哪吒L：前17 后15 左18 右19 等） */
    static void applyCamPreset(MainActivity act, String name, String f, String b, String l, String r) {
        act.etCamF.setText(f);
        act.etCamB.setText(b);
        act.etCamL.setText(l);
        act.etCamR.setText(r);
        SentryPrefs.setCamIds(act, f, b, l, r);
        String msg = "已套用" + name + "摄像头 ID：前" + f + " 后" + b + " 左" + l + " 右" + r;
        act.toast(msg);
        act.log(msg);
    }

    /** v3.146：哨兵存储下拉候选（索引 0 = 自动，其余与 sentryDirChoices 一一对应） */
    static java.util.List<SentryStorage.Dir> sentryDirChoices = new java.util.ArrayList<>();

    static void initSentryDirSpinner(MainActivity act) {
        act.spSentryDir = (android.widget.Spinner) act.findViewById(R.id.spSentryDir);
        refreshSentryDirSpinner(act);
    }

    /** v3.146：刷新存储候选——自动读取本机存储与已挂载 U 盘，免手写路径；进哨兵页时重读 */
    static void refreshSentryDirSpinner(MainActivity act) {
        if (act == null || act.spSentryDir == null) {
            return;
        }
        java.util.List<SentryStorage.Dir> choices = SentryStorage.listChoices(act);
        sentryDirChoices = choices;
        java.util.List<String> items = new java.util.ArrayList<>();
        items.add("自动（优先 U 盘，无 U 盘用本机存储）");
        for (SentryStorage.Dir d : choices) {
            items.add(d.label);
        }
        android.widget.ArrayAdapter<String> ad = new android.widget.ArrayAdapter<>(act,
                android.R.layout.simple_spinner_item, items);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        act.spSentryDir.setAdapter(ad);
        int sel = 0;
        String saved = SentryPrefs.saveDir(act);
        if (saved != null && !saved.trim().isEmpty()) {
            String sAbs = normalizeDir(saved);
            for (int i = 0; i < choices.size(); i++) {
                if (normalizeDir(choices.get(i).dir.getAbsolutePath()).equals(sAbs)) {
                    sel = i + 1;
                    break;
                }
            }
            if (sel == 0) {
                // 原保存路径当前不可用（如 U 盘已拔）→ 回到自动，避免落盘失败
                SentryPrefs.setSaveDir(act, "");
            }
        }
        act.spSentryDir.setSelection(sel, false);
        act.spSentryDir.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, View view, int pos, long id) {
                if (pos <= 0) {
                    SentryPrefs.setSaveDir(act, "");
                } else if (pos - 1 < sentryDirChoices.size()) {
                    SentryPrefs.setSaveDir(act, sentryDirChoices.get(pos - 1).dir.getAbsolutePath());
                }
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> parent) {
            }
        });
    }

    private static String normalizeDir(String p) {
        String s = p == null ? "" : p.trim();
        while (s.length() > 1 && s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    /** P5：分段时长/码率选择器（选中即落盘，生效于下一段起录） */
    static void initSentrySpinners(MainActivity act) {
        act.spSeg = (android.widget.Spinner) act.findViewById(R.id.spSeg);
        act.spBit = (android.widget.Spinner) act.findViewById(R.id.spBit);

        final String[] segItems = {"不分段", "1分钟/段", "3分钟/段", "5分钟/段"};
        final int[] segVals = {0, 1, 3, 5};
        android.widget.ArrayAdapter<String> segAd = new android.widget.ArrayAdapter<>(act,
                android.R.layout.simple_spinner_item, segItems);
        segAd.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        act.spSeg.setAdapter(segAd);
        int curSeg = SentryPrefs.segMinutes(act);
        for (int i = 0; i < segVals.length; i++) {
            if (segVals[i] == curSeg) {
                act.spSeg.setSelection(i, false);
            }
        }
        act.spSeg.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                SentryPrefs.setSegMinutes(act, segVals[pos]);
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> p) {
            }
        });

        final String[] bitItems = {"4 Mbps · 省空间", "8 Mbps · 高质量"};
        final int[] bitVals = {4, 8};
        android.widget.ArrayAdapter<String> bitAd = new android.widget.ArrayAdapter<>(act,
                android.R.layout.simple_spinner_item, bitItems);
        bitAd.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        act.spBit.setAdapter(bitAd);
        int curBit = SentryPrefs.bitMbps(act);
        for (int i = 0; i < bitVals.length; i++) {
            if (bitVals[i] == curBit) {
                act.spBit.setSelection(i, false);
            }
        }
        act.spBit.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                SentryPrefs.setBitMbps(act, bitVals[pos]);
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> p) {
            }
        });

        // ---- P9a-3：录制格式 / 四向 码率 / 四向 分辨率 ----
        act.spFormat = (android.widget.Spinner) act.findViewById(R.id.spFormat);
        act.spQuadBit = (android.widget.Spinner) act.findViewById(R.id.spQuadBit);
        act.spQuadRes = (android.widget.Spinner) act.findViewById(R.id.spQuadRes);

        final String[] fmtItems = {"格式：四路分文件", "格式：四向 单文件"};
        android.widget.ArrayAdapter<String> fmtAd = new android.widget.ArrayAdapter<>(act,
                android.R.layout.simple_spinner_item, fmtItems);
        fmtAd.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        act.spFormat.setAdapter(fmtAd);
        act.spFormat.setSelection(SentryPrefs.recFormat(act), false);
        act.spFormat.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                SentryPrefs.setRecFormat(act, pos);
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> p) {
            }
        });

        final int[] quadBits = {8, 12, 16, 20, 24};
        String[] qbItems = new String[quadBits.length];
        for (int i = 0; i < quadBits.length; i++) {
            qbItems[i] = "四向码率：" + quadBits[i] + " Mbps";
        }
        android.widget.ArrayAdapter<String> qbAd = new android.widget.ArrayAdapter<>(act,
                android.R.layout.simple_spinner_item, qbItems);
        qbAd.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        act.spQuadBit.setAdapter(qbAd);
        int curQb = SentryPrefs.quadBitMbps(act);
        for (int i = 0; i < quadBits.length; i++) {
            if (quadBits[i] == curQb) {
                act.spQuadBit.setSelection(i, false);
            }
        }
        act.spQuadBit.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                SentryPrefs.setQuadBitMbps(act, quadBits[pos]);
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> p) {
            }
        });

        final String[] qrItems = {"四向档位：省（低存储）", "四向档位：标（默认）",
                "四向档位：高（1:1 零损）"};
        android.widget.ArrayAdapter<String> qrAd = new android.widget.ArrayAdapter<>(act,
                android.R.layout.simple_spinner_item, qrItems);
        qrAd.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        act.spQuadRes.setAdapter(qrAd);
        act.spQuadRes.setSelection(SentryPrefs.quadRes(act), false);
        act.spQuadRes.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                SentryPrefs.setQuadRes(act, pos);
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> p) {
            }
        });

        // ---- v3.26：合成比例（4:3 原视野 / 16:9 盲区同款裁切，下次开录生效） ----
        act.spQuadAspect = (android.widget.Spinner) act.findViewById(R.id.spQuadAspect);
        final String[] qaItems = {"比例：4:3（原视野）", "比例：16:9（盲区同款裁切）"};
        android.widget.ArrayAdapter<String> qaAd = new android.widget.ArrayAdapter<>(act,
                android.R.layout.simple_spinner_item, qaItems);
        qaAd.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        act.spQuadAspect.setAdapter(qaAd);
        act.spQuadAspect.setSelection(SentryPrefs.quadAspect(act), false);
        act.spQuadAspect.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                SentryPrefs.setQuadAspect(act, pos);
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> p) {
            }
        });

        // ---- P7b：运动检测灵敏度（改后下次开检测生效） ----
        act.spSens = (android.widget.Spinner) act.findViewById(R.id.spSens);
        final String[] sensItems = {"灵敏度：低", "灵敏度：中", "灵敏度：高", "灵敏度：关闭"};
        android.widget.ArrayAdapter<String> sensAd = new android.widget.ArrayAdapter<>(act,
                android.R.layout.simple_spinner_item, sensItems);
        sensAd.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        act.spSens.setAdapter(sensAd);
        act.spSens.setSelection(SentryPrefs.motionSens(act), false);
        act.spSens.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                SentryPrefs.setMotionSens(act, pos);
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> p) {
            }
        });

        // ---- P7.5b：振动检测灵敏度（0=低 1=中 2=高 3=关闭；改后下次开 四向 录制生效） ----
        act.spVibSens = (android.widget.Spinner) act.findViewById(R.id.spVibSens);
        final String[] vibItems = {"振动：低", "振动：中", "振动：高", "振动：关闭"};
        android.widget.ArrayAdapter<String> vibAd = new android.widget.ArrayAdapter<>(act,
                android.R.layout.simple_spinner_item, vibItems);
        vibAd.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        act.spVibSens.setAdapter(vibAd);
        act.spVibSens.setSelection(SentryPrefs.vibSens(act), false);
        act.spVibSens.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id) {
                SentryPrefs.setVibSens(act, pos);
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> p) {
            }
        });
    }

    static boolean sentryAnyOn(android.content.Context act) { // v3.13：Context 化
        for (int i = 0; i < 4; i++) {
            if (AppCore.sentryPrev[i] != null || AppCore.sentryRec[i] != null) {
                return true;
            }
        }
        return false;
    }

    static void toggleSentryPreview(MainActivity act) {
        boolean previewOn = false;
        for (SentryPreview p : AppCore.sentryPrev) {
            if (p != null) {
                previewOn = true;
                break;
            }
        }
        if (previewOn) {
            stopSentryPreview(act);
            return;
        }
        if (act.checkSelfPermission("android.permission.CAMERA")
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            act.requestPermissions(new String[]{"android.permission.CAMERA"}, 1002);
            return;
        }
        if (AppCore.countRecording() > 0) {
            AppCore.toast("录制中相机被占用，请先 ■ 停止全部再开预览");
            return;
        }
        startSentryPreview(act);
    }

    static void startSentryPreview(MainActivity act) {
        if (AppCore.countRecording() > 0) {
            AppCore.toast("录制中相机被占用，请先 ■ 停止全部再开预览");
            return;
        }
        act.blindReleaseFor("预览启动"); // v2.59 仲裁
        // 落盘 ID 设置（顺序：前/后/左/右，实测映射 22/20/23/21）
        SentryPrefs.setCamIds(act,
                act.etCamF.getText().toString().trim(),
                act.etCamB.getText().toString().trim(),
                act.etCamL.getText().toString().trim(),
                act.etCamR.getText().toString().trim());
        String[] ids = SentryPrefs.camIds(act);
        stopSentryPreview(act); // 纯预览兜底清理（不动录制引擎）

        // 四路独立 session 并发打开；失败降级：单路报错不拖累其他路
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            final String id = ids[i];
            if (id.isEmpty()) {
                AppCore.sentryErrMsg[idx] = "ID 未配置";
                setSentryLabel(act, idx, " · 未配置");
                continue;
            }
            AppCore.sentryErrMsg[idx] = null;
            AppCore.sentryPrev[idx] = new SentryPreview(act, id, makeSentryListener(act, idx));
            android.view.TextureView[] tvs = {act.tvCamFront, act.tvCamRear, act.tvCamLeft, act.tvCamRight};
            AppCore.sentryPrev[idx].attach(tvs[idx]);
        }
        act.btnSentryPreview.setText("关闭预览");
        updateSentryStatus(act);
        // v2.33：内存监控 UI 已隐藏，tick 不再调度（refreshSentryMem/sentryMemTick 保留备用）
    }

    /** P6.5 解耦：一套回调服务预览/录制两种引擎（哪个引擎在用就触发哪组回调） */
    static SentryCamListener makeSentryListener(android.content.Context act, final int idx) {
        return new SentryCamListener() {
            @Override
            public void onOpened(String camId, android.util.Size size) {
                setSentryLabel(act, idx, size == null ? " · 后台录制"
                        : " · " + camId + " " + size.getWidth() + "×" + size.getHeight());
                updateSentryStatus(act);
            }

            @Override
            public void onError(String camId, String msg) {
                AppCore.sentryErrMsg[idx] = msg;
                setSentryLabel(act, idx, " · 失败");
                if (AppCore.sentryRec[idx] != null) {
                    AppCore.sentryRec[idx] = null; // 录制引擎失败（内部已 closed，仅清引用）
                    restartLaneIfActive(act, idx, "断连: " + msg);
                } else {
                    AppCore.sentryPrev[idx] = null; // 预览引擎失败
                }
                updateRecordButton(act);
                syncSentryService(act); // P4b：其他路若仍在录则刷新通知，否则撤保护伞
                updateSentryStatus(act);
            }

            // ---- P4a 录制回调（4 路并发，按钮统一全录/全停语义；只来自录制引擎） ----
            @Override
            public void onRecordStarted(String camId, java.io.File file, android.util.Size size) {
                AppCore.laneRetry[idx] = 0; // 起录成功清零重启计数
                setSentryLabel(act, idx, " · ●REC");
                updateRecordButton(act);
                syncSentryService(act); // P4b
                AppCore.log("● 开始录制 " + MainActivity.SENTRY_POS[idx] + " " + size.getWidth() + "×"
                        + size.getHeight() + " → " + file.getName());
                updateSentryStatus(act);
            }

            @Override
            public void onRecordStopped(String camId, java.io.File file, boolean ok) {
                // P6：0 字节残段（stop 无有效帧时产生）直接删，防混进会话目录
                try {
                    if (!ok && file != null && file.exists() && file.length() == 0) {
                        file.delete();
                    }
                } catch (Exception ignore) {
                }
                setSentryLabel(act, idx, AppCore.sentryRec[idx] != null ? " · 后台" : sentryInfoSuffix(act, idx));
                updateRecordButton(act);
                // v1.98：切段窗口期（用户未主动全停）不撤服务——避免通知 stop→start 抖动
                if (AppCore.countRecording() > 0 || AppCore.stopAllRequested) {
                    syncSentryService(act); // P4b
                }
                // v1.87：只在用户主动全停时清理空会话目录——切片轮换期间
                // countRecording 瞬时为 0，tidy 会把刚建的新目录误删（ENOENT）
                if (AppCore.countRecording() == 0 && AppCore.stopAllRequested) {
                    AppCore.stopAllRequested = false;
                    SentryStorage.tidySession(AppCore.sessionDir);
                }
                updateSentryStatus(act);
                AppCore.log((ok ? "■ 录制完成: " : "■ 录制停止（无有效帧，文件可能损坏）: ")
                        + file.getAbsolutePath());
            }

            @Override
            public void onRecordError(String camId, String msg, java.io.File partial) {
                // 空文件（0 字节）直接清掉；有内容的坏文件留给 P6 损坏清理
                try {
                    if (partial != null && partial.exists() && partial.length() == 0) {
                        partial.delete();
                    }
                } catch (Exception ignore) {
                }
                setSentryLabel(act, idx, AppCore.sentryRec[idx] != null ? " · 后台" : sentryInfoSuffix(act, idx));
                updateRecordButton(act);
                syncSentryService(act); // P4b
                AppCore.log("✗ 录制失败[" + MainActivity.SENTRY_POS[idx] + "]: " + msg);
                if (AppCore.sentryRec[idx] != null) {
                    AppCore.sentryRec[idx] = null;
                    restartLaneIfActive(act, idx, msg);
                }
                updateSentryStatus(act);
            }
        };
    }

    static void stopSentryPreview(android.content.Context act) {
        // P6.5 解耦：只收预览引擎——录制引擎（AppCore.sentryRec）独立运行，完全不受影响
        for (int i = 0; i < 4; i++) {
            if (AppCore.sentryPrev[i] != null) {
                AppCore.sentryPrev[i].close();
                AppCore.sentryPrev[i] = null;
            }
        }
        MainActivity a = AppCore.liveActivity(); // v3.13：UI 出口守门
        if (a != null) {
            exitSentryFull(a);
            a.btnSentryPreview.setText("开启预览");
            a.tvSentryMem.setText("可用内存 --");
        }
        if (AppCore.countRecording() > 0) {
            // 录制中关预览：只清预览路角标，录制路角标保留
            sentrySetStatus(act, "● 后台录制中 " + AppCore.countRecording() + "/4 ｜ 预览已关");
            return;
        }
        for (int i = 0; i < 4; i++) {
            setSentryLabel(act, i, "");
            AppCore.sentryErrMsg[i] = null;
        }
        AppCore.ui.removeCallbacks(sentryMemTick);
        sentrySetStatus(act, "哨兵待机 · 预览与录制已解耦（v1.86）");
    }

    /** 点击已出流的格子切全屏：weight 收缩隐藏其他格（INVISIBLE+0 尺寸），
     *  四路 Surface 全程保活、预览零中断；再点返回。
     *  P4a：录制与全屏切换解耦——录制中允许自由切格/全屏，录制不受影响。 */
    static void toggleSentryFull(MainActivity act, int idx) {
        if (act.sentryFullCell == idx) {
            exitSentryFull(act);
            updateSentryStatus(act);
            return;
        }
        if (AppCore.sentryPrev[idx] == null || !AppCore.sentryPrev[idx].isOpened()) {
            AppCore.toast(MainActivity.SENTRY_POS[idx] + "路未出流" + (AppCore.sentryErrMsg[idx] != null ? "（" + AppCore.sentryErrMsg[idx] + "）" : ""));
            return;
        }
        exitSentryFull(act);
        act.sentryFullCell = idx;
        // 收缩另一行容器
        android.view.View otherRow = (idx < 2) ? act.llSentryRow2 : act.llSentryRow1;
        otherRow.setVisibility(android.view.View.INVISIBLE);
        LinearLayout.LayoutParams rlp = (LinearLayout.LayoutParams) otherRow.getLayoutParams();
        rlp.height = 0;
        rlp.weight = 0f;
        otherRow.setLayoutParams(rlp);
        // 收缩同行另一格
        android.view.View other = (idx % 2 == 0) ? new android.view.View[]{act.cellFront, act.cellRear, act.cellLeft, act.cellRight}[idx + 1]
                : new android.view.View[]{act.cellFront, act.cellRear, act.cellLeft, act.cellRight}[idx - 1];
        other.setVisibility(android.view.View.INVISIBLE);
        LinearLayout.LayoutParams clp = (LinearLayout.LayoutParams) other.getLayoutParams();
        clp.weight = 0f; // width 已是 0dp，weight=0 → 宽 0
        other.setLayoutParams(clp);
        sentrySetStatus(act, "全屏 · " + MainActivity.SENTRY_POS[idx] + "(" + AppCore.sentryPrev[idx].getCamId() + ")");
    }

    static void exitSentryFull(MainActivity act) {
        if (act.sentryFullCell < 0) {
            return;
        }
        act.sentryFullCell = -1;
        act.llSentryRow1.setVisibility(android.view.View.VISIBLE);
        act.llSentryRow2.setVisibility(android.view.View.VISIBLE);
        LinearLayout.LayoutParams r1 = (LinearLayout.LayoutParams) act.llSentryRow1.getLayoutParams();
        r1.height = 0;
        r1.weight = 1f;
        act.llSentryRow1.setLayoutParams(r1);
        LinearLayout.LayoutParams r2 = (LinearLayout.LayoutParams) act.llSentryRow2.getLayoutParams();
        r2.height = 0;
        r2.weight = 1f;
        act.llSentryRow2.setLayoutParams(r2);
        android.view.View[] cells = {act.cellFront, act.cellRear, act.cellLeft, act.cellRight};
        for (android.view.View c : cells) {
            c.setVisibility(android.view.View.VISIBLE);
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) c.getLayoutParams();
            lp.weight = 1f;
            c.setLayoutParams(lp);
        }
    }

    /** 状态行汇总（P6.5 解耦）：录制 x/4（后台）或 预览 x/4 + 失败原因 */
    static void updateSentryStatus(android.content.Context act) {
        int rec = AppCore.countRecording();
        int prev = 0;
        StringBuilder fail = new StringBuilder();
        for (int i = 0; i < 4; i++) {
            if (AppCore.sentryPrev[i] != null && AppCore.sentryPrev[i].isOpened()) {
                prev++;
            } else if (AppCore.sentryPrev[i] == null && AppCore.sentryRec[i] == null
                    && AppCore.sentryErrMsg[i] != null) {
                if (fail.length() > 0) {
                    fail.append("；");
                }
                fail.append(MainActivity.SENTRY_POS[i]).append(":").append(AppCore.sentryErrMsg[i]);
            }
        }
        String s;
        if (AppCore.quadRec != null && AppCore.quadRec.isRecording()) {
            s = "● 四向 录制中 ｜ quad.mp4"; // P9a-3
        } else if (rec > 0) {
            s = "● 后台录制中 " + rec + "/4";
        } else if (prev > 0) {
            s = "预览中 " + prev + "/4";
        } else {
            s = fail.length() > 0 ? "未出流（" + fail + "）" : "哨兵待机";
        }
        sentrySetStatus(act, s);
    }

    // ---- P4a：4 路并发录制（全录/全停统一交互；P6.5 起由 SentryRecorder 引擎承载） ----

    /** 录制中的路数（P6.5 解耦：只数录制引擎） */

    /** 录制按钮文案统一刷新（任一路录制态变化时调用；P9a-3 起含 四向） */
    static void updateRecordButton(android.content.Context act) {
        MainActivity a = AppCore.liveActivity(); // v3.13：UI 出口守门（Activity 死则跳过刷新，录制照跑）
        if (a == null) {
            return;
        }
        boolean rec = AppCore.countRecording() > 0 || (AppCore.quadRec != null && AppCore.quadRec.isRecording());
        a.btnSentryRecord.setText(rec ? "■ 停止全部" : "● 全部录制");
    }

    /** P4b：按当前录制态同步前台服务（录制路数变化的统一出口；P9a-2 起含 四向） */
    static void syncSentryService(android.content.Context act) {
        int n = AppCore.countRecording() + (AppCore.quadRec != null && AppCore.quadRec.isRecording() ? 1 : 0);
        if (n > 0) {
            SentryService.start(act, n);
            sentryUidUnlock(act); // 首次起录时顺手挂相机后台保险
        } else {
            SentryService.startResident(act); // P10a：停录不停车——服务切回常驻态
        }
    }

/** P4b 保险：经内置 ADB 把本 App uid 标记为前台态（绕过 ROM 后台相机策略收紧）。
     *  v3.39：持久化去重——prefs 记忆「已成功执行过」，进程被杀重启不再重复
     *  set-uid-state（避免系统侧反复留下相机使用痕迹）；命令失败不落标记，
     *  下次起录仍会重试。仅内置 ADB 模式；命令不存在/失败均静默
     *  （P4a 实测本机不掐后台相机，本保险为双保险） */
    static boolean uidUnlockDone(android.content.Context c) {
        return c.getSharedPreferences("sentry", android.content.Context.MODE_PRIVATE)
                .getBoolean("uid_unlock_done", false);
    }

    static void markUidUnlock(android.content.Context c, boolean ok) {
        if (ok) {
            c.getSharedPreferences("sentry", android.content.Context.MODE_PRIVATE)
                    .edit().putBoolean("uid_unlock_done", true).apply();
        }
    }

    static boolean sentryUnlockTried; // 进程内快速路径（防重复读 prefs）

    static void sentryUidUnlock(android.content.Context act) {
        if (sentryUnlockTried || uidUnlockDone(act) || !MainActivity.USE_LOCAL_ADB) {
            return;
        }
        sentryUnlockTried = true;
        AppCore.exe.execute(() -> {
            try {
                int uid = android.os.Process.myUid();
                String out = AppCore.execAdbOrEngine(
                        "cmd media.camera set-uid-state " + uid + " active 2>&1");
                boolean ok = out == null
                        || !(out.contains("Error") || out.contains("Exception"));
                markUidUnlock(act, ok);
                AppCore.log("相机后台保险: " + (out == null || out.trim().isEmpty()
                        ? "(无输出=已生效)" : out.trim()));
            } catch (Throwable t) {
                AppCore.log("相机后台保险跳过: " + t.getMessage());
            }
        });
    }

    /** P6.5 修复：后台开相机前先【同步】挂 uid 保险，完成后再回主线程执行 action。
     *  旧版 syncSentryService 里异步挂赶不上 openCamera，导致 checkPidStatus 掐断。
     *  v3.39：同 sentryUidUnlock——持久化去重，每次安装/清数据后只执行一次。 */
    static void ensureUidUnlockThen(android.content.Context act, final Runnable action) {
        if (sentryUnlockTried || uidUnlockDone(act) || !MainActivity.USE_LOCAL_ADB) {
            action.run();
            return;
        }
        sentryUnlockTried = true;
        AppCore.exe.execute(() -> {
            String note;
            boolean ok = false;
            try {
                int uid = android.os.Process.myUid();
                String out = AppCore.execAdbOrEngine(
                        "cmd media.camera set-uid-state " + uid + " active 2>&1");
                ok = out == null
                        || !(out.contains("Error") || out.contains("Exception"));
                note = out == null || out.trim().isEmpty() ? "(无输出=已生效)" : out.trim();
            } catch (Throwable t) {
                note = "失败: " + t.getMessage();
            }
            final boolean fOk = ok;
            final String fNote = note;
            AppCore.ui.post(() -> {
                markUidUnlock(act, fOk);
                AppCore.log("相机后台保险(前置): " + fNote);
                action.run();
            });
        });
    }

    /** 角标常规后缀（P6.5 解耦：仅预览引擎有画面信息；录制路显示后台） */
    static String sentryInfoSuffix(android.content.Context act, int idx) {
        if (AppCore.sentryPrev[idx] == null || !AppCore.sentryPrev[idx].isOpened()) {
            return " · 后台";
        }
        android.util.Size s = AppCore.sentryPrev[idx].getPreviewSize();
        if (s == null) {
            return " · 后台";
        }
        return " · " + AppCore.sentryPrev[idx].getCamId() + " " + s.getWidth() + "×" + s.getHeight();
    }

    /** 全录/全停开关（P6.5 解耦版）：录制走独立 SentryRecorder 引擎，与预览互斥 */
    /** v2.45：录制期内存自检（每 5 分钟 PSS + 可用内存，长时挂机增长曲线观察） */
static Runnable memSelfCheck;
static android.content.Context memSelfCheckAct; // v3.12 P6：闭包所属代（换代重建）

    static void scheduleMemSelfCheck(android.content.Context act) {
        if (memSelfCheck != null) {
            AppCore.ui.removeCallbacks(memSelfCheck); // v3.12 P6：防换代后双链
        }
        if (memSelfCheck == null || memSelfCheckAct != act) {
            memSelfCheckAct = act;
            memSelfCheck = new Runnable() {
                @Override
                public void run() {
                    boolean rec = AppCore.countRecording() > 0
                            || (AppCore.quadRec != null && AppCore.quadRec.isRecording());
                    if (!rec) {
                        return; // 会话结束即停（不再调度）
                    }
                    try {
                        android.os.Debug.MemoryInfo mi = new android.os.Debug.MemoryInfo();
                        android.os.Debug.getMemoryInfo(mi);
                        android.app.ActivityManager am =
                                (android.app.ActivityManager) act.getSystemService(
                                        android.content.Context.ACTIVITY_SERVICE);
                        android.app.ActivityManager.MemoryInfo sys =
                                new android.app.ActivityManager.MemoryInfo();
                        am.getMemoryInfo(sys);
                        AppCore.log(String.format(java.util.Locale.US,
                                "[自检] 进程PSS %dMB（dalvik %d + native %d）· 系统可用 %dMB",
                                mi.getTotalPss(), mi.dalvikPss, mi.nativePss,
                                sys.availMem / 1048576L));
                    } catch (Throwable ignore) {
                    }
                    AppCore.ui.postDelayed(memSelfCheck, 5 * 60_000L);
                }
            };
        }
        AppCore.ui.postDelayed(memSelfCheck, 5 * 60_000L);
    }

    static void toggleSentryRecord(android.content.Context act) {
        // P8b：哨兵流程接管期间，手动录制锁定
        if (SentryPage.busy()) {
            AppCore.toast("哨兵流程进行中，录制由哨兵接管");
            return;
        }
        // P9a-3：四向 在录 → 主按钮语义为全停
        if (AppCore.quadRec != null && AppCore.quadRec.isRecording()) {
            QuadPage.stopQuadEngine(act);
            return;
        }
        if (AppCore.countRecording() > 0) {
            stopSentryRecordingCore(act);
            return;
        }
        startSentryRecordingCore(act);
    }

    /** P8b 抽取：停止当前所有录制（无录制则跳过——统一退出链的「可跳过停录」） */
    static void stopSentryRecordingCore(android.content.Context act) {
        AppCore.ui.removeCallbacks(memSelfCheck); // v2.45：停录即停自检
        if (AppCore.quadRec != null && AppCore.quadRec.isRecording()) {
            QuadPage.stopQuadEngine(act);
            GearLink.notifyCameraFreed(); // v3.46：档位联动兜底（哨兵四向退录）
            return;
        }
        if (AppCore.countRecording() > 0) {
            AppCore.ui.removeCallbacks(AppCore.sessionSegTask); // 停止统一分段时钟
            AppCore.stopAllRequested = true; // v1.87：用户主动全停，收尾时才允许 tidy 空目录
            for (SentryRecorder r : AppCore.sentryRec) {
                if (r != null) {
                    r.stopRecording();
                }
            }
            GearLink.notifyCameraFreed(); // v3.46：档位联动兜底（哨兵退录→相机空，非P则补开记录仪）
        }
    }

    /** P8b 抽取：发起一轮录制（权限/目录/清理/格式分流/uid 保险），手动按钮与哨兵自动共用 */
    static void startSentryRecordingCore(android.content.Context act) {
        if (AppCore.countRecording() > 0 || (AppCore.quadRec != null && AppCore.quadRec.isRecording())) {
            return; // 已在录（P8b 锁车确认时防重复启动）
        }
        BlindPage.blindReleaseFor(act, "录制启动"); // v2.59 仲裁：盲区让位（v3.13 直调）
        // P6.5：无预览也能录——需要 CAMERA 权限（后台开相机）
        if (act.checkSelfPermission("android.permission.CAMERA")
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            AppCore.toast("请先授予摄像头权限（需打开车控工作台授权）");
            // v3.13：运行时权限请求仅 Activity 可发起——无宿主时仅提示（一次性场景）
            MainActivity a = AppCore.liveActivity();
            if (a != null) {
                a.requestPermissions(new String[]{"android.permission.CAMERA"}, 1002);
            }
            return;
        }
        // P6.5 解耦：预览与录制互斥——先收预览引擎让出相机
        boolean hadPreview = false;
        for (SentryPreview p : AppCore.sentryPrev) {
            if (p != null) {
                hadPreview = true;
                break;
            }
        }
        if (hadPreview) {
            stopSentryPreview(act);
            AppCore.log("预览已收起（录制与预览互斥，v1.86 解耦）");
        }
        // v3.13：配置源 = SentryPrefs（initSentry 的 TextWatcher 实时落库，
        // Activity 死后录制入口直读 prefs，与表单解耦）
        SentryStorage.Dir d = SentryStorage.pickDir(act, SentryPrefs.saveDir(act));
        if (d.label.startsWith("⚠")) {
            AppCore.toast(d.label);
            return;
        }
        String cleaned = SentryStorage.enforceLimit(d.dir, SentryPrefs.sentryLimitMb(act), null); // v3.144 哨兵独立上限
        if (cleaned != null) {
            AppCore.log("哨兵P6 " + cleaned);
        }
        AppCore.sessionDir = SentryStorage.newSessionDir(d.dir);
        AppCore.log("哨兵录制会话 → " + AppCore.sessionDir.getName() + "（" + d.label + "）");
        scheduleMemSelfCheck(act);
        // P9a-3：录制格式分流——四向 单文件走 GL 合成引擎
        if (SentryPrefs.recFormat(act) == 1) {
            int qm = SentryPrefs.quadBitMbps(act);
            int[] sz = SentryPrefs.quadResSize(SentryPrefs.quadRes(act),
                    SentryPrefs.quadAspect(act) == 1); // v3.26：档位×比例
            AppCore.log("四向 分段：" + SentryPrefs.segMinutes(act) + " 分钟/切片 · 码率 "
                    + qm + " Mbps（输出 " + sz[0] + "×" + sz[1] + "）");            if (QuadPage.quadStartPending) {
                return;
            }
            QuadPage.quadStartPending = true;
            ensureUidUnlockThen(act, () -> {
                QuadPage.quadStartPending = false;
                QuadPage.startQuadEngine(act, qm);
            });
            return;
        }
        // P5/P6：码率与分段时长从设置读，目录由统一分段时钟切换
        int segMin = SentryPrefs.segMinutes(act);
        int mbps = SentryPrefs.bitMbps(act);
        if (segMin > 0) {
            AppCore.log("分段：" + segMin + " 分钟/切片 · 码率 " + mbps + " Mbps");
        }
        // P6.5 修复：后台开相机前必须先同步挂 uid 保险——否则 cameraserver
        // checkPidStatus 会把无预览后台客户端直接断开（CAMERA_DISCONNECTED 根因）
        final int fMbps = mbps;
        ensureUidUnlockThen(act, () -> kickSentryRecord(act, fMbps));
    }

    /** P6.5 解耦：真正发起四路录制（uid 保险挂好后驱动，主线程，只走录制引擎） */
    static void kickSentryRecord(android.content.Context act, int mbps) {
        int n = 0;
        String[] ids = SentryPrefs.camIds(act);
        for (int i = 0; i < 4; i++) {
            SentryRecorder r = AppCore.sentryRec[i];
            // 无实例 → 新建纯录制引擎（开相机由 startRecording 内部触发，只此一条路）
            if (r == null && !ids[i].isEmpty()) {
                r = new SentryRecorder(act, ids[i], makeSentryListener(act, i), AppCore::log);
                AppCore.sentryRec[i] = r;
                AppCore.log(MainActivity.SENTRY_POS[i] + " 后台录制引擎创建（无预览）");
            }
            if (r != null) {
                r.startRecording(AppCore.sessionDir, MainActivity.SENTRY_TAG[i], mbps); // 未开完自动挂起 pendingRec
                n++;
            } else {
                AppCore.log("跳过 " + MainActivity.SENTRY_POS[i] + "（ID 未配置）");
            }
        }
        if (n == 0) {
            AppCore.toast("无可用路（摄像头 ID 未配置?）");
            syncSentryService(act);
        } else {
            AppCore.toast("已发起 " + n + "/4 路录制");
            // v1.98：发起即出通知（不等起录确认）——此前 sync 在此为 n=0 会撤服务
            SentryService.start(act, n);
        }
        updateRecordButton(act);
        AppCore.scheduleNextSegment(); // P6：分段时钟到点统一切目录
    }

    static void setSentryLabel(android.content.Context act, int idx, String suffix) {
        MainActivity a = AppCore.liveActivity(); // v3.13：UI 出口守门
        if (a == null) {
            return;
        }
        TextView[] lbs = {a.lbCamFront, a.lbCamRear, a.lbCamLeft, a.lbCamRight};
        lbs[idx].setText(MainActivity.SENTRY_POS[idx] + suffix);
    }

    static void sentrySetStatus(android.content.Context act, String s) {
        MainActivity a = AppCore.liveActivity(); // v3.13：UI 出口守门
        if (a != null) {
            a.tvSentryStatus.setText(s);
        }
    }

    /** 内存红线监控（2G 可用）：5s 刷新一次，仅预览开着时 */
static Runnable sentryMemTick;
static android.content.Context sentryMemTickAct; // v3.12 P6：闭包所属代（换代重建）

    static void scheduleMemTick(android.content.Context act) {
        if (sentryMemTick != null) {
            AppCore.ui.removeCallbacks(sentryMemTick); // v3.12 P6：防换代后双链
        }
        if (sentryMemTick == null || sentryMemTickAct != act) {
            sentryMemTickAct = act;
            sentryMemTick = new Runnable() {
                @Override
                public void run() {
                    if (!sentryAnyOn(act)) {
                        return;
                    }
                    refreshSentryMem(act);
                    AppCore.ui.postDelayed(sentryMemTick, 5000);
                }
            };
        }
        AppCore.ui.postDelayed(sentryMemTick, 5000);
    }

    static void refreshSentryMem(android.content.Context act) { // v3.13：Context 化
        try {
            android.app.ActivityManager am =
                    (android.app.ActivityManager) act.getSystemService(android.content.Context.ACTIVITY_SERVICE);
            android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            MainActivity a = AppCore.liveActivity(); // v3.13：UI 出口守门
            if (a != null) {
                a.tvSentryMem.setText("系统可用内存 " + (mi.availMem / 1048576) + " MB"
                        + (mi.lowMemory ? " ⚠ 低内存" : ""));
            }
        } catch (Exception e) {
            MainActivity a = AppCore.liveActivity(); // v3.13：UI 出口守门
            if (a != null) {
                a.tvSentryMem.setText("可用内存 --");
            }
        }
    }

// ---------------- P8b：四路单路失败自愈 + 媒体/麦克风测试按钮 ----------------

    /** 四路模式：某路录制失败/断连 → 会话仍活跃时自动重启该路（≤2 次，1.5s 后）。
     *  四向 模式已有 HeartbeatMonitor 断流自愈，不重复。 */
    static void restartLaneIfActive(android.content.Context act, final int idx, String why) {
        boolean sessionActive = AppCore.countRecording() > 0
                || (AppCore.quadRec != null && AppCore.quadRec.isRecording()) || SentryPage.isRec();
        if (!sessionActive) {
            return; // 录制会话已结束（用户全停/退出），不重启
        }
        int n = AppCore.laneRetry[idx];
        if (n >= 2) {
            AppCore.log("✗ [" + MainActivity.SENTRY_POS[idx] + "] 重试上限（" + n + " 次），放弃本路");
            return;
        }
        AppCore.laneRetry[idx] = n + 1;
        AppCore.log("⚠ [" + MainActivity.SENTRY_POS[idx] + "] " + why + " → " + (n + 1) + "s 后自动重启该路"
                + "（第 " + (n + 1) + "/2 次重试）");
        AppCore.ui.postDelayed(() -> {
            // 发射前再查会话（可能用户已全停）
            boolean stillActive = AppCore.countRecording() > 0
                    || (AppCore.quadRec != null && AppCore.quadRec.isRecording()) || SentryPage.isRec();
            if (!stillActive || AppCore.sentryRec[idx] != null) {
                return;
            }
            String[] ids = SentryPrefs.camIds(act);
            if (ids[idx] == null || ids[idx].isEmpty() || AppCore.sessionDir == null) {
                return;
            }
            ensureUidUnlockThen(act, () -> {
                if (AppCore.countRecording() == 0 && (AppCore.quadRec == null || !AppCore.quadRec.isRecording())
                        && !SentryPage.isRec()) {
                    return;
                }
                AppCore.sentryRec[idx] = new SentryRecorder(act, ids[idx], makeSentryListener(act, idx),
                        AppCore::log);
                AppCore.sentryRec[idx].startRecording(AppCore.sessionDir, MainActivity.SENTRY_TAG[idx],
                        SentryPrefs.bitMbps(act));
                AppCore.log("● [" + MainActivity.SENTRY_POS[idx] + "] 重启录制（第 " + AppCore.laneRetry[idx] + "/2 次）");
            });
        }, 1500);
    }

    /** 媒体暂停测试（root 注入 media pause 键） */
    static void mediaPauseTest(MainActivity act) {
        AppCore.exe.execute(() -> {
            try {
                String r = AppCore.execAdbOrEngine("input keyevent 127");
                AppCore.ui.post(() -> AppCore.log("[测试] 媒体暂停: "
                        + (r == null || r.trim().isEmpty() ? "✓ 已注入" : r.trim())));
            } catch (Throwable t) {
                AppCore.ui.post(() -> AppCore.log("✗ [测试] 媒体暂停失败: " + t.getMessage()));
            }
        });
    }

    /** 麦克风静音/取消 测试（toggle） */
    static void micMuteTest(MainActivity act) {
        try {
            android.media.AudioManager am =
                    (android.media.AudioManager) act.getSystemService(android.content.Context.AUDIO_SERVICE);
            act.testMicMuted = !act.testMicMuted;
            am.setMicrophoneMute(act.testMicMuted);
            act.btnMicMute.setText(act.testMicMuted ? "取消麦克风静音" : "麦克风静音");
            AppCore.log("[测试] 麦克风" + (act.testMicMuted ? "已静音" : "已取消静音")
                    + "（系统回读=" + am.isMicrophoneMute() + "）");
        } catch (Throwable t) {
            AppCore.log("✗ [测试] 麦克风控制失败: " + t.getMessage());
        }
    }
}
