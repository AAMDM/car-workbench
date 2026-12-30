package com.example.vehiclespeed;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.net.Uri;
import android.os.Looper;
import android.os.RemoteException;
import android.widget.ImageView;

import java.io.File;
import android.media.MediaPlayer;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import android.util.Log;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import com.example.vehiclespeed.adb.LocalAdbManager;
import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuProvider;

// 极简 Demo UI：获取/设置驾驶模式 + 读取原始属性 + 订阅 + 日志区。
//
// 通信路径（v1.22 起，订阅已收进 UserService）：
//   1) UserService 通道（主通道，真车已验证）：Shizuku bindUserService -> server 用
//      app_process + ServiceStarter 拉起常驻 root 进程（RootVehicleService extends
//      BridgeBinder）-> binder 直调，毫秒级延迟，适合自动化高频读写；
//      订阅也走此通道：App 注册 IVehicleEventCallback 回调 binder，
//      HAL 事件在 root 进程内到达后经 binder 反向 transact 通知 App（无轮询）；
//   2) root 命令通道（保留但屏蔽自动触发）：newProcess + HalCli，
//      仅手动「诊断」可在紧急时启用 CLI 通道兜底（旧订阅 daemon HalDaemon 已退役删除）；
//   3) 都不可用（模拟器 / 未安装 Shizuku / 未授权）-> 本地 VehicleSpeedService（Mock）。
// 注：旧版 RootVehicleService extends android.app.Service 不满足 server 端 (IBinder)
//     强转，导致 ":vehicle_root 进程始终未出现"；v1.19 已按官方形态修复。
public class MainActivity extends Activity {

    private static final int REQUEST_SHIZUKU_PERMISSION = 1;
    private static final long SHIZUKU_TIMEOUT_MS = 3000;

    /**
     * v1.48：true = 内置 ADB 自提权通道（App 内直连本机 adbd -> AUTH 握手 ->
     * adb root 提权 -> app_process 拉起 EngineMain -> 127.0.0.1:15730 JSON 行协议直调）。
     * 首次使用需在车机屏允许一次调试授权（硬编码密钥，卸载重装免授权）。
     * Shizuku 全链路代码【保留未删】，置 false 即整体恢复原通道。
     *
     * v1.49：握手支持 STLS/TLS 升级（Android 11+ adbd secure 模式，哪吒 S 出厂状态），
     * 端口候选加入 service.adb.tls.port——与 carhelper「安装即用」同一条通道，
     * 无需任何电脑 adb 预开启步骤。
     */
    static final boolean USE_LOCAL_ADB = true;

    /**
     * UI 缩放（v1.36）：车机屏 density 偏小导致字体/按钮整体偏小，
     * 在 Activity 级放大 density —— sp 与 dp 一起等比放大，布局零改动。
     * 实车体验还不够大就调大（如 1.7），太大就调小（如 1.3）。
     */
    private static final float UI_SCALE = 1.5f;

    @Override
    protected void attachBaseContext(android.content.Context base) {
        // v2.83：先强制主题 uiMode（浅/深），再应用 UI 缩放（密度）
        super.attachBaseContext(applyUiScale(applyThemeMode(base)));
    }

    /** v2.83：主题强制（0跟随系统 1浅色 2深色）——createConfigurationContext
     *  是 API 17+ 正式 API，不依赖 ROM 是否回调 applyOverrideConfiguration */
    private android.content.Context applyThemeMode(android.content.Context base) {
        try {
            int mode = base.getSharedPreferences("ui", Context.MODE_PRIVATE)
                    .getInt("theme_mode", 0);
            android.content.res.Configuration c =
                    new android.content.res.Configuration(base.getResources().getConfiguration());
            int mask = android.content.res.Configuration.UI_MODE_NIGHT_MASK;
            if (mode == 1) {
                c.uiMode = (c.uiMode & ~mask) | android.content.res.Configuration.UI_MODE_NIGHT_NO;
            } else if (mode == 2) {
                c.uiMode = (c.uiMode & ~mask) | android.content.res.Configuration.UI_MODE_NIGHT_YES;
            }
            return base.createConfigurationContext(c);
        } catch (Throwable t) {
            return base; // 失败回退：跟随系统
        }
    }

    private android.content.Context applyUiScale(android.content.Context base) {
        try {
            android.content.res.Configuration c =
                    new android.content.res.Configuration(base.getResources().getConfiguration());
            c.densityDpi = Math.max(120, (int) (c.densityDpi * UI_SCALE));
            return base.createConfigurationContext(c);
        } catch (Throwable t) {
            return base; // 缩放失败回退原始尺寸
        }
    }

    volatile IVehicleBridge bridge; // v2.88 包内可见（SentryPage P8 读写）
    volatile boolean bound = false;
    volatile boolean usingShizuku = false;
    volatile CliBridge cliBridge = null;
    // v1.48 内置 ADB 连接进行中标记（防重入）
    private static volatile boolean localAdbBusy = false; // v3.43：静态化（看门狗经 adbConnecting() 查询避让）

    /** v3.43：看门狗避让查询——全新连接路径进行中时看门狗本轮跳过 */
    static boolean adbConnecting() {
        return localAdbBusy;
    }
    // Shizuku 链路推进状态：用于避免过早回退到 Mock
    private boolean binderReady = false;
    private boolean shizukuBindRequested = false;
    private int fallbackWait = 0;

    // 订阅：UserService 直调通道 + IVehicleEventCallback 反向回调（v1.22 起，
    // 取代旧的 HalDaemon 独立 root 进程 + stdout 文本管道；v1.23 起属性可选）
    private volatile boolean subscribed = false;
    private int evCount = 0;
    private Button btnSub;
    private Spinner spProp;

    // 自动化引擎（v1.26 P1）：按钮文案跟随服务端真实状态
    Button btnEngine;

    // v1.57 ADB 属性实验：验证 app 域能否直接 setprop 拉起无线 ADB
    android.widget.EditText etPropName; // v2.91 包内可见（PropLabPage 用）
    android.widget.EditText etPropValue; // v2.91 包内可见

    // UI-2：页面框架（固定顶栏 + 左侧导航 + 四页切换）
    private TextView navPanel, navWorkflow, navTools, navSentry;
    private android.view.View pagePanel, pageWorkflow, pageTools, pageSentry;
    // v3.27 行车记录仪页
    TextView navDashcam;
    android.view.View pageDashcam;
    // v3.134 行车行程页
    private TextView navTrip;
    private android.view.View pageTrip;
    private TextView navEnergy; // v3.135 能量监测
    private android.view.View pageEnergy;
    private TextView navInsight; // C1/C2/C5 用车洞察
    private android.view.View pageInsight;
    private TextView navDataTools; // C3/C4/C6 数据与配置工具
    private android.view.View pageDataTools;
    private android.view.View pageApps; // v2.85 应用管理页
    private TextView navApps; // v2.85 应用管理导航条目
    private android.view.View pageAbout; // v3.50 关于/打赏/防伪页
    private TextView navAbout;

    // 哨兵-P2：四路并发预览（0=前 1=后 2=左 3=右；P3+ 录制）
    TextView tvSentryStatus, tvSentryMem;
    Button btnSentryPreview, btnSentryRecord; // P3：录制开关（全屏态）
    Button btnSentryArm; // P8：哨兵总开关（v2.88 包内可见，SentryPage 回写）
    Button btnMediaPause, btnMicMute; // P8b：媒体暂停/麦克风静音测试按钮
    boolean testMicMuted; // 测试按钮的麦克风状态
    android.view.View llSentryRow1, llSentryRow2, cellFront, cellRear, cellLeft, cellRight;
    android.view.TextureView tvCamFront, tvCamRear, tvCamLeft, tvCamRight;
    TextView lbCamFront, lbCamRear, lbCamLeft, lbCamRight;
    android.widget.EditText etCamF, etCamB, etCamL, etCamR; // v2.88 包内可见
    android.widget.Spinner spSentryDir; // v3.146：保存位置下拉（自动读取本机存储与U盘）
    Button btnCamNezhaL; // v3.146：摄像头ID一键预设 哪吒L
    android.widget.Spinner spSeg, spBit; // P5：分段时长 / 码率
    android.widget.Spinner spFormat, spQuadBit, spQuadRes, spQuadAspect, spSens, spVibSens; // P9a-3/P7b/P7.5b
    /** P6：当前会话目录（<Sentry根>/<时间戳>，四路共享 → 严格同目录切片） */
    java.io.File sessionDir; // v2.88 包内可见。v3.10 P5：权威在 AppCore.sessionDir（镜像，写入点双写）

    /** P6 统一分段时钟。v3.10 P5：真身迁 AppCore（进程级单实例），此处为别名 */
    final Runnable sessionSegTask = AppCore.sessionSegTask;

    void scheduleNextSegment() { // v2.91 包内可见（SentryCore 用）。v3.10 P5：迁 AppCore
        AppCore.scheduleNextSegment();
    }
    final SentryPreview[] sentryPrev = AppCore.sentryPrev; // v2.91 包内可见。v3.10 P5：进程级状态
    /** P6.5 解耦：纯后台录制引擎，与预览实例互斥（同一路相机同一时刻只被一个引擎持有） */
    final SentryRecorder[] sentryRec = AppCore.sentryRec; // v2.91 包内可见。v3.10 P5：进程级状态
    // ---------------- 回放页（P9.5a） ----------------

    /** v1.87：仅用户主动全停时置位——onRecordStopped 据此决定是否 tidy 会话目录。
     *  切片轮换期间绝不 tidy：新目录还没写文件，会被当空目录误删（ENOENT 事故）。 */
    final String[] sentryErrMsg = AppCore.sentryErrMsg; // v2.91 包内可见。v3.10 P5：进程级状态
    int sentryFullCell = -1;    // 全屏格（-1=无）
    static final String[] SENTRY_POS = {"前", "后", "左", "右"}; // v2.88 包内可见
    /** P3：文件名标签（英文，规避部分 U 盘 vfat 对中文文件名的兼容问题） */
    static final String[] SENTRY_TAG = {"front", "rear", "left", "right"}; // v2.88 包内可见
    QuadRecorder quadRec; // v2.88 包内可见。v3.10 P5：权威在 AppCore.quadRec（镜像，写入点双写）
    // v2.88 回迁：导航/页面切换字段（QuadPage 绑定，宿主持有）
    TextView navQuad;
    android.view.View pageQuad;
    // v2.90 回迁：导航/页面切换字段（Vib/Term/Share 绑定，宿主持有）
    TextView navVib, navTerm, navShare;
    android.view.View pageVib, pageTerm, pageShare;
    TextView navBlind;
    android.view.View pageBlind;
    // v2.88 回迁：导航/页面切换字段（PlayPage 绑定，宿主持有）
    TextView navPlayback;
    android.view.View pagePlayback;
    TextView tvEnergy;      // 设备信息卡：能量状态（点击重读）
    TextView tvKeyBatt;     // v3.31 设备信息卡：蓝牙钥匙电量（右上角小字）
    TextView tvSvc;         // 服务状态卡：链路 + 双域
    TextView tvSvcEngine;   // 服务状态卡：引擎行
    // v1.37 快捷任务卡：手动触发+钉选的工作流，一键执行（点击弹确认）
    android.widget.LinearLayout llQuick;
    TextView tvQuickHint;
    android.widget.LinearLayout llOps; // v3.29 车控操作卡（QuickOps.bindPanel 生成按钮）
    // 回前台刷新策略：首次 onResume 跳过（连接探测已覆盖），仅真正从后台回来时确认一次
    private boolean resumedOnce = false;
    private boolean wentBackground = false;

    // App 端回调 binder：HAL 事件从 root 进程 transact 过来（binder 线程），post 回主线程
    volatile IVehicleEventCallback eventCb; // v3.10 P2：真身迁 AppCore.eventCb（onCreate 同步别名），页面仍走 act.eventCb

    private TextView tvDisplay;
    TextView tvLog;
    TextView tvVer;
    ScrollView svLog;
    EditText etSet; // v2.91 包内可见（PropPage 用）

    final ExecutorService executor = AppCore.exe; // v2.88 包内可见。v3.10 P1：进程级池（AppCore 持有，Activity 死不 shutdown）

    final Handler ui = AppCore.ui; // v2.88 包内可见。v3.10 P1：进程级主线程 Handler

    // 本地兜底连接
    private final ServiceConnection localConn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            bridge = IVehicleBridge.Stub.asInterface(binder);
            bound = true;
            usingShizuku = false;
            log("已连接本地 VehicleSpeedService（" + halMode() + "）");
            if (tvSvc != null) {
                tvSvc.setText("Shizuku: 未连接（本地 Mock 兜底）"
                        + "\n车控域: " + halMode());
            }
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            bound = false;
            bridge = null;
            log("本地服务断开");
        }
    };

    // Shizuku UserService 连接：root 常驻进程 + binder 直调（低延迟，适合自动化高频调用）
    private final ServiceConnection shizukuConn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            bridge = IVehicleBridge.Stub.asInterface(binder);
            bound = true;
            usingShizuku = true;
            log("✓ UserService 已连接（root 进程 binder 直调，uid=" + Shizuku.getUid() + "）");
            probeEnvironment();
            ensureAppCallback();
            loadQuickCards(); // v1.41：连接就绪立即刷新快捷卡（修复首启不显示——
                              // onCreate 的 showPage("panel") 跑在连接之前，当时 bridge 为空）
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            log("UserService 断开");
            bound = false;
            bridge = null;
            usingShizuku = false;
            // v1.41：断连即清卡片为引导态（loadQuickCards 在 bridge=null 时直接 return，
            // 清不了旧按钮——旧按钮点了只会报「服务未连接」）
            runOnUiThread(() -> {
                if (llQuick != null) {
                    llQuick.removeAllViews();
                }
                if (tvQuickHint != null) {
                    tvQuickHint.setVisibility(View.VISIBLE);
                    tvQuickHint.setText("服务未连接——连接后自动显示已钉选的任务");
                }
            });
        }
    };

    /** 连接后立刻探测运行环境：在服务端进程内判断 HAL 是否真实可用 */
    /**
     * v1.40：连上 UserService 后立即空订阅（props=[]，只注册回调不订阅属性）。
     * 手动触发规则不订阅属性、用户也可能没手动点过订阅——但没有这条回调通道，
     * 引擎的播放动作就无处转发（requestAppPlaySink 报「回调未就绪」）。
     */
    void ensureAppCallback() {
        final IVehicleBridge b = bridge;
        if (b == null) return;
        executor.execute(() -> {
            try {
                String r = b.subscribe("[]", eventCb);
                if (r == null || !r.contains("\"ok\":true")) {
                    ui.post(() -> log("⚠ 播放回调通道注册失败: " + r));
                    return;
                }
                // v3.23：通道就绪 → 重放合并订阅（引擎重启场景）+ 恢复盲区开关状态
                ui.post(() -> {
                    AppCore.reapplySubs();
                    BlindPage.autoResume(this);
                });
            } catch (Throwable t) {
                ui.post(() -> log("⚠ 播放回调通道注册异常: " + t.getMessage()));
            }
        });
    }

    /** P3b：当前是否深色模式（车机系统切换深浅色时资源自动换肤，仅 Java 直绘色需按此分流） */
    boolean isNightMode() { // v2.93 包内可见（Diag 用）
        int mask = getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
        return mask == android.content.res.Configuration.UI_MODE_NIGHT_YES;
    }

    /** 从一行 JSON 里取 "key":"value" 的字符串部分 */
    static String jsonStr(String json, String key) { // v2.93 包内可见
        String needle = "\"" + key + "\":\"";
        int i = json.indexOf(needle);
        if (i < 0) return null;
        int s = i + needle.length();
        int e = json.indexOf('"', s);
        return (e < 0) ? null : json.substring(s, e);
    }

    // ---- P10a：常驻保活（v2.67） ----
    // v2.73 导航折叠：长名/短名映射（顺序与布局一致）
    private static final String[][] NAV_TEXT = {
            {"面板", "面板"}, {"工作流", "工作"}, {"工具", "工具"}, {"哨兵", "哨兵"},
            {"行车记录", "记录"}, // v3.27
            {"四向", "四向"}, {"回放", "回放"}, {"振动", "振动"},
            {"终端", "终端"}, {"互传", "互传"}, {"盲区", "盲区"},
            {"应用", "应用"}, {"关于", "关于"}}; // v3.50 关于
    private LinearLayout navCol;
    private TextView btnNavFold, navG1, navG2, navG3;
    private boolean navFolded;

    /** v2.73：初始化导航折叠（恢复上次状态；展开宽 120dp / 折叠 56dp） */
    private void initNavFold() {
        navCol = (LinearLayout) findViewById(R.id.navCol);
        btnNavFold = (TextView) findViewById(R.id.btnNavFold);
        navG1 = (TextView) findViewById(R.id.navG1);
        navG2 = (TextView) findViewById(R.id.navG2);
        navG3 = (TextView) findViewById(R.id.navG3);
        btnNavFold.setOnClickListener(v -> toggleNavFold());
        navFolded = getSharedPreferences("ui", MODE_PRIVATE).getBoolean("nav_folded", false);
        applyNavFold(false);
    }

    private void toggleNavFold() {
        navFolded = !navFolded;
        applyNavFold(true);
        getSharedPreferences("ui", MODE_PRIVATE)
                .edit().putBoolean("nav_folded", navFolded).apply();
    }

    private void applyNavFold(boolean animate) {
        TextView[] items = {navPanel, navWorkflow, navTools, navSentry, navDashcam, navQuad,
                navPlayback, navVib, navTerm, navShare, navBlind, navApps, navAbout};
        TextView[] groups = {navG1, navG2, navG3};
        for (int i = 0; i < items.length; i++) {
            items[i].setText(NAV_TEXT[i][navFolded ? 1 : 0]);
            items[i].setGravity(navFolded
                    ? android.view.Gravity.CENTER : android.view.Gravity.START
                    | android.view.Gravity.CENTER_VERTICAL);
        }
        for (TextView g : groups) {
            g.setVisibility(navFolded ? View.GONE : View.VISIBLE);
        }
        btnNavFold.setText(navFolded ? "▶" : "◀ 收起");
        int target = (int) (getResources().getDisplayMetrics().density
                * (navFolded ? 56 : 120));
        android.view.ViewGroup.LayoutParams lp = navCol.getLayoutParams();
        if (!animate) {
            lp.width = target;
            navCol.setLayoutParams(lp);
            return;
        }
        android.animation.ValueAnimator va = android.animation.ValueAnimator
                .ofInt(navCol.getWidth(), target).setDuration(180);
        va.addUpdateListener(anim -> {
            lp.width = (int) anim.getAnimatedValue();
            navCol.setLayoutParams(lp);
        });
        va.start();
    }

    /** 退出 App：结束本进程（daemon=true 下 root 引擎进程不随之退出，自动化继续运行） */
    /**
     * 退出：先让用户选择退出语义（v1.28）——
     *   仅退出 App：root 引擎进程继续常驻，自动化继续运行（默认语义）；
     *   退出并销毁：调 destroy() 让 root 进程 System.exit 干净退场（server 自动清记录，
     *   下次打开 App 会重新拉起并从磁盘恢复规则）。
     */
    private void exitApp() {
        if (!bound || bridge == null) {
            doExit();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("退出")
                .setItems(new CharSequence[]{
                                "退出 App（自动化继续运行）",
                                "退出并销毁引擎进程（自动化停止）",
                        },
                        (d, w) -> {
                            if (w == 1) {
                                destroyEngineAndExit();
                            } else {
                                doExit();
                            }
                        })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 调 destroy()（AIDL 16777114）-> root 进程 System.exit，随后正常退出 App */
    private void destroyEngineAndExit() {
        log("⏻ 正在销毁引擎进程…");
        executor.execute(() -> {
            try {
                bridge.destroy();
            } catch (Throwable ignored) {
            }
            ui.post(this::doExit);
        });
    }

    private void doExit() {
        log("退出：结束 App 进程");
        SentryService.stop(this); // P10a：主动退出时常驻服务真停（通知同步消失）
        stopSubscribe();
        // v3.10 P1：池已进程级（AppCore.exe），System.exit 随进程一起走
        finishAffinity();
        ui.postDelayed(() -> System.exit(0), 200);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        AppCore.init(this); // v3.10 P1：App 级内核就位（线程池/Handler/连接与 Activity 生死解耦）
        AppCore.setActivity(this); // v3.12 P3：UI 宿主登记（liveActivity 守门用）
        setContentView(R.layout.activity_main);

        // v1.40：播放动作在 App 进程读 /storage/emulated/0 的音频文件，需要存储权限
        if (checkSelfPermission("android.permission.READ_EXTERNAL_STORAGE")
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.READ_EXTERNAL_STORAGE"}, 1001);
        }

        tvDisplay = findViewById(R.id.tvDisplay);
        tvLog = findViewById(R.id.tvLog);
        tvVer = findViewById(R.id.tvVer);
        svLog = findViewById(R.id.svLog);

        // v3.10 P1：日志出口注册到 AppCore（Activity 死则出口静默，重开自动重注册）
        AppCore.setLogSink(msg -> {
            tvLog.append(coloredLine(msg, isNightMode()));
            logLineCount++;
            if (logLineCount > 400) { // v2.45：上限 400 行，超出裁掉头 100 行（裁剪时丢颜色，低频无碍）
                String t = tvLog.getText().toString();
                int cut = 0, found = 0;
                while (found < 100 && cut < t.length()) {
                    int idx = t.indexOf('\n', cut);
                    if (idx < 0) {
                        break;
                    }
                    cut = idx + 1;
                    found++;
                }
                if (cut > 0) {
                    tvLog.setText(t.substring(cut));
                    logLineCount -= found;
                }
            }
            svLog.post(() -> svLog.fullScroll(View.FOCUS_DOWN));
        });
        // v3.10 P2：引擎事件与连接态出口（订阅本体在 AppCore，Activity 只是视图）
        AppCore.setEventSink(this::handleEvent);
        AppCore.setUiStateSink(this::onEngineDeadUi);
        eventCb = AppCore.eventCb;   // 页面/悬浮球仍读 act.eventCb
        bridge = AppCore.bridge;     // 镜像同步：AppCore 为权威
        bound = AppCore.bound;
        sessionDir = AppCore.sessionDir; // v3.10 P5：录制状态镜像同步（重开 App 接管显示）
        quadRec = AppCore.quadRec;
        etSet = findViewById(R.id.etSet);
        spProp = findViewById(R.id.spProp);

        // UI-2 页面框架：导航/页面/卡片控件
        navPanel = findViewById(R.id.navPanel);
        navWorkflow = findViewById(R.id.navWorkflow);
        navTools = findViewById(R.id.navTools);
        navSentry = findViewById(R.id.navSentry);
        navDashcam = (TextView) findViewById(R.id.navDashcam); // v3.27
        pageDashcam = findViewById(R.id.pageDashcam); // v3.27
        navTrip = (TextView) findViewById(R.id.navTrip); // v3.134
        pageTrip = findViewById(R.id.pageTrip); // v3.134
        navEnergy = (TextView) findViewById(R.id.navEnergy); // v3.135
        pageEnergy = findViewById(R.id.pageEnergy); // v3.135
        navInsight = (TextView) findViewById(R.id.navInsight);
        pageInsight = findViewById(R.id.pageInsight);
        navDataTools = (TextView) findViewById(R.id.navDataTools);
        pageDataTools = findViewById(R.id.pageDataTools);
        navQuad = (TextView) findViewById(R.id.navQuad);
        pagePanel = findViewById(R.id.pagePanel);
        pageWorkflow = findViewById(R.id.pageWorkflow);
        pageApps = findViewById(R.id.pageApps); // v2.85 应用管理页
        navApps = (TextView) findViewById(R.id.navApps);
        pageAbout = findViewById(R.id.pageAbout); // v3.50 关于页
        navAbout = (TextView) findViewById(R.id.navAbout);
        pageTools = findViewById(R.id.pageTools);
        pageSentry = findViewById(R.id.pageSentry);
        pageQuad = findViewById(R.id.pageQuad);
        // v3.146：小屏（手机）页面区按 720dp 虚拟宽度渲染 → 左右滑动可看全；大屏（车机）按视口铺满
        android.view.View pageHs = findViewById(R.id.pageHScroll);
        android.view.View pageHostV = findViewById(R.id.pageHost);
        if (pageHs != null && pageHostV != null) {
            final int minPageW = Math.round(720f * getResources().getDisplayMetrics().density);
            pageHs.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                int target = Math.max(r - l, minPageW);
                android.view.ViewGroup.LayoutParams lp = pageHostV.getLayoutParams();
                if (lp.width != target) {
                    lp.width = target;
                    pageHostV.setLayoutParams(lp);
                }
            });
        }
        tvEnergy = findViewById(R.id.tvEnergy);
        tvKeyBatt = findViewById(R.id.tvKeyBatt);
        tvSvc = findViewById(R.id.tvSvc);
        tvSvcEngine = findViewById(R.id.tvSvcEngine);
        llQuick = findViewById(R.id.llQuick);
        tvQuickHint = findViewById(R.id.tvQuickHint);
        llOps = findViewById(R.id.llOps);
        QuickOps.bindPanel(this); // v3.29：车控操作（点击执行/长按加入悬浮球）

        // 属性选择器：全部条目（多区域属性已展开）
        PropCatalog.Entry[] entries = PropCatalog.all();
        String[] names = new String[entries.length];
        for (int i = 0; i < entries.length; i++) {
            // 音频域条目无 propId（0x0 无意义），标识为 DSP 方法直调
            names[i] = entries[i].label + (entries[i].isAudio()
                    ? "  [DSP]" : "  [" + entries[i].hex() + "]");
        }
        spProp.setAdapter(new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_dropdown_item, names));

        ((Button) findViewById(R.id.btnGet)).setOnClickListener(v -> PropPage.doRead(this));
        ((Button) findViewById(R.id.btnSet)).setOnClickListener(v -> PropPage.doWrite(this));
        ((Button) findViewById(R.id.btnRaw)).setOnClickListener(v -> PropPage.doRaw(this));
        btnEngine = (Button) findViewById(R.id.btnEngine);
        btnEngine.setOnClickListener(v -> toggleEngine());
        // P6：长按查看引擎状态详情（含引擎侧最近 8 条记录回显）
        btnEngine.setOnLongClickListener(v -> {
            showEngineStatus();
            return true;
        });
        ((Button) findViewById(R.id.btnDiag)).setOnClickListener(v -> runDiagnostics("手动"));
        // v1.57 ADB 属性实验
        etPropName = (android.widget.EditText) findViewById(R.id.etPropName);
        etPropValue = (android.widget.EditText) findViewById(R.id.etPropValue);
        ((Button) findViewById(R.id.btnPropGet)).setOnClickListener(v -> PropLabPage.runPropGet(this));
        ((Button) findViewById(R.id.btnPropSet)).setOnClickListener(v -> PropLabPage.runPropSetExperiment(this));
        // v3.59 AVAS 循环间隔设置（工具页，改完即时保存；配合面板「限速」按钮）
        final android.widget.EditText etAvasInt =
                (android.widget.EditText) findViewById(R.id.etAvasInterval);
        etAvasInt.setText(QuickOps.intervalSecText(this));
        etAvasInt.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c2) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c2) {
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
                try { // v3.61：整数秒——0=单次写入，1~60=循环间隔；其余（小数/越界/非法）不保存
                    long sec = Long.parseLong(s.toString().trim());
                    if (sec == 0 || (sec >= 1 && sec <= 60)) {
                        QuickOps.setIntervalMs(getApplicationContext(), (int) sec * 1000);
                    }
                } catch (Throwable ignored) { // 空值/非法输入不保存，等合法再写
                }
            }
        });
        ((Button) findViewById(R.id.btnClear)).setOnClickListener(v -> tvLog.setText(""));
        ((Button) findViewById(R.id.btnCopy)).setOnClickListener(v -> copyLog());
        // 顶栏（UI-2）：退出保留双语义弹窗；重启 = 重启 App 进程（引擎不受影响）
        ((Button) findViewById(R.id.btnExit)).setOnClickListener(v -> exitApp());
        ((Button) findViewById(R.id.btnRestart)).setOnClickListener(v -> restartApp());
        btnSub = (Button) findViewById(R.id.btnSub);
        btnSub.setOnClickListener(v -> toggleSubscribe());

        // UI-2：左侧导航 + 页面切换
        navPanel.setOnClickListener(v -> showPage("panel"));
        navWorkflow.setOnClickListener(v -> showPage("workflow"));
        navTools.setOnClickListener(v -> showPage("tools"));
        navApps.setOnClickListener(v -> showPage("apps")); // v2.85 应用管理
        navAbout.setOnClickListener(v -> showPage("about")); // v3.50 关于/打赏/防伪
        ((Button) findViewById(R.id.btnAppsRefresh)).setOnClickListener(v -> AppsPage.load(this));
        navSentry.setOnClickListener(v -> showPage("sentry"));
        navDashcam.setOnClickListener(v -> showPage("dashcam")); // v3.27
        navTrip.setOnClickListener(v -> showPage("trip")); // v3.134
        navEnergy.setOnClickListener(v -> showPage("energy")); // v3.135
        navInsight.setOnClickListener(v -> showPage("insight"));
        navDataTools.setOnClickListener(v -> showPage("datatools"));
        SentryCore.initSentry(this); // 哨兵-P1（v2.91 迁出）
        navQuad.setOnClickListener(v -> showPage("quad"));
        QuadPage.initQuad(this); // P9a-1：四向 测试页（v2.88 迁出）
        PlayPage.initPlayback(this); // P9.5a：回放页（绑定控件必须在首个 showPage 之前）
        VibPage.initVibration(this); // P7.5a（v2.90 迁出）
        TermPage.initTerminal(this); // v2.53（v2.90 迁出）
        SharePage.initShare(this); // v2.54（v2.90 迁出）
        BlindPage.initBlind(this); // v2.59（v2.90 迁出）
        DashcamPage.init(this); // v3.27 行车记录仪页
        TripPage.init(this); // v3.134 行车行程记录页
        EnergyPage.init(this); // v3.135 能量监测页
        InsightsPage.init(this); // C1/C2/C5 用车洞察页
        LedgerToolsPage.init(this); // C3/C4/C6 数据与配置工具页
        initNavFold(); // v2.73：导航折叠
        AppearancePage.initBackground(this); // v2.74（v2.91 迁出）
        FloatBall.restore(this); // v2.96：悬浮球（应用管理页开关控制）
        SentryService.startResident(this); // P10a：常驻保活（通知文案随录制态切换）
        // 状态面板卡：能量状态点击重读（不主动刷新）
        tvEnergy.setOnClickListener(v -> readEnergy());
        // 状态面板快捷卡：引擎记录详情（长按 btnEngine 也可）
        ((Button) findViewById(R.id.btnEngineInfo)).setOnClickListener(v -> showEngineStatus());
        // 工作流页：页面化规则列表（原对话框列表迁移）
        RuleUi.bindPage(this, (ListView) findViewById(R.id.lvRules),
                (TextView) findViewById(R.id.tvWfSummary));
        ((Button) findViewById(R.id.btnNewRule)).setOnClickListener(v -> {
            if (ensure()) {
                RuleUi.openEditor(this, bridge);
            }
        });

        showPage("panel"); // 默认页：状态面板
        // 长按日志区 = 复制全部（兜底路径，配合 textIsSelectable 使用）
        tvLog.setOnLongClickListener(v -> {
            copyLog();
            return true;
        });
        logBuildVersion();

        if (USE_LOCAL_ADB) {
            // v1.49：内置 ADB 自提权通道 + STLS/TLS 支持（Shizuku 链路代码保留，见下方 else 分支）
            if (getIntent() != null && getIntent().getBooleanExtra("autostart", false)) {
                // v1.58 开机自启：车机刚启动系统未就绪，延迟 12s 再连，失败自动重试
                // （共 3 次机会）。连接失败时 LocalAdbManager 会自动点火 TLS adbd（自举）。
                log("开机自启：12s 后自动连接（等待系统就绪），失败将自动重试");
                for (int i = 1; i <= 3; i++) {
                    final int attempt = i;
                    ui.postDelayed(() -> {
                        if (!bound && !localAdbBusy) {
                            if (attempt > 1) {
                                log("开机自启：自动重试连接（第 " + attempt + " 次）");
                            }
                            ensureLocalAdb();
                        }
                    }, 12_000L * i);
                }
            } else {
                log("模式：内置 ADB 自提权（TLS/STLS 支持）——Shizuku 链路已屏蔽（代码保留）");
                ensureLocalAdb();
            }
        } else {
            initShizuku();
            startProbeLoop();
            // 兜底：Shizuku 链路没走通才回退本地服务
            ui.postDelayed(this::maybeFallback, SHIZUKU_TIMEOUT_MS);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        // v3.24：销毁原因留痕——finishing=用户主动退出；changingConfigurations=配置变更
        // 重建；两者皆 false = 系统后台修剪/清栈重建。log sink 尚未注销，能落盘
        log("Activity 销毁: finishing=" + isFinishing()
                + " changingConfigurations=" + isChangingConfigurations());
        if (!isFinishing() && isChangingConfigurations()) {
            // v3.46：主题/深浅色切换走 recreate——录制引擎在 AppCore 常驻层不动，
            // 此行即「切主题不断录」的回归留痕（若见此行后录制时长清零则为真 bug）
            log("主题/配置变更重建：录制引擎不停录，新实例镜像接管显示");
        }
        SharePage.stopServer(); // v2.54：互传服务随 App 退出停止
        // v3.10 P2：系统销毁（!isFinishing，后台修剪/不保留活动）不退订引擎——
        // 订阅与连接随 AppCore 常驻；仅用户主动退出（isFinishing）才完整退订
        if (isFinishing()) {
            stopSubscribe();
        }
        AppCore.setEventSink(null);   // v3.10：注销 UI 出口（状态与连接留在 AppCore）
        AppCore.setLogSink(null);
        AppCore.setUiStateSink(null);
        if (isFinishing()) {
            // v3.10 P5：仅用户主动退出才完整收摊。系统销毁（!isFinishing）时录制、
            // 统一分段时钟（AppCore.sessionSegTask）、心跳全部继续——状态在 AppCore，
            // 重开 App 由 onCreate 镜像同步自动接管显示
            if (SentryPage.busy()) { // P8b：退出时恢复整备+停录
                SentryPage.exit(this, "App 退出");
            }
            QuadPage.stopRecordingLoop(this); // P7a/P7.5b：心跳+振动检测释放
            // 哨兵 P6.5 解耦：录制引擎先同步收文件（MP4 写 moov 盒）再整体释放
            for (int i = 0; i < 4; i++) {
                SentryRecorder r = sentryRec[i];
                if (r != null) {
                    r.stopRecording();
                    r.close();
                    sentryRec[i] = null;
                }
            }
            ui.removeCallbacks(sessionSegTask);
            if (quadRec != null) { // P9a-2：四向 引擎收段+释放
                quadRec.stopRecording();
                quadRec = null;
                AppCore.quadRec = null;
            }
            SentryService.stop(this); // 录制已全停，撤保护伞（幂等）
        }
        PlayPage.releasePlayer(); // P9.5a：回放播放器（UI 绑定，随 Activity 释放）
        VibPage.stopSensor(); // P7.5a：振动测试释放
        QuadPage.stopDemo(this); // P9a-1：demo 也释放（关四路相机 + GL 线程）
        SentryCore.stopSentryPreview(this); // 哨兵-P1：预览释放（与录制引擎互斥，不影响录制）
        RuleUi.releasePage();
        if (isFinishing() && bound && !usingShizuku) { // v3.10 P5：系统销毁不解绑
            try {
                unbindService(localConn);
            } catch (IllegalArgumentException e) {
                // v1.96 修复：bound 标志与实际注册状态不同步（bind 失败/已解绑）时
                // onDestroy 抛 Service not registered → 退出闪退
                log("解绑服务跳过（未注册）");
            }
        }
        if (!USE_LOCAL_ADB) {
            // v1.42：退出时清干净 Shizuku 侧挂着的本 Activity 回调——
            // 否则进程存活期间重开 App，新连接可能撞上旧 Activity 的陈旧 ServiceConnection，
            // 表现为「服务状态一直连接中」。
            // 第三参 remove=false：只解除本 Activity 的连接映射，不从 server 注销服务——
            // daemon(true) 语义不受影响，root 引擎进程继续跑，自动化不中断。
            // v1.48：内置 ADB 模式下跳过（引擎 socket 随进程退出自动断开，引擎进程保留）。
            try {
                Shizuku.unbindUserService(buildUserServiceArgs(), shizukuConn, false);
            } catch (Throwable ignored) {
            }
            try {
                Shizuku.removeBinderReceivedListener(shizukuBinderListener);
            } catch (Throwable ignored) {
            }
        }
        // v3.10 P1：线程池已进程级常驻（AppCore.exe），此处不再 shutdown
    }

    /** v1.42：bind/unbind 共用的 UserService 描述。
     *  version 变更 -> server 强制重启 root 进程加载新代码（v1.40=18）；
     *  daemon(true) -> App 断开后 server 不回收 root 进程，自动化持续运行。 */
    private Shizuku.UserServiceArgs buildUserServiceArgs() {
        return new Shizuku.UserServiceArgs(new ComponentName(this, RootVehicleService.class))
                .processNameSuffix("vehicle_root")
                .version(23)
                .daemon(true);
    }

    // ---------------- Shizuku 初始化 ----------------

    // v1.42：listener 提为字段，onDestroy 时注销——旧 Activity 的匿名 listener
    // 挂在 Shizuku 里会在 binder 到达时对已销毁页面再次触发 bind（陈旧状态竞态）
    private final Shizuku.OnBinderReceivedListener shizukuBinderListener =
            new Shizuku.OnBinderReceivedListener() {
                @Override
                public void onBinderReceived() {
                    binderReady = true;
                    ensureShizukuPermission();
                }
            };

    private void initShizuku() {
        try {
            Shizuku.addBinderReceivedListenerSticky(shizukuBinderListener);
        } catch (Throwable t) {
            log("Shizuku 初始化失败: " + t.getMessage());
        }
    }

    // ---------------- 诊断探针 ----------------

    private static final String BINDER_KEY = "moe.shizuku.privileged.api.intent.extra.BINDER";
    private int probeTimes = 0;

    /**
     * 周期性探测 binder 是否到位，并给出可定位的诊断：
     *  - SecurityException -> provider 的 android:permission 挡住了调用方
     *  - 空包裹            -> provider 存活正常，但 Shizuku server 尚未把 binder 推给本 App
     *  - 含 binder         -> 已拿到，可交给 Shizuku 客户端链路
     */
    private void startProbeLoop() {
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (isFinishing() || usingShizuku) return;
                if (probeTimes++ >= 8) return;
                probeOnce();
                ui.postDelayed(this, 2500);
            }
        }, 1500);
    }

    private void probeOnce() {
        String result;
        try {
            Uri uri = Uri.parse("content://" + getPackageName() + ".shizuku");
            android.os.Bundle extras = new android.os.Bundle();
            android.os.Bundle reply = getContentResolver().call(uri, "getBinder", null, extras);
            if (reply == null) {
                result = "provider call 返回 null";
            } else {
                reply.setClassLoader(getClass().getClassLoader());
                boolean has = reply.containsKey(BINDER_KEY);
                result = has ? "provider 已持有 binder" : "provider 存活但空包裹";
            }
        } catch (SecurityException se) {
            result = "SecurityException: " + se.getMessage();
        } catch (Throwable t) {
            result = "探针异常 " + t;
        }
        if (!result.contains("已持有")) {
            log("探针#" + probeTimes + ": " + result);
        }
    }

    /**
     * 兜底判定：UserService 通道没在推进时才回退本地 Mock。
     * root 命令通道不再自动参与（代码保留，手动诊断可用）。
     */
    private void maybeFallback() {
        if (bound) return;
        if (binderReady && fallbackWait < 2) {
            // binder 已就绪：UserService 启动需要几秒，再等等
            fallbackWait++;
            ui.postDelayed(this::maybeFallback, 8000);
            return;
        }
        if (binderReady) {
            log("UserService 通道未就绪（已等 " + (SHIZUKU_TIMEOUT_MS / 1000 + fallbackWait * 8) + "s），回退本地 Mock");
        }
        bindLocal();
    }

    private void ensureShizukuPermission() {
        try {
            if (Shizuku.checkSelfPermission() == 0) {
                // 主通道：UserService binder 直调（常驻、低延迟）
                // root 命令通道已屏蔽自动触发（代码保留，可通过「诊断」按钮手动启用）
                bindShizukuUserService();
            } else {
                log("请求 Shizuku 授权…");
                Shizuku.addRequestPermissionResultListener((requestCode, grantResult) -> {
                    if (grantResult == 0) {
                        bindShizukuUserService();
                    } else {
                        log("Shizuku 授权被拒");
                    }
                });
                Shizuku.requestPermission(REQUEST_SHIZUKU_PERMISSION);
            }
        } catch (Throwable t) {
            log("权限检查异常: " + t.getMessage());
        }
    }

    private void bindShizukuUserService() {
        try {
            shizukuBindRequested = true;
            Shizuku.bindUserService(buildUserServiceArgs(), shizukuConn);
            log("已请求 bindUserService（uid=" + Shizuku.getUid() + " version=18 daemon=常驻）");
            watchUserService(buildUserServiceArgs());
        } catch (Throwable t) {
            log("bindUserService 失败: " + t);
        }
    }

    /** 用 peekUserService 把「已连接 / 未连接」区分开。
     *  v13 返回值语义（官方源码 UserServiceManager.addUserService）：已连接=versionCode（>=1），未连接=-1 */
    private void watchUserService(final Shizuku.UserServiceArgs args) {
        ui.postDelayed(new Runnable() {
            int tries = 0;

            @Override
            public void run() {
                if (isFinishing() || bound) return;
                tries++;
                int st;
                try {
                    st = Shizuku.peekUserService(args, shizukuConn);
                } catch (Throwable t) {
                    st = -2;
                }
                if (st >= 1) {
                    log("peek: UserService 已连接（version=" + st + "）");
                    // v1.42：服务在 server 侧已就绪但连接回调没到（daemon 复用时的
                    // 已知竞态）——重新 bind 一次，SDK 缓存命中会立即回调 onServiceConnected
                    if (!bound) {
                        try {
                            Shizuku.bindUserService(args, shizukuConn);
                        } catch (Throwable t) {
                            log("peek: 重新绑定失败 " + t.getMessage());
                        }
                    }
                } else if (st == -1) {
                    if (tries < 8) ui.postDelayed(this, 2500);
                    else {
                        log("peek: 20s 内未连接（server 可能未拉起进程）");
                        // v1.42：别让状态卡永远停在「连接中…」——给出可操作提示
                        runOnUiThread(() -> {
                            if (tvSvc != null && !bound) {
                                tvSvc.setText("Shizuku 服务连接超时——请确认 Shizuku 正在运行（"
                                        + "车机重启后需重新激活），然后重新打开本应用");
                            }
                        });
                    }
                } else {
                    log("peek: 查询异常(" + st + ")");
                }
            }
        }, 4000);
    }

    private void bindLocal() {
        if (bound && !usingShizuku) return;
        Intent intent = new Intent(this, VehicleSpeedService.class);
        bindService(intent, localConn, Context.BIND_AUTO_CREATE);
    }

    // ---------------- 按钮逻辑（作用于当前选中的属性条目） ----------------

    /** 当前选中的属性条目 */
    PropCatalog.Entry curEntry() { // v2.91 包内可见（PropPage 用）
        return PropCatalog.get(spProp == null ? 0 : spProp.getSelectedItemPosition());
    }

    /** 从 {"int32Values":[..]} / {"floatValues":[..]} 里取数组第一个元素（字符串） */
    static String firstArrayVal(String json, String key) {
        String needle = "\"" + key + "\":[";
        int i = json.indexOf(needle);
        if (i < 0) {
            return null;
        }
        int s = i + needle.length(), e = s;
        while (e < json.length() && (Character.isDigit(json.charAt(e))
                || json.charAt(e) == '.' || json.charAt(e) == '-')) {
            e++;
        }
        return (e == s) ? null : json.substring(s, e);
    }

    /** v2.52：root 命令双通道——引擎 shell 优先（root 进程直执行，免 adb），
     *  引擎不可用/旧引擎无此方法时回退 LocalAdbManager。仅后台线程调用。
     *  v2.85：改包内可见（AppsPage 复用同一条通道） */
    String execAdbOrEngine(String cmd) { // v3.10 P1：逻辑迁 AppCore（进程级通道）
        return AppCore.execAdbOrEngine(cmd);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 1002) { // 哨兵-P1：CAMERA
            if (grantResults != null && grantResults.length > 0
                    && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                SentryCore.startSentryPreview(this);
            } else {
                toast("未授予摄像头权限，无法预览");
            }
        }
        if (requestCode == 1003) { // P9a-1：四向 demo（v2.88 迁 QuadPage）
            QuadPage.onCamPermission(this, grantResults != null && grantResults.length > 0
                    && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED);
        }
    }

    /** UI-2 页面切换：四页 visibility + 侧栏选中高亮；进工作流页时拉一次数据 */
    void showPage(String which) { // v2.88 包内可见（PlayPage 导航回调）
        pagePanel.setVisibility("panel".equals(which) ? View.VISIBLE : View.GONE);
        pageWorkflow.setVisibility("workflow".equals(which) ? View.VISIBLE : View.GONE);
        pageTools.setVisibility("tools".equals(which) ? View.VISIBLE : View.GONE);
        // 哨兵页：预览开着时切走用 INVISIBLE（TextureView Surface 不销毁，预览不中断），
        // 未开预览时用 GONE
        pageSentry.setVisibility("sentry".equals(which) ? View.VISIBLE
                : (SentryCore.sentryAnyOn(this) ? View.INVISIBLE : View.GONE));
        pageDashcam.setVisibility("dashcam".equals(which) ? View.VISIBLE : View.GONE); // v3.27
        pageTrip.setVisibility("trip".equals(which) ? View.VISIBLE : View.GONE); // v3.134
        pageEnergy.setVisibility("energy".equals(which) ? View.VISIBLE : View.GONE); // v3.135
        pageInsight.setVisibility("insight".equals(which) ? View.VISIBLE : View.GONE);
        pageDataTools.setVisibility("datatools".equals(which) ? View.VISIBLE : View.GONE);
        // P9a-1：四向 测试页——demo 运行中切走用 INVISIBLE（输出 Surface 保活）
        pageQuad.setVisibility("quad".equals(which) ? View.VISIBLE
                : (QuadPage.demoRunning() ? View.INVISIBLE : View.GONE));
        // P9.5a：回放页（纯只读，GONE 即回收）
        pagePlayback.setVisibility("playback".equals(which) ? View.VISIBLE : View.GONE);
        pageVib.setVisibility("vibration".equals(which) ? View.VISIBLE : View.GONE);
        pageTerm.setVisibility("term".equals(which) ? View.VISIBLE : View.GONE);
        pageShare.setVisibility("share".equals(which) ? View.VISIBLE : View.GONE);
        pageBlind.setVisibility("blind".equals(which) ? View.VISIBLE : View.GONE);
        pageApps.setVisibility("apps".equals(which) ? View.VISIBLE : View.GONE); // v2.85
        pageAbout.setVisibility("about".equals(which) ? View.VISIBLE : View.GONE); // v3.50
        // P2：选中态交给 selector（state_selected 驱动主色竖条 + 底色 + 文字色）
        navPanel.setSelected("panel".equals(which));
        navWorkflow.setSelected("workflow".equals(which));
        navTools.setSelected("tools".equals(which));
        navSentry.setSelected("sentry".equals(which));
        navDashcam.setSelected("dashcam".equals(which)); // v3.27
        navTrip.setSelected("trip".equals(which)); // v3.134
        navEnergy.setSelected("energy".equals(which)); // v3.135
        navInsight.setSelected("insight".equals(which));
        navDataTools.setSelected("datatools".equals(which));
        navQuad.setSelected("quad".equals(which));
        navPlayback.setSelected("playback".equals(which));
        navVib.setSelected("vibration".equals(which));
        navTerm.setSelected("term".equals(which));
        navShare.setSelected("share".equals(which));
        navBlind.setSelected("blind".equals(which));
        navApps.setSelected("apps".equals(which)); // v2.85
        navAbout.setSelected("about".equals(which)); // v3.50
        if ("sentry".equals(which)) {
            SentryCore.refreshSentryDirSpinner(this); // v3.146：进页重读本机/U盘存储候选
        }
        if ("about".equals(which)) {
            AboutPage.render(this); // v3.50：进页重建内容（版本号/签名徽章实时取）
        }
        if ("apps".equals(which)) {
            AppsPage.load(this); // v2.85：进页刷新应用列表
        }
        if ("playback".equals(which)) {
            PlayPage.refreshPlayList(this); // 进页刷新（顺带吃掉录制中新增的事件）
        }
        if ("workflow".equals(which)) {
            if (ensure()) {
                log("打开工作流…");
                RuleUi.loadWorkflow(this, bridge);
            }
        }
        if ("panel".equals(which)) {
            loadQuickCards(); // v1.37：进状态面板时刷新快捷任务（不轮询）
            // v3.40：进面板自动读能量卡——Activity 重建后旧值随旧视图消失，
            // 复用引擎路径不再触发"连接成功"读取；此后仍保留点击重读
            readEnergy();
        }
        if ("sentry".equals(which) && spQuadRes != null) {
            // v3.40：档位双向联动——与记录页共用 quad_res 键，切页时同步为本页
            // Spinner 当前值（先比对再设，防 onItemSelected 回写循环）
            int pos = SentryPrefs.quadRes(this);
            if (spQuadRes.getSelectedItemPosition() != pos) {
                spQuadRes.setSelection(pos, false);
            }
        }
        if ("dashcam".equals(which)) {
            DashcamPage.refresh(this); // v3.27：进行车记录页刷新状态
        }
        TripPage.setVisible(this, "trip".equals(which)); // v3.134：行程页进/出页启停刷新与 ticker
        EnergyPage.setVisible(this, "energy".equals(which)); // v3.135：能量页进/出页启停刷新与 ticker
        InsightsPage.setVisible(this, "insight".equals(which));
        if ("datatools".equals(which)) {
            LedgerToolsPage.refresh();
        }
    }

    /**
     * v1.37 快捷任务卡：拉取规则 -> 重建「手动触发+钉选」按钮（进面板时刷一次，不轮询）。
     * 桥未就绪/引擎未挂载时保留引导文案，不报错。
     */
    void toast(String msg) { // v2.88 包内可见。v3.10 P1：走 AppCore 门面（Activity 死也可弹）
        AppCore.toast(msg);
    }

    /** UI-2 顶栏「重启」：重启 App 进程（重新走 Shizuku 连接链路），引擎 root 进程不受影响 */
    private void restartApp() {
        log("↻ 重启 App 进程（引擎不受影响）…");
        stopSubscribe();
        RuleUi.releasePage();
        // v2.70：旧实现 startActivity 后 300ms System.exit——新 Activity 在同进程，
        // 一起陪葬，表现为「点了就退出」。改为托付引擎（root 常驻，不受 App 生死影响）
        // 延时 am start：进程退出后由引擎拉起全新进程，前台显示。
        final IVehicleBridge b = bridge;
        if (b != null) {
            executor.execute(() -> {
                try {
                    // 子 shell 是引擎的子进程，App 退出后照常执行。
                    // v3.24：monkey LAUNCHER 式（v3.06 悬浮球同款）——`am start -n`
                    // 会创建野生任务污染 task 根，之后桌面点击触发清栈重建
                    b.shell("sh -c 'sleep 1; monkey -p "
                            + getPackageName()
                            + " -c android.intent.category.LAUNCHER 1' 2>&1");
                } catch (Throwable ignore) {
                }
            });
        }
        finishAffinity();
        ui.postDelayed(() -> System.exit(0), 300);
    }

    /** v3.24：singleTask 下重复启动走 onNewIntent（不再重建）——接管 autostart 参数 */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent); // 后续 getIntent() 读到最新参数
        if (intent != null && intent.getBooleanExtra("autostart", false)
                && !bound && !localAdbBusy) {
            log("onNewIntent：携带开机自启参数 → 连接引擎");
            ensureLocalAdb();
        }
    }

    /**
     * v3.25：返回键改为「回桌面不退出」（moveTaskToBack = 等价 HOME）——
     * 默认行为是 finish()，Activity 必然销毁，再点图标走全新 onCreate、
     * 「回前台确认」路径失效（v3.24 分析实锤的第二条确定性重建路径）。
     * 真正退出走菜单的深度退出/重启入口，不受影响。
     */
    @Override
    public void onBackPressed() {
        moveTaskToBack(true);
    }

    /**
     * UI-2 刷新策略（用户确认）：不轮询。
     * 首次 onResume 跳过（连接探测已覆盖，避免重复查询）；
     * 仅真正从后台回到前台时确认一次服务状态。
     */
    @Override
    protected void onResume() {
        super.onResume();
        AppearancePage.resumeBg(); // v2.74：GIF 恢复播放（v2.91 迁出）
        if (!resumedOnce) {
            resumedOnce = true;
            return;
        }
        if (wentBackground) {
            wentBackground = false;
            log("回前台：确认一次服务状态");
            if (bound) {
                probeEnvironment();
            }
            if (USE_LOCAL_ADB) {
                // v1.48：本地通道断开则自动重连
                if (!bound && !localAdbBusy) {
                    log("回前台：引擎未连，重试内置 ADB 通道…");
                    ensureLocalAdb();
                }
            } else if (binderReady && !bound) {
                // v1.42：回前台发现 Shizuku 通道未连（如连接超时/服务中途断开），
                // 且 binder 已就绪 -> 重新走授权+绑定，自动恢复直调通道
                log("回前台：Shizuku 通道未连，重试绑定…");
                ensureShizukuPermission();
            }
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        wentBackground = true;
        AppearancePage.pauseBg(); // v2.74：GIF 切后台冻结（省电闸①，v2.91 迁出）
    }

    // ---------------- 工具方法 ----------------

    boolean ensure() { // v2.88 包内可见
        if (!bound || bridge == null) {
            if (USE_LOCAL_ADB) {
                log("引擎连接中…（内置 ADB 自提权，首次需在车机屏允许调试授权）");
                ensureLocalAdb();
                return false;
            }
            log("服务未连接，无法发起请求");
            return false;
        }
        return true;
    }

    // ---------------- v1.48 内置 ADB 自提权通道 ----------------

    /**
     * 连接本地 adbd -> 提 root -> 拉起引擎 -> socket 直调（后台线程）。
     * 成功后 bridge = SocketBridge（与 Shizuku 的 binder 代理同接口互换），
     * 后续全部既有调用路径（属性读写/规则引擎/快捷卡/按键捕获）零改动。
     */
    private void ensureLocalAdb() {
        if (AppCore.bound && AppCore.bridge != null) { // v3.10 P2：进程级连接已在线，直接复用
            bridge = AppCore.bridge;
            bound = true;
            log("✓ 复用常驻引擎连接（v3.10 AppCore）");
            loadQuickCards();
            // v3.24：复用分支也要走 ensureAppCallback——Activity 重建（无论何因）
            // 场景连接一直活着，不会触发"连接成功"事件；此处补做
            // reapplySubs（合并订阅重放）+ BlindPage.autoResume（盲区状态恢复）
            ensureAppCallback();
            // v3.40：复用分支补环境/引擎状态探测——重建后引擎状态卡、环境域徽标、
            // 能量卡此前停留新布局默认态（全新连接路径有 probeEnvironment，复用路径漏了）
            probeEnvironment();
            return;
        }
        if (localAdbBusy || AppCore.wdBusy) { // v3.43：看门狗重连中避让，防双通道
            log("引擎重连进行中，请稍候…"); // v3.54：不再静默（曾致无日志排查困难）
            return;
        }
        localAdbBusy = true;
        final android.content.Context ctx = getApplicationContext();
        new Thread(() -> {
            try {
                LineSocket ls = com.example.vehiclespeed.adb.LocalAdbManager
                        .ensureEngineRunning(ctx, MainActivity.this::log);
                AppCore.bridge = new SocketBridge(ls, AppCore.eventCb, AppCore::onEngineDead);
                AppCore.bound = true;
                bridge = AppCore.bridge; // v3.10 P2：页面镜像同步
                bound = true;
                usingShizuku = false;
                log("✓ 引擎已连接（内置 ADB · root 直调）");
                probeEnvironment();
                ensureAppCallback();
                loadQuickCards();
            } catch (Throwable t) {
                log("✗ 本地 ADB 引擎连接失败: " + t.getMessage());
            } finally {
                localAdbBusy = false;
            }
        }, "local-adb").start();
    }

    /** socket 意外断开（非主动关闭）：置回未连接态，下一次任意操作自动重连 */
    /** v3.43：看门狗重连成功后同步页面镜像（Activity 存活但连接由看门狗重建的场景） */
    void syncBridgeFromAppCore() {
        runOnUiThread(() -> {
            if (AppCore.bound && AppCore.bridge != null) {
                bridge = AppCore.bridge;
                bound = true;
                usingShizuku = false;
            }
        });
    }

    /** v3.10 P2：引擎断开的 UI 刷新（状态清理已迁 AppCore.onEngineDead，进程级） */
    private void onEngineDeadUi() {        runOnUiThread(() -> {
            if (llQuick != null) {
                llQuick.removeAllViews();
            }
            if (tvQuickHint != null) {
                tvQuickHint.setVisibility(View.VISIBLE);
                tvQuickHint.setText("引擎未连接——任意操作将自动重连（内置 ADB 模式）");
            }
        });
    }

    int targetSdk() { // v2.93 包内可见（Diag 用）
        try {
            return getApplicationInfo().targetSdkVersion;
        } catch (Throwable t) {
            return -1;
        }
    }

    private int minSdk() {
        return -1;
    }

    void setDisplay(String text) { // v2.91 包内可见（PropPage 用）
        tvDisplay.setText(text);
    }

    private String halMode() {
        return RealVehicleHal.available()
                ? "真实 HIDL（直连，非反射）"
                : "Mock（本机无 android.hardware.automotive.vehicle@2.0::IVehicle 服务）";
    }

    // 检测 Shizuku app（特权进程 / 管理器）是否已安装，用于给出明确诊断
    private boolean isShizukuAppInstalled() {
        PackageManager pm = getPackageManager();
        for (String pkg : new String[]{"moe.shizuku.privileged.api", "moe.shizuku.manager"}) {
            try {
                pm.getPackageInfo(pkg, 0);
                return true;
            } catch (PackageManager.NameNotFoundException e) {
                // 继续检查下一个
            }
        }
        return false;
    }

    private int logLineCount; // v2.45：日志行数计数（防长时挂机内存增长）

    void log(String msg) { // v2.88 包内可见。v3.10 P1：走 AppCore 门面（UI 出口 = onCreate 注册的 sink）
        AppCore.log(msg);
    }

    /**
     * P2 日志行级着色（关键词命中制）+ P3b 深浅色双套对比度适配色：
     * 错误类→红 / 成功类→绿 / 警告类→黄 / 默认→次级灰。
     * 夜间用 GitHub Dark 系（colors.xml 的 night 值），日间用 GitHub Light 系；
     * static 方法取不到主题资源，此处直接写 hex（token 变更时需同步）。
     */
    private static CharSequence coloredLine(String msg, boolean night) {
        String m = msg.toLowerCase();
        int color;
        if (m.contains("error") || m.contains("失败") || m.contains("错误")
                || m.contains("异常") || m.contains("✗")) {
            color = night ? 0xfff85149 : 0xffcf222e;   // c_danger
        } else if (m.contains("成功") || m.contains("✓") || m.contains("success")
                || m.contains("已连接")) {
            color = night ? 0xff3fb950 : 0xff1a7f37;   // c_success
        } else if (m.contains("警告") || m.contains("重试") || m.contains("跳过")
                || m.contains("warn")) {
            color = night ? 0xffd29922 : 0xff9a6700;   // c_warning
        } else {
            color = night ? 0xffc9d1d9 : 0xff57606a;   // text_secondary
        }
        android.text.SpannableString ss = new android.text.SpannableString(msg + "\n");
        ss.setSpan(new android.text.style.ForegroundColorSpan(color), 0, ss.length(),
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return ss;
    }

    /** RuleUi 等对话框组件回写日志的入口（同包可见） */
    void appendLog(String msg) {
        log(msg);
    }

    // 一键复制全部日志到剪贴板（并给出 Toast 反馈，便于确认真的复制成功）
    private void copyLog() {
        CharSequence text = tvLog.getText();
        if (text == null || text.length() == 0) {
            Toast.makeText(this, "日志为空，无可复制内容", Toast.LENGTH_SHORT).show();
            log("日志为空，无可复制内容");
            return;
        }
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null) {
                Toast.makeText(this, "无法访问剪贴板服务", Toast.LENGTH_SHORT).show();
                log("无法访问剪贴板服务");
                return;
            }
            cm.setPrimaryClip(ClipData.newPlainText("VehicleSpeedLog", text));
            String tip = "已复制 " + text.length() + " 字符到剪贴板";
            Toast.makeText(this, tip, Toast.LENGTH_SHORT).show();
            log(tip);
        } catch (Throwable t) {
            Toast.makeText(this, "复制失败：" + t.getMessage(), Toast.LENGTH_SHORT).show();
            log("复制失败：" + t);
        }
    }

    // ---------------- root 自取证：经 Shizuku newProcess 跑 root shell ----------------
    //
    // 之前判断 ":vehicle_root 进程到底有没有起来" 只能让用户去捞 adb logcat，
    // 而且 ActivityManager.getRunningAppProcesses() 对 app_process 拉起的进程可能是假的
    // （这类进程不注册 AMS）。这里改用 Shizuku server 的 newProcess() 以 root 身份直接执行
    // ps / logcat，把 ServiceStarter 的真实报错读回 App，显示在同一个日志区里（可复制）。

        // ---------------- 订阅：UserService 直调 + binder 反向回调（v1.22 起） ----------------
    //
    // App 把 IVehicleEventCallback 回调 binder 传给 root 进程（bridge.subscribe），
    // root 进程内 IVehicle.subscribe -> HAL onPropertyEvent -> binder transact 回 App。
    // 全程无轮询；subscribe 失败（如 INVALID_ARG）如实报错。属性列表 JSON 化，
    // 为后续多属性订阅预留：SUB_PROPS 直接追加 {"prop":..,"areaId":..,"sampleRate":..}。

    // ---------------- 订阅/事件分发/诊断（v2.91 回迁） ----------------
    void stopSubscribe() {
        if (!AppCore.subscribed) return;
        AppCore.subscribed = false;
        ui.post(() -> btnSub.setText(R.string.btn_sub));
        AppCore.subRemove("tool"); // v3.23：走订阅协调器（合并集为空才真正退订）
        log("■ 已移除工具页订阅需求");
    }

    /** 事件 JSON 分发：{"t":"ev","prop":..,"areaId":..,"int32":[..],"float":[..]} */
    void toggleSubscribe() {
        if (AppCore.subscribed) {
            stopSubscribe();
            return;
        }
        if (!ensure()) return;
        final PropCatalog.Entry en = curEntry();
        if (en.isAudio()) {
            log("音频域订阅暂未支持（需要 IHzAudioControlCallback 反向回调，后续版本实现）");
            return;
        }
        final String props = PropCatalog.subJson(en);
        log("订阅 " + en.label + "（" + en.hex() + "）…（v3.23 走订阅协调器，合并订阅）");
        AppCore.subscribed = true;
        evCount = 0;
        btnSub.setText(R.string.btn_unsub);
        // v3.23：解析 PropCatalog JSON 提取 propId 登记需求（VHAL 的 areaId/sampleRate 不参与匹配）
        java.util.regex.Matcher pm = java.util.regex.Pattern
                .compile("\"prop\":(\\d+)").matcher(props);
        java.util.Set<Long> ids = new java.util.LinkedHashSet<>();
        while (pm.find()) {
            try {
                ids.add(Long.parseLong(pm.group(1)));
            } catch (Throwable ignore) {
            }
        }
        if (ids.isEmpty()) {
            AppCore.subscribed = false;
            btnSub.setText(R.string.btn_sub);
            log("✗ 订阅失败: 属性 JSON 无 prop 字段");
            return;
        }
        long[] arr = new long[ids.size()];
        int i = 0;
        for (Long id : ids) {
            arr[i++] = id;
        }
        AppCore.subAdd("tool", arr);
    }

    void handleEvent(String json) {
        // v1.44 按键捕获期间事件只走捕获链（此路订阅此时只订了按键属性）
        if (KeyCapturePage.capturing()) {
            KeyCapturePage.handle(this, json);
            return;
        }
        // v3.47：哨兵 P8 事件已上移 AppCore.eventCb 进程级直调（此处不再分发，
        // 否则 sink 链与进程级链会双路处理同一事件）
        // v2.59：盲区总开关激活期间，转向灯事件走联动链（订阅槽此时只有转向灯）
        // v3.14：盲区分发已上移 AppCore.eventCb（进程级），此处不再重复处理
        if (json.contains("\"t\":\"err\"")) {
            log("✗ [事件] " + json);
            return;
        }
        evCount++;
        final String propStr = jsonNum(json, "prop");
        final String areaStr = jsonNum(json, "areaId");
        final PropCatalog.Entry en = matchEntry(propStr, areaStr);
        if (en == null) {
            if (evCount % 10 == 1) {
                log("[订阅] 事件#" + evCount + ": " + json);
            }
            return;
        }
        final String val = firstArrayVal(json, en.isFloat ? "float" : "int32");
        final String el = PropCatalog.enumLabel(en, val);
        setDisplay(en.label + ": " + (el != null ? el + " (" + val + ")"
                : (val == null ? "--" : val)));
        if (evCount % 10 == 1) {
            log("[订阅] 已收 " + evCount + " 个事件，最新=" + en.label + "="
                    + (el != null ? el + " (" + val + ")" : val));
        }
    }

    /** 事件 prop/areaId -> 注册表条目（area 精确匹配优先，退回同名首条目） */
    static PropCatalog.Entry matchEntry(String propStr, String areaStr) {
        if (propStr == null) return null;
        long prop;
        try {
            prop = Long.parseLong(propStr.trim());
        } catch (Exception e) {
            return null;
        }
        int area = -1;
        try {
            if (areaStr != null) area = Integer.parseInt(areaStr.trim());
        } catch (Exception ignored) {
        }
        PropCatalog.Entry first = null;
        for (PropCatalog.Entry e : PropCatalog.all()) {
            if (e.propId != prop) continue;
            if (e.areaId == area) return e;
            if (first == null) first = e;
        }
        return first;
    }

    /** 从一行 JSON 里取 "key":number 的数字部分 */
    static String jsonNum(String json, String key) {
        String needle = "\"" + key + "\":";
        int i = json.indexOf(needle);
        if (i < 0) return null;
        int s = i + needle.length(), e = s;
        while (e < json.length() && (Character.isDigit(json.charAt(e))
                || json.charAt(e) == '.' || json.charAt(e) == '-')) {
            e++;
        }
        return json.substring(s, e);
    }

    // ---- v2.93 委托壳（PanelPage/EngineCtl/Diag 宿主内调用点保持） ----

    void loadQuickCards() { PanelPage.loadQuickCards(this); }
    void confirmRunRule(RuleEngine.Rule r) { PanelPage.confirmRunRule(this, r); }
    void toggleEngine() { EngineCtl.toggleEngine(this); }
    void setEngineBtn(boolean running) { EngineCtl.setEngineBtn(this, running); }
    void setEngineLine(String es) { EngineCtl.setEngineLine(this, es); }
    void readEnergy() { EngineCtl.readEnergy(this); }
    void showEngineStatus() { EngineCtl.showEngineStatus(this); }
    void probeEnvironment() { Diag.probeEnvironment(this); }
    void setEnvBadge(String text, String color) { Diag.setEnvBadge(this, text, color); }
    void autoDiagnostics(String reason) { Diag.autoDiagnostics(this, reason); }
    void runDiagnostics(String reason) { Diag.runDiagnostics(this, reason); }
    void enableCliBridge(CliBridge cb) { Diag.enableCliBridge(this, cb); }
    void runRootCmd(String title, String shell) { Diag.runRootCmd(this, title, shell); }
    void logBlock(String text) { Diag.logBlock(this, text); }
    void logBuildVersion() { Diag.logBuildVersion(this); }

    // ---- v2.91 委托壳（SentryPage/QuadPage/PlayPage 的哨兵层契约保持） ----

    int countRecording() { return AppCore.countRecording(); } // v3.10 P5：进程级状态
    void startSentryRecordingCore() { SentryCore.startSentryRecordingCore(this); }
    void stopSentryRecordingCore() { SentryCore.stopSentryRecordingCore(this); }
    void updateRecordButton() { SentryCore.updateRecordButton(this); }
    void updateSentryStatus() { SentryCore.updateSentryStatus(this); }
    void syncSentryService() { SentryCore.syncSentryService(this); }
    boolean sentryAnyOn() { return SentryCore.sentryAnyOn(this); }
    void stopSentryPreview() { SentryCore.stopSentryPreview(this); }
    void ensureUidUnlockThen(Runnable action) { SentryCore.ensureUidUnlockThen(this, action); }
    void sentrySetStatus(String s) { SentryCore.sentrySetStatus(this, s); }

    // ---- v2.90 委托壳（RuleUi/QuadPage 外部契约保持） ----

    /** RuleUi 按键捕获入口（原 MainActivity public 方法） */
    public boolean startKeyCapture(java.util.function.IntConsumer cb) {
        return KeyCapturePage.start(this, cb);
    }

    /** RuleUi 按键捕获结束 */
    public void stopKeyCapture() {
        KeyCapturePage.stop(this);
    }

    /** 相机仲裁钩子（QuadPage/哨兵启动路径调用） */
    void blindReleaseFor(String why) {
        BlindPage.blindReleaseFor(this, why);
    }
}
