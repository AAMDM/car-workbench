package com.example.vehiclespeed;

import android.view.View;
import android.widget.Button;
import android.widget.TextView;

/**
 * v2.90 振动测试页（自 MainActivity 机械迁出，逻辑零改动）。
 */
public final class VibPage {

    private VibPage() {
    }

// ---- 振动测试页（P7.5a） ----
    static TextView tvVibStatus, tvVibCur;
    static Button btnVibToggle;
    static WaveView waveVib;
    static VibrationSensor vibSensor;
    static float vibPeak;
    static float vibPeakJ;
    static int vibEvents;

    /** P7.5a：开启/关闭振动测试（无需任何权限；与录制/检测并行不冲突） */
    static void toggleVibration(MainActivity act) {
        if (vibSensor != null && vibSensor.isRunning()) {
            vibSensor.stop();
            vibSensor = null;
            btnVibToggle.setText("开启测试");
            tvVibStatus.setText("振动测试已关闭");
            return;
        }
        vibSensor = new VibrationSensor(act, new VibrationSensor.Listener() {
            @Override
            public void onSample(float amp, float jerk) {
                vibPeak = Math.max(vibPeak, amp);
                vibPeakJ = Math.max(vibPeakJ, jerk);
                waveVib.push(amp, jerk);
                tvVibCur.setText(String.format(java.util.Locale.US,
                        "当前 %.2f · 峰值 %.2f m/s² · jerk %.2f（峰 %.2f）· 事件 %d 起",
                        amp, vibPeak, jerk, vibPeakJ, vibEvents));
            }

            @Override
            public void onEvent(String ch, float score, float other, long ts) {
                vibEvents++;
                act.log(String.format(java.util.Locale.US, "⚠ 振动事件[%s]: 峰值 %.2f %s（对侧 %.2f）",
                        ch, score, "ACC".equals(ch) ? "m/s²" : "m/s³", other));
                tvVibStatus.setText("⚠ 检测到振动[" + ch + "]（" + vibEvents + " 起）");
            }
        });
        // 测试页跟随振动灵敏度设置（关闭档仍可测试，用中档阈值）
        int vs = SentryPrefs.vibSens(act);
        vibSensor.setSens(Math.min(vs, 2));
        if (!vibSensor.available()) {
            act.toast("本机无加速度计传感器");
            vibSensor = null;
            return;
        }
        vibSensor.start();
        vibPeak = 0;
        vibPeakJ = 0;
        vibEvents = 0;
        waveVib.clear();
        btnVibToggle.setText("关闭测试");
        tvVibStatus.setText("振动测试中 @200Hz");
        act.log(String.format(java.util.Locale.US,
                "振动测试开始（加速度计 @200Hz，阈值线 高%.2f/中%.2f/低%.2f，jerk=橙线 满格20）",
                VibrationSensor.TH_HIGH, VibrationSensor.TH_MID, VibrationSensor.TH_LOW));
    }


    /** P7.5a：振动测试页初始化 */
    static void initVibration(MainActivity act) {
        act.navVib = (TextView) act.findViewById(R.id.navVib);
        act.pageVib = act.findViewById(R.id.pageVib);
        tvVibStatus = (TextView) act.findViewById(R.id.tvVibStatus);
        tvVibCur = (TextView) act.findViewById(R.id.tvVibCur);
        btnVibToggle = (Button) act.findViewById(R.id.btnVibToggle);
        waveVib = (WaveView) act.findViewById(R.id.waveVib);
        act.navVib.setOnClickListener(v -> act.showPage("vibration"));
        btnVibToggle.setOnClickListener(v -> toggleVibration(act));
    }

    /** onDestroy：停振动测试传感器（幂等） */
    static void stopSensor() {
        if (vibSensor != null) {
            vibSensor.stop();
            vibSensor = null;
        }
    }
}
