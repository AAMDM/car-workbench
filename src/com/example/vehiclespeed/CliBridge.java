package com.example.vehiclespeed;

import android.content.Context;

/**
 * IVehicleBridge 的第三个实现：经 Shizuku 的 newProcess() 以 root 身份
 * 直接跑 app_process + HalCli，把 HIDL 调用结果从 stdout 读回。
 *
 * 存在的意义：Shizuku UserService 机制（bindUserService）在部分版本/设备上
 * 拉不起 :vehicle_root（processNameSuffix + ServiceStarter 一条复杂链路），
 * 而 newProcess() 只是一次 exec，链路短得多。
 *
 * 这条通道每调用一次会 fork 一个 root JVM（约 0.5~2s），对 Demo 完全够用；
 * 量产优化可以做成常驻进程 + socket/binder。
 */
public final class CliBridge extends IVehicleBridge.Stub {

    private static final long PROP_DRIVE_MODE = 0x2140062aL;

    private final String apk;

    public CliBridge(Context ctx) {
        this.apk = ctx.getApplicationInfo().sourceDir;
    }

    @Override
    public String getMode() {
        return exec("get", PROP_DRIVE_MODE, 0, 0);
    }

    @Override
    public String setMode(int mode) {
        return exec("set", PROP_DRIVE_MODE, 0, mode);
    }

    @Override
    public String getRawProp(long propId, int areaId) {
        return exec("raw", propId, areaId, 0);
    }

    @Override
    public void destroy() {
        // 一次性命令通道，无进程可销毁
    }

    @Override
    public String info() {
        return exec("info", 0, 0, 0);
    }

    // CLI 通道是一次性 exec 模式（每调用 fork 一个 root JVM），无法承载持续事件流；
    // 订阅必须走 UserService 直调通道。这里如实报错，不做轮询兜底。
    @Override
    public String subscribe(String propsJson, IVehicleEventCallback cb) {
        return "{\"error\":\"root 命令通道不支持订阅（一次性 exec 模式），请用 UserService 直调通道\"}";
    }

    @Override
    public String unsubscribe() {
        return "{\"ok\":true,\"msg\":\"no-sub\"}";
    }

    // CLI 通道未实现泛化写入（HalCli 只有驾驶模式 set），如实报错
    @Override
    public String writeProp(long propId, int areaId, String valuesJson) {
        return "{\"error\":\"root 命令通道不支持泛化写入，请用 UserService 直调通道\"}";
    }

    @Override
    public String audioExec(String op, String arg) {
        return "{\"error\":\"root 命令通道不支持音频域，请用 UserService 直调通道\"}";
    }

    // v1.26 P1：引擎只在 root 常驻进程（UserService）/本地服务内运行，CLI 一次性 exec 无法承载
    @Override
    public String startEngine() {
        return "{\"error\":\"root 命令通道不支持规则引擎，请用 UserService 直调通道\"}";
    }

    @Override
    public String stopEngine() {
        return "{\"error\":\"root 命令通道不支持规则引擎，请用 UserService 直调通道\"}";
    }

    @Override
    public String engineStatus() {
        return "{\"error\":\"root 命令通道不支持规则引擎，请用 UserService 直调通道\"}";
    }

    // v1.27 P2：规则管理同样仅限常驻引擎通道
    @Override
    public String addRule(String ruleJson) {
        return "{\"error\":\"root 命令通道不支持规则管理，请用 UserService 直调通道\"}";
    }

    @Override
    public String removeRule(String name) {
        return "{\"error\":\"root 命令通道不支持规则管理，请用 UserService 直调通道\"}";
    }

    @Override
    public String setRuleEnabled(String name, boolean enabled) {
        return "{\"error\":\"root 命令通道不支持规则管理，请用 UserService 直调通道\"}";
    }

    @Override
    public String listRules() {
        return "{\"error\":\"root 命令通道不支持规则管理，请用 UserService 直调通道\"}";
    }

    @Override
    public String triggerRule(String name) {
        return "{\"error\":\"root 命令通道不支持规则管理，请用 UserService 直调通道\"}";
    }

    // v1.45 按键捕获（引擎 evdev）：root 命令通道不承载，仅 UserService 通道支持
    @Override
    public String startKeyCapture() {
        return "{\"error\":\"root 命令通道不支持按键捕获，请用 UserService 直调通道\"}";
    }

    @Override
    public String stopKeyCapture() {
        return "{\"ok\":true}";
    }

    private String exec(String op, long prop, int area, int val) {
        // app_process 在不同设备上的可用文件名不一致（32/64 位），逐个尝试
        String script =
                "for AP in /system/bin/app_process64 /system/bin/app_process32 /system/bin/app_process; do "
                + "  if [ -x \"$AP\" ]; then "
                + "    \"$AP\" -Djava.class.path='" + apk + "' /system/bin "
                + "        com.example.vehiclespeed.HalCli " + op + " " + prop + " " + area + " " + val
                + "        2>&1; "
                + "    echo \"exit=$?\"; "
                + "    break; "
                + "  fi; "
                + "done";

        ShizukuShell.Result r = ShizukuShell.run(
                new String[]{"/system/bin/sh", "-c", script}, 20000);

        if (!r.ok()) {
            return "{\"error\":" + q("newProcess 调用失败: " + r.error) + "}";
        }

        String all = (r.out != null ? r.out : "") + (r.err != null ? r.err : "");
        String json = lastJsonLine(all);
        if (json != null) return json;
        return "{\"error\":" + q("root 进程无 JSON 输出 exit=" + r.exit + " raw=" + trim(all)) + "}";
    }

    private static String lastJsonLine(String text) {
        String found = null;
        for (String raw : text.split("\n")) {
            String s = raw.trim();
            if (s.startsWith("{") && s.endsWith("}")) {
                found = s;
            }
        }
        return found;
    }

    private static String trim(String s) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() > 200 ? t.substring(0, 200) + "..." : t;
    }

    private static String q(String s) {
        if (s == null) return "\"null\"";
        return "\"" + s.replace("\"", "'").replace("\n", " ") + "\"";
    }

    // v2.51 文件服务：CLI 桥不支持（readdir 被禁的进程内做不了枚举），回退通道走 adb
    @Override
    public String fsFind(String rootsJson, int maxDepth, String extsJson) {
        return "{\"error\":\"cli 桥不支持 fsFind\"}";
    }

    @Override
    public String fsRm(String path, String rootsJson) {
        return "{\"error\":\"cli 桥不支持 fsRm\"}";
    }

    @Override
    public String shell(String cmd) {
        return "{\"error\":\"cli 桥不支持 shell\"}";
    }
}
