package com.example.vehiclespeed;

import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;

import java.io.FileInputStream;
import java.io.InputStream;

import moe.shizuku.server.IRemoteProcess;
import moe.shizuku.server.IShizukuService;
import rikka.shizuku.Shizuku;

/**
 * 通过 Shizuku server 的 IShizukuService.newProcess() 以 Shizuku server 的身份
 * （adb root 启动的 server => uid 0 / root）执行 shell 命令，并把 stdout/stderr
 * 原样读回 App。
 *
 * 这是本 Demo 的"自取证"通道：以前判断 :vehicle_root 进程到底有没有被拉起，
 * 只能让用户去 adb logcat；现在 App 自己就能把
 * ServiceStarter / UserService.create() 的真实报错抓出来，直接显示在日志区。
 *
 * 注意：newProcess() 由 server 侧 fork/exec 一个进程（不是 su），
 * 返回的 IRemoteProcess 通过 ParcelFileDescriptor 暴露三个流。
 */
public final class ShizukuShell {

    public static final class Result {
        /** 进程退出码，-1 表示没拿到 */
        public int exit = -1;
        public String out = "";
        public String err = "";
        /** 调用层面的错误（非命令本身失败）；null 表示调用成功 */
        public String error = null;

        public boolean ok() {
            return error == null;
        }
    }

    private ShizukuShell() {
    }

    /**
     * @param cmd        argv，建议用 /system/bin/sh -c "..." 以获得管道/重定向能力
     * @param timeoutMs  等待进程结束的最长时间（毫秒）
     */
    public static Result run(String[] cmd, long timeoutMs) {
        Result r = new Result();
        try {
            IBinder binder = Shizuku.getBinder();
            if (binder == null) {
                r.error = "Shizuku.getBinder()=null（server 未运行 / binder 未送达本 App）";
                return r;
            }
            IShizukuService service = IShizukuService.Stub.asInterface(binder);
            if (service == null) {
                r.error = "IShizukuService.Stub.asInterface()=null";
                return r;
            }

            IRemoteProcess proc = service.newProcess(cmd, null, null);
            if (proc == null) {
                r.error = "newProcess() 返回 null（服务端拒绝）";
                return r;
            }

            StringBuilder so = new StringBuilder();
            StringBuilder se = new StringBuilder();
            Thread t1 = new Thread(() -> drain(proc, false, so), "shz-out");
            Thread t2 = new Thread(() -> drain(proc, true, se), "shz-err");
            t1.start();
            t2.start();

            boolean ended;
            try {
                ended = proc.waitForTimeout(timeoutMs, null);
            } catch (Throwable ignore) {
                ended = false;
            }

            joinQuietly(t1, 4000);
            joinQuietly(t2, 4000);

            try {
                r.exit = ended ? proc.exitValue() : -1;
            } catch (Throwable ignore) {
                r.exit = -1;
            }
            r.out = so.toString();
            r.err = se.toString();
        } catch (SecurityException se) {
            r.error = "SecurityException：服务端拒绝 newProcess -> " + se.getMessage();
        } catch (RemoteException re) {
            r.error = "RemoteException: " + re.getMessage();
        } catch (Throwable t) {
            r.error = t.getClass().getSimpleName() + ": " + t.getMessage();
        }
        return r;
    }

    private static void joinQuietly(Thread t, long ms) {
        try {
            t.join(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void drain(IRemoteProcess proc, boolean error, StringBuilder sink) {
        ParcelFileDescriptor pfd = null;
        try {
            pfd = error ? proc.getErrorStream() : proc.getInputStream();
            if (pfd == null) return;
            InputStream in = new FileInputStream(pfd.getFileDescriptor());
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                sink.append(new String(buf, 0, n, "UTF-8"));
            }
            try {
                in.close();
            } catch (Throwable ignore) {
            }
        } catch (Throwable ignore) {
            // 对端关闭 / 读取中断都属于正常收尾
        } finally {
            if (pfd != null) {
                try {
                    pfd.close();
                } catch (Throwable ignore) {
                }
            }
        }
    }
}
