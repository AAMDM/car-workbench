package com.example.vehiclespeed.adb;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import javax.net.ssl.SSLSocket;

/**
 * 内置 ADB 客户端（v1 协议）：CNXN/AUTH 握手 -> shell/本地服务通道。
 *
 * 握手流程：
 *   1. 客户端发 CNXN（版本 0x01000001）
 *   2. adbd 回 AUTH(type=1, 20B token) —— 已授权时直接回 CNXN（ro.adb.secure=0 同）
 *   3. 用 AdbKeys 做 SHA1withRSA 签名回 AUTH(type=2)；校验通过 -> CNXN
 *   4. 校验失败（新密钥）-> adbd 重发新 token -> 客户端回 AUTH(type=3, 公钥载荷)
 *      -> 车机屏弹「允许 USB 调试」授权框 -> 用户允许 -> 同连接回 CNXN
 *
 * v1.49：Android 11+ adbd secure 模式（哪吒 S 出厂状态）会在 CNXN 后回 STLS
 * 要求把明文连接升级为 TLS（电脑 adb 客户端同样自动处理这一步）。本类收到
 * STLS 后回空载荷 STLS(arg0=0x01000000)，再用 AdbKeys.tlsContext() 把当前
 * Socket 包装成 SSLSocket（内置客户端证书 + 信任一切），此后 ADB 协议照旧。
 */
public final class AdbClient implements Closeable {

    /** 进度日志回调（任意线程） */
    public interface Log {
        void log(String s);
    }

    private final String host;
    private final int port;
    private Socket sock;
    private InputStream in;
    private OutputStream out;
    private final Log log;
    private int remoteMax = 4096;
    private int streamSeq = 0;

    private AdbClient(Socket sock, String host, int port, Log log) throws IOException {
        this.sock = sock;
        this.host = host;
        this.port = port;
        this.in = sock.getInputStream();
        this.out = sock.getOutputStream();
        this.log = log;
    }

    /** 连接并完成握手；authTimeoutMs 覆盖「等用户在车机屏点允许」的时长 */
    public static AdbClient connect(String host, int port, Log log, long authTimeoutMs)
            throws IOException {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(host, port), 3000);
        } catch (IOException e) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
            throw e;
        }
        s.setTcpNoDelay(true);
        AdbClient c = new AdbClient(s, host, port, log);
        c.handshake(authTimeoutMs);
        return c;
    }

    private void handshake(long authTimeoutMs) throws IOException {
        // CNXN：maxdata=256KB、banner 与 carhelper 同风格（host::名称\0）。
        // 真车 adbd 对异常 banner 的 CNXN 可能走非标分支（v1.50 实测教训）。
        AdbProtocol.write(out, AdbProtocol.A_CNXN, AdbProtocol.VERSION,
                256 * 1024, "host::vehiclespeed\0".getBytes("UTF-8"));
        boolean signed = false;
        boolean pubkeySent = false;
        boolean tlsUpgraded = false;
        long deadline = System.currentTimeMillis() + authTimeoutMs;
        while (true) {
            long remain = deadline - System.currentTimeMillis();
            if (remain <= 0) {
                throw new IOException(pubkeySent
                        ? "等待授权超时：请在车机屏幕上允许 USB 调试后重试"
                        : "握手超时");
            }
            sock.setSoTimeout((int) Math.min(remain, 5000));
            AdbProtocol.Frame f;
            try {
                f = AdbProtocol.read(in);
            } catch (SocketTimeoutException e) {
                continue;
            }
            if (f.cmd == AdbProtocol.A_CNXN) {
                remoteMax = Math.min(Math.max(1024, f.arg1), 256 * 1024);
                log.log("adbd 握手成功（版本 0x" + Integer.toHexString(f.arg0)
                        + "，TLS " + (tlsUpgraded ? "已启用" : "未启用") + "）");
                return;
            }
            if (f.cmd == AdbProtocol.A_CLSE) {
                throw new IOException("连接被 adbd 关闭（若刚弹过授权框，可能是点了拒绝）");
            }
            if (f.cmd == AdbProtocol.A_STLS) {
                if (tlsUpgraded) {
                    throw new IOException("adbd 异常地重复要求 STLS 升级");
                }
                tlsUpgraded = true;
                // 同意升级：回 STLS 并 echo 设备给的版本 arg0（AOSP adb 客户端行为）
                AdbProtocol.write(out, AdbProtocol.A_STLS,
                        f.arg0 != 0 ? f.arg0 : 0x01000000, 0, null);
                log.log("adbd 要求 TLS（secure 模式，版本 0x" + Integer.toHexString(f.arg0)
                        + "），升级连接…");
                SSLSocket ts;
                try {
                    javax.net.ssl.SSLContext ctx;
                    try {
                        ctx = AdbKeys.tlsContext();
                    } catch (Exception e) {
                        throw new IOException("内置 TLS 证书加载失败: " + e);
                    }
                    ts = (SSLSocket) ctx.getSocketFactory()
                            .createSocket(sock, host, port, true);
                    ts.setUseClientMode(true);
                    ts.setSoTimeout((int) Math.min(remain, 10000));
                    ts.startHandshake();
                } catch (IOException e) {
                    try {
                        sock.close();
                    } catch (IOException ignored) {
                    }
                    throw new IOException("TLS 升级失败（车机拒绝了内置客户端证书）: " + e);
                }
                sock = ts;
                in = ts.getInputStream();
                out = ts.getOutputStream();
                log.log("TLS 升级完成，继续 ADB 认证…");
                continue;
            }
            if (f.cmd == AdbProtocol.A_AUTH && f.arg0 == AdbProtocol.AUTH_TOKEN) {
                if (!signed) {
                    byte[] sig;
                    try {
                        sig = AdbKeys.sign(f.data);
                    } catch (Exception e) {
                        throw new IOException("内置密钥签名失败: " + e);
                    }
                    AdbProtocol.write(out, AdbProtocol.A_AUTH, AdbProtocol.AUTH_SIGNATURE, 0, sig);
                    signed = true;
                    log.log("已提交密钥签名，等待 adbd 校验…");
                } else {
                    // 签名被拒（新密钥）：提交公钥触发车机授权框
                    byte[] pub;
                    try {
                        pub = AdbKeys.publicKeyPayload("vehiclespeed");
                    } catch (Exception e) {
                        throw new IOException("内置公钥编码失败: " + e);
                    }
                    AdbProtocol.write(out, AdbProtocol.A_AUTH, AdbProtocol.AUTH_PUBLICKEY, 0, pub);
                    if (!pubkeySent) {
                        pubkeySent = true;
                        log.log("★ 新密钥：请在车机屏幕弹出的调试授权框点【允许】"
                                + "（一次即可，卸载重装本 App 也不用再点）");
                    }
                }
                continue;
            }
            throw new IOException("握手阶段收到意外帧 " + AdbProtocol.cmdName(f.cmd)
                    + (tlsUpgraded ? "" : "（可能 adbd 处于未支持的连接模式）"));
        }
    }

    /** 执行 shell 命令，收集 stdout+stderr 混合流直到会话关闭 */
    public String shell(String cmd, long timeoutMs) throws IOException {
        return session("shell:" + cmd, timeoutMs);
    }

    /** 打开任意本地服务（如 "root:"），收集输出直到会话关闭 */
    public String service(String name, long timeoutMs) throws IOException {
        return session(name, timeoutMs);
    }

    /** adbd 拒绝流（OPEN 后直接 CLSE）——瞬时退出的 shell 命令在部分 adbd 上会触发竞态 */
    private static class ServiceRejectedException extends IOException {
        ServiceRejectedException(String msg) {
            super(msg);
        }
    }

    /** 会话执行，被拒时自动重试一次（adbd 秒退竞态的容错） */
    private String session(String service, long timeoutMs) throws IOException {
        IOException last = null;
        for (int attempt = 1; attempt <= 2; attempt++) {
            try {
                return sessionOnce(service, timeoutMs);
            } catch (ServiceRejectedException e) {
                last = e;
                try {
                    Thread.sleep(300);
                } catch (InterruptedException ignored) {
                }
            }
        }
        throw last;
    }

    private String sessionOnce(String service, long timeoutMs) throws IOException {
        int localId = ++streamSeq;
        byte[] payload = (service + "\0").getBytes("UTF-8");
        if (payload.length > remoteMax) {
            throw new IOException("命令超过 adbd 载荷上限");
        }
        AdbProtocol.write(out, AdbProtocol.A_OPEN, localId, 0, payload);
        long deadline = System.currentTimeMillis() + timeoutMs;
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        boolean opened = false;
        int remoteId = 0;
        int stale = 0;
        try {
            while (true) {
                long remain = deadline - System.currentTimeMillis();
                if (remain <= 0) {
                    throw new IOException("adb 会话超时: " + service);
                }
                sock.setSoTimeout((int) Math.min(remain, 3000));
                AdbProtocol.Frame f;
                try {
                    f = AdbProtocol.read(in);
                } catch (SocketTimeoutException e) {
                    continue;
                }
                if (f.cmd == AdbProtocol.A_OKAY) {
                    // 只认本流的 OKAY（arg1 回显客户端 localId）
                    if (f.arg1 == localId) {
                        opened = true;
                        remoteId = f.arg0;
                    }
                    continue;
                }
                if (f.cmd == AdbProtocol.A_WRTE) {
                    if (f.arg1 != localId) {
                        continue; // 旧流滞留数据，丢弃
                    }
                    buf.write(f.data, 0, f.data.length);
                    // 流控：每个 WRTE 必须回 OKAY
                    AdbProtocol.write(out, AdbProtocol.A_OKAY, localId, f.arg0, null);
                    continue;
                }
                if (f.cmd == AdbProtocol.A_CLSE) {
                    if (!opened) {
                        // arg1 不是本流 -> 是上一个流的滞留关闭帧（adbd 对已关流的补发确认），排空
                        if (f.arg1 != localId && stale < 8) {
                            stale++;
                            continue;
                        }
                        throw new ServiceRejectedException("adb 服务被拒绝: " + service
                                + "（CLSE arg0=" + f.arg0 + " arg1=" + f.arg1 + "）");
                    }
                    break;
                }
                throw new IOException("adb 会话中断（adbd 重启或掉线）");
            }
        } finally {
            // 礼貌关闭本地流（与 carhelper 一致）：部分魔改 adbd 对未关闭流
            // 占位计数，不回 CLSE 会导致同连接后续流被拒
            if (opened) {
                try {
                    AdbProtocol.write(out, AdbProtocol.A_CLSE, localId, remoteId, null);
                } catch (IOException ignored) {
                }
            }
        }
        return buf.toString("UTF-8");
    }

    @Override
    public void close() throws IOException {
        try {
            sock.close();
        } catch (IOException ignored) {
        }
    }
}
