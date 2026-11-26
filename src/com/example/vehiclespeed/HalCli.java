package com.example.vehiclespeed;

/**
 * Root 命令行入口 —— 绕开 Shizuku UserService 机制的第三条路。
 *
 * 由 /system/bin/app_process 以 Shizuku server 的身份（adb root 下是 uid 0）
 * 加载本 APK 后执行：
 *   app_process -Djava.class.path=<base.apk> /system/bin \
 *       com.example.vehiclespeed.HalCli get 557844010 0
 *
 * 只在标准输出打印**一行 JSON**，便于上层从 ShizukuShell 读回：
 *   成功: {"mode":3,"label":"舒适"}
 *   失败: {"error":"java.lang.RuntimeException: HAL get status=ACCESS_DENIED(4)"}
 *
 * 注意：这里刻意**不**做"失败就静默用 Mock"的处理 —— 真机上出现 ACCESS_DENIED /
 * NOT_AVAILABLE 必须如实暴露，否则会把假数据当成车速。
 */
public final class HalCli {

    private HalCli() {
    }

    public static void main(String[] args) {
        try {
            String op = args.length > 0 ? args[0] : "get";
            long prop = args.length > 1 ? Long.parseLong(args[1]) : 557844010L;
            int area = args.length > 2 ? Integer.parseInt(args[2]) : 0;
            int mode = args.length > 3 ? Integer.parseInt(args[3]) : 0;

            String line;
            if ("info".equals(op)) {
                StringBuilder sb = new StringBuilder();
                sb.append("{\"uid\":").append(myUid());
                sb.append(",\"pid\":").append(myPid());
                sb.append(",\"hal\":");
                try {
                    // 统一字符串格式：real=HAL 可用；none=设备无此 HAL
                    sb.append(RealVehicleHal.available() ? "\"real\"" : "\"none\"");
                } catch (Throwable t) {
                    sb.append('"').append(String.valueOf(t)).append('"');
                }
                sb.append('}');
                line = sb.toString();
            } else {
                VehicleHal hal = new RealVehicleHal(); // 失败直接抛，绝不用 Mock 兜底
                if ("set".equals(op)) {
                    hal.setDriveMode(mode);
                    line = "{\"set\":" + mode + ",\"label\":" + BridgeBinder.label(mode) + "}";
                } else if ("raw".equals(op)) {
                    line = hal.getRawProp(prop, area);
                } else {
                    int m = hal.getDriveMode();
                    line = "{\"mode\":" + m + ",\"label\":" + BridgeBinder.label(m) + "}";
                }
            }
            System.out.println(line);
            System.out.flush();
        } catch (Throwable t) {
            String msg = String.valueOf(t);
            if (t instanceof java.util.NoSuchElementException) {
                // hwservicemanager 会同步打印 "Cannot find entry <name> in either
                // framework or device VINTF manifest." —— 设备没有这个 HAL，
                // 不是权限问题，别把它当成代码 bug
                msg = "hwservicemanager 中找不到该 HIDL 服务（设备无此 HAL / "
                        + "VINTF manifest 未声明）：NoSuchElementException";
            } else if (t instanceof SecurityException) {
                msg = "SELinux 或 SELinux-域策略拒绝访问 hwbinder：SecurityException " + msg;
            }
            System.out.println("{\"error\":" + quote(msg) + "}");
            System.out.flush();
        }
        // app_process 不会自动退出，必须显式结束
        try {
            Thread.sleep(30);
        } catch (Throwable ignore) {
        }
        System.exit(0);
    }

    private static int myUid() {
        try {
            Class<?> c = Class.forName("android.os.Process");
            java.lang.reflect.Method m = c.getMethod("myUid");
            Object o = m.invoke(null);
            return o instanceof Integer ? (Integer) o : -1;
        } catch (Throwable t) {
            return -1;
        }
    }

    private static int myPid() {
        try {
            Class<?> c = Class.forName("android.os.Process");
            java.lang.reflect.Method m = c.getMethod("myPid");
            Object o = m.invoke(null);
            return o instanceof Integer ? (Integer) o : -1;
        } catch (Throwable t) {
            return -1;
        }
    }

    private static String quote(String s) {
        if (s == null) return "\"null\"";
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': break;
                default: sb.append(c);
            }
        }
        return sb.append('"').toString();
    }
}
