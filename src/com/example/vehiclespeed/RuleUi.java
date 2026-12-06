package com.example.vehiclespeed;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.TextUtils;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * P4 规则编辑器（对话框流，不占主界面）：
 *   规则列表 -> 点条目（启停/编辑/删除）或「新建规则」 -> 编辑对话框
 *   触发：属性 + 比较符（等于/不等于/大于/小于/区间）+ 值（区间两个值）
 *   条件：两行，各为 属性 + 比较符（等于/不等于/大于/小于）+ 值，全 AND
 *   动作：v3.94 动态行按序执行（新建默认 3 行可加减/排序/复制，引擎上限 32 步）；
 *         写动作失败按规则级重试次数（0~5）间隔 500ms 重试
 * 全部经 IVehicleBridge 规则管理接口在引擎侧落地（root 进程 + 磁盘持久化）。
 */
public final class RuleUi {

    private static final ExecutorService EX = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "rule-ui");
        t.setDaemon(true);
        return t;
    });

    private static final String[] OPS = {"eq", "ne", "gt", "lt", "range"};
    private static final String[] OP_LABELS = {"等于", "不等于", "大于", "小于", "介于(区间)"};
    // 条件不支持区间（闭区间触发已够表达常见需求，条件区间极少用）
    private static final String[] COND_OPS = {"eq", "ne", "gt", "lt"};
    private static final String[] COND_OP_LABELS = {"等于", "不等于", "大于", "小于"};
    // 单个延时动作上限（防呆：60s）
    private static final int MAX_DELAY_MS = 60000;

    private RuleUi() {
    }

    // ---- 工作流页面会话（UI-2：列表整页化，操作后原地刷新数据） ----
    private static MainActivity wfAct;
    private static ListView wfList;
    private static TextView wfHeader;
    private static RuleCardAdapter wfAdapter;
    private static boolean wfBound;

    /** UI-2：把工作流页控件绑定进 RuleUi（onCreate 时一次），之后 loadWorkflow/refreshList 直接填充 */
    public static void bindPage(MainActivity act, ListView lv, TextView header) {
        wfAct = act;
        wfList = lv;
        wfHeader = header;
        wfBound = true;
    }

    /** Activity 销毁时释放页面引用（防静态泄漏） */
    public static void releasePage() {
        wfAct = null;
        wfList = null;
        wfHeader = null;
        wfAdapter = null;
        wfBound = false;
    }

    /** 新建/编辑入口（页面「新建规则」按钮调用） */
    public static void openEditor(MainActivity act, IVehicleBridge bridge) {
        refreshVarCacheAsync(act, null); // v3.96：预拉变量缓存（「变量」类别目标列表用）
        showEditor(act, bridge, null);
    }

    /** 切到工作流页/手动刷新：拉取规则并填充页面（原地刷新数据，不涉及任何对话框） */
    public static void loadWorkflow(MainActivity act, IVehicleBridge bridge) {
        EX.execute(() -> {
            final String json;
            try {
                json = bridge.listRules();
            } catch (Throwable t) {
                toUi(act, "规则列表获取失败: " + t.getMessage());
                return;
            }
            if (json == null || json.contains("\"error\"")) {
                toUi(act, "规则列表获取失败: " + json);
                return;
            }
            // 状态摘要：失败不影响列表展示
            String st = null;
            try {
                st = bridge.engineStatus();
            } catch (Throwable ignored) {
            }
            final String status = st;
            final ArrayList<RuleEngine.Rule> rules;
            try {
                rules = RuleEngine.parseRuleArray(json);
            } catch (Throwable t) {
                toUi(act, "规则解析失败: " + t);
                return;
            }
            act.runOnUiThread(() -> {
                if (!wfBound || wfAct == null || wfAct.isFinishing()) {
                    return; // 页面已释放
                }
                if (wfAdapter == null && wfList != null) {
                    wfAdapter = new RuleCardAdapter(act, bridge, rules);
                    wfList.setAdapter(wfAdapter);
                } else if (wfAdapter != null) {
                    wfAdapter.replace(rules);
                }
                applyHeader(wfHeader, rules, status);
            });
        });
    }

    /** 操作（启停/删除/保存）后的统一刷新入口：页面绑定中才原地更新数据 */
    private static void refreshList(MainActivity act, IVehicleBridge bridge) {
        if (!wfBound || wfAdapter == null || wfAct == null) {
            return;
        }
        EX.execute(() -> {
            String json;
            try {
                json = bridge.listRules();
            } catch (Throwable t) {
                toUi(act, "规则列表刷新失败: " + t.getMessage());
                return;
            }
            if (json == null || json.contains("\"error\"")) {
                toUi(act, "规则列表刷新失败: " + json);
                return;
            }
            String st = null;
            try {
                st = bridge.engineStatus();
            } catch (Throwable ignored) {
            }
            final ArrayList<RuleEngine.Rule> fresh;
            try {
                fresh = RuleEngine.parseRuleArray(json);
            } catch (Throwable t) {
                toUi(act, "规则解析失败: " + t);
                return;
            }
            final String status = st;
            act.runOnUiThread(() -> {
                if (!wfBound || wfAdapter == null || wfAct == null || wfAct.isFinishing()) {
                    return;
                }
                wfAdapter.replace(fresh);
                applyHeader(wfHeader, fresh, status);
            });
        });
    }

    /** 摘要条内容：引擎状态 + 空表引导 */
    private static void applyHeader(TextView header, ArrayList<RuleEngine.Rule> rules,
                                    String status) {
        if (header == null) return;
        StringBuilder head = new StringBuilder();
        String sum = statusSummary(status);
        if (sum != null) {
            head.append(sum);
        }
        if (rules.isEmpty()) {
            if (head.length() > 0) {
                head.append('\n');
            }
            head.append("还没有规则，点下方「新建规则」创建第一条自动化。");
        }
        header.setText(head.toString());
        header.setVisibility(head.length() > 0 ? android.view.View.VISIBLE : android.view.View.GONE);
    }

    /** 规则卡片 Adapter：名字 + 描述 + 回显行 + 启停 Switch；复用 convertView 时先摘 listener 防状态抖动 */
    private static final class RuleCardAdapter extends android.widget.BaseAdapter {
        private final MainActivity act;
        private final IVehicleBridge bridge;
        private ArrayList<RuleEngine.Rule> rules;

        RuleCardAdapter(MainActivity act, IVehicleBridge bridge,
                        ArrayList<RuleEngine.Rule> rules) {
            this.act = act;
            this.bridge = bridge;
            this.rules = rules;
        }

        /** 原地刷新数据（列表对话框不关闭） */
        void replace(ArrayList<RuleEngine.Rule> fresh) {
            rules = fresh;
            notifyDataSetChanged();
        }

        @Override
        public int getCount() {
            return rules.size();
        }

        @Override
        public Object getItem(int position) {
            return rules.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public android.view.View getView(int position, android.view.View convertView,
                                         android.view.ViewGroup parent) {
            android.view.View v = convertView != null ? convertView
                    : android.view.LayoutInflater.from(act).inflate(R.layout.item_rule, parent, false);
            RuleEngine.Rule r = rules.get(position);
            android.widget.TextView name = v.findViewById(R.id.tvRuleName);
            android.widget.TextView desc = v.findViewById(R.id.tvRuleDesc);
            android.widget.TextView meta = v.findViewById(R.id.tvRuleMeta);
            android.widget.Switch sw = v.findViewById(R.id.swRule);

            name.setText(r.name);
            desc.setText(describe(r));
            meta.setText("上次触发: " + agoText(r.lastAgoMs)
                    + (r.listSkips > 0 ? " · 冷却跳过" + r.listSkips + "次" : ""));

            // Switch：先摘 listener 再回填状态（convertView 复用时防误触发）
            sw.setOnCheckedChangeListener(null);
            sw.setChecked(r.enabled);
            sw.setOnCheckedChangeListener((b, checked) -> EX.execute(() -> {
                String res;
                try {
                    res = bridge.setRuleEnabled(r.name, checked);
                } catch (Throwable t) {
                    toUi(act, "操作失败: " + t.getMessage());
                    refreshList(act, bridge); // 拨动失败：原地刷新恢复开关显示
                    return;
                }
                toUi(act, "[" + r.name + "] -> " + res);
                if (res != null && res.contains("\"error\"")) {
                    refreshList(act, bridge); // 引擎报错：恢复开关显示
                    return;
                }
                refreshList(act, bridge); // 成功：原地刷新（不重弹对话框）
            }));
            v.setOnClickListener(x -> showEditor(act, bridge, r));
            v.setOnLongClickListener(x -> {
                showMenu(act, bridge, r);
                return true;
            });
            return v;
        }
    }

    /** 引擎状态摘要（列表对话框顶部）：引擎：运行中 · 规则3 · 触发12 · 命中4 · 冷却跳过2 */
    private static String statusSummary(String status) {
        if (status == null || status.contains("\"error\"")) {
            return null;
        }
        String state = jstr(status, "state");
        if (state == null) return null;
        StringBuilder sb = new StringBuilder("引擎：");
        if ("running".equals(state)) sb.append("运行中");
        else if ("stopped".equals(state)) sb.append("已停止");
        else if ("error".equals(state)) sb.append("异常: ").append(jstr(status, "err"));
        else sb.append(state);
        sb.append(" · 规则").append(jnumOr(status, "rules", 0));
        sb.append(" · 触发").append(jnumOr(status, "evals", 0));
        sb.append(" · 命中").append(jnumOr(status, "hits", 0));
        sb.append(" · 冷却跳过").append(jnumOr(status, "skips", 0));
        return sb.toString();
    }

    /** 距上次触发的可读文本 */
    private static String agoText(long ms) {
        if (ms < 0) return "从未触发";
        if (ms < 60000) return (ms / 1000) + "秒前";
        if (ms < 3600000) return (ms / 60000) + "分前";
        return (ms / 3600000) + "小时前";
    }

    private static String jstr(String json, String key) {
        String needle = "\"" + key + "\":\"";
        int i = json.indexOf(needle);
        if (i < 0) return null;
        int s = i + needle.length();
        StringBuilder sb = new StringBuilder();
        for (int p = s; p < json.length(); p++) {
            char c = json.charAt(p);
            if (c == '\\' && p + 1 < json.length()) {
                sb.append(json.charAt(++p));
            } else if (c == '"') {
                break;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static int jnumOr(String json, String key, int def) {
        String needle = "\"" + key + "\":";
        int i = json.indexOf(needle);
        if (i < 0) return def;
        int s = i + needle.length(), e = s;
        while (e < json.length() && (Character.isDigit(json.charAt(e)) || json.charAt(e) == '-')) {
            e++;
        }
        try {
            return e == s ? def : Integer.parseInt(json.substring(s, e));
        } catch (Exception ex) {
            return def;
        }
    }

    private static void showMenu(MainActivity act, IVehicleBridge bridge, RuleEngine.Rule r) {
        String toggle = r.enabled ? "禁用" : "启用";
        new AlertDialog.Builder(act)
                .setTitle(r.name)
                .setItems(new CharSequence[]{
                                toggle + "此规则",
                                "编辑此规则",
                                "删除此规则",
                        },
                        (d, which) -> EX.execute(() -> {
                            if (which == 1) {
                                act.runOnUiThread(() -> showEditor(act, bridge, r));
                                return;
                            }
                            if (which == 2) {
                                // P6：删除不可撤销，二次确认
                                act.runOnUiThread(() -> confirmDelete(act, bridge, r));
                                return;
                            }
                            String res;
                            try {
                                res = bridge.setRuleEnabled(r.name, !r.enabled);
                            } catch (Throwable t) {
                                toUi(act, "操作失败: " + t.getMessage());
                                return;
                            }
                            toUi(act, "[" + r.name + "] -> " + res);
                            refreshList(act, bridge); // 原地刷新
                        }))
                .setNegativeButton("取消", null)
                .show();
    }

    /** 删除二次确认（P6） */
    private static void confirmDelete(MainActivity act, IVehicleBridge bridge, RuleEngine.Rule r) {
        if (act.isFinishing()) return;
        new AlertDialog.Builder(act)
                .setTitle("删除规则")
                .setMessage("确定删除「" + r.name + "」？该操作不可撤销。")
                .setPositiveButton("删除", (d, w) -> EX.execute(() -> {
                    String res;
                    try {
                        res = bridge.removeRule(r.name);
                    } catch (Throwable t) {
                        toUi(act, "删除失败: " + t.getMessage());
                        return;
                    }
                    toUi(act, "[" + r.name + "] 删除 -> " + res);
                    refreshList(act, bridge); // 原地刷新
                }))
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 编辑/新建对话框。edit 传 null 表示新建；否则预填。
     * 保存时拼规则 JSON 走 addRule（同名即更新）。
     */
    private static void showEditor(MainActivity act, IVehicleBridge bridge, RuleEngine.Rule edit) {
        android.view.View v = android.view.LayoutInflater
                .from(act).inflate(R.layout.dialog_rule_edit, null);
        final EditText etName = v.findViewById(R.id.etRuleName);
        // v1.37 触发类别：车辆控制/能量状态/手动触发
        final Spinner spTrigCat = v.findViewById(R.id.spTrigCat);
        final android.view.View trigPropBox = v.findViewById(R.id.trigPropBox);
        final android.view.View rowPinned = v.findViewById(R.id.rowPinned);
        final android.widget.CheckBox cbPinned = v.findViewById(R.id.cbPinned);
        final Spinner spTrig = v.findViewById(R.id.spTrig);
        final Spinner spTrigOp = v.findViewById(R.id.spTrigOp);
        final EditText etTrigVal = v.findViewById(R.id.etTrigVal);
        final EditText etTrigVal2 = v.findViewById(R.id.etTrigVal2);
        // v3.94 动态行容器：条件（默认 0 行）/ 动作（新建默认 3 行）/ 退出动作（默认 0 行），
        // 每行 = ActRow/CondRow 状态包，行内控件程序化构建（复用现有联动辅助）
        final LinearLayout llConds = v.findViewById(R.id.llConds);
        final java.util.List<CondRow> condRows = new java.util.ArrayList<>();
        final LinearLayout llActs = v.findViewById(R.id.llActs);
        final java.util.List<ActRow> actRows = new java.util.ArrayList<>();
        final LinearLayout llXActs = v.findViewById(R.id.llXActs);
        final java.util.List<ActRow> xActRows = new java.util.ArrayList<>();
        // v3.98 分支判断区（IF 条件 + THEN 动作 + ELSE 动作，勾选 cbBranch 展开）
        final android.widget.CheckBox cbBranch = v.findViewById(R.id.cbBranch);
        final android.view.View llBranch = v.findViewById(R.id.llBranch);
        cbBranch.setOnCheckedChangeListener((b, checked) ->
                llBranch.setVisibility(checked ? android.view.View.VISIBLE : android.view.View.GONE));
        final LinearLayout llBConds = v.findViewById(R.id.llBConds);
        final java.util.List<CondRow> bCondRows = new java.util.ArrayList<>();
        final LinearLayout llBThen = v.findViewById(R.id.llBThen);
        final java.util.List<ActRow> bThenRows = new java.util.ArrayList<>();
        final LinearLayout llBElse = v.findViewById(R.id.llBElse);
        final java.util.List<ActRow> bElseRows = new java.util.ArrayList<>();
        final EditText etRetry = v.findViewById(R.id.etRetry);
        final EditText etCooldown = v.findViewById(R.id.etCooldown);
        // UI-1：触发行枚举快选 Spinner（有 enumSpec 的属性选择即填值）
        final Spinner spTrigEnum = v.findViewById(R.id.spTrigEnum);
        // ---- v3.64：循环播放开关 + 场景规则退出动作区（v3.94 动态行，见 llXActs） ----
        final android.widget.CheckBox cbPlayLoop = v.findViewById(R.id.cbPlayLoop);
        final android.widget.CheckBox cbScene = v.findViewById(R.id.cbScene);
        final android.view.View llXScene = v.findViewById(R.id.llXScene);
        cbScene.setOnCheckedChangeListener((b, checked) ->
                llXScene.setVisibility(checked ? android.view.View.VISIBLE : android.view.View.GONE));
        // v1.43/v1.44 按键触发：捕获开关（选按键条目才显示按钮）。
        // v1.44 主通道 = HAL 层捕获（startKeyCapture：临时订阅 289475088 直读 HAL 事件，
        // 系统拦截的键也能收到）；KeyEvent 分发监听保留作后备（能注入窗口的键，更快）。
        final android.widget.Button btnCapKey = v.findViewById(R.id.btnCapKey);
        final boolean[] capturing = {false};
        final Runnable[] stopCap = {null}; // 退出捕获：HAL 退订恢复 + UI 态复位
        btnCapKey.setOnClickListener(v2 -> {
            if (capturing[0]) {
                if (stopCap[0] != null) {
                    stopCap[0].run();
                }
                return;
            }
            capturing[0] = true;
            btnCapKey.setText("◉ 监听中…再点取消");
            toast(act, "监听已开启：请按下方向盘上的目标按键（HAL 直读，被系统拦截的键也能收到）");
            boolean started =             act.startKeyCapture(code -> {
                capturing[0] = false;
                btnCapKey.setText("🎮 捕获");
                if (code <= 0) {
                    toast(act, "按键捕获启动失败，详见状态面板日志");
                    return;
                }
                etTrigVal.setText(String.valueOf(code));
                // v1.45：值是厂商扫描码（evdev 原始键值，非 Android keycode），
                // 无标准名称映射，显示十六进制便于与 getevent/工程模式对表
                toast(act, "已捕获键值 code=" + code + "（0x"
                        + Integer.toHexString(code).toUpperCase()
                        + "），保存后按下即可触发");
            });
            if (!started) {
                capturing[0] = false;
                btnCapKey.setText("🎮 捕获");
                toast(act, "服务未连接，无法捕获");
            }
        });
        stopCap[0] = () -> {
            capturing[0] = false;
            btnCapKey.setText("🎮 捕获");
            act.stopKeyCapture();
        };

        // ---- v1.37 分类联动数据：触发条目列表按类别动态重建 ----
        // 触发类别：0=车辆控制 1=能量状态 2=按键 3=手动触发（初始 -1：保证首次 apply 不被防抖跳过）
        final int TRIG_MANUAL = 3;
        final int[] lastTrigCat = {-1};
        // 触发条目列表（按类别重建）
        final ArrayList<PropCatalog.Entry> trigEntries = new ArrayList<>();

        // 条件首项 = 无条件（两行条件共用同一数据源，v1.37 条件暂不分类）
        PropCatalog.Entry[] all = PropCatalog.all();
        ArrayList<String> condNames = new ArrayList<>();
        condNames.add("（无条件）");
        ArrayList<PropCatalog.Entry> condEntries = new ArrayList<>();
        condEntries.add(null); // 占位=无条件
        for (PropCatalog.Entry e : all) {
            if (!e.isAudio() && !e.isPlay() && !e.isKey()) { // 按键是瞬态事件，不能作条件
                condNames.add(e.label + " [" + e.hex() + "]");
                condEntries.add(e);
            }
        }
        // v3.99 条件下拉追加变量条目（缓存先同步补 + 异步刷新重建各条件行 adapter）
        appendVarConds(condNames, condEntries);
        refreshVarCacheAsync(act, () -> refreshCondRowsAdapters(act,
                condNames, condEntries,
                java.util.Arrays.asList(condRows, bCondRows)));

        spTrigCat.setAdapter(ad(act, arr(new String[]{
                PropCatalog.G_VEH, PropCatalog.G_ENERGY, PropCatalog.G_KEY, "手动触发"})));
        spTrigOp.setAdapter(ad(act, arr(OP_LABELS)));

        // 触发类别切换：重建触发条目列表；手动触发 -> 隐藏属性行、显示钉选开关
        // （回调统一读 getSelectedItemPosition 而非回调 pos：免疫 setAdapter/setSelection 的陈旧回调）
        applyTrigCat(act, spTrigCat.getSelectedItemPosition(), lastTrigCat,
                trigEntries, spTrig, trigPropBox, rowPinned);
        spTrigCat.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> p, android.view.View v2,
                                       int pos, long id) {
                applyTrigCat(act, spTrigCat.getSelectedItemPosition(), lastTrigCat,
                        trigEntries, spTrig, trigPropBox, rowPinned);
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> p) {
            }
        });

        // v3.94 动态行接线：触发行值辅助 + 添加按钮 + 新建默认 1 个动作行（v3.95）
        bindPropValueUi(spTrig, trigEntries, etTrigVal, spTrigEnum, "触发值1", act,
                -1, null, null, btnCapKey);
        if (edit == null) {
            addActRow(act, llActs, actRows, condNames, condEntries, "动作1", -1);
        }
        ((android.widget.Button) v.findViewById(R.id.btnAddAct)).setOnClickListener(v2 ->
                addActRow(act, llActs, actRows, condNames, condEntries,
                        "动作" + (actRows.size() + 1), -1));
        ((android.widget.Button) v.findViewById(R.id.btnAddCond)).setOnClickListener(v2 ->
                addCondRow(act, llConds, condRows, condNames, condEntries));
        ((android.widget.Button) v.findViewById(R.id.btnAddXAct)).setOnClickListener(v2 ->
                addActRow(act, llXActs, xActRows, condNames, condEntries,
                        "退出动作" + (xActRows.size() + 1), -1));
        // v3.98 分支区添加按钮
        ((android.widget.Button) v.findViewById(R.id.btnAddBCond)).setOnClickListener(v2 ->
                addCondRow(act, llBConds, bCondRows, condNames, condEntries));
        ((android.widget.Button) v.findViewById(R.id.btnAddBThen)).setOnClickListener(v2 ->
                addActRow(act, llBThen, bThenRows, condNames, condEntries,
                        "那么动作" + (bThenRows.size() + 1), -1));
        ((android.widget.Button) v.findViewById(R.id.btnAddBElse)).setOnClickListener(v2 ->
                addActRow(act, llBElse, bElseRows, condNames, condEntries,
                        "否则动作" + (bElseRows.size() + 1), -1));

        // 编辑模式预填
        if (edit != null) {
            etName.setText(edit.name);
            if (edit.manual) {
                // v1.37 手动触发规则：类别切手动 + 恢复钉选状态（v1.43 手动=3）
                spTrigCat.setSelection(3);
                applyTrigCat(act, 3, lastTrigCat, trigEntries, spTrig, trigPropBox, rowPinned);
                cbPinned.setChecked(edit.pinned);
            } else {
                etTrigVal.setText(String.valueOf(edit.trigValue));
                PropCatalog.Entry te = findEntryByVehicle(all, edit.trigProp, 0);
                int catPos = 0;
                if (te != null) {
                    if (te.isKey()) {
                        catPos = 2; // v1.43 按键
                    } else if (PropCatalog.G_ENERGY.equals(PropCatalog.groupOf(te))) {
                        catPos = 1;
                    }
                }
                spTrigCat.setSelection(catPos);
                applyTrigCat(act, catPos, lastTrigCat, trigEntries, spTrig, trigPropBox,
                        rowPinned);
                int ti = trigEntries.indexOf(te);
                if (ti >= 0) spTrig.setSelection(ti);
                spTrigOp.setSelection(opIndex(OPS, edit.trigOp));
                if ("range".equals(edit.trigOp)) {
                    etTrigVal2.setText(String.valueOf(edit.trigValue2));
                }
            }
            // v3.94 条件回填（动态行，条数不限）
            for (RuleEngine.Cond c : edit.conds) {
                CondRow cr = addCondRow(act, llConds, condRows, condNames, condEntries);
                if (cr == null) {
                    break; // 超上限已提示
                }
                int ci = condBackfillIndex(condNames, condEntries, c);
                if (ci >= 0) {
                    cr.spCond.setSelection(ci);
                }
                cr.spOp.setSelection(opIndex(COND_OPS, c.op));
                // v3.96 值引用变量回填 @名
                cr.etVal.setText(c.ref != null ? c.ref : String.valueOf(c.value));
            }
            // v3.94 动作序列回填（动态行，行数上限 32=引擎防呆）：
            //   延时挂到「当前空行」的槽前延时；没有空行就开新行（连续延时=多个仅延时行，
            //   执行顺序与原序列一致）；写动作填当前行后清空 cur，下一个动作开新行。
            //   [delay500, 写A, delay300, 写B, delay800] -> 行1(延时500,写A) 行2(延时300,写B) 行3(延时800)
            boolean truncated = fillActRows(act, llActs, actRows, condNames, condEntries,
                    all, edit.actions, cbPlayLoop, "动作");
            truncated |= fillActRows(act, llBThen, bThenRows, condNames, condEntries,
                    all, edit.bThen, cbPlayLoop, "那么动作");
            truncated |= fillActRows(act, llBElse, bElseRows, condNames, condEntries,
                    all, edit.bElse, cbPlayLoop, "否则动作");
            if (truncated) {
                toast(act, "该规则动作超过编辑器 " + MAX_EDIT_ROWS
                        + " 步上限，超出部分未回填，保存将丢失");
            }
            // v3.98 分支判断回填（勾选展开分支区 + 条件行逐条回填）
            if (edit.bConds != null) {
                cbBranch.setChecked(true); // listener 展开 llBranch
                boolean btrunc = false;
                for (RuleEngine.Cond c : edit.bConds) {
                    CondRow cr = addCondRow(act, llBConds, bCondRows, condNames, condEntries);
                    if (cr == null) {
                        btrunc = true;
                        break;
                    }
                    int ci = condBackfillIndex(condNames, condEntries, c);
                    if (ci >= 0) {
                        cr.spCond.setSelection(ci);
                    }
                    cr.spOp.setSelection(opIndex(COND_OPS, c.op));
                    cr.etVal.setText(c.ref != null ? c.ref : String.valueOf(c.value));
                }
                if (btrunc) {
                    toast(act, "分支条件超过编辑器 " + MAX_EDIT_CONDS
                            + " 条上限，超出部分未回填，保存将丢失");
                }
            }
            // v3.64 退出动作回填（场景规则，动态行）
            if (edit.exitActions.length > 0) {
                cbScene.setChecked(true); // listener 展开 llXScene
                boolean xtrunc = false;
                for (RuleEngine.Action a : edit.exitActions) {
                    if (RuleEngine.Action.T_DELAY.equals(a.type)) {
                        continue; // 旧编辑器退出动作无延时，兜底跳过（解析不受影响）
                    }
                    ActRow xr = addActRow(act, llXActs, xActRows, condNames, condEntries,
                            "退出动作" + (xActRows.size() + 1), -1);
                    if (xr == null) {
                        xtrunc = true;
                        break;
                    }
                    int[] catPosOut = {0};
                    PropCatalog.Entry ae = classifyAction(a, all, catPosOut);
                    if (ae != null) {
                        xr.spCat.setSelection(catPosOut[0]);
                        applyActCat(act, catPosOut[0], xr.lastCat, xr.entries, xr.spAct);
                        int ai = indexOfEntry(xr.entries, ae);
                        if (ai >= 0) {
                            xr.spAct.setSelection(ai);
                        }
                        if (RuleEngine.Action.T_PLAY.equals(a.type)) {
                            xr.etVal.setText(a.path);
                            xr.usage[0] = a.usage > 0 ? a.usage : 1;
                        } else if (RuleEngine.Action.T_SPEAK.equals(a.type)) {
                            xr.etVal.setText(a.path);
                            xr.usage[0] = (a.usage >= 0 && a.usage <= 3) ? a.usage : 1;
                        } else if (RuleEngine.Action.T_VAR.equals(a.type)) {
                            // v3.97 变量动作回填：op 转回带符号操作数（+10/-10/10）
                            xr.etVal.setText(varOperand(a));
                        } else if (!RuleEngine.Action.T_TOGGLE.equals(a.type)
                                && !RuleEngine.Action.T_STOP.equals(a.type)) {
                            // v3.96 值引用变量回填 @名
                            xr.etVal.setText(a.ref != null ? a.ref : String.valueOf(a.value));
                        } else {
                            xr.etVal.setText("");
                        }
                        applySlotItem(xr.entries, Math.max(0, xr.spAct.getSelectedItemPosition()),
                                xr.etVal, xr.spEnum, xr.label + "写入值", act, 0,
                                xr.usage, xr.browse, null);
                    }
                }
                if (xtrunc) {
                    toast(act, "退出动作超过编辑器 " + MAX_EDIT_ROWS
                            + " 步上限，超出部分未回填，保存将丢失");
                }
            }
            if (edit.retry > 0) {
                etRetry.setText(String.valueOf(edit.retry));
            }
            if (edit.cooldownMs > 0) {
                etCooldown.setText(String.valueOf(edit.cooldownMs));
            }
        }

        AlertDialog dlg = new AlertDialog.Builder(act)
                .setTitle(edit == null ? "新建规则" : "编辑规则")
                .setView(v)
                .setPositiveButton("保存", (d, w) -> {
                    String json = buildJson(trigEntries, condEntries,
                            spTrigCat, lastTrigCat, cbPinned,
                            spTrig, spTrigOp, etTrigVal, etTrigVal2,
                            condRows, actRows, xActRows,
                            etRetry, etCooldown, etName, act, cbScene, cbPlayLoop,
                            cbBranch, bCondRows, bThenRows, bElseRows);
                    if (json == null) {
                        return; // 校验失败已提示
                    }
                    final String ruleJson = json;
                    final String newName = etName.getText().toString().trim();
                    // UI-1：同名即整体覆盖（引擎语义），除「编辑自身」外先确认
                    final boolean editingSelf = edit != null && edit.name.equals(newName);
                    EX.execute(() -> {
                        if (!editingSelf) {
                            boolean dup = false;
                            try {
                                for (RuleEngine.Rule r
                                        : RuleEngine.parseRuleArray(bridge.listRules())) {
                                    if (r.name.equals(newName)) {
                                        dup = true;
                                        break;
                                    }
                                }
                            } catch (Throwable ignored) {
                            }
                            if (dup) {
                                act.runOnUiThread(
                                        () -> confirmOverwrite(act, bridge, ruleJson, newName));
                                return;
                            }
                        }
                        doSave(act, bridge, ruleJson);
                    });
                })
                .setNegativeButton("取消", null)
                .create();
        // v1.45：KeyEvent 窗口监听已移除——窗口收到的是 Android keycode（如语音键 231），
        // 而引擎触发匹配用的是 evdev 厂商扫描码（780 段），两套值混录会导致规则永不命中。
        // 捕获唯一通道 = 引擎 evdev（startKeyCapture），语义与触发完全一致。
        // 对话框关闭时若仍在捕获态，通知引擎取消（否则残留一次性 sink）
        dlg.setOnDismissListener(d -> {
            if (capturing[0] && stopCap[0] != null) {
                stopCap[0].run();
            }
        });
        dlg.show();
    }

    // ==================== v3.94 动态行（条件 / 动作 / 退出动作） ====================

    private static final int MAX_EDIT_ROWS = 32;   // 编辑器动作行上限（与引擎 MAX_ACTIONS 对齐）
    private static final int MAX_EDIT_CONDS = 8;   // 编辑器条件行上限（防呆）

    // ---- v3.96 全局变量（编辑器「变量」类别目标列表数据源）----

    /** 变量名缓存（VarDialog 变更时同步；编辑器拉取后更新） */
    static final java.util.ArrayList<String> VAR_CACHE = new java.util.ArrayList<>();

    private static long varFetchAt = 0;   // 上次拉取时间（3s 防抖，避免每行每次选类别都拉）

    /** VarDialog 变更后回写缓存（编辑器打开中的「变量」行下次重建时生效） */
    static void setVarCache(java.util.List<String> names) {
        VAR_CACHE.clear();
        VAR_CACHE.addAll(names);
        varFetchAt = System.currentTimeMillis();
    }

    /** 后台拉引擎变量列表刷新缓存；onDone 在 UI 线程回调（拉完无论成败都回） */
    static void refreshVarCacheAsync(Activity act, Runnable onDone) {
        AppCore.exe.execute(() -> {
            java.util.ArrayList<String> names = new java.util.ArrayList<>();
            try {
                if (AppCore.bridge instanceof SocketBridge) {
                    String r = ((SocketBridge) AppCore.bridge).rawCall("varList");
                    org.json.JSONObject vars = new org.json.JSONObject(r)
                            .optJSONObject("vars");
                    if (vars != null) {
                        java.util.Iterator<String> it = vars.keys();
                        while (it.hasNext()) {
                            names.add(it.next());
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            Collections.sort(names);
            setVarCache(names);
            if (onDone != null) {
                AppCore.ui.post(onDone);
            }
        });
    }

    /** 变量目标条目（合成：audioSet 携带变量名；vn=null 为「无变量」占位） */
    private static PropCatalog.Entry varEntry(String vn) {
        return new PropCatalog.Entry(
                vn == null ? "（无变量）" : "变量:" + vn,
                vn == null ? "var_" : "var_" + vn,
                0, 0, false, null, PropCatalog.DOMAIN_VEHICLE, vn, null);
    }

    /** v3.99 条件数据源追加「变量:X」条目（幂等：先清旧变量条目再按 VAR_CACHE 追加到末尾） */
    private static void appendVarConds(ArrayList<String> condNames,
                                       ArrayList<PropCatalog.Entry> condEntries) {
        for (int i = condEntries.size() - 1; i >= 1; i--) {
            PropCatalog.Entry e = condEntries.get(i);
            if (e != null && e.name != null && e.name.startsWith("var_")) {
                condNames.remove(i);
                condEntries.remove(i);
            }
        }
        for (String vn : VAR_CACHE) {
            condNames.add("变量:" + vn);
            condEntries.add(varEntry(vn));
        }
    }

    /** v3.99 变量列表拉到后：更新数据源并重建全部条件行 adapter（按选中名对位，防丢选中） */
    private static void refreshCondRowsAdapters(Activity act,
                                                ArrayList<String> condNames,
                                                ArrayList<PropCatalog.Entry> condEntries,
                                                java.util.List<java.util.List<CondRow>> rowLists) {
        // 改数据源前先记录各行当前选中名
        ArrayList<ArrayList<String>> sels = new ArrayList<>();
        for (java.util.List<CondRow> rows : rowLists) {
            ArrayList<String> s = new ArrayList<>();
            for (CondRow r : rows) {
                int sel = r.spCond.getSelectedItemPosition();
                s.add(sel >= 0 && sel < condNames.size() ? condNames.get(sel) : null);
            }
            sels.add(s);
        }
        appendVarConds(condNames, condEntries);
        for (int i = 0; i < rowLists.size(); i++) {
            java.util.List<CondRow> rows = rowLists.get(i);
            for (int j = 0; j < rows.size(); j++) {
                CondRow r = rows.get(j);
                r.condNames = condNames;
                r.condEntries = condEntries;
                r.spCond.setAdapter(ad(act, condNames));
                String cur = sels.get(i).get(j);
                if (cur != null) {
                    int np = condNames.indexOf(cur);
                    if (np >= 0) {
                        r.spCond.setSelection(np);
                    }
                }
            }
        }
    }

    /** v3.97 变量动作回填：op（add/sub/set）转回带符号操作数（+10 / -10 / 10），与保存侧符号解析互逆 */
    private static String varOperand(RuleEngine.Action a) {
        if ("add".equals(a.method)) {
            return "+" + a.value;
        }
        if ("sub".equals(a.method)) {
            return "-" + a.value;
        }
        return String.valueOf(a.value);
    }

    /** v3.94 动作行状态包：length-1 数组形式直接复用现有联动辅助（applyActCat 等） */
    private static final class ActRow {
        LinearLayout view;
        EditText etDelay;
        Spinner spCat;
        Spinner spAct;
        Spinner spEnum;
        EditText etVal;
        String label = "动作";
        final int[] lastCat = {-1};
        final ArrayList<PropCatalog.Entry> entries = new ArrayList<>();
        final ArrayList<PropCatalog.Entry>[] entriesArr = new ArrayList[]{entries};
        final int[] usage = {1};
        final android.widget.Button[] browse = new android.widget.Button[1];
    }

    /** v3.94 条件行状态包 */
    private static final class CondRow {
        LinearLayout view;
        Spinner spCond;
        Spinner spOp;
        EditText etVal;
        Spinner spEnum;
        // 数据源（复制行时需要重建 adapter）
        ArrayList<String> condNames;
        ArrayList<PropCatalog.Entry> condEntries;
    }

    private static int dp(android.content.Context c, float v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    /**
     * v3.94 新建动作行（延时 + 类别 + 目标 + 值/枚举快选/浏览），加入容器与列表。
     * at=-1 追加末尾；行内联动复用 applyActCat/bindPropValueUi（本行 length-1 数组）。
     * 长按行弹：删除 / 上移 / 下移 / 复制。超 32 行拒绝并提示。
     */
    private static ActRow addActRow(MainActivity act, LinearLayout parent,
                                    java.util.List<ActRow> rows,
                                    ArrayList<String> condNames,
                                    ArrayList<PropCatalog.Entry> condEntries,
                                    String label, int at) {
        if (rows.size() >= MAX_EDIT_ROWS) {
            toast(act, "最多 " + MAX_EDIT_ROWS + " 步（引擎防呆上限）");
            return null;
        }
        android.content.Context c = act;
        final ActRow r = new ActRow();
        r.label = label;

        // 行 1：延时 + 类别 + 目标
        LinearLayout top = new LinearLayout(c);
        top.setOrientation(LinearLayout.HORIZONTAL);
        EditText etDelay = new EditText(c);
        etDelay.setHint("延时ms");
        etDelay.setTextSize(11);
        etDelay.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        etDelay.setBackgroundResource(R.drawable.shape_input);
        etDelay.setPadding(dp(c, 6), 0, dp(c, 6), 0);
        etDelay.setLayoutParams(new LinearLayout.LayoutParams(dp(c, 90), dp(c, 38)));
        Spinner spCat = new Spinner(c);
        spCat.setBackgroundResource(R.drawable.shape_input);
        LinearLayout.LayoutParams lpCat = new LinearLayout.LayoutParams(dp(c, 110), dp(c, 38));
        lpCat.leftMargin = dp(c, 4);
        spCat.setLayoutParams(lpCat);
        Spinner spAct = new Spinner(c);
        spAct.setBackgroundResource(R.drawable.shape_input);
        LinearLayout.LayoutParams lpAct = new LinearLayout.LayoutParams(0, dp(c, 38), 1f);
        lpAct.leftMargin = dp(c, 4);
        spAct.setLayoutParams(lpAct);
        // v3.95 行菜单按钮「☰」：单击弹删除/上移/下移/复制（长按只在空隙生效，子控件消费触摸）
        android.widget.Button btnRowMenu = new android.widget.Button(c);
        btnRowMenu.setText("☰");
        btnRowMenu.setTextSize(14);
        btnRowMenu.setTextColor(0xFFBBBBBB);
        btnRowMenu.setBackgroundResource(R.drawable.shape_input);
        btnRowMenu.setPadding(0, 0, 0, 0);
        LinearLayout.LayoutParams lpMenu = new LinearLayout.LayoutParams(dp(c, 36), dp(c, 38));
        lpMenu.leftMargin = dp(c, 4);
        btnRowMenu.setLayoutParams(lpMenu);
        top.addView(etDelay);
        top.addView(spCat);
        top.addView(spAct);
        top.addView(btnRowMenu);
        LinearLayout.LayoutParams lpTop = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lpTop.bottomMargin = dp(c, 3); // v3.95 行内两排间留缝
        top.setLayoutParams(lpTop);

        // 行 2：写入值 + 枚举快选 + 浏览
        LinearLayout bot = new LinearLayout(c);
        bot.setOrientation(LinearLayout.HORIZONTAL);
        bot.setGravity(android.view.Gravity.CENTER_VERTICAL);
        EditText etVal = new EditText(c);
        etVal.setTextSize(13);
        etVal.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
                | android.text.InputType.TYPE_NUMBER_FLAG_SIGNED);
        etVal.setBackgroundResource(R.drawable.shape_input);
        etVal.setPadding(dp(c, 8), 0, dp(c, 8), 0);
        etVal.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Spinner spEnum = new Spinner(c);
        spEnum.setBackgroundResource(R.drawable.shape_input);
        LinearLayout.LayoutParams lpEnum = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        lpEnum.leftMargin = dp(c, 4);
        spEnum.setLayoutParams(lpEnum);
        android.widget.Button btnBrowse = new android.widget.Button(c);
        btnBrowse.setText("浏览");
        btnBrowse.setTextSize(12);
        btnBrowse.setTextColor(0xFFEEEEEE);
        btnBrowse.setVisibility(android.view.View.GONE);
        LinearLayout.LayoutParams lpBtn = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT);
        lpBtn.leftMargin = dp(c, 4);
        btnBrowse.setLayoutParams(lpBtn);
        bot.addView(etVal);
        bot.addView(spEnum);
        bot.addView(btnBrowse);

        r.view = new LinearLayout(c);
        r.view.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lpRow = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lpRow.bottomMargin = dp(c, 10); // v3.95 行间放宽 6→10
        r.view.setLayoutParams(lpRow);
        r.view.addView(top);
        r.view.addView(bot);

        r.etDelay = etDelay;
        r.spCat = spCat;
        r.spAct = spAct;
        r.spEnum = spEnum;
        r.etVal = etVal;
        r.browse[0] = btnBrowse;

        btnBrowse.setOnClickListener(v2 -> FilePicker.pick(act, r.etVal));
        btnRowMenu.setOnClickListener(v2 -> actRowMenu(act, parent, rows, r));

        // 类别联动（复用现有辅助，传本行 length-1 数组）
        spCat.setAdapter(ad(act, arr(new String[]{
                "（无）", PropCatalog.G_VEH, PropCatalog.G_ENERGY,
                PropCatalog.G_AUDIO, PropCatalog.G_MEDIA, "开关取反", "变量", "打开应用",
                "关闭应用"})));
        applyActCat(act, spCat.getSelectedItemPosition(), r.lastCat, r.entries, r.spAct);
        spCat.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> p, android.view.View v2,
                                       int pos, long id) {
                applyActCat(act, spCat.getSelectedItemPosition(),
                        r.lastCat, r.entries, r.spAct);
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> p) {
            }
        });
        bindPropValueUi(r.spAct, r.entries, r.etVal, r.spEnum, label + "写入值",
                act, 0, r.usage, r.browse, null);

        android.view.View.OnLongClickListener menu = v2 -> {
            actRowMenu(act, parent, rows, r);
            return true;
        };
        top.setOnLongClickListener(menu);
        bot.setOnLongClickListener(menu);

        if (at >= 0 && at <= parent.getChildCount()) {
            parent.addView(r.view, at);
            rows.add(Math.min(at, rows.size()), r);
        } else {
            parent.addView(r.view);
            rows.add(r);
        }
        return r;
    }

    /** v3.94 动作行长按菜单：删除 / 上移 / 下移 / 复制 */
    private static void actRowMenu(MainActivity act, LinearLayout parent,
                                   java.util.List<ActRow> rows, ActRow r) {
        String[] items = {"🗑 删除此步骤", "⬆ 上移", "⬇ 下移", "⧉ 复制此步骤"};
        new AlertDialog.Builder(act)
                .setTitle(r.label)
                .setItems(items, (d, w) -> {
                    int i = rows.indexOf(r);
                    if (i < 0) {
                        return;
                    }
                    if (w == 0) {
                        parent.removeView(r.view);
                        rows.remove(i);
                    } else if (w == 1 && i > 0) {
                        parent.removeView(r.view);
                        parent.addView(r.view, i - 1);
                        rows.remove(i);
                        rows.add(i - 1, r);
                    } else if (w == 2 && i < rows.size() - 1) {
                        parent.removeView(r.view);
                        parent.addView(r.view, i + 1);
                        rows.remove(i);
                        rows.add(i + 1, r);
                    } else if (w == 3) {
                        copyActRow(act, parent, rows, r, i + 1);
                    }
                })
                .show();
    }

    /**
     * v3.98 动作数组回填到动态行容器（动作序列/分支 THEN/ELSE 共用；退出动作保持原路径）。
     * 延时挂当前空行、无空行开新行；classifyAction 对位 + 值框回填 + 值输入辅助同步。
     * 返回 true=有动作超上限被截断（调用方统一 toast）。
     */
    private static boolean fillActRows(MainActivity act, LinearLayout parent,
                                       java.util.List<ActRow> rows,
                                       ArrayList<String> condNames,
                                       ArrayList<PropCatalog.Entry> condEntries,
                                       PropCatalog.Entry[] all,
                                       RuleEngine.Action[] actions,
                                       android.widget.CheckBox cbPlayLoop, String prefix) {
        ActRow cur = null;
        boolean truncated = false;
        for (RuleEngine.Action a : actions) {
            if (RuleEngine.Action.T_DELAY.equals(a.type)) {
                int ms = Math.min(a.ms, MAX_DELAY_MS);
                if (cur != null && cur.lastCat[0] <= 0 && parseInt(cur.etDelay) == null) {
                    cur.etDelay.setText(String.valueOf(ms)); // 挂到当前空行
                } else {
                    cur = addActRow(act, parent, rows, condNames, condEntries,
                            prefix + (rows.size() + 1), -1);
                    if (cur == null) {
                        truncated = true;
                        break;
                    }
                    cur.etDelay.setText(String.valueOf(ms));
                }
                continue;
            }
            if (cur == null) {
                cur = addActRow(act, parent, rows, condNames, condEntries,
                        prefix + (rows.size() + 1), -1);
                if (cur == null) {
                    truncated = true;
                    break;
                }
            }
            int[] catPosOut = {0};
            PropCatalog.Entry ae = classifyAction(a, all, catPosOut);
            if (RuleEngine.Action.T_PLAY.equals(a.type) && a.ms == 1) {
                cbPlayLoop.setChecked(true); // v3.64：循环播放标志回填
            }
            if (ae != null) {
                cur.spCat.setSelection(catPosOut[0]);
                applyActCat(act, catPosOut[0], cur.lastCat, cur.entries, cur.spAct);
                int ai = indexOfEntry(cur.entries, ae);
                if (ai >= 0) {
                    cur.spAct.setSelection(ai);
                }
                if (RuleEngine.Action.T_PLAY.equals(a.type)) {
                    cur.etVal.setText(a.path);
                    cur.usage[0] = a.usage > 0 ? a.usage : 1;
                } else if (RuleEngine.Action.T_SPEAK.equals(a.type)) {
                    // TTS：值框复用存文本、usage 复用存优先级（v1.47）
                    cur.etVal.setText(a.path);
                    cur.usage[0] = (a.usage >= 0 && a.usage <= 3) ? a.usage : 1;
                } else if (RuleEngine.Action.T_VAR.equals(a.type)) {
                    // v3.97 变量动作回填：op 转回带符号操作数（+10/-10/10）
                    cur.etVal.setText(varOperand(a));
                } else if (!RuleEngine.Action.T_TOGGLE.equals(a.type)
                        && !RuleEngine.Action.T_STOP.equals(a.type)) {
                    // v3.96 值引用变量回填 @名
                    cur.etVal.setText(a.ref != null ? a.ref : String.valueOf(a.value));
                } else {
                    // v3.63 toggle / v3.64 stopplay：无参数，值框由 applySlotItem 禁用清空
                    cur.etVal.setText("");
                }
                // 同步刷新该行值输入辅助（hint/输入类型/快选），不等异步回调
                applySlotItem(cur.entries, Math.max(0, cur.spAct.getSelectedItemPosition()),
                        cur.etVal, cur.spEnum, cur.label + "写入值", act, 0,
                        cur.usage, cur.browse, null);
            }
            cur = null;
        }
        return truncated;
    }

    /** v3.94 复制动作行：新行按源行状态对位（类别联动 + 目标对位 + 值/延时/通道） */
    private static void copyActRow(MainActivity act, LinearLayout parent,
                                   java.util.List<ActRow> rows, ActRow src, int at) {
        ActRow n = addActRow(act, parent, rows, null, null, src.label, at);
        if (n == null) {
            return;
        }
        int catPos = src.spCat.getSelectedItemPosition();
        // v3.95 修复：必须先设类别选择——否则 spCat 初始适配器通知异步触发时读到「（无）」，
        // 按类别 0 重建条目列表，把刚复制好的目标整个清空（只剩纯文本的值/延时活着）
        n.spCat.setSelection(catPos);
        applyActCat(act, catPos, n.lastCat, n.entries, n.spAct);
        int ai = src.spAct.getSelectedItemPosition();
        if (ai >= 0) {
            n.spAct.setSelection(ai);
        }
        n.usage[0] = src.usage[0];
        // 值辅助同步（hint/枚举快选/浏览按钮），再回填文本（与编辑回填路径同序）
        applySlotItem(n.entries, Math.max(0, ai), n.etVal, n.spEnum,
                src.label + "写入值", act, 0, n.usage, n.browse, null);
        n.etVal.setText(src.etVal.getText().toString());
        n.etDelay.setText(src.etDelay.getText().toString());
    }

    /** v3.94 新建条件行（属性 + 比较符 + 值/枚举快选），超 8 行拒绝。长按弹同款菜单 */
    private static CondRow addCondRow(MainActivity act, LinearLayout parent,
                                      java.util.List<CondRow> rows,
                                      ArrayList<String> condNames,
                                      ArrayList<PropCatalog.Entry> condEntries) {
        if (rows.size() >= MAX_EDIT_CONDS) {
            toast(act, "最多 " + MAX_EDIT_CONDS + " 条条件（防呆）");
            return null;
        }
        android.content.Context c = act;
        final CondRow r = new CondRow();
        String label = "条件" + (rows.size() + 1);

        LinearLayout top = new LinearLayout(c);
        top.setOrientation(LinearLayout.HORIZONTAL);
        Spinner spCond = new Spinner(c);
        spCond.setBackgroundResource(R.drawable.shape_input);
        spCond.setLayoutParams(new LinearLayout.LayoutParams(0, dp(c, 38), 1f));
        Spinner spOp = new Spinner(c);
        spOp.setBackgroundResource(R.drawable.shape_input);
        LinearLayout.LayoutParams lpOp = new LinearLayout.LayoutParams(dp(c, 92), dp(c, 38));
        lpOp.leftMargin = dp(c, 4);
        spOp.setLayoutParams(lpOp);
        // v3.95 行菜单按钮「☰」：单击弹删除/上移/下移/复制
        android.widget.Button btnRowMenu = new android.widget.Button(c);
        btnRowMenu.setText("☰");
        btnRowMenu.setTextSize(14);
        btnRowMenu.setTextColor(0xFFBBBBBB);
        btnRowMenu.setBackgroundResource(R.drawable.shape_input);
        btnRowMenu.setPadding(0, 0, 0, 0);
        LinearLayout.LayoutParams lpMenu = new LinearLayout.LayoutParams(dp(c, 36), dp(c, 38));
        lpMenu.leftMargin = dp(c, 4);
        btnRowMenu.setLayoutParams(lpMenu);
        top.addView(spCond);
        top.addView(spOp);
        top.addView(btnRowMenu);
        LinearLayout.LayoutParams lpTop = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lpTop.bottomMargin = dp(c, 3); // v3.95 行内两排间留缝
        top.setLayoutParams(lpTop);

        LinearLayout bot = new LinearLayout(c);
        bot.setOrientation(LinearLayout.HORIZONTAL);
        bot.setGravity(android.view.Gravity.CENTER_VERTICAL);
        EditText etVal = new EditText(c);
        etVal.setTextSize(13);
        etVal.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
                | android.text.InputType.TYPE_NUMBER_FLAG_SIGNED);
        etVal.setBackgroundResource(R.drawable.shape_input);
        etVal.setPadding(dp(c, 8), 0, dp(c, 8), 0);
        etVal.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Spinner spEnum = new Spinner(c);
        spEnum.setBackgroundResource(R.drawable.shape_input);
        LinearLayout.LayoutParams lpEnum = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        lpEnum.leftMargin = dp(c, 4);
        spEnum.setLayoutParams(lpEnum);
        bot.addView(etVal);
        bot.addView(spEnum);

        r.view = new LinearLayout(c);
        r.view.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lpRow = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lpRow.bottomMargin = dp(c, 10); // v3.95 行间放宽 6→10
        r.view.setLayoutParams(lpRow);
        r.view.addView(top);
        r.view.addView(bot);

        r.spCond = spCond;
        r.spOp = spOp;
        r.etVal = etVal;
        r.spEnum = spEnum;
        r.condNames = condNames;
        r.condEntries = condEntries;

        spCond.setAdapter(ad(act, condNames));
        spOp.setAdapter(ad(act, arr(COND_OP_LABELS)));
        bindPropValueUi(spCond, condEntries, etVal, spEnum, label + "的值", act,
                -1, null, null, null);

        btnRowMenu.setOnClickListener(v2 -> condRowMenu(act, parent, rows, r));

        android.view.View.OnLongClickListener menu = v2 -> {
            condRowMenu(act, parent, rows, r);
            return true;
        };
        top.setOnLongClickListener(menu);
        bot.setOnLongClickListener(menu);

        parent.addView(r.view);
        rows.add(r);
        return r;
    }

    /** v3.94 条件行长按菜单：删除 / 上移 / 下移 / 复制 */
    private static void condRowMenu(MainActivity act, LinearLayout parent,
                                    java.util.List<CondRow> rows, CondRow r) {
        String[] items = {"🗑 删除此条件", "⬆ 上移", "⬇ 下移", "⧉ 复制此条件"};
        new AlertDialog.Builder(act)
                .setTitle("条件")
                .setItems(items, (d, w) -> {
                    int i = rows.indexOf(r);
                    if (i < 0) {
                        return;
                    }
                    if (w == 0) {
                        parent.removeView(r.view);
                        rows.remove(i);
                    } else if (w == 1 && i > 0) {
                        parent.removeView(r.view);
                        parent.addView(r.view, i - 1);
                        rows.remove(i);
                        rows.add(i - 1, r);
                    } else if (w == 2 && i < rows.size() - 1) {
                        parent.removeView(r.view);
                        parent.addView(r.view, i + 1);
                        rows.remove(i);
                        rows.add(i + 1, r);
                    } else if (w == 3) {
                        // 复制：直接建新行并回填源行状态
                        CondRow n = addCondRow(act, parent, rows,
                                r.condNames, r.condEntries);
                        if (n == null) {
                            return;
                        }
                        // 条件数据源一致，直接对位
                        int si = r.spCond.getSelectedItemPosition();
                        if (si >= 0) {
                            n.spCond.setSelection(si);
                        }
                        n.spOp.setSelection(r.spOp.getSelectedItemPosition());
                        n.etVal.setText(r.etVal.getText().toString());
                    }
                })
                .show();
    }

    /** 实际执行保存（UI-1 从保存回调抽出，覆盖确认与直接保存共用） */
    private static void doSave(MainActivity act, IVehicleBridge bridge, String ruleJson) {
        EX.execute(() -> {
            String res;
            try {
                res = bridge.addRule(ruleJson);
            } catch (Throwable t) {
                toast(act, "保存失败: " + t.getMessage());
                toUi(act, "保存失败: " + t.getMessage());
                return;
            }
            if (res != null && res.contains("\"error\"")) {
                toast(act, "保存失败: " + res);
                toUi(act, "保存失败: " + res);
                return;
            }
            toast(act, "规则已保存（" + res + "）"); // v3.66：保存结果弹窗提示（此前只写日志页，无感知）
            toUi(act, "保存规则 -> " + res);
            refreshList(act, bridge); // 编辑器在列表上层，底层列表原地刷新
        });
    }

    /** UI-1：同名规则覆盖确认（引擎语义=同名整体替换） */
    private static void confirmOverwrite(MainActivity act, IVehicleBridge bridge,
                                         String ruleJson, String name) {
        if (act.isFinishing()) return;
        new AlertDialog.Builder(act)
                .setTitle("覆盖规则")
                .setMessage("已存在同名规则「" + name + "」，保存将整体覆盖它。继续？")
                .setPositiveButton("覆盖", (d, w) -> doSave(act, bridge, ruleJson))
                .setNegativeButton("取消", null)
                .show();
    }

    /** 校验输入并拼规则 JSON；校验失败弹 Toast 并返回 null（v3.94：动态条件/动作行） */
    private static String buildJson(ArrayList<PropCatalog.Entry> trigEntries,
                                    ArrayList<PropCatalog.Entry> condEntries,
                                    Spinner spTrigCat, int[] lastTrigCat,
                                    android.widget.CheckBox cbPinned,
                                    Spinner spTrig, Spinner spTrigOp,
                                    EditText etTrigVal, EditText etTrigVal2,
                                    java.util.List<CondRow> condRows,
                                    java.util.List<ActRow> actRows,
                                    java.util.List<ActRow> xActRows,
                                    EditText etRetry, EditText etCooldown,
                                    EditText etName, Activity act,
                                    android.widget.CheckBox cbScene,
                                    android.widget.CheckBox cbPlayLoop,
                                    android.widget.CheckBox cbBranch,
                                    java.util.List<CondRow> bCondRows,
                                    java.util.List<ActRow> bThenRows,
                                    java.util.List<ActRow> bElseRows) {
        String name = etName.getText().toString().trim();
        if (TextUtils.isEmpty(name)) {
            toast(act, "规则名不能为空");
            return null;
        }
        boolean manual = lastTrigCat[0] == 3; // v1.43：类别 2=按键、3=手动
        long trigPropId;
        int trigVal;
        int trigVal2;
        String trigOp;
        if (manual) {
            // 手动触发：不订阅属性、无触发值
            trigPropId = 0;
            trigVal = 0;
            trigVal2 = 0;
            trigOp = "eq";
        } else {
            Integer tv = parseInt(etTrigVal);
            if (tv == null) {
                toast(act, "触发值必须是整数");
                return null;
            }
            trigVal = tv;
            trigOp = OPS[Math.max(0, spTrigOp.getSelectedItemPosition())];
            trigVal2 = trigVal;
            if ("range".equals(trigOp)) {
                Integer v2 = parseInt(etTrigVal2);
                if (v2 == null) {
                    toast(act, "区间触发需要填写第二个值");
                    return null;
                }
                trigVal2 = v2;
            }
            int ti = spTrig.getSelectedItemPosition();
            if (ti < 0 || ti >= trigEntries.size()) {
                toast(act, "触发条目无效");
                return null;
            }
            trigPropId = trigEntries.get(ti).propId;
        }

        // 条件：动态行逐行收集，选了属性且填了值才纳入（v3.98 抽方法，分支条件共用）
        String condsJson = collectConds(condRows, condEntries, act, "条件");
        if (condsJson == null) {
            return null;
        }

        // 动作序列（P4+P5+P37，v3.94 行数不限）：每行先取延时（>0 输出 delay 动作）；
        // 类别（无）跳过写入动作（仅延时行合法）；播放条目输出 type=play，音频走 audio 域。
        // v3.98 抽方法（退出/分支动作共用）；勾选分支判断时主干允许空（动作全在分支里）
        int[] mainAdded = {0};
        String actionsJson = collectActs(actRows, cbPlayLoop.isChecked(), act, mainAdded);
        if (actionsJson == null) {
            return null;
        }

        // v3.98 分支判断收集（勾选才生效；THEN 至少一动作，ELSE 可空=不满足就不执行）
        String branchJson = "";
        if (cbBranch.isChecked()) {
            String bCondsJson = collectConds(bCondRows, condEntries, act, "分支条件");
            if (bCondsJson == null) {
                return null;
            }
            if (bCondsJson.isEmpty()) {
                toast(act, "分支判断需要至少一个条件（属性 + 比较值填好）");
                return null;
            }
            int[] thenAdded = {0};
            String thenJson = collectActs(bThenRows, cbPlayLoop.isChecked(), act, thenAdded);
            if (thenJson == null) {
                return null;
            }
            if (thenAdded[0] == 0) {
                toast(act, "「那么」分支需要至少一个动作，或取消勾选分支判断");
                return null;
            }
            String elseJson = collectActs(bElseRows, cbPlayLoop.isChecked(), act, new int[1]);
            if (elseJson == null) {
                return null;
            }
            branchJson = ",\"branch\":{\"conds\":[" + bCondsJson + "],\"then\":["
                    + thenJson + "],\"else\":[" + elseJson + "]}";
        }
        if (mainAdded[0] == 0 && branchJson.isEmpty()) {
            toast(act, "至少需要配置一个动作（延时、写入、播放或播报）");
            return null;
        }

        // v3.64 场景规则退出动作（勾选场景规则才收集；引擎按 exitActions 判定场景规则）
        boolean scene = cbScene.isChecked();
        String exitActionsJson = "";
        if (scene) {
            int[] xAdded = {0};
            exitActionsJson = collectActs(xActRows, cbPlayLoop.isChecked(), act, xAdded);
            if (exitActionsJson == null) {
                return null;
            }
            if (xAdded[0] == 0) {
                toast(act, "场景规则需要至少配置一个退出动作（如「停止播放」），或取消勾选场景规则");
                return null;
            }
        }
        Integer retry = parseInt(etRetry);
        int retryN = retry == null ? 0 : Math.max(0, Math.min(5, retry));
        Integer cd = parseInt(etCooldown);
        int cooldownN = cd == null ? 0 : Math.max(0, Math.min(600000, cd)); // 上限 10 分钟

        return "{\"name\":\"" + esc(name) + "\",\"enabled\":true"
                + (manual ? ",\"manual\":true" : "")
                + (manual && cbPinned.isChecked() ? ",\"pinned\":true" : "")
                + ",\"trigProp\":" + trigPropId
                + ",\"trigOp\":\"" + trigOp + "\""
                + ",\"trigVal\":" + trigVal + ",\"trigVal2\":" + trigVal2
                + ",\"retry\":" + retryN
                + ",\"cooldown\":" + cooldownN
                + ",\"conds\":[" + condsJson + "]"
                + ",\"actions\":[" + actionsJson + "]"
                + (scene ? ",\"exitActions\":[" + exitActionsJson + "]" : "")
                + branchJson
                + "}";
    }

    /** v3.98 条件行收集（规则级/分支共用）：选了属性且填了值才纳入。错误 null（已 toast），空串=无条件 */
    private static String collectConds(java.util.List<CondRow> rows,
                                       ArrayList<PropCatalog.Entry> condEntries,
                                       Activity act, String prefix) {
        StringBuilder conds = new StringBuilder();
        for (int i = 0; i < rows.size(); i++) {
            CondRow cr = rows.get(i);
            int ci = condIndex(cr.spCond, condEntries, cr.etVal, prefix + (i + 1), act);
            if (ci < 0) {
                return null;
            }
            if (ci > 0) {
                if (conds.length() > 0) {
                    conds.append(',');
                }
                PropCatalog.Entry ce = condEntries.get(ci);
                String cv = cr.etVal.getText().toString().trim();
                // v3.99 变量条目作为判断主体（lv=变量名，prop 忽略）；属性条目 prop 照旧
                boolean varLhs = ce.name != null && ce.name.startsWith("var_")
                        && ce.audioSet != null;
                conds.append("{\"label\":\"").append(esc(varLhs ? "变量:" + ce.audioSet : ce.label))
                        .append("\",\"prop\":").append(ce.propId)
                        .append(",\"op\":\"").append(COND_OPS[Math.max(0, cr.spOp.getSelectedItemPosition())])
                        .append("\",\"value\":0,\"value2\":0");
                if (cv.startsWith("@")) {
                    // v3.96 值引用变量：比较「左值 与 变量当前值」
                    conds.append(",\"ref\":\"").append(esc(cv)).append("\"}");
                } else {
                    conds.append(",\"value\":").append(Integer.parseInt(cv));
                }
                if (varLhs) { // v3.99 左值变量（判断变量本身）
                    conds.append(",\"lv\":\"").append(esc(ce.audioSet)).append('"');
                }
                conds.append('}');
            }
        }
        return conds.toString();
    }

    /** v3.98 动作行收集（主干/退出/分支共用）：每行先延时后写动作。错误 null（已 toast），addedOut[0]=动作数 */
    private static String collectActs(java.util.List<ActRow> rows, boolean loopChecked,
                                      Activity act, int[] addedOut) {
        StringBuilder actions = new StringBuilder();
        for (int i = 0; i < rows.size(); i++) {
            ActRow r = rows.get(i);
            Integer delayMs = parseInt(r.etDelay);
            if (delayMs != null && delayMs > 0) {
                int ms = Math.min(delayMs, MAX_DELAY_MS);
                if (addedOut[0] > 0) actions.append(',');
                actions.append("{\"type\":\"delay\",\"ms\":").append(ms).append('}');
                addedOut[0]++;
            }
            String s = buildSlotAction(r.label, r.lastCat, r.spAct, r.entriesArr,
                    r.etVal, r.usage, loopChecked, act);
            if (s == null) {
                return null;
            }
            if (!s.isEmpty()) {
                if (addedOut[0] > 0) actions.append(',');
                actions.append(s);
                addedOut[0]++;
            }
        }
        return actions.toString();
    }

    /**
     * v3.64 单行动作收集（进入/退出行共用）：空行返回 ""，配置错误返回 null（已 toast）。
     * v3.94：参数改单行状态（length-1 数组）。loopChecked：播放动作是否带循环标志。
     */
    private static String buildSlotAction(String tag, int[] lastActCat, Spinner spAct,
                                          ArrayList<PropCatalog.Entry>[] slotEntries,
                                          EditText etVal, int[] slotUsage,
                                          boolean loopChecked, Activity act) {
        if (lastActCat[0] == 0) {
            return ""; // （无）行：类别未选，跳过
        }
        int ai = spAct.getSelectedItemPosition();
        if (ai < 0 || ai >= slotEntries[0].size()) {
            return "";
        }
        PropCatalog.Entry ae = slotEntries[0].get(ai);
        if (ae.name != null && ae.name.startsWith("toggle_")) {
            // v3.63 开关取反：目标 id 在 audioSet；开/关值引擎侧目标表带出
            return "{\"type\":\"toggle\",\"target\":\"" + esc(ae.audioSet)
                    + "\",\"ms\":1000}";
        }
        if (ae.name != null && ae.name.startsWith("stopplay_")) {
            // v3.64 停止播放：无参数
            return "{\"type\":\"stopplay\"}";
        }
        if (ae.isMediaCtrl()) {
            // v3.68 媒体控制：method 存在条目 audioSet（next/prev/playpause），无参数
            return "{\"type\":\"media\",\"method\":\"" + esc(ae.audioSet) + "\"}";
        }
        if (ae.isApp()) {
            // v3.106/v3.109 打开/关闭应用：method=包名（audioSet 携带，name 前缀区分）
            if (ae.audioSet == null) {
                toast(act, "没有可选应用");
                return null;
            }
            String type = ae.name != null && ae.name.startsWith("kill_")
                    ? "killapp" : "app";
            return "{\"type\":\"" + type + "\",\"method\":\"" + esc(ae.audioSet) + "\"}";
        }
        if (ae.isTts()) {
            // v1.47 TTS：etVal 存的是播报文本，优先级在 slotUsage[0]
            String text = etVal.getText().toString().trim();
            if (text.isEmpty()) {
                toast(act, tag + "已选TTS语音播报，需要填写播报文本");
                return null;
            }
            int prio = Math.max(0, Math.min(3, slotUsage[0]));
            return "{\"type\":\"speak\",\"text\":\"" + esc(text)
                    + "\",\"prio\":" + prio + "}";
        }
        if (ae.isPlay()) {
            // 播放：etVal 存的是文件路径，通道在 slotUsage[0]
            String path = etVal.getText().toString().trim();
            if (path.isEmpty()) {
                toast(act, tag + "已选本地播放音频，需要填写文件完整路径");
                return null;
            }
            return "{\"type\":\"play\",\"path\":\"" + esc(path)
                    + "\",\"usage\":" + slotUsage[0]
                    + (loopChecked ? ",\"loop\":1" : "") + "}";
        }
        if (ae.name != null && ae.name.startsWith("var_")) {
            // v3.96 变量动作：audioSet=变量名；操作数符号决定 op（10=设为 +10=加 -10=减）
            if (ae.audioSet == null) {
                toast(act, "没有可用变量：请先到 工作流页→导出/导入→变量管理 新建");
                return null;
            }
            String raw = etVal.getText().toString().trim();
            if (raw.isEmpty()) {
                toast(act, tag + "已选变量动作，需要填写操作数（10=设为 +10=加 -10=减）");
                return null;
            }
            String op = "set";
            String num = raw;
            if (raw.startsWith("+")) {
                op = "add";
                num = raw.substring(1);
            } else if (raw.startsWith("-")) {
                op = "sub";
                num = raw.substring(1);
            }
            int v;
            try {
                v = Integer.parseInt(num);
            } catch (Throwable t) {
                toast(act, tag + "变量操作数必须是整数");
                return null;
            }
            return "{\"type\":\"var\",\"name\":\"" + esc(ae.audioSet)
                    + "\",\"op\":\"" + op + "\",\"value\":" + v + "}";
        }
        // v3.96 值引用变量：@变量名 → 写入时取该变量当前值（车控/音频写入动作）
        String rawVal = etVal.getText().toString().trim();
        if (rawVal.startsWith("@") && rawVal.length() > 1) {
            if (ae.isAudio()) {
                return "{\"type\":\"audio\",\"method\":\"" + esc(ae.audioSet)
                        + "\",\"value\":0,\"ref\":\"" + esc(rawVal) + "\"}";
            }
            return "{\"type\":\"vehicle\",\"prop\":" + ae.propId
                    + ",\"area\":" + ae.areaId
                    + ",\"value\":0,\"ref\":\"" + esc(rawVal) + "\"}";
        }
        Integer val = parseInt(etVal);
        if (val == null) {
            toast(act, tag + "已选条目，写入值必须是整数");
            return null;
        }
        if (ae.isAudio()) {
            return "{\"type\":\"audio\",\"method\":\"" + esc(ae.audioSet)
                    + "\",\"value\":" + val + "}";
        }
        return "{\"type\":\"vehicle\",\"prop\":" + ae.propId
                + ",\"area\":" + ae.areaId
                + ",\"value\":" + val + "}";
    }

    /**
     * v1.37 触发类别切换（状态驱动 + 幂等，防 Spinner 异步回调竞态）：
     * 重建触发条目列表；手动触发 -> 隐藏属性行、显示钉选开关。
     * v1.43：新增「按键」类别（HW_KEY_INPUT）。
     * @param pos 目标类别（0=车辆控制 1=能量状态 2=按键 3=手动触发）；lastTrigCat 初始须为 -1
     */
    private static void applyTrigCat(Activity act, int pos, int[] lastTrigCat,
                                     ArrayList<PropCatalog.Entry> trigEntries, Spinner spTrig,
                                     android.view.View trigPropBox, android.view.View rowPinned) {
        if (pos < 0) pos = 0;
        if (pos == lastTrigCat[0]) {
            return; // Spinner 异步回调防抖：同类别重复回调直接跳过
        }
        lastTrigCat[0] = pos;
        boolean manual = pos == 3;
        trigPropBox.setVisibility(manual ? android.view.View.GONE : android.view.View.VISIBLE);
        rowPinned.setVisibility(manual ? android.view.View.VISIBLE : android.view.View.GONE);
        ArrayList<String> names = new ArrayList<>();
        trigEntries.clear();
        if (manual) {
            names.add("（手动触发：从快捷任务卡执行）");
        } else {
            String want = pos == 1 ? PropCatalog.G_ENERGY
                    : pos == 2 ? PropCatalog.G_KEY : PropCatalog.G_VEH;
            for (PropCatalog.Entry e : PropCatalog.all()) {
                if (!e.isAudio() && !e.isPlay() && want.equals(PropCatalog.groupOf(e))) {
                    trigEntries.add(e);
                    names.add(e.label + " [" + e.hex() + "]");
                }
            }
        }
        spTrig.setAdapter(ad(act, names));
    }

    /**
     * v1.37 动作行类别切换（状态驱动 + 幂等）：重建该行条目列表。
     * v3.94 改单行版本（length-1 数组，动作行/退出行共用）。
     * @param pos 0=（无）1=车辆控制 2=能量状态 3=音频 4=媒体 5=开关取反；lastCat[0] 初始须为 -1
     */
    private static void applyActCat(Activity act, int pos, int[] lastCat,
                                    ArrayList<PropCatalog.Entry> entries, Spinner spAct) {
        if (pos < 0) pos = 0;
        if (pos == lastCat[0]) {
            return; // 防抖
        }
        lastCat[0] = pos;
        ArrayList<String> names = new ArrayList<>();
        entries.clear();
        if (pos == 0) {
            names.add("（无）");
        } else if (pos == 5) { // v3.63 开关取反目标（合成条目，audioSet 携带目标 id）
            for (PropCatalog.Entry e : toggleEntries()) {
                entries.add(e);
                names.add(e.label);
            }
        } else if (pos == 6) { // v3.96 全局变量（合成条目，audioSet 携带变量名）
            for (String vn : VAR_CACHE) {
                entries.add(varEntry(vn));
                names.add("变量:" + vn);
            }
            if (VAR_CACHE.isEmpty()) {
                entries.add(varEntry(null));
                names.add("（无变量，请到 工作流页→导出/导入→变量管理 新建）");
            }
            // 缓存可能过期：后台刷新（3s 防抖），拉完该行仍在变量类别则重建
            if (System.currentTimeMillis() - varFetchAt > 3000) {
                final int[] flc = lastCat;
                final ArrayList<PropCatalog.Entry> fe = entries;
                final Spinner fsp = spAct;
                refreshVarCacheAsync(act, () -> {
                    if (flc[0] == 6) {
                        flc[0] = -1; // 强制重建
                        applyActCat(act, 6, flc, fe, fsp);
                    }
                });
            }
        } else if (pos == 7) { // v3.106 打开应用（伪条目 DOMAIN_APP，audioSet=包名）
            fillAppEntries(act, entries, names, false);
        } else if (pos == 8) { // v3.109 关闭应用（同款应用枚举，kill_ 前缀条目）
            fillAppEntries(act, entries, names, true);
        } else {
            String want = pos == 1 ? PropCatalog.G_VEH
                    : pos == 2 ? PropCatalog.G_ENERGY
                    : pos == 3 ? PropCatalog.G_AUDIO : PropCatalog.G_MEDIA;
            for (PropCatalog.Entry e : PropCatalog.all()) {
                if (want.equals(PropCatalog.groupOf(e))) {
                    entries.add(e);
                    // 伪条目（propId=0：播放/媒体控制/合成）不带 hex 后缀
                    names.add(e.label + (e.propId == 0 ? "" : " [" + e.hex() + "]"));
                }
            }
            if (PropCatalog.G_MEDIA.equals(want)) {
                // v3.64：合成「停止播放」条目（name=stopplay_ 前缀标识；保存输出 type=stopplay）
                PropCatalog.Entry sp = new PropCatalog.Entry("[媒]停止播放", "stopplay_",
                        0L, 0, false, null, PropCatalog.DOMAIN_PLAY, null, null);
                entries.add(sp);
                names.add(sp.label);
            }
        }
        spAct.setAdapter(ad(act, names));
    }

    /** v3.63 开关取反目标 -> 合成条目列表（name=toggle_ 前缀标识；audioSet=目标 id） */
    private static ArrayList<PropCatalog.Entry> toggleEntries() {
        ArrayList<PropCatalog.Entry> l = new ArrayList<>();
        for (RuleEngine.ToggleTarget t : RuleEngine.TOGGLES) {
            l.add(new PropCatalog.Entry(t.label, "toggle_" + t.id, 0, 0, false, null,
                    PropCatalog.DOMAIN_VEHICLE, t.id, null));
        }
        return l;
    }

    /** v3.106 打开应用合成条目（name=app_ 前缀标识；audioSet=包名；pkg=null 为空占位） */
    private static PropCatalog.Entry appEntry(String label, String pkg) {
        return new PropCatalog.Entry(
                pkg == null ? "（无可启动应用）" : "应用:" + label,
                pkg == null ? "app_" : "app_" + pkg,
                0, 0, false, null, PropCatalog.DOMAIN_APP, pkg, null);
    }

    /** v3.109 应用枚举共用（打开/关闭两类别同列表，kill=true 产 kill_ 前缀条目） */
    private static void fillAppEntries(Activity act,
                                       ArrayList<PropCatalog.Entry> entries,
                                       ArrayList<String> names, boolean kill) {
        try {
            android.content.pm.PackageManager pm = act.getPackageManager();
            android.content.Intent li = new android.content.Intent(
                    android.content.Intent.ACTION_MAIN)
                    .addCategory(android.content.Intent.CATEGORY_LAUNCHER);
            java.util.List<android.content.pm.ResolveInfo> rl =
                    pm.queryIntentActivities(li, 0);
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (android.content.pm.ResolveInfo ri : rl) {
                String pkg = ri.activityInfo.packageName;
                if (pkg == null || !seen.add(pkg)) {
                    continue; // 同包多入口去重
                }
                String label = String.valueOf(ri.loadLabel(pm));
                entries.add(kill ? killEntry(label, pkg) : appEntry(label, pkg));
                names.add((kill ? "关闭应用:" : "应用:") + label);
            }
        } catch (Throwable t) {
            // 枚举失败留空，下方空占位兜底
        }
        if (entries.isEmpty()) {
            PropCatalog.Entry e = kill ? killEntry(null, null) : appEntry(null, null);
            entries.add(e);
            names.add(kill ? "（无应用）" : "（无可启动应用）");
        }
    }

    /** v3.109 关闭应用合成条目（name=kill_ 前缀标识；audioSet=包名；pkg=null 为空占位） */
    private static PropCatalog.Entry killEntry(String label, String pkg) {
        return new PropCatalog.Entry(
                pkg == null ? "（无应用）" : "关闭应用:" + label,
                pkg == null ? "kill_" : "kill_" + pkg,
                0, 0, false, null, PropCatalog.DOMAIN_APP, pkg, null);
    }

    /**
     * v3.64 动作 -> (合成/真实条目, 类别位) 分类（进入/退出槽回填共用）。
     * catPosOut[0] 带回类别 Spinner 位；返回 null = 无法对位（槽留空）。
     */
    private static PropCatalog.Entry classifyAction(RuleEngine.Action a,
                                                    PropCatalog.Entry[] all, int[] catPosOut) {
        if (RuleEngine.Action.T_TOGGLE.equals(a.type)) {
            catPosOut[0] = 5; // 开关取反
            for (PropCatalog.Entry e : toggleEntries()) {
                if (a.method != null && e.audioSet != null && e.audioSet.equals(a.method)) {
                    return e;
                }
            }
            return null;
        }
        if (RuleEngine.Action.T_STOP.equals(a.type)) {
            catPosOut[0] = 4; // 媒体（合成「停止播放」条目，applyActCat 建列表时追加）
            return new PropCatalog.Entry("[媒]停止播放", "stopplay_",
                    0L, 0, false, null, PropCatalog.DOMAIN_PLAY, null, null);
        }
        if (RuleEngine.Action.T_VAR.equals(a.type)) { // v3.96 变量动作
            catPosOut[0] = 6;
            return varEntry(a.name);
        }
        if (RuleEngine.Action.T_APP.equals(a.type)) { // v3.106 打开应用
            catPosOut[0] = 7;
            return appEntry(a.method, a.method);
        }
        if (RuleEngine.Action.T_KILL.equals(a.type)) { // v3.109 关闭应用
            catPosOut[0] = 8;
            return killEntry(a.method, a.method);
        }
        if (RuleEngine.Action.T_MEDIA.equals(a.type)) {
            // v3.68 媒体控制：按 method 对位 ALL 里的 media 条目（audioSet=method）
            catPosOut[0] = 4; // 媒体
            for (PropCatalog.Entry e : all) {
                if (e.isMediaCtrl() && a.method != null && a.method.equals(e.audioSet)) {
                    return e;
                }
            }
            return null;
        }
        if (RuleEngine.Action.T_PLAY.equals(a.type)) {
            catPosOut[0] = 4; // 媒体
            return findPlayEntry();
        }
        if (RuleEngine.Action.T_SPEAK.equals(a.type)) {
            catPosOut[0] = 4; // 媒体（v1.47 TTS 条目同属媒体类别）
            return findTtsEntry();
        }
        if (RuleEngine.Action.T_AUDIO.equals(a.type)) {
            catPosOut[0] = 3; // 音频
            for (PropCatalog.Entry e : all) {
                if (e.isAudio() && a.method != null && a.method.equals(e.audioSet)) {
                    return e;
                }
            }
            return null;
        }
        PropCatalog.Entry ae = findEntryByVehicle(all, a.propId, a.area);
        catPosOut[0] = (ae != null && PropCatalog.G_ENERGY.equals(PropCatalog.groupOf(ae)))
                ? 2 : 1;
        return ae;
    }

    /**
     * v3.64 条目对位：Entry 未重写 equals（ArrayList.indexOf 是身份比较），
     * 合成条目（toggle_/stopplay_）每次新建对象，必须按 name/prop/area/audioSet 值匹配。
     */
    private static int indexOfEntry(ArrayList<PropCatalog.Entry> list, PropCatalog.Entry target) {
        for (int i = 0; i < list.size(); i++) {
            PropCatalog.Entry e = list.get(i);
            if (e.name == null || target.name == null) {
                continue;
            }
            if (e.name.equals(target.name) && e.propId == target.propId
                    && e.areaId == target.areaId
                    && (target.audioSet == null ? e.audioSet == null
                    : target.audioSet.equals(e.audioSet))) {
                return i;
            }
        }
        return -1;
    }

    /**
     * v1.37 条目选中 -> 同步值输入辅助 UI：
     * 普通条目 = 动态枚举 hint（P6）+ 枚举快选 Spinner；播放条目 = 路径文本输入 + 通道快选。
     * slot<0 表示触发/条件行（无播放条目，不会有通道）。
     */
    private static void applySlotItem(ArrayList<PropCatalog.Entry> entries, int pos,
                                      EditText etVal, Spinner spEnum, String defHint,
                                      Activity act, int slot, int[] slotUsage,
                                      android.widget.Button[] btnBrowses,
                                      android.widget.Button btnCapKey) {
        PropCatalog.Entry e = (pos >= 0 && pos < entries.size()) ? entries.get(pos) : null;
        if (e != null && e.name != null && e.name.startsWith("toggle_")) {
            // v3.63 开关取反条目：开/关值由引擎目标表带出，值框禁用
            etVal.setText("");
            etVal.setEnabled(false);
            etVal.setHint("按一下开、再按一下关（开/关值自动）");
            fillEnumSpinner(spEnum, null, etVal, act);
            return;
        }
        if (e != null && e.name != null && e.name.startsWith("stopplay_")) {
            // v3.64 停止播放条目：无参数，值框禁用
            etVal.setText("");
            etVal.setEnabled(false);
            etVal.setHint("停止循环/单次播放（无参数）");
            fillEnumSpinner(spEnum, null, etVal, act);
            return;
        }
        if (e != null && e.name != null && e.name.startsWith("var_")) {
            if (slot < 0) {
                // v3.99 条件行变量条目（判断变量本身）：值框 = 比较右值（整数 或 @另一变量）
                etVal.setEnabled(true);
                etVal.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
                        | android.text.InputType.TYPE_NUMBER_FLAG_SIGNED);
                etVal.setHint("比较值（整数；填 @变量名=变量与变量比较）");
            } else if (e.audioSet == null) {
                // v3.96 变量条目（动作行）：值框 = 操作数
                etVal.setText("");
                etVal.setEnabled(false);
                etVal.setHint("先到 工作流页→导出/导入→变量管理 新建变量");
            } else {
                etVal.setEnabled(true);
                etVal.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
                        | android.text.InputType.TYPE_NUMBER_FLAG_SIGNED);
                etVal.setHint("操作数：10=设为，+10=加10，-10=减10");
            }
            fillEnumSpinner(spEnum, null, etVal, act);
            return;
        }
        if (e != null && e.isMediaCtrl()) {
            // v3.68 媒体控制条目：无参数，值框禁用
            etVal.setText("");
            etVal.setEnabled(false);
            etVal.setHint("注入标准媒体键，无需填值");
            fillEnumSpinner(spEnum, null, etVal, act);
            return;
        }
        if (e != null && e.isApp()) {
            // v3.106/v3.109 打开/关闭应用条目：包名在 audioSet，无参数，值框禁用
            boolean kill = e.name != null && e.name.startsWith("kill_");
            etVal.setText("");
            etVal.setEnabled(false);
            etVal.setHint(kill ? "am force-stop 杀掉该应用，无需填值"
                    : "monkey 直启该应用，无需填值");
            fillEnumSpinner(spEnum, null, etVal, act);
            return;
        }
        if (e != null && e.isKey()) {
            // v1.43/v1.45 按键条目：显示捕获按钮。
            // 值 = 厂商扫描码（evdev 原始键值，如 780），无标准键名快选，捕获直录
            etVal.setEnabled(true); // v3.63：从「开关取反」切回时恢复值框
            etVal.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
                    | android.text.InputType.TYPE_NUMBER_FLAG_SIGNED);
            if (btnCapKey != null) {
                btnCapKey.setVisibility(android.view.View.VISIBLE);
            }
            etVal.setHint("键值（点「捕获」直录方向盘按键）");
            fillEnumSpinner(spEnum, null, etVal, act);
            return;
        }
        if (btnCapKey != null) {
            btnCapKey.setVisibility(android.view.View.GONE);
        }
        if (e != null && e.isTts()) {
            // v1.47 TTS：值框转为播报文本输入；快选 Spinner 变优先级选择（P0~P3）
            etVal.setEnabled(true); // v3.63：从「开关取反」切回时恢复值框
            etVal.setHint("要播报的文本内容");
            etVal.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                    | android.text.InputType.TYPE_TEXT_VARIATION_NORMAL);
            if (btnBrowses != null) {
                btnBrowses[slot].setVisibility(android.view.View.GONE);
            }
            fillTtsPrioSpinner(spEnum, slotUsage, slot, act);
            return;
        }
        if (e != null && e.isPlay()) {
            // 播放：值框转为文件路径输入；快选 Spinner 变通道选择（媒体/提示）
            // 注意必须 setInputType（会重建软键盘 KeyListener），setRawInputType 不生效——
            // EditText 初始是数字键盘，切文本后 / . 等符号打不出来
            etVal.setEnabled(true); // v3.63：从「开关取反」切回时恢复值框
            etVal.setHint("音频文件完整路径（可手填或点「浏览」选择）");
            etVal.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                    | android.text.InputType.TYPE_TEXT_VARIATION_URI);
            if (btnBrowses != null) {
                btnBrowses[slot].setVisibility(android.view.View.VISIBLE);
            }
            fillUsageSpinner(spEnum, slotUsage, slot, act);
        } else {
            etVal.setEnabled(true); // v3.63：从「开关取反」切回时恢复值框
            etVal.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
                    | android.text.InputType.TYPE_NUMBER_FLAG_SIGNED);
            if (btnBrowses != null) {
                btnBrowses[slot].setVisibility(android.view.View.GONE);
            }
            String hint = (e == null) ? null : PropCatalog.enumHint(e);
            etVal.setHint(hint != null ? defHint + "（" + hint + "）" : defHint);
            fillEnumSpinner(spEnum, e, etVal, act);
        }
    }

    /** 选中条目变化 -> 应用值输入辅助（listener 读实际选中位，免疫陈旧回调；slot<0=触发/条件行）。
     *  btnBrowses=动作槽「浏览」按钮（触发/条件行传 null）；slot>=0 时按播放条目显隐。
     *  btnCapKey=触发行「按键捕获」按钮（仅触发行传，其他 null）；选中按键条目才显示。 */
    private static void bindPropValueUi(Spinner spProp, ArrayList<PropCatalog.Entry> entries,
                                        EditText etVal, Spinner spEnum, String defHint,
                                        Activity act, int slot, int[] slotUsage,
                                        android.widget.Button[] btnBrowses,
                                        android.widget.Button btnCapKey) {
        spProp.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> p, android.view.View v2,
                                       int pos, long id) {
                applySlotItem(entries, spProp.getSelectedItemPosition(),
                        etVal, spEnum, defHint, act, slot, slotUsage, btnBrowses, btnCapKey);
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> p) {
            }
        });
    }

    /**
     * v1.37 播放通道快选：首项「（保持当前）」，其后 媒体(1)/提示(5)。
     * 选中把 usage 写进 slotUsage[slot]（不碰 etVal——那里存的是文件路径）。
     */
    private static void fillUsageSpinner(Spinner spEnum, int[] slotUsage, int slot, Activity act) {
        ArrayList<String> items = new ArrayList<>();
        ArrayList<Integer> values = new ArrayList<>();
        items.add("（保持当前通道）");
        values.add(null);
        items.add("媒体通道(1)");
        values.add(1);
        items.add("提示通道(5)");
        values.add(5);
        spEnum.setAdapter(ad(act, items));
        spEnum.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> p, android.view.View v2,
                                       int pos, long id) {
                if (slot >= 0 && pos > 0 && pos < values.size() && values.get(pos) != null) {
                    slotUsage[slot] = values.get(pos);
                }
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> p) {
            }
        });
        // 反向对位：当前 usage 匹配则选中
        int hit = 0;
        for (int i = 1; i < values.size(); i++) {
            if (slotUsage[slot] == values.get(i)) {
                hit = i;
                break;
            }
        }
        spEnum.setSelection(hit);
    }

    /**
     * v1.47 TTS 优先级快选：首项「（保持当前）」，其后 P0(0)~P3(3)。
     * 选中把优先级写进 slotUsage[slot]（不碰 etVal——那里存的是播报文本）。
     */
    private static void fillTtsPrioSpinner(Spinner spEnum, int[] slotUsage, int slot, Activity act) {
        ArrayList<String> items = new ArrayList<>();
        ArrayList<Integer> values = new ArrayList<>();
        items.add("（保持当前优先级）");
        values.add(null);
        items.add("P0 最高(0)");
        values.add(0);
        items.add("P1(1)");
        values.add(1);
        items.add("P2(2)");
        values.add(2);
        items.add("P3 最低(3)");
        values.add(3);
        spEnum.setAdapter(ad(act, items));
        spEnum.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> p, android.view.View v2,
                                       int pos, long id) {
                if (slot >= 0 && pos > 0 && pos < values.size() && values.get(pos) != null) {
                    slotUsage[slot] = values.get(pos);
                }
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> p) {
            }
        });
        // 反向对位：当前优先级匹配则选中
        int hit = 0;
        for (int i = 1; i < values.size(); i++) {
            if (slotUsage[slot] == values.get(i)) {
                hit = i;
                break;
            }
        }
        spEnum.setSelection(hit);
    }

    /**
     * 用 enumSpec 填充快选 Spinner：首项=「（手输）」，其后「名称(值)」。
     * 选枚举项 -> 填数字进 etVal；填完按 etVal 当前文本反向对位（不匹配停「手输」）。
     * 保存取值永远读 etVal，Spinner 只是快选填充，buildJson 无需感知。
     */
    private static void fillEnumSpinner(Spinner spEnum, PropCatalog.Entry e,
                                        EditText etVal, Activity act) {
        ArrayList<String> items = new ArrayList<>();
        ArrayList<Integer> values = new ArrayList<>();
        items.add("（手输）");
        values.add(null);
        if (e != null && e.enumSpec != null) {
            for (String pair : e.enumSpec.split(",")) {
                int eq = pair.indexOf('=');
                if (eq < 0) {
                    continue;
                }
                try {
                    values.add(Integer.parseInt(pair.substring(0, eq).trim()));
                    items.add(pair.substring(eq + 1).trim()
                            + "(" + pair.substring(0, eq).trim() + ")");
                } catch (Exception ignore) {
                }
            }
        }
        spEnum.setAdapter(ad(act, items));
        spEnum.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> p, android.view.View v2,
                                       int pos, long id) {
                if (pos > 0 && pos < values.size() && values.get(pos) != null) {
                    etVal.setText(String.valueOf(values.get(pos)));
                }
                // pos=0（手输）：不动输入框
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> p) {
            }
        });
        // 反向对位：etVal 已有值（预填/换属性保留）匹配枚举则选中，否则停「手输」
        Integer cur = parseInt(etVal);
        int hit = 0;
        for (int i = 1; i < values.size(); i++) {
            if (cur != null && cur.equals(values.get(i))) {
                hit = i;
                break;
            }
        }
        spEnum.setSelection(hit); // 触发的回调会写回同值或不动，无副作用
    }

    /**
     * 条件行取值：返回选中的 condEntries 下标（0=无条件）。
     * 选中了属性但值无效 -> 提示并返回 -1（中止保存）。
     */
    private static int condIndex(Spinner sp, ArrayList<PropCatalog.Entry> condEntries,
                                 EditText etVal, String which, Activity act) {
        int idx = sp.getSelectedItemPosition();
        if (idx <= 0) {
            return 0; // 无条件
        }
        String t = etVal.getText().toString().trim();
        if (t.startsWith("@")) {
            // v3.96 值引用变量：@变量名 → 条件比较「属性值 与 变量当前值」，跳过整数校验
            if (t.length() < 2) {
                toast(act, which + "变量引用为空（如 @车速阈值）");
                return -1;
            }
            return idx;
        }
        Integer val = parseInt(etVal);
        if (val == null) {
            toast(act, which + "已选属性，值必须是整数（或填 @变量名 引用）");
            return -1;
        }
        return idx;
    }

    // ---------------- 杂项 ----------------

    /** 规则一句话描述（列表副行）：动作序列用 → 步进，延时显示「等Nms」 */
    private static String describe(RuleEngine.Rule r) {
        StringBuilder sb = new StringBuilder("当 ");
        if (r.manual) {
            sb.append("手动触发");
            if (r.pinned) {
                sb.append("（已钉快捷卡）");
            }
        } else {
            sb.append(labelOf(r.trigProp))
                    .append(RuleEngine.opSym(r.trigOp, r.trigValue, r.trigValue2));
        }
        for (RuleEngine.Cond c : r.conds) {
            if (c.lv != null) {
                // v3.99 左值变量：判断变量本身
                sb.append(" 且 变量").append(c.lv).append(RuleEngine.opSym(c.op, c.value, c.value2));
            } else if (c.ref != null) {
                // v3.96 值引用变量：副行显示 @名
                sb.append(" 且 ").append(c.label).append("（与变量 ")
                        .append(c.ref.substring(1)).append(" 比较）");
            } else {
                sb.append(" 且 ").append(c.label)
                        .append(RuleEngine.opSym(c.op, c.value, c.value2));
            }
        }
        sb.append(" → ");
        if (r.bConds != null) { // v3.98 分支规则摘要：IF 条件 ？then动作 ｜ 否则 else动作
            sb.append("IF ");
            for (int i = 0; i < r.bConds.length; i++) {
                if (i > 0) {
                    sb.append(" 且 ");
                }
                RuleEngine.Cond c = r.bConds[i];
                sb.append(c.lv != null ? "变量" + c.lv + RuleEngine.opSym(c.op, c.value, c.value2)
                        : c.ref != null ? c.label + "（与变量" + c.ref.substring(1) + "比较）"
                        : c.label + RuleEngine.opSym(c.op, c.value, c.value2));
            }
            sb.append(" ？ ").append(r.bThen.length > 0 ? actionsDesc(r.bThen) : "（无动作）");
            if (r.bElse.length > 0) {
                sb.append(" ｜ 否则 ").append(actionsDesc(r.bElse));
            }
        } else {
            sb.append(actionsDesc(r.actions));
        }
        if (r.retry > 0) {
            sb.append("（重试×").append(r.retry).append("）");
        }
        if (r.cooldownMs > 0 && !r.manual) {
            sb.append("（冷却").append(cooldownText(r.cooldownMs)).append("）");
        }
        return sb.toString();
    }

    /** 冷却时长展示：整秒显示 s，否则 ms */
    private static String cooldownText(int ms) {
        return (ms % 1000 == 0) ? (ms / 1000) + "s" : ms + "ms";
    }

    /** v3.98 动作数组短描述（规则摘要共用）：步与步之间用 → 连接 */
    private static String actionsDesc(RuleEngine.Action[] list) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.length; i++) {
            if (i > 0) {
                sb.append(" → ");
            }
            sb.append(actionDesc(list[i]));
        }
        return sb.toString();
    }

    /** 单个动作短描述：label=值（车控）/ label=值（音频反查）/ 等Nms（延时）/ 播放路径(通道) */
    private static String actionDesc(RuleEngine.Action a) {
        if (RuleEngine.Action.T_DELAY.equals(a.type)) {
            return "等" + a.ms + "ms";
        }
        if (RuleEngine.Action.T_TOGGLE.equals(a.type)) { // v3.63 开关取反
            RuleEngine.ToggleTarget t = RuleEngine.findToggle(a.method);
            return t == null ? "取反:?" : "取反:「" + t.label + "」";
        }
        if (RuleEngine.Action.T_STOP.equals(a.type)) { // v3.64 停止播放
            return "停止播放";
        }
        if (RuleEngine.Action.T_MEDIA.equals(a.type)) { // v3.68 媒体控制
            return "next".equals(a.method) ? "媒体:下一曲"
                    : "prev".equals(a.method) ? "媒体:上一曲" : "媒体:播放/暂停";
        }
        if (RuleEngine.Action.T_APP.equals(a.type)) { // v3.106 打开应用
            return "打开应用:" + (a.method == null ? "?" : a.method);
        }
        if (RuleEngine.Action.T_KILL.equals(a.type)) { // v3.109 关闭应用
            return "关闭应用:" + (a.method == null ? "?" : a.method);
        }
        if (RuleEngine.Action.T_SPEAK.equals(a.type)) {
            String t = a.path == null ? "?" : a.path;
            if (t.length() > 14) {
                t = t.substring(0, 14) + "…";
            }
            return "播报 \"" + t + "\"(P" + a.usage + ")";
        }
        if (RuleEngine.Action.T_PLAY.equals(a.type)) {
            String p = a.path == null ? "?" : a.path;
            int slash = Math.max(p.lastIndexOf('/'), p.lastIndexOf('\\'));
            if (slash >= 0 && slash < p.length() - 1) {
                p = p.substring(slash + 1);
            }
            return "播放 " + p
                    + (a.usage == 5 ? "(提示)" : "(媒体)")
                    + (a.ms == 1 ? " ∞" : "");
        }
        if (RuleEngine.Action.T_AUDIO.equals(a.type)) {
            for (PropCatalog.Entry e : PropCatalog.all()) {
                if (e.isAudio() && a.method != null && a.method.equals(e.audioSet)) {
                    return e.label + "=" + (a.ref != null ? "@" + a.ref : a.value);
                }
            }
            return (a.method == null ? "?" : a.method) + "="
                    + (a.ref != null ? "@" + a.ref : a.value);
        }
        if (RuleEngine.Action.T_VAR.equals(a.type)) { // v3.96 全局变量
            return "变量:" + a.name
                    + ("add".equals(a.method) ? " +" + a.value
                    : "sub".equals(a.method) ? " -" + a.value
                    : " =" + a.value);
        }
        return labelOf(a.propId) + "=" + (a.ref != null ? "@" + a.ref : a.value);
    }

    /** v3.99 条件回填对位：lv 变量条件找 var_ 条目（变量列表未拉到时直接补条目进数据源与缓存），否则按 propId */
    private static int condBackfillIndex(ArrayList<String> condNames,
                                         ArrayList<PropCatalog.Entry> condEntries,
                                         RuleEngine.Cond c) {
        if (c.lv == null) {
            return findEntryIndex(condEntries, c.prop);
        }
        for (int k = 0; k < condEntries.size(); k++) {
            PropCatalog.Entry e = condEntries.get(k);
            if (e != null && e.name != null && e.name.equals("var_" + c.lv)) {
                return k;
            }
        }
        if (!VAR_CACHE.contains(c.lv)) {
            VAR_CACHE.add(c.lv);
            Collections.sort(VAR_CACHE);
        }
        condNames.add("变量:" + c.lv);
        condEntries.add(varEntry(c.lv));
        return condEntries.size() - 1;
    }

    /** propId -> 注册表显示名（找不到回退 hex） */
    private static String labelOf(long propId) {
        for (PropCatalog.Entry e : PropCatalog.all()) {
            if (e.propId == propId && !e.isAudio()) {
                return e.label;
            }
        }
        return "0x" + Long.toHexString(propId);
    }

    private static int opIndex(String[] ops, String op) {
        String o = RuleEngine.normOp(op);
        for (int i = 0; i < ops.length; i++) {
            if (ops[i].equals(o)) {
                return i;
            }
        }
        return 0;
    }

    private static int findEntryIndex(ArrayList<PropCatalog.Entry> entries, long propId) {
        for (int i = 0; i < entries.size(); i++) {
            PropCatalog.Entry e = entries.get(i);
            if (e != null && e.propId == propId) {
                return i;
            }
        }
        return -1;
    }

    /** v1.37：在注册表里找车控条目（propId 优先精确 area，退回同 propId 首条目） */
    private static PropCatalog.Entry findEntryByVehicle(PropCatalog.Entry[] all,
                                                        long propId, int area) {
        PropCatalog.Entry loose = null;
        for (PropCatalog.Entry e : all) {
            if (!e.isAudio() && !e.isPlay() && !e.isTts() && e.propId == propId) {
                if (e.areaId == area) {
                    return e;
                }
                if (loose == null) {
                    loose = e;
                }
            }
        }
        return loose;
    }

    /** v1.37：媒体域播放条目（注册表里唯一一个 DOMAIN_PLAY 条目） */
    private static PropCatalog.Entry findPlayEntry() {
        for (PropCatalog.Entry e : PropCatalog.all()) {
            if (e.isPlay()) {
                return e;
            }
        }
        return null;
    }

    /** v1.47：TTS 播报条目（注册表里唯一一个 DOMAIN_TTS 条目） */
    private static PropCatalog.Entry findTtsEntry() {
        for (PropCatalog.Entry e : PropCatalog.all()) {
            if (e.isTts()) {
                return e;
            }
        }
        return null;
    }

    private static Integer parseInt(EditText et) {
        try {
            String s = et.getText().toString().trim();
            return s.isEmpty() ? null : Integer.parseInt(s);
        } catch (Exception e) {
            return null;
        }
    }

    private static ArrayAdapter<String> ad(Activity act, ArrayList<String> data) {
        return new ArrayAdapter<>(act, android.R.layout.simple_spinner_dropdown_item, data);
    }

    private static ArrayList<String> arr(String[] src) {
        ArrayList<String> out = new ArrayList<>();
        for (String s : src) out.add(s);
        return out;
    }

    private static void toast(Activity act, String msg) {
        // v3.66：允许后台线程调用（保存结果提示在 rule-ui 线程产生），内部切主线程
        Runnable r = () -> {
            if (act.isFinishing() || act.isDestroyed()) {
                return;
            }
            android.widget.Toast.makeText(act, msg, android.widget.Toast.LENGTH_SHORT).show();
        };
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            r.run();
        } else {
            act.runOnUiThread(r);
        }
    }

    private static void toUi(MainActivity act, String msg) {
        act.runOnUiThread(() -> act.appendLog(msg));
    }

    private static String esc(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
