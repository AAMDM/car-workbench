package com.example.vehiclespeed;

/**
 * P7a：四路帧差运动检测（纯 Java，检测线程调用，与 GL 线程解耦）。
 *
 * 输入：GL 合成的 128×96 RGBA 帧（四象限 = 前/后/左/右，读回布局见 QuadDemo）。
 * 每路 64×48 区域 → 8×8 网格（每块 8×6=48 像素）。
 * 灰度取 G 通道（帧差足够，省运算）。鱼眼原始帧直喂（畸变对帧差免疫）。
 *
 * 判定规则（v1.99 定稿）：
 *  ① 整帧均值差 >15 → 光线突变：静默替换参考帧，本帧不判定
 *  ② 单块差 >25 → 变化块；变化块 ≥3 → 该帧命中
 *  ③ 连续 2 帧命中 → 运动事件（冷却 30s，冷却期内 streak 重置）
 *  ④ 参考帧 3:1 慢速衰减（非命中帧），适应光影渐变
 */
public final class MotionDetector {

    public interface Listener {
        /** 运动事件（检测线程回调，调用方自行切线程） */
        void onMotion(int lane, long ts, int score);
    }

    public static final int W = 128;
    public static final int H = 96;
    public static final int LW = 64;   // 每路区域 64×48
    public static final int LH = 48;
    private static final int GRID = 8;              // 8×8 块
    private static final int BW = LW / GRID;        // 8
    private static final int BH = LH / GRID;        // 6
    // P7b：判定阈值按灵敏度档实例化（0=低 1=中 2=高）
    private final int thMean;      // 光线突变阈值（整帧均值差）
    private final int thBlock;     // 变化块阈值（块均值差）
    private final int minBlocks;   // 命中所需变化块数
    private static final int STREAK_NEED = 2;       // 连续命中帧数
    private static final long COOLDOWN_MS = 30_000;

    private static final String[] POS = {"前", "后", "左", "右"};

    private final Listener listener;
    private final int lanes;
    private final byte[][] ref;      // 每路参考灰度帧（LW*LH）
    private final boolean[] hasRef;
    private final int[] streak;
    private final long[] lastEvent;
    private final int[] lastChanged; // 可视化：最近帧变化块数
    private final int[] lastMean;    // 可视化：最近帧整帧均值差
    private final byte[] cur;        // 临时灰度区

    public MotionDetector(int lanes, Listener l) {
        this(lanes, l, 1);
    }

    /** P7b：sens 0=低（防误报）1=中（默认）2=高（远距离/微动） */
    public MotionDetector(int lanes, Listener l, int sens) {
        this.lanes = lanes;
        this.listener = l;
        switch (sens) {
            case 0:
                thBlock = 40;
                minBlocks = 5;
                thMean = 12;
                break;
            case 2:
                thBlock = 15;
                minBlocks = 2;
                thMean = 20;
                break;
            default:
                thBlock = 25;
                minBlocks = 3;
                thMean = 15;
        }
        ref = new byte[lanes][LW * LH];
        hasRef = new boolean[lanes];
        streak = new int[lanes];
        lastEvent = new long[lanes];
        lastChanged = new int[lanes];
        lastMean = new int[lanes];
        cur = new byte[LW * LH];
    }

    /** 喂一帧（检测线程串行调用） */
    public void feed(byte[] rgba, long ts) {
        for (int lane = 0; lane < lanes; lane++) {
            // 读回布局：glReadPixels 从 GL 底行开始——数组前半(y<48)=GL 底部=左/右，
            // 数组后半=GL 顶部=前/后（v2.00 修复：此前上下颠倒，四路标签错位）
            int x0 = (lane % 2) * LW;
            int y0 = (lane < 2) ? LH : 0;
            int sumDiff = 0;
            byte[] rf = ref[lane];
            int p = 0;
            for (int y = 0; y < LH; y++) {
                int base = ((y0 + y) * W + x0) * 4;
                for (int x = 0; x < LW; x++) {
                    int g = rgba[base + x * 4 + 1] & 0xFF; // G 通道近似亮度
                    cur[p] = (byte) g;
                    if (hasRef[lane]) {
                        sumDiff += Math.abs(g - (rf[p] & 0xFF));
                    }
                    p++;
                }
            }
            if (!hasRef[lane]) {
                System.arraycopy(cur, 0, rf, 0, p);
                hasRef[lane] = true;
                lastMean[lane] = 0;
                lastChanged[lane] = 0;
                continue;
            }
            int meanDiff = sumDiff / (LW * LH);
            lastMean[lane] = meanDiff;
            if (meanDiff > thMean) {
                // ① 光线突变：静默换参考帧
                System.arraycopy(cur, 0, rf, 0, p);
                lastChanged[lane] = 0;
                streak[lane] = 0;
                continue;
            }
            // ② 网格块差
            int changed = 0;
            for (int by = 0; by < GRID; by++) {
                for (int bx = 0; bx < GRID; bx++) {
                    int bs = 0;
                    for (int yy = 0; yy < BH; yy++) {
                        int idx = (by * BH + yy) * LW + bx * BW;
                        for (int xx = 0; xx < BW; xx++) {
                            bs += Math.abs((cur[idx + xx] & 0xFF) - (rf[idx + xx] & 0xFF));
                        }
                    }
                    if (bs / (BW * BH) > thBlock) {
                        changed++;
                    }
                }
            }
            lastChanged[lane] = changed;
            boolean hit = changed >= minBlocks;
            if (hit) {
                streak[lane]++;
            } else {
                streak[lane] = 0;
            }
            if (hit && streak[lane] >= STREAK_NEED
                    && ts - lastEvent[lane] > COOLDOWN_MS) {
                lastEvent[lane] = ts;
                streak[lane] = 0;
                if (listener != null) {
                    listener.onMotion(lane, ts, changed);
                }
            }
            // ④ 参考帧衰减（命中帧不更新，保留事件前基线）
            if (!hit) {
                for (int i = 0; i < p; i++) {
                    int v = ((rf[i] & 0xFF) * 3 + (cur[i] & 0xFF)) >> 2;
                    rf[i] = (byte) v;
                }
            }
        }
    }

    /** 可视化快照（检测线程外只读近似值）：「前:3块/d8 后:0块/d1 …」 */
    public String snapshot() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lanes; i++) {
            if (i > 0) {
                sb.append(" ▏");
            }
            sb.append(POS[i]).append(":").append(lastChanged[i])
                    .append("块/d").append(lastMean[i]);
        }
        return sb.toString();
    }
}
