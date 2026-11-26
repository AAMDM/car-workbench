package com.example.vehiclespeed;

import android.media.MediaPlayer;
import android.view.View;
import com.example.vehiclespeed.adb.LocalAdbManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * v2.88 回放页（自 MainActivity 机械迁出，逻辑零改动）。
 * 范围：P9.5a 字段/播放器/列表/事件行 + v2.51 双通道扫描 + 回放-b 倍速/删除/清空。
 * static 模式（首参 MainActivity act），与 SentryPage 同范；
 * 依赖宿主包内可见成员：bridge/ui/executor/log/toast/countRecording/quadRec/
 * sessionDir/SENTRY_POS/SENTRY_TAG。
 */
public final class PlayPage {

    private PlayPage() {
    }

// ---- 回放页（P9.5a） ----
    static android.view.View playListArea, playViewArea;
    static android.widget.LinearLayout llPlayList, llPlaySources, llPlayEvents;
    static android.widget.CheckBox cbOnlyEvents;
    static Button btnPlayRefresh, btnPlayBack, btnPlayToggle, btnPlaySpeed, btnPlayWipe;
    static TextView tvPlayTitle, tvPlayTime;
    static android.view.TextureView tvPlayVideo;
    static android.widget.SeekBar sbPlaySeek;
    static MediaPlayer player;            // 当前播放器（列表态为 null）
    static java.io.File playSessionDir;   // 当前播放会话目录
    static java.io.File playFile;         // 当前播放文件
    static final java.util.List<double[]> playEvents = new java.util.ArrayList<>(); // {tMs,laneIdx,score}（v2.29 score 支持小数）
    static boolean playPrepared;
    static boolean playPendingStart;      // TextureView surface 未就绪时暂存起播
    // ---- 回放-b ----
    static float[] SPEEDS = {0.5f, 1f, 2f, 4f};
    static int speedIdx = 1;              // 默认 1×
    static final java.util.List<android.widget.TextView> eventRowViews = new java.util.ArrayList<>();
    static java.util.List<Object[]> playRows = new java.util.ArrayList<>(); // 当前列表行数据（清空用）
    // ---- v3.30：哨兵/行车分页 ----
    static android.widget.LinearLayout llPlayTabs;
    static int playTab; // 0=全部 1=哨兵 2=行车
    static final Button[] tabBtns = new Button[3];
    static java.util.List<Object[]> allRows = new java.util.ArrayList<>(); // 扫描全量行（tab 过滤源）

    static boolean isDashRow(Object[] row) {
        java.io.File sd = (java.io.File) row[0];
        return sd.getParentFile() != null
                && "Dashcam".equals(sd.getParentFile().getName());
    }

    static String tabName() {
        return playTab == 1 ? "哨兵" : playTab == 2 ? "行车" : "全部";
    }

    static java.util.List<Object[]> tabFiltered() {
        if (playTab == 0) {
            return allRows;
        }
        java.util.List<Object[]> out = new java.util.ArrayList<>();
        for (Object[] r : allRows) {
            if ((playTab == 2) == isDashRow(r)) {
                out.add(r);
            }
        }
        return out;
    }

    /** v3.30：tab 条（全部/哨兵/行车），点切不过滤只重建（不重扫） */
    static void buildTabBar(MainActivity act) {
        llPlayTabs.removeAllViews();
        String[] names = {"全部", "哨兵", "行车"};
        for (int i = 0; i < 3; i++) {
            final int fi = i;
            Button b = new Button(act);
            b.setText(names[i]);
            b.setTextSize(11);
            b.setAllCaps(false);
            b.setPadding(0, 0, 0, 0);
            android.widget.LinearLayout.LayoutParams lp =
                    new android.widget.LinearLayout.LayoutParams(0,
                            (int) (32 * act.getResources().getDisplayMetrics().density), 1f);
            lp.leftMargin = i > 0 ? 6 : 0;
            b.setLayoutParams(lp);
            b.setOnClickListener(v -> {
                playTab = fi;
                paintTabs();
                buildPlayListRows(act, tabFiltered(), "扫描缓存 · " + tabName());
            });
            llPlayTabs.addView(b);
            tabBtns[i] = b;
        }
        paintTabs();
    }

    static void paintTabs() {
        for (int i = 0; i < 3; i++) {
            tabBtns[i].setTextColor(i == playTab ? 0xFF26C6DA : 0xFF8A8A8A);
        }
    }
static Runnable sTick;
static MainActivity sTickAct; // v3.12 P6：闭包所属代（换代重建，不再永久钉住旧代 Activity）

    static void scheduleTick(MainActivity act) {
        if (sTick != null) {
            act.ui.removeCallbacks(sTick); // v3.12 P6：防换代后双链
        }
        if (sTick == null || sTickAct != act) {
            sTickAct = act;
            sTick = new Runnable() {
                @Override
                public void run() {
                    if (player != null && playPrepared) {
                        try {
                            int cur = player.getCurrentPosition();
                            int dur = Math.max(1, player.getDuration());
                            sbPlaySeek.setProgress(cur * 100 / dur);
                            tvPlayTime.setText(fmtMs(cur) + " / " + fmtMs(dur));
                            highlightEvent(act, cur); // 回放-b 3：正在经过的事件行高亮
                        } catch (Throwable ignore) {
                        }
                    }
                    act.ui.postDelayed(sTick, 200);
                }
            };
        }
        act.ui.postDelayed(sTick, 200);
    }

    /** 回放-b 2：应用当前倍速（保持播放状态） */
    static void applySpeed(MainActivity act) {
        btnPlaySpeed.setText(speedTxt());
        if (player == null || !playPrepared) {
            return;
        }
        try {
            boolean wasPlaying = player.isPlaying();
            player.setPlaybackParams(player.getPlaybackParams().setSpeed(SPEEDS[speedIdx]));
            if (!wasPlaying) {
                player.pause(); // setPlaybackParams 会隐式进入 started，未在播则压回
            }
        } catch (Throwable t) {
            act.toast("该倍速不受支持");
        }
    }

    static String speedTxt() {
        float s = SPEEDS[speedIdx];
        return s == (int) s ? (int) s + "×" : s + "×";
    }

    /** 回放-b 3：高亮「最近一个已过去的事件」行 */
    static void highlightEvent(MainActivity act, int curMs) {
        int hit = -1;
        for (int i = 0; i < playEvents.size(); i++) {
            if (playEvents.get(i)[0] <= curMs) {
                hit = i;
            } else {
                break;
            }
        }
        for (int i = 0; i < eventRowViews.size(); i++) {
            android.widget.TextView tv = eventRowViews.get(i);
            Integer color = i == hit ? 0x33FFC107 : 0x00000000;
            if (tv.getTag() == null || !color.equals(tv.getTag())) {
                tv.setBackgroundColor(color);
                tv.setTag(color);
            }
        }
    }

    static String fmtMs(int ms) {
        return String.format(java.util.Locale.US, "%02d:%02d", ms / 60000, ms / 1000 % 60);
    }


    static void initPlayback(MainActivity act) {
        act.navPlayback = (TextView) act.findViewById(R.id.navPlayback);
        act.pagePlayback = act.findViewById(R.id.pagePlayback);
        playListArea = act.findViewById(R.id.playListArea);
        playViewArea = act.findViewById(R.id.playViewArea);
        llPlayList = act.findViewById(R.id.llPlayList);
        llPlayTabs = act.findViewById(R.id.llPlayTabs);
        buildTabBar(act); // v3.30：哨兵/行车分页条
        llPlaySources = act.findViewById(R.id.llPlaySources);
        llPlayEvents = act.findViewById(R.id.llPlayEvents);
        cbOnlyEvents = act.findViewById(R.id.cbOnlyEvents);
        btnPlayRefresh = (Button) act.findViewById(R.id.btnPlayRefresh);
        btnPlayBack = (Button) act.findViewById(R.id.btnPlayBack);
        btnPlayToggle = (Button) act.findViewById(R.id.btnPlayToggle);
        btnPlaySpeed = (Button) act.findViewById(R.id.btnPlaySpeed);
        btnPlayWipe = (Button) act.findViewById(R.id.btnPlayWipe);
        tvPlayTitle = (TextView) act.findViewById(R.id.tvPlayTitle);
        tvPlayTime = (TextView) act.findViewById(R.id.tvPlayTime);
        tvPlayVideo = (android.view.TextureView) act.findViewById(R.id.tvPlayVideo);
        sbPlaySeek = (android.widget.SeekBar) act.findViewById(R.id.sbPlaySeek);
        act.navPlayback.setOnClickListener(v -> act.showPage("playback"));
        btnPlayRefresh.setOnClickListener(v -> refreshPlayList(act));
        cbOnlyEvents.setOnCheckedChangeListener((b, c) -> refreshPlayList(act));
        btnPlayBack.setOnClickListener(v -> closePlayback(act));
        btnPlayToggle.setOnClickListener(v -> togglePlay(act));
        btnPlaySpeed.setOnClickListener(v -> { // 回放-b 2：倍速循环 0.5→1→2→4
            speedIdx = (speedIdx + 1) % SPEEDS.length;
            applySpeed(act);
        });
        btnPlayWipe.setOnClickListener(v -> wipeAllSessions(act)); // 回放-b 7
        sbPlaySeek.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(android.widget.SeekBar s, int p, boolean fromUser) {
            }

            @Override
            public void onStartTrackingTouch(android.widget.SeekBar s) {
            }

            @Override
            public void onStopTrackingTouch(android.widget.SeekBar s) {
                if (player != null && playPrepared) {
                    player.seekTo(s.getProgress() * Math.max(1, player.getDuration()) / 100);
                }
            }
        });
        tvPlayVideo.setSurfaceTextureListener(new android.view.TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(android.graphics.SurfaceTexture st, int w, int h) {
                if (playPendingStart && player != null) { // 播放早于 surface 就绪：补挂起播
                    player.setSurface(new android.view.Surface(st));
                    playPendingStart = false;
                    player.start();
                }
            }

            @Override
            public void onSurfaceTextureSizeChanged(android.graphics.SurfaceTexture st, int w, int h) {
            }

            @Override
            public boolean onSurfaceTextureDestroyed(android.graphics.SurfaceTexture st) {
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(android.graphics.SurfaceTexture st) {
            }
        });
        scheduleTick(act);
    }

    /** v2.51：回放扫描根（哨兵三路 + v3.27 行车记录仪 Dashcam 三路），引擎/adb 双通道共用 */
    static java.util.List<String> sentryRoots(MainActivity act) {
        java.util.List<String> roots = new java.util.ArrayList<>();
        try {
            SentryStorage.Dir d = SentryStorage.pickDir(act, SentryPrefs.saveDir(act));
            java.io.File root = d.dir;
            roots.add(root.getAbsolutePath());
            if (root.getParentFile() != null && root.getParentFile().getParentFile() != null) {
                roots.add(new java.io.File(
                        root.getParentFile().getParentFile(), "Sentry").getAbsolutePath());
            }
            roots.add(new java.io.File(root, "Sentry").getAbsolutePath());
            // v3.28：行车记录仪根（与 Sentry 平级的 Dashcam/），结构同哨兵三路
            roots.add(SentryStorage.dashcamRoot(root).getAbsolutePath());
            if (root.getParentFile() != null && root.getParentFile().getParentFile() != null) {
                roots.add(new java.io.File(
                        root.getParentFile().getParentFile(), "Dashcam").getAbsolutePath());
            }
            roots.add(new java.io.File(root, "Dashcam").getAbsolutePath());
        } catch (Throwable ignore) {
        }
        return roots;
    }

    /** v2.51：引擎 fsRm 删除（root 进程直删）；引擎不可用返回 false（调用方回退 adb） */
    static boolean deleteViaEngine(MainActivity act, String path) {
        final IVehicleBridge b = act.bridge;
        if (b == null) {
            return false;
        }
        try {
            String rootsJson = new org.json.JSONArray(sentryRoots(act)).toString();
            String r = b.fsRm(path, rootsJson);
            org.json.JSONObject o = new org.json.JSONObject(r);
            if (o.optBoolean("ok")) {
                return true;
            }
            act.log("引擎 fsRm 拒绝: " + o.optString("error"));
        } catch (Throwable t) {
            act.log("引擎 fsRm 不可用（" + t.getMessage() + "）");
        }
        return false;
    }

    /** 会话列表：扫时间戳目录 + events.txt 摘要（act.executor，主线程重建行） */
    static void refreshPlayList(MainActivity act) {
        act.executor.execute(() -> {
            try {
                java.util.List<String> roots = sentryRoots(act);
                if (roots.isEmpty()) {
                    act.ui.post(() -> buildPlayListRows(act, 
                            new java.util.ArrayList<>(), "无可用保存目录"));
                    return;
                }
                // v2.51 通道一：引擎 root 进程 fsFind（毫秒级、免 adb）；失败回退通道二
                String out = null;
                String via = "root-ls";
                final IVehicleBridge vb = act.bridge;
                if (vb != null) {
                    try {
                        String rootsJson = new org.json.JSONArray(roots).toString();
                        String extsJson = new org.json.JSONArray(
                                java.util.Arrays.asList(".mp4", "events.txt")).toString();
                        String r = vb.fsFind(rootsJson, 2, extsJson);
                        org.json.JSONObject o = new org.json.JSONObject(r);
                        if (o.optBoolean("ok")) {
                            org.json.JSONArray files = o.optJSONArray("files");
                            StringBuilder sb = new StringBuilder();
                            if (files != null) {
                                for (int i = 0; i < files.length(); i++) {
                                    sb.append(files.getJSONObject(i).optString("p")).append('\n');
                                }
                            }
                            out = sb.toString();
                            via = "引擎";
                        } else {
                            act.log("引擎 fsFind 失败: " + o.optString("error") + "，回退 root-ls");
                        }
                    } catch (Throwable t) {
                        act.log("引擎 fsFind 不可用（" + t.getMessage() + "），回退 root-ls");
                    }
                }
                if (out == null) {
                    // 通道二（原有）：adb root find
                    StringBuilder cmd = new StringBuilder("find");
                    for (String r2 : roots) {
                        cmd.append(" '").append(r2).append("'");
                    }
                    cmd.append(" -maxdepth 2 -type f \\( -name '*.mp4' -o -name 'events.txt' \\)")
                            .append(" 2>/dev/null");
                    out = LocalAdbManager.runShellOnce(cmd.toString(), act::log);
                }
                // 按父目录分组（文件本体用 File stat 校验，不依赖 readdir）
                java.util.Map<String, java.util.List<java.io.File>> byDir = new java.util.LinkedHashMap<>();
                java.util.Map<String, java.util.List<double[]>> evByDir = new java.util.HashMap<>();
                if (out != null) {
                    for (String line : out.split("\n")) {
                        line = line.trim();
                        if (line.isEmpty()) {
                            continue;
                        }
                        java.io.File f = new java.io.File(line);
                        if (!f.isFile() || f.length() == 0) {
                            continue;
                        }
                        String dir = f.getParent();
                        if (f.getName().equals("events.txt")) {
                            evByDir.put(dir, parseEvents(act, f.getParentFile()));
                        } else {
                            java.util.List<java.io.File> lst = byDir.computeIfAbsent(dir,
                                    k -> new java.util.ArrayList<>());
                            if (f.getName().equals("quad.mp4")) {
                                lst.add(0, f); // quad 优先
                            } else {
                                lst.add(f);
                            }
                        }
                    }
                }
                // 行数据：目录 / 事件数 / 路别摘要 / 大小MB / 视频文件列表
                java.util.List<Object[]> rows = new java.util.ArrayList<>();
                boolean only = cbOnlyEvents != null && cbOnlyEvents.isChecked();
                for (java.util.Map.Entry<String, java.util.List<java.io.File>> e : byDir.entrySet()) {
                    java.util.List<java.io.File> vids = e.getValue();
                    java.util.List<double[]> evs = evByDir.getOrDefault(e.getKey(),
                            new java.util.ArrayList<>());
                    if (only && evs.isEmpty()) {
                        continue;
                    }
                    long bytes = 0;
                    for (java.io.File vf : vids) {
                        bytes += vf.length();
                    }
                    int[] laneCnt = new int[4];
                    for (double[] ev : evs) {
                        if (ev[1] >= 0 && ev[1] < 4) {
                            laneCnt[(int) ev[1]]++;
                        }
                    }
                    rows.add(new Object[]{new java.io.File(e.getKey()), evs.size(),
                            laneCnt, bytes / 1048576L, vids.toArray(new java.io.File[0])});
                }
                rows.sort((a, b) -> ((java.io.File) b[0]).getName()
                        .compareTo(((java.io.File) a[0]).getName()));
                final String viaF = via;
                act.ui.post(() -> {
                    allRows = rows; // v3.30：全量缓存，tab 切换免重扫
                    buildPlayListRows(act, tabFiltered(), viaF + " 扫描 " + roots.size()
                            + " 处 · 会话" + byDir.size() + " · 有视频 " + rows.size()
                            + " · " + tabName());
                });
            } catch (Throwable t) {
                act.ui.post(() -> act.toast("回放列表加载失败: " + t.getMessage()
                        + "（root ls 不可用?）"));
            }
        });
    }

    /** 目录内视频文件：v3.28 dc.mp4（行车）优先，其次 quad.mp4，再次四路 */
    static java.io.File[] listVideoFiles(java.io.File sd) {
        java.util.List<java.io.File> out = new java.util.ArrayList<>();
        String[] names = {"dc.mp4", "quad.mp4", "front.mp4", "rear.mp4", "left.mp4", "right.mp4"};
        for (String n : names) {
            java.io.File f = new java.io.File(sd, n);
            if (f.exists() && f.length() > 0) {
                out.add(f);
            }
        }
        return out.toArray(new java.io.File[0]);
    }

    /** 解析会话 events.txt → {tMs, laneIdx, score} 列表（vibration=4，score 支持小数） */
    static java.util.List<double[]> parseEvents(MainActivity act, java.io.File sd) {
        java.util.List<double[]> out = new java.util.ArrayList<>();
        try {
            java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.FileReader(new java.io.File(sd, "events.txt")));
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                org.json.JSONObject o = new org.json.JSONObject(line);
                long tMs = (long) (o.optDouble("t", 0) * 1000);
                String lane = o.optString("lane", "");
                int li = -1;
                for (int i = 0; i < act.SENTRY_TAG.length; i++) {
                    if (act.SENTRY_TAG[i].equals(lane)) {
                        li = i;
                    }
                }
                if ("vibration".equals(lane)) {
                    li = 4; // P7.5b：振动事件（无路别概念）
                }
                out.add(new double[]{tMs, li, o.optDouble("score", 0)});
            }
            r.close();
        } catch (Exception ignore) {
        }
        return out;
    }

    /** 主线程：重建会话列表行（首行为诊断：回放实际扫描的根目录） */
    static void buildPlayListRows(MainActivity act, java.util.List<Object[]> rows, String diag) {
        playRows = rows; // 回放-b 7：清空操作的数据源
        llPlayList.removeAllViews();
        android.widget.TextView diagTv = new android.widget.TextView(act);
        diagTv.setText("扫描: " + diag);
        diagTv.setTextSize(11);
        diagTv.setPadding(8, 8, 8, 8);
        diagTv.setTextColor(0xFF7FBFFF);
        llPlayList.addView(diagTv);
        if (rows.isEmpty()) {
            android.widget.TextView tv = new android.widget.TextView(act);
            tv.setText(playTab == 2 ? "暂无行车记录会话"
                    : playTab == 1 ? "暂无哨兵会话" : "暂无录像会话");
            tv.setPadding(8, 16, 8, 16);
            llPlayList.addView(tv);
            return;
        }
        for (Object[] row : rows) {
            java.io.File sd = (java.io.File) row[0];
            int evCount = (Integer) row[1];
            int[] laneCnt = (int[]) row[2];
            long mb = (Long) row[3];
            java.io.File[] vids = (java.io.File[]) row[4];
            StringBuilder sb = new StringBuilder();
            // v3.28：行车记录仪会话（父目录为 Dashcam）加前缀区分，无事件概念显示「连续录」
            boolean dcSess = sd.getParentFile() != null
                    && "Dashcam".equals(sd.getParentFile().getName());
            sb.append(dcSess ? "[行车] " : "")
                    .append(evCount > 0 ? "⚠ " : "").append(sd.getName())
                    .append("   ").append(vids.length == 1 ? "四向" : vids.length + "路")
                    .append("  ").append(mb).append("MB");
            if (evCount > 0) {
                sb.append("   ").append(evCount).append("起 [");
                for (int i = 0; i < 4; i++) {
                    if (laneCnt[i] > 0) {
                        sb.append(act.SENTRY_POS[i]).append(laneCnt[i]).append(" ");
                    }
                }
                sb.append("]");
            } else {
                sb.append(dcSess ? "   连续录" : "   无事件");
            }
            android.widget.TextView tv = new android.widget.TextView(act);
            tv.setText(sb.toString());
            tv.setTextSize(13);
            tv.setPadding(12, 18, 12, 18);
            tv.setTextColor(evCount > 0 ? 0xFFFFC107 : 0xFF8A8A8A);
            tv.setBackgroundResource(R.drawable.shape_input);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.topMargin = 8;
            tv.setLayoutParams(lp);
            tv.setOnClickListener(v -> openPlayback(act, sd, vids));
            // 回放-b 6：行容器 + 删除按钮
            LinearLayout rowL = new LinearLayout(act);
            rowL.setOrientation(LinearLayout.HORIZONTAL);
            rowL.setBackgroundResource(R.drawable.shape_input);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rlp.topMargin = 8;
            rowL.setLayoutParams(rlp);
            LinearLayout.LayoutParams tvLp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            tv.setLayoutParams(tvLp);
            rowL.addView(tv);
            android.widget.Button del = new android.widget.Button(act);
            del.setText("删");
            del.setTextSize(11);
            del.setOnClickListener(v -> confirmDeleteSession(act, sd, mb));
            rowL.addView(del);
            llPlayList.addView(rowL);
        }
    }

    /** 回放-b 6：删除单个会话（root rm -rf 精确路径；录制中/播放中的目录保护） */
    static void confirmDeleteSession(MainActivity act, java.io.File sd, long mb) {
        String path = sd.getAbsolutePath();
        if (act.sessionDir != null && act.sessionDir.getAbsolutePath().equals(path)
                && (act.countRecording() > 0 || (act.quadRec != null && act.quadRec.isRecording()))) {
            act.toast("正在录制该会话，请先 ■ 停止全部");
            return;
        }
        if (playSessionDir != null && playSessionDir.getAbsolutePath().equals(path)
                && player != null) {
            act.toast("正在播放该会话，请先 ‹ 返回列表");
            return;
        }
        new android.app.AlertDialog.Builder(act)
                .setTitle("删除会话")
                .setMessage("删除 " + sd.getName() + "（约 " + mb + " MB）？\n不可恢复。")
                .setPositiveButton("删除", (dlg, w) -> act.executor.execute(() -> {
                    try {
                        boolean viaEngine = deleteViaEngine(act, path);
                        if (!viaEngine) {
                            LocalAdbManager.runShellOnce("rm -rf '" + path + "'",
                                    act::log);
                        }
                        act.ui.post(() -> {
                            act.log("已删除会话 " + sd.getName()
                                    + (viaEngine ? "（引擎）" : "（adb）"));
                            refreshPlayList(act);
                        });
                    } catch (Throwable t) {
                        act.ui.post(() -> act.toast("删除失败: " + t.getMessage()));
                    }
                }))
                .setNegativeButton("取消", null)
                .show();
    }

    /** 回放-b 7：清空全部会话（root 逐个 rm -rf；跳过录制中/播放中的目录） */
    static void wipeAllSessions(MainActivity act) {
        if (playRows.isEmpty()) {
            act.toast("列表为空");
            return;
        }
        String cur = act.sessionDir != null ? act.sessionDir.getAbsolutePath() : "";
        boolean recording = act.countRecording() > 0
                || (act.quadRec != null && act.quadRec.isRecording());
        long totalMb = 0;
        int n = 0;
        StringBuilder names = new StringBuilder();
        for (Object[] row : playRows) {
            java.io.File sd = (java.io.File) row[0];
            if (recording && sd.getAbsolutePath().equals(cur)) {
                continue; // 保护录制中会话
            }
            if (playSessionDir != null && sd.getAbsolutePath().equals(playSessionDir.getAbsolutePath())
                    && player != null) {
                continue; // 保护播放中会话
            }
            totalMb += (Long) row[3];
            n++;
            if (names.length() < 120) {
                names.append(sd.getName()).append(" ");
            }
        }
        if (n == 0) {
            act.toast("没有可删除的会话（录制/播放中的已保护）");
            return;
        }
        new android.app.AlertDialog.Builder(act)
                .setTitle(playTab == 2 ? "清空行车会话"
                        : playTab == 1 ? "清空哨兵会话" : "清空全部会话")
                .setMessage("将删除 " + n + " 个会话（约 " + totalMb + " MB）？\n不可恢复。\n"
                        + names + (recording ? "\n（录制中的会话已保护）" : ""))
                .setPositiveButton("全部删除", (dlg, w) -> act.executor.execute(() -> {
                    int ok = 0;
                    for (Object[] row : playRows) {
                        java.io.File sd = (java.io.File) row[0];
                        String p = sd.getAbsolutePath();
                        if (recording && p.equals(cur)) {
                            continue;
                        }
                        if (playSessionDir != null
                                && p.equals(playSessionDir.getAbsolutePath()) && player != null) {
                            continue;
                        }
                        try {
                            if (deleteViaEngine(act, p)) {
                                ok++;
                            } else {
                                LocalAdbManager.runShellOnce("rm -rf '" + p + "'",
                                        act::log);
                                ok++; // adb 通道尽力而为，与原逻辑一致
                            }
                        } catch (Throwable ignore) {
                        }
                    }
                    final int fOk = ok;
                    act.ui.post(() -> {
                        act.log("已清空 " + fOk + " 个会话");
                        refreshPlayList(act);
                    });
                }))
                .setNegativeButton("取消", null)
                .show();
    }

    /** 打开会话：切播放态 + 列数据源按钮 + 解析事件 + 起播 */
    static void openPlayback(MainActivity act, java.io.File sd, java.io.File[] vids) {
        playSessionDir = sd;
        playEvents.clear();
        playEvents.addAll(parseEvents(act, sd));
        playListArea.setVisibility(View.GONE);
        playViewArea.setVisibility(View.VISIBLE);
        btnPlayToggle.setText("❚❚");
        // 数据源切换按钮（quad 优先已排前）
        llPlaySources.removeAllViews();
        for (java.io.File f : vids) {
            android.widget.Button b = new android.widget.Button(act);
            b.setText(f.getName().replace(".mp4", ""));
            b.setTextSize(11);
            android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.leftMargin = 4;
            b.setLayoutParams(lp);
            b.setOnClickListener(v -> startPlayer(act, f));
            llPlaySources.addView(b);
        }
        startPlayer(act, vids[0]);
    }

    /** 起/换播放文件（surface 未就绪时暂存起播意图） */
    static void startPlayer(MainActivity act, java.io.File f) {
        try {
            releasePlayer();
            playFile = f;
            tvPlayTitle.setText(playSessionDir.getName() + " / " + f.getName()
                    + "（事件 " + playEvents.size() + " 起）");
            buildEventRows(act);
            player = new MediaPlayer();
            player.setDataSource(f.getAbsolutePath());
            player.setOnPreparedListener(mp -> {
                playPrepared = true;
                sbPlaySeek.setProgress(0);
                if (tvPlayVideo.isAvailable() && tvPlayVideo.getSurfaceTexture() != null) {
                    mp.setSurface(new android.view.Surface(tvPlayVideo.getSurfaceTexture()));
                    mp.start();
                    applySpeed(act); // 回放-b 2：换文件后保持所选倍速
                } else {
                    playPendingStart = true; // surface 就绪回调里补挂
                }
            });
            player.setOnCompletionListener(mp -> btnPlayToggle.setText("▶"));
            player.setOnErrorListener((mp, what, extra) -> {
                act.toast("播放失败（U 盘已移除?）");
                closePlayback(act);
                return true;
            });
            player.prepareAsync();
        } catch (Throwable t) {
            act.toast("打开文件失败: " + t.getMessage());
        }
    }

    /** 事件列表行：00:12 [front] 强度8，点击 seek */
    static void buildEventRows(MainActivity act) {
        llPlayEvents.removeAllViews();
        eventRowViews.clear();
        for (double[] e : playEvents) {
            android.widget.TextView tv = new android.widget.TextView(act);
            String lane = e[1] >= 0 && e[1] < 4 ? act.SENTRY_POS[(int) e[1]]
                    : (e[1] == 4 ? "振动" : "?");
            String desc = e[1] == 4
                    ? String.format(java.util.Locale.US, "峰值 %.2f", e[2])
                    : "强度 " + (int) e[2];
            tv.setText(fmtMs((int) e[0]) + "   " + lane + "   " + desc);
            tv.setTextSize(13);
            tv.setPadding(12, 14, 12, 14);
            tv.setTextColor(0xFFFFC107);
            tv.setOnClickListener(v -> {
                if (player != null && playPrepared) {
                    player.seekTo((int) e[0]);
                    if (!player.isPlaying()) {
                        player.start();
                        btnPlayToggle.setText("❚❚");
                    }
                }
            });
            llPlayEvents.addView(tv);
            eventRowViews.add(tv); // 回放-b 3：行视图引用（高亮用）
        }
        if (playEvents.isEmpty()) {
            android.widget.TextView tv = new android.widget.TextView(act);
            tv.setText("（本会话无事件）");
            tv.setTextSize(12);
            tv.setPadding(12, 10, 12, 10);
            llPlayEvents.addView(tv);
        }
    }

    static void togglePlay(MainActivity act) {
        if (player == null || !playPrepared) {
            return;
        }
        try {
            if (player.isPlaying()) {
                player.pause();
                btnPlayToggle.setText("▶");
            } else {
                player.start();
                btnPlayToggle.setText("❚❚");
            }
        } catch (Throwable ignore) {
        }
    }

    static void releasePlayer() {
        playPrepared = false;
        playPendingStart = false;
        if (player != null) {
            try {
                player.stop();
            } catch (Throwable ignore) {
            }
            try {
                player.release();
            } catch (Throwable ignore) {
            }
            player = null;
        }
    }

    /** 关播放回列表（MediaPlayer 释放） */
    static void closePlayback(MainActivity act) {
        releasePlayer();
        playViewArea.setVisibility(View.GONE);
        playListArea.setVisibility(View.VISIBLE);
        refreshPlayList(act); // 回列表顺手刷新（录制中的会话可能新增事件）
    }
}
