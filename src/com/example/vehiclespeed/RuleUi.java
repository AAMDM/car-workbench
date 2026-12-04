package com.example.vehiclespeed;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.TextUtils;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * P4 规则编辑器（对话框流，不占主界面）：
 *   规则列表 -> 点条目（启停/编辑/删除）或「新建规则」 -> 编辑对话框
 *   触发：属性 + 比较符（等于/不等于/大于/小于/区间）+ 值（区间两个值）
 *   条件：两行，各为 属性 + 比较符（等于/不等于/大于/小于）+ 值，全 AND
 *   动作：三槽按序执行（P4），每槽 = 可选延时(ms) + 可选写入（车控/音频条目 + 写入值）；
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
        final Spinner spCond1 = v.findViewById(R.id.spCond1);
        final Spinner spCondOp1 = v.findViewById(R.id.spCondOp1);
        final EditText etCondVal1 = v.findViewById(R.id.etCondVal1);
        final Spinner spCond2 = v.findViewById(R.id.spCond2);
        final Spinner spCondOp2 = v.findViewById(R.id.spCondOp2);
        final EditText etCondVal2 = v.findViewById(R.id.etCondVal2);
        // 动作三槽（每槽：槽前延时 + 类别 + 目标 + 写入值）+ 重试次数（P4）
        final EditText[] etDelays = {v.findViewById(R.id.etDelay1),
                v.findViewById(R.id.etDelay2), v.findViewById(R.id.etDelay3)};
        final Spinner[] spActCats = {v.findViewById(R.id.spActCat1),
                v.findViewById(R.id.spActCat2), v.findViewById(R.id.spActCat3)};
        final Spinner[] spActs = {v.findViewById(R.id.spAct1),
                v.findViewById(R.id.spAct2), v.findViewById(R.id.spAct3)};
        final EditText[] etActVals = {v.findViewById(R.id.etActVal1),
                v.findViewById(R.id.etActVal2), v.findViewById(R.id.etActVal3)};
        final EditText etRetry = v.findViewById(R.id.etRetry);
        final EditText etCooldown = v.findViewById(R.id.etCooldown);
        // UI-1：6 个值输入位置的枚举快选 Spinner（有 enumSpec 的属性选择即填值）
        final Spinner spTrigEnum = v.findViewById(R.id.spTrigEnum);
        final Spinner spCondEnum1 = v.findViewById(R.id.spCondEnum1);
        final Spinner spCondEnum2 = v.findViewById(R.id.spCondEnum2);
        final Spinner[] spEnums = {v.findViewById(R.id.spActEnum1),
                v.findViewById(R.id.spActEnum2), v.findViewById(R.id.spActEnum3)};
        // v1.41：播放槽「浏览」按钮（选中播放条目才显示），点击弹文件浏览器回填路径
        final android.widget.Button[] btnBrowses = {v.findViewById(R.id.btnBrowse1),
                v.findViewById(R.id.btnBrowse2), v.findViewById(R.id.btnBrowse3)};
        for (int i = 0; i < btnBrowses.length; i++) {
            final int slot = i;
            btnBrowses[i].setOnClickListener(v2 -> FilePicker.pick(act, etActVals[slot]));
        }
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

        // ---- v1.37 分类联动数据：触发与动作槽的条目列表按类别动态重建 ----
        // 触发类别：0=车辆控制 1=能量状态 2=按键 3=手动触发（初始 -1：保证首次 apply 不被防抖跳过）
        final int TRIG_MANUAL = 3;
        final int[] lastTrigCat = {-1};
        // 动作槽类别：0=（无）1=车辆控制 2=能量状态 3=音频 4=媒体（初始 -1 同上）
        final int[] lastActCat = {-1, -1, -1};
        // 每槽当前条目列表（applyActCat 重建内容，引用不变供 listener 读取）
        final ArrayList<PropCatalog.Entry>[] slotEntries = new ArrayList[]{
                new ArrayList<PropCatalog.Entry>(), new ArrayList<PropCatalog.Entry>(),
                new ArrayList<PropCatalog.Entry>()};
        // 播放槽的通道（1=媒体 5=提示）
        final int[] slotUsage = {1, 1, 1};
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

        spTrigCat.setAdapter(ad(act, arr(new String[]{
                PropCatalog.G_VEH, PropCatalog.G_ENERGY, PropCatalog.G_KEY, "手动触发"})));
        spTrigOp.setAdapter(ad(act, arr(OP_LABELS)));
        spCond1.setAdapter(ad(act, condNames));
        spCondOp1.setAdapter(ad(act, arr(COND_OP_LABELS)));
        spCond2.setAdapter(ad(act, condNames));
        spCondOp2.setAdapter(ad(act, arr(COND_OP_LABELS)));
        for (Spinner sp : spActCats) {
            sp.setAdapter(ad(act, arr(new String[]{
                    "（无）", PropCatalog.G_VEH, PropCatalog.G_ENERGY,
                    PropCatalog.G_AUDIO, PropCatalog.G_MEDIA, "开关取反"})));
        }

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

        // 动作槽类别切换：重建该槽条目列表（（无）=跳过此槽）
        for (int i = 0; i < spActCats.length; i++) {
            final int slot = i;
            applyActCat(act, slot, spActCats[slot].getSelectedItemPosition(), lastActCat,
                    slotEntries, spActs);
            spActCats[slot].setOnItemSelectedListener(
                    new android.widget.AdapterView.OnItemSelectedListener() {
                        @Override
                        public void onItemSelected(android.widget.AdapterView<?> p,
                                                   android.view.View v2, int pos, long id) {
                            applyActCat(act, slot, spActCats[slot].getSelectedItemPosition(),
                                    lastActCat, slotEntries, spActs);
                        }

                        @Override
                        public void onNothingSelected(android.widget.AdapterView<?> p) {
                        }
                    });
        }

        // P6+UI-1 打磨：选中条目变化 -> 更新 hint + 重建快选 Spinner（播放条目=路径+通道模式）
        // v1.43：触发行额外传「按键捕获」按钮（按键条目才显示）
        bindPropValueUi(spTrig, trigEntries, etTrigVal, spTrigEnum, "触发值1", act,
                -1, null, null, btnCapKey);
        bindPropValueUi(spCond1, condEntries, etCondVal1, spCondEnum1, "条件1的值", act,
                -1, null, null, null);
        bindPropValueUi(spCond2, condEntries, etCondVal2, spCondEnum2, "条件2的值", act,
                -1, null, null, null);
        for (int i = 0; i < spActs.length; i++) {
            String defHint = i == 0 ? "动作1写入值" : "动作" + (i + 1) + "写入值";
            bindPropValueUi(spActs[i], slotEntries[i], etActVals[i], spEnums[i], defHint, act,
                    i, slotUsage, btnBrowses, null);
        }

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
                applyTrigCat(act, catPos, lastTrigCat, trigEntries, spTrig, trigPropBox, rowPinned);
                int ti = trigEntries.indexOf(te);
                if (ti >= 0) spTrig.setSelection(ti);
                spTrigOp.setSelection(opIndex(OPS, edit.trigOp));
                if ("range".equals(edit.trigOp)) {
                    etTrigVal2.setText(String.valueOf(edit.trigValue2));
                }
            }
            if (edit.conds.length > 0) {
                RuleEngine.Cond c1 = edit.conds[0];
                int c1i = findEntryIndex(condEntries, c1.prop);
                if (c1i >= 0) spCond1.setSelection(c1i);
                spCondOp1.setSelection(opIndex(COND_OPS, c1.op));
                etCondVal1.setText(String.valueOf(c1.value));
            }
            if (edit.conds.length > 1) {
                RuleEngine.Cond c2 = edit.conds[1];
                int c2i = findEntryIndex(condEntries, c2.prop);
                if (c2i >= 0) spCond2.setSelection(c2i);
                spCondOp2.setSelection(opIndex(COND_OPS, c2.op));
                etCondVal2.setText(String.valueOf(c2.value));
            }
            // 动作序列回填（P4+P5）：delay 归属当前槽的「槽前延时」，写入动作回填当前槽后前进一格
            //   [delay500, 写A, delay300, 写B] -> 槽1(延时500,写A) 槽2(延时300,写B)
            // v1.37：按动作类型先定类别（车辆/能量/音频/媒体），再在类别条目里对位
            int slot = 0;
            boolean truncated = false;
            for (RuleEngine.Action a : edit.actions) {
                if (slot >= spActs.length) {
                    truncated = true;
                    break;
                }
                if (RuleEngine.Action.T_DELAY.equals(a.type)) {
                    etDelays[slot].setText(String.valueOf(a.ms));
                    continue;
                }
                int catPos;
                PropCatalog.Entry ae;
                if (RuleEngine.Action.T_TOGGLE.equals(a.type)) {
                    // v3.63 开关取反：类别 5，按目标 id 对位合成条目
                    catPos = 5;
                    ae = null;
                    for (PropCatalog.Entry e : toggleEntries()) {
                        if (a.method != null && e.audioSet != null
                                && e.audioSet.equals(a.method)) {
                            ae = e;
                            break;
                        }
                    }
                } else if (RuleEngine.Action.T_PLAY.equals(a.type)) {
                    catPos = 4; // 媒体
                    ae = findPlayEntry();
                } else if (RuleEngine.Action.T_SPEAK.equals(a.type)) {
                    catPos = 4; // 媒体（v1.47 TTS 条目同属媒体类别）
                    ae = findTtsEntry();
                } else if (RuleEngine.Action.T_AUDIO.equals(a.type)) {
                    catPos = 3; // 音频
                    ae = null;
                    for (PropCatalog.Entry e : all) {
                        if (e.isAudio() && a.method != null && a.method.equals(e.audioSet)) {
                            ae = e;
                            break;
                        }
                    }
                } else {
                    ae = findEntryByVehicle(all, a.propId, a.area);
                    catPos = (ae != null && PropCatalog.G_ENERGY.equals(PropCatalog.groupOf(ae)))
                            ? 2 : 1;
                }
                if (ae != null) {
                    spActCats[slot].setSelection(catPos);
                    applyActCat(act, slot, catPos, lastActCat, slotEntries, spActs);
                    int ai = slotEntries[slot].indexOf(ae);
                    if (ai >= 0) {
                        spActs[slot].setSelection(ai);
                    }
                    if (RuleEngine.Action.T_PLAY.equals(a.type)) {
                        etActVals[slot].setText(a.path);
                        slotUsage[slot] = a.usage > 0 ? a.usage : 1;
                    } else if (RuleEngine.Action.T_SPEAK.equals(a.type)) {
                        // TTS：path 字段复用存文本、usage 字段复用存优先级（v1.47）
                        etActVals[slot].setText(a.path);
                        slotUsage[slot] = (a.usage >= 0 && a.usage <= 3) ? a.usage : 1;
                    } else if (!RuleEngine.Action.T_TOGGLE.equals(a.type)) {
                        // v3.63 toggle：值由目标表带出，值框由 applySlotItem 禁用清空
                        etActVals[slot].setText(String.valueOf(a.value));
                    } else {
                        etActVals[slot].setText("");
                    }
                    // 同步刷新该槽值输入辅助（hint/输入类型/快选），不等异步回调
                    applySlotItem(slotEntries[slot], Math.max(0, spActs[slot]
                                    .getSelectedItemPosition()), etActVals[slot], spEnums[slot],
                            "动作" + (slot + 1) + "写入值", act, slot, slotUsage, btnBrowses,
                            null);
                }
                slot++;
            }
            if (truncated) {
                toast(act, "该规则动作超过编辑器 3 槽容量，超出部分未回填，保存将丢失");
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
                    String json = buildJson(trigEntries, condEntries, slotEntries,
                            spTrigCat, lastTrigCat, cbPinned,
                            spTrig, spTrigOp, etTrigVal, etTrigVal2,
                            spCond1, spCondOp1, etCondVal1,
                            spCond2, spCondOp2, etCondVal2,
                            etDelays, spActs, etActVals, etRetry, etCooldown, etName, act,
                            lastActCat, slotUsage);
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

    /** 实际执行保存（UI-1 从保存回调抽出，覆盖确认与直接保存共用） */
    private static void doSave(MainActivity act, IVehicleBridge bridge, String ruleJson) {
        EX.execute(() -> {
            String res;
            try {
                res = bridge.addRule(ruleJson);
            } catch (Throwable t) {
                toUi(act, "保存失败: " + t.getMessage());
                return;
            }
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

    /** 校验输入并拼规则 JSON；校验失败弹 Toast 并返回 null（v1.37：手动触发 + 分类联动 + 播放动作） */
    private static String buildJson(ArrayList<PropCatalog.Entry> trigEntries,
                                    ArrayList<PropCatalog.Entry> condEntries,
                                    ArrayList<PropCatalog.Entry>[] slotEntries,
                                    Spinner spTrigCat, int[] lastTrigCat,
                                    android.widget.CheckBox cbPinned,
                                    Spinner spTrig, Spinner spTrigOp,
                                    EditText etTrigVal, EditText etTrigVal2,
                                    Spinner spCond1, Spinner spCondOp1, EditText etCondVal1,
                                    Spinner spCond2, Spinner spCondOp2, EditText etCondVal2,
                                    EditText[] etDelays, Spinner[] spActs, EditText[] etActVals,
                                    EditText etRetry, EditText etCooldown,
                                    EditText etName, Activity act,
                                    int[] lastActCat, int[] slotUsage) {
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

        // 条件：两行，选了属性且填了值才纳入
        StringBuilder conds = new StringBuilder();
        int c1 = condIndex(spCond1, condEntries, etCondVal1, "条件1", act);
        if (c1 < 0) return null;
        if (c1 > 0) {
            PropCatalog.Entry ce = condEntries.get(c1);
            conds.append("{\"label\":\"").append(esc(ce.label))
                    .append("\",\"prop\":").append(ce.propId)
                    .append(",\"op\":\"").append(COND_OPS[Math.max(0, spCondOp1.getSelectedItemPosition())])
                    .append("\",\"value\":").append(Integer.parseInt(etCondVal1.getText().toString().trim()))
                    .append(",\"value2\":0}");
        }
        int c2 = condIndex(spCond2, condEntries, etCondVal2, "条件2", act);
        if (c2 < 0) return null;
        if (c2 > 0) {
            if (conds.length() > 0) conds.append(',');
            PropCatalog.Entry ce = condEntries.get(c2);
            conds.append("{\"label\":\"").append(esc(ce.label))
                    .append("\",\"prop\":").append(ce.propId)
                    .append(",\"op\":\"").append(COND_OPS[Math.max(0, spCondOp2.getSelectedItemPosition())])
                    .append("\",\"value\":").append(Integer.parseInt(etCondVal2.getText().toString().trim()))
                    .append(",\"value2\":0}");
        }

        // 动作三槽（P4+P5+P37）：每槽先取延时（>0 输出 delay 动作）；
        // 类别（无）跳过；播放条目输出 type=play（路径+通道），音频条目走 audio 域，其余写车控属性
        StringBuilder actions = new StringBuilder();
        int added = 0;
        for (int i = 0; i < spActs.length; i++) {
            Integer delayMs = parseInt(etDelays[i]);
            if (delayMs != null && delayMs > 0) {
                int ms = Math.min(delayMs, MAX_DELAY_MS);
                if (added > 0) actions.append(',');
                actions.append("{\"type\":\"delay\",\"ms\":").append(ms).append('}');
                added++;
            }
            if (lastActCat[i] == 0) {
                continue; // （无）槽：类别未选，跳过
            }
            int ai = spActs[i].getSelectedItemPosition();
            if (ai < 0 || ai >= slotEntries[i].size()) {
                continue;
            }
            PropCatalog.Entry ae = slotEntries[i].get(ai);
            if (ae.name != null && ae.name.startsWith("toggle_")) {
                // v3.63 开关取反：目标 id 在 audioSet；开/关值引擎侧目标表带出
                if (added > 0) actions.append(',');
                actions.append("{\"type\":\"toggle\",\"target\":\"").append(esc(ae.audioSet))
                        .append("\",\"ms\":1000}");
                added++;
            } else if (ae.isTts()) {
                // v1.47 TTS：etVal 存的是播报文本，优先级在 slotUsage[i]
                String text = etActVals[i].getText().toString().trim();
                if (text.isEmpty()) {
                    toast(act, "动作" + (i + 1) + "已选TTS语音播报，需要填写播报文本");
                    return null;
                }
                if (added > 0) actions.append(',');
                int prio = Math.max(0, Math.min(3, slotUsage[i]));
                actions.append("{\"type\":\"speak\",\"text\":\"").append(esc(text))
                        .append("\",\"prio\":").append(prio).append('}');
                added++;
            } else if (ae.isPlay()) {
                // 播放：etVal 存的是文件路径，通道在 slotUsage[i]
                String path = etActVals[i].getText().toString().trim();
                if (path.isEmpty()) {
                    toast(act, "动作" + (i + 1) + "已选本地播放音频，需要填写文件完整路径");
                    return null;
                }
                if (added > 0) actions.append(',');
                actions.append("{\"type\":\"play\",\"path\":\"").append(esc(path))
                        .append("\",\"usage\":").append(slotUsage[i]).append('}');
                added++;
            } else {
                Integer val = parseInt(etActVals[i]);
                if (val == null) {
                    toast(act, "动作" + (i + 1) + "已选条目，写入值必须是整数");
                    return null;
                }
                if (added > 0) actions.append(',');
                if (ae.isAudio()) {
                    actions.append("{\"type\":\"audio\",\"method\":\"").append(esc(ae.audioSet))
                            .append("\",\"value\":").append(val).append('}');
                } else {
                    actions.append("{\"type\":\"vehicle\",\"prop\":").append(ae.propId)
                            .append(",\"area\":").append(ae.areaId)
                            .append(",\"value\":").append(val).append('}');
                }
                added++;
            }
        }
        if (added == 0) {
            toast(act, "至少需要配置一个动作（延时、写入、播放或播报）");
            return null;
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
                + ",\"conds\":[" + conds + "]"
                + ",\"actions\":[" + actions + "]}";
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
     * v1.37 动作槽类别切换（状态驱动 + 幂等）：重建该槽条目列表。
     * @param pos 0=（无）1=车辆控制 2=能量状态 3=音频 4=媒体 5=开关取反；lastActCat[slot] 初始须为 -1
     */
    private static void applyActCat(Activity act, int slot, int pos, int[] lastActCat,
                                    ArrayList<PropCatalog.Entry>[] slotEntries, Spinner[] spActs) {
        if (pos < 0) pos = 0;
        if (pos == lastActCat[slot]) {
            return; // 防抖
        }
        lastActCat[slot] = pos;
        ArrayList<String> names = new ArrayList<>();
        slotEntries[slot].clear();
        if (pos == 0) {
            names.add("（无）");
        } else if (pos == 5) { // v3.63 开关取反目标（合成条目，audioSet 携带目标 id）
            for (PropCatalog.Entry e : toggleEntries()) {
                slotEntries[slot].add(e);
                names.add(e.label);
            }
        } else {
            String want = pos == 1 ? PropCatalog.G_VEH
                    : pos == 2 ? PropCatalog.G_ENERGY
                    : pos == 3 ? PropCatalog.G_AUDIO : PropCatalog.G_MEDIA;
            for (PropCatalog.Entry e : PropCatalog.all()) {
                if (want.equals(PropCatalog.groupOf(e))) {
                    slotEntries[slot].add(e);
                    names.add(e.label + (e.isAudio() || e.isPlay() ? "" : " [" + e.hex() + "]"));
                }
            }
        }
        spActs[slot].setAdapter(ad(act, names));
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
        Integer val = parseInt(etVal);
        if (val == null) {
            toast(act, which + "已选属性，值必须是整数");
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
            sb.append(" 且 ").append(c.label).append(RuleEngine.opSym(c.op, c.value, c.value2));
        }
        sb.append(" → ");
        for (int i = 0; i < r.actions.length; i++) {
            if (i > 0) sb.append(" → ");
            sb.append(actionDesc(r.actions[i]));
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

    /** 单个动作短描述：label=值（车控）/ label=值（音频反查）/ 等Nms（延时）/ 播放路径(通道) */
    private static String actionDesc(RuleEngine.Action a) {
        if (RuleEngine.Action.T_DELAY.equals(a.type)) {
            return "等" + a.ms + "ms";
        }
        if (RuleEngine.Action.T_TOGGLE.equals(a.type)) { // v3.63 开关取反
            RuleEngine.ToggleTarget t = RuleEngine.findToggle(a.method);
            return t == null ? "取反:?" : "取反:「" + t.label + "」";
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
                    + (a.usage == 5 ? "(提示)" : "(媒体)");
        }
        if (RuleEngine.Action.T_AUDIO.equals(a.type)) {
            for (PropCatalog.Entry e : PropCatalog.all()) {
                if (e.isAudio() && a.method != null && a.method.equals(e.audioSet)) {
                    return e.label + "=" + a.value;
                }
            }
            return (a.method == null ? "?" : a.method) + "=" + a.value;
        }
        return labelOf(a.propId) + "=" + a.value;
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
        android.widget.Toast.makeText(act, msg, android.widget.Toast.LENGTH_SHORT).show();
    }

    private static void toUi(MainActivity act, String msg) {
        act.runOnUiThread(() -> act.appendLog(msg));
    }

    private static String esc(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
