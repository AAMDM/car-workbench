package com.example.vehiclespeed;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * v2.90 引擎播放/播报落地（自 MainActivity 机械迁出，逻辑零改动）。
 * doPlay：App 进程代播（引擎播放动作 sink）；doTts：思必驰 AISpeechServices 播报。
 */
public final class AppMedia {

    private AppMedia() {
    }

// v1.40 播放线程池：单线程串行，prepare 同步执行（阻塞的是本线程，引擎在等）
    static ExecutorService EX_PLAY = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "app-play");
        t.setDaemon(true);
        return t;
    });
    // 当前播放中的 MediaPlayer（防重叠：新请求先停旧的）
    static android.media.MediaPlayer curPlayer;

    /** App 进程内播放音频文件（引擎播放动作的真正实现）。返回 true=已开始播放 */
    static boolean play(android.content.Context ctx, String path, int usage) { // v3.10：Context 化（AppCore 调用，Activity 死也可播）
        if (path == null || path.trim().isEmpty()) {
            AppCore.ui.post(() -> AppCore.log("✗ 播放失败: 路径为空"));
            return false;
        }
        final String p = path.trim();
        final int u = usage == android.media.AudioAttributes.USAGE_NOTIFICATION
                ? android.media.AudioAttributes.USAGE_NOTIFICATION
                : android.media.AudioAttributes.USAGE_MEDIA;
        // EX_PLAY.submit().get() 保证 binder 线程拿到的是「prepare+start 完成后」的结果
        try {
            Boolean ok = EX_PLAY.submit(() -> {
                java.io.File f = new java.io.File(p);
                if (!f.exists() || !f.isFile()) {
                    AppCore.ui.post(() -> AppCore.log("✗ 播放失败: 文件不存在 " + p));
                    return false;
                }
                stopCurPlayer();
                android.media.MediaPlayer mp = new android.media.MediaPlayer();
                try {
                    mp.setAudioAttributes(new android.media.AudioAttributes.Builder()
                            .setUsage(u)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build());
                    mp.setDataSource(p);
                    mp.setOnCompletionListener(m -> m.release());
                    mp.setOnErrorListener((m, what, extra) -> {
                        try { m.release(); } catch (Throwable ignored) { }
                        AppCore.ui.post(() -> AppCore.log("✗ 播放错误 what=" + what + " extra=" + extra));
                        return true;
                    });
                    mp.prepare();
                    mp.start();
                    curPlayer = mp;
                    AppCore.ui.post(() -> AppCore.log("▶ 播放 " + p.substring(Math.max(0, p.lastIndexOf('/') + 1))
                            + (u == 5 ? "（提示）" : "（媒体）")));
                    return true;
                } catch (Throwable t) {
                    try { mp.release(); } catch (Throwable ignored) { }
                    AppCore.ui.post(() -> AppCore.log("✗ 播放失败: " + t.getMessage()));
                    return false;
                }
            }).get();
            return ok != null && ok;
        } catch (Throwable t) {
            AppCore.ui.post(() -> AppCore.log("✗ 播放异常: " + t.getMessage()));
            return false;
        }
    }

    static void stopCurPlayer() {
        android.media.MediaPlayer old = curPlayer;
        curPlayer = null;
        if (old != null) {
            try { old.stop(); } catch (Throwable ignored) { }
            try { old.release(); } catch (Throwable ignored) { }
        }
    }


    // ---------------- v1.47 TTS 语音播报（车机语音服务：思必驰） ----------------

    /** 语音管理器是否已 init（init 幂等但去重省一次 PackageManager 查询） */
    static boolean ttsInited = false;

    /** 语音服务播报结果回调（binder 线程进来，只转 UI 日志，不阻塞）。
     *  Stub 来自本项目 aidl/com/hozonauto/aispeech 重新生成的标准类
     *  （原 jar 反编译产物嵌套关系丢失，构建时已剔除冲突类）。 */
    static com.hozonauto.aispeech.ITTSResultCallBack.Stub ttsCb; // 延迟初始化（v3.10：捕获 ctx）

    static com.hozonauto.aispeech.ITTSResultCallBack.Stub ttsCb(android.content.Context ctx) {
        if (ttsCb == null) {
            ttsCb = new com.hozonauto.aispeech.ITTSResultCallBack.Stub() {
                @Override
                public void onPlayBeginning(String id) {
                }

                @Override
                public void onPlayEnd(String id, int code) {
                    AppCore.ui.post(() -> AppCore.log("✓ TTS 播报完成"));
                }

                @Override
                public void onPlayError(String id, String reason) {
                    AppCore.ui.post(() -> AppCore.log("✗ TTS 播报失败: " + reason));
                }
            };
        }
        return ttsCb;
    }

    /**
     * 引擎 TTS 动作入口（binder 线程同步调用）。
     * AISpeechManager 是 SDK 单例：init(context) 一次；speakAndPriority 未绑定时
     * 自动先 bindService（绑定期间调用会排队，连接成功后重放），低频使用无竞态。
     * priority：0=P0 最高 ~ 3=P3（与车机 PrioritySpeakInfo.PRIORITY_V2_* 一致）。
     */
    static boolean tts(android.content.Context ctx, String text, int priority) { // v3.10：Context 化
        if (text == null || text.trim().isEmpty()) {
            AppCore.ui.post(() -> AppCore.log("✗ TTS 失败: 文本为空"));
            return false;
        }
        final String t = text.trim();
        final int prio = Math.max(0, Math.min(3, priority));
        try {
            com.hozon.aispeech.AISpeechManager m =
                    com.hozon.aispeech.AISpeechManager.getInstance();
            if (!ttsInited) {
                m.init(ctx);
                ttsInited = true;
            }
            m.speakAndPriority(t, prio, ttsCb(ctx));
            AppCore.ui.post(() -> AppCore.log("🔊 TTS(P" + prio + ") -> " + t));
            return true;
        } catch (Throwable th) {
            AppCore.ui.post(() -> AppCore.log("✗ TTS 异常: " + th.getMessage()
                    + "（确认车机语音服务 com.aispeech.lyra.adapter 可用）"));
            return false;
        }
    }
}
