package com.example.vehiclespeed;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.view.View;

/**
 * P7.5a：振动幅值波形图（自绘）。
 * 最近 ~15s 两条轨迹（100ms/点）：绿=幅值 m/s²（满格 0.5）+ 橙=jerk m/s³（满格 20，v2.47 观测通道）。
 * 另有低/中/高三条灵敏度阈值虚线。
 */
public final class WaveView extends View {

    private static final int MAX_PTS = 150;      // 100ms/点 ≈ 15s
    private static final float SCALE_MAX = 0.5f; // 幅值满高（向量法量级：静止噪声<0.05，拍车>0.5）
    private static final float JSCALE_MAX = 20f; // jerk 满高（200Hz 下关门瞬态约 10~40，先观测再定）
    private static final float[] TH = {VibrationSensor.TH_LOW,
            VibrationSensor.TH_MID, VibrationSensor.TH_HIGH};

    private final float[] pts = new float[MAX_PTS];
    private final float[] ptsJ = new float[MAX_PTS];
    private int head, count;
    private final Paint pLine = new Paint();
    private final Paint pJerk = new Paint();
    private final Paint pTh = new Paint();
    private final Paint pTxt = new Paint();

    public WaveView(Context c) {
        super(c);
        initPaints();
    }

    /** XML 布局实例化走此构造（缺失会导致 setContentView 崩溃） */
    public WaveView(Context c, android.util.AttributeSet attrs) {
        super(c, attrs);
        initPaints();
    }

    private void initPaints() {
        pLine.setColor(0xFF58D364);
        pLine.setStrokeWidth(3f);
        pLine.setStyle(Paint.Style.STROKE);
        pJerk.setColor(0xFFFF9432);
        pJerk.setStrokeWidth(2f);
        pJerk.setStyle(Paint.Style.STROKE);
        pTh.setColor(0x80F85149);
        pTh.setStrokeWidth(2f);
        pTh.setStyle(Paint.Style.STROKE);
        pTh.setPathEffect(new DashPathEffect(new float[]{8, 8}, 0));
        pTxt.setColor(0xFF9A9A9A);
        pTxt.setTextSize(22f);
    }

    /** 推入一个采样点（~10Hz）：v=幅值 m/s²，j=jerk 峰值 m/s³ */
    public void push(float v, float j) {
        pts[head] = Math.min(v, SCALE_MAX);
        ptsJ[head] = Math.min(j, JSCALE_MAX);
        head = (head + 1) % MAX_PTS;
        if (count < MAX_PTS) {
            count++;
        }
        invalidate();
    }

    public void clear() {
        count = 0;
        head = 0;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas cv) {
        float w = getWidth(), h = getHeight() - 30f;
        cv.drawColor(Color.argb(255, 20, 20, 24));
        // 阈值虚线（高=顶 0.8×SCALE，中、低按比例）
        String[] names = {"高0.02", "中0.04", "低0.07"};
        for (int i = 0; i < TH.length; i++) {
            float y = h - (TH[i] / SCALE_MAX) * h;
            cv.drawLine(0, y, w, y, pTh);
            cv.drawText(names[i], 8, y - 6, pTxt);
        }
        if (count < 2) {
            return;
        }
        // 折线（环形缓冲按时间序）
        float step = w / (float) (MAX_PTS - 1);
        for (int t = 0; t < 2; t++) {
            Paint pen = (t == 0) ? pLine : pJerk;
            float scale = (t == 0) ? SCALE_MAX : JSCALE_MAX;
            float prevX = 0, prevY = 0;
            for (int i = 0; i < count; i++) {
                int idx = (head - count + i + MAX_PTS * 2) % MAX_PTS;
                float v = (t == 0) ? pts[idx] : ptsJ[idx];
                float x = (MAX_PTS - count + i) * step;
                float y = h - (v / scale) * h;
                if (i > 0) {
                    cv.drawLine(prevX, prevY, x, y, pen);
                }
                prevX = x;
                prevY = y;
            }
        }
    }
}
