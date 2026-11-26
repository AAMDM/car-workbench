package com.example.vehiclespeed;

/**
 * v2.91 ADB 属性实验（自 MainActivity 机械迁出，逻辑零改动）。
 * GETPROP/SETPROP 实验：判定 app 域 setprop 拉起无线 ADB 的回路可行性。
 */
public final class PropLabPage {

    private PropLabPage() {
    }

// ---------------- v1.57 ADB 属性实验 ----------------

    static String propShow(String v) {
        return (v == null || v.isEmpty()) ? "（空）" : v;
    }

    /** 探测本机端口是否有监听者（TCP 层握手成功即算，不发 ADB 协议） */
    static boolean canConnect(int port) {
        java.net.Socket s = new java.net.Socket();
        try {
            s.connect(new java.net.InetSocketAddress("127.0.0.1", port), 1200);
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
    }

    /** GETPROP：读任意系统属性（app 域可读绝大多数属性） */
    static void runPropGet(MainActivity act) {
        final String name = act.etPropName.getText().toString().trim();
        if (name.isEmpty()) {
            act.log("属性名为空");
            return;
        }
        new Thread(() -> act.log("getprop " + name + " = "
                + propShow(com.example.vehiclespeed.adb.LocalAdbManager.getprop(name))), "prop-get").start();
    }

    /**
     * SETPROP 实验：判定「app 域能否直接 setprop 拉起无线 ADB」。
     * 流程：写前存底 → 双路径写入（SystemProperties 反射 + sh setprop，
     * 后者复刻应用管家 libsu 兜底路径）→ 回读对比 → 轮询观测 TLS adbd 拉起。
     * 三种结局：
     *   A = 写入成功且 service.adb.tls.port 出现/5555 可连 → 回路最短路径成立
     *   B = 写入成功但 adbd 未拉起 → 属性通、触发器不通
     *   C = 回读不变 → SELinux 拒绝（avc denied），回路主打 WRITE_SECURE_SETTINGS
     */
    static void runPropSetExperiment(MainActivity act) {
        final String name = act.etPropName.getText().toString().trim();
        final String value = act.etPropValue.getText().toString().trim();
        if (name.isEmpty()) {
            act.log("属性名为空");
            return;
        }
        new Thread(() -> {
            try {
                propSetExperiment(act, name, value);
            } catch (Throwable t) {
                act.log("实验异常: " + t);
            }
        }, "prop-set").start();
    }

    static void propSetExperiment(MainActivity act, String name, String value) throws Exception {
        act.log("════ ADB 属性实验: " + name + "=" + value + " ════");
        String before = com.example.vehiclespeed.adb.LocalAdbManager.getprop(name);
        act.log("写入前值: " + propShow(before));

        // 路径1：SystemProperties.set 进程内直调（失败静默，唯一判据是回读）
        String r1 = before;
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            sp.getMethod("set", String.class, String.class).invoke(null, name, value);
            r1 = com.example.vehiclespeed.adb.LocalAdbManager.getprop(name);
            act.log("路径1 SystemProperties.set → 回读: " + propShow(r1));
        } catch (Throwable t) {
            act.log("路径1 SystemProperties.set 不可用: " + t.getMessage());
        }

        // 路径2：sh -c setprop（复刻应用管家 libsu 兜底路径 = app 自己身份）
        String r2 = r1;
        int code = -1;
        String err = "";
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"sh", "-c", "setprop " + name + " " + value});
            java.io.BufferedReader er = new java.io.BufferedReader(
                    new java.io.InputStreamReader(p.getErrorStream()));
            String line;
            while ((line = er.readLine()) != null) {
                err = err + (err.isEmpty() ? "" : " | ") + line;
            }
            boolean fin = p.waitFor(3, java.util.concurrent.TimeUnit.SECONDS);
            code = fin ? p.exitValue() : -2;
            p.destroy();
        } catch (Throwable t) {
            err = t.toString();
        }
        r2 = com.example.vehiclespeed.adb.LocalAdbManager.getprop(name);
        act.log("路径2 sh setprop (exit=" + code + (err.isEmpty() ? "" : ", stderr: " + err)
                + ") → 回读: " + propShow(r2));

        boolean written = value.equals(r1) || value.equals(r2);
        if (!written) {
            act.log("★ 结局 C：app 域写入被拒（SELinux avc denied）");
            act.log("  确认: 电脑 adb shell 'logcat -d | grep avc' 应有 denied 记录");
            act.log("  回路主打 WRITE_SECURE_SETTINGS 层（settings 通道）");
            return;
        }
        act.log("✓ 属性写入成功（app 域可写此属性）——观测 TLS adbd 拉起（16s）…");
        boolean isTcpProp = name.contains("tcp.port"); // 对照实验才观测 5555（v1.58：TLS 走随机端口）
        for (int i = 1; i <= 8; i++) {
            Thread.sleep(2000);
            String port = com.example.vehiclespeed.adb.LocalAdbManager.getprop("service.adb.tls.port").trim();
            int pNum = 0;
            try {
                pNum = Integer.parseInt(port);
            } catch (Exception ignored) {
            }
            boolean tlsOk = pNum > 0 && canConnect(pNum);
            boolean p5555 = isTcpProp && canConnect(5555);
            act.log("第" + i + "次: service.adb.tls.port=" + (port.isEmpty() ? "空" : port)
                    + (tlsOk ? "（可连✓）" : "")
                    + (isTcpProp ? " | 5555=" + (p5555 ? "监听✓" : "无") : ""));
            if (tlsOk || p5555) {
                act.log("★ 结局 A：★ 回路成立！App 直接 setprop 即可拉起无线 ADB（无需 root/授权/应用管家）");
                return;
            }
        }
        act.log("★ 结局 B：属性写入成功但 TLS adbd 未拉起（init 触发器不通）");
        act.log("  候选下一步: root 会话 'setprop ctl.start adbd.tls'；或主打 WRITE_SECURE_SETTINGS 层");
        act.log("  另: 重启车机后再 GETPROP 此属性——若仍为 " + value + " 则持久化成立（开机自启候选）");
    }
}
