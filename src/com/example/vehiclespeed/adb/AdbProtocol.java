package com.example.vehiclespeed.adb;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * ADB 私有协议帧层（v1 本地客户端实现，仅用于连接本机 adbd）。
 *
 * 帧格式（小端）：cmd(4) arg0(4) arg1(4) dataLen(4) dataCrc32(4) magic(4) [data]
 * magic = cmd ^ 0xffffffff；命令值为 ASCII 小端编码（CNXN=0x4e584e43 等）。
 * 每收到一个 WRTE 必须回一个 OKAY（流控），否则 adbd 发送窗口会卡死。
 */
public final class AdbProtocol {

    public static final int A_CNXN = cmd("CNXN");
    public static final int A_AUTH = cmd("AUTH");
    public static final int A_OPEN = cmd("OPEN");
    public static final int A_OKAY = cmd("OKAY");
    public static final int A_CLSE = cmd("CLSE");
    public static final int A_WRTE = cmd("WRTE");
    /** Android 11+ adbd secure 模式：要求客户端把当前连接升级为 TLS（v1.49） */
    public static final int A_STLS = cmd("STLS");

    /** 客户端协议版本 0x01000001（v1） */
    public static final int VERSION = 0x01000001;

    public static final int AUTH_TOKEN = 1;
    public static final int AUTH_SIGNATURE = 2;
    public static final int AUTH_PUBLICKEY = 3;

    private static final int MAX_PAYLOAD = 4 * 1024 * 1024;

    private AdbProtocol() {
    }

    /** "CNXN" -> 0x4E584E43（ASCII 小端 u32） */
    private static int cmd(String s) {
        return ((s.charAt(3) & 0xff) << 24) | ((s.charAt(2) & 0xff) << 16)
                | ((s.charAt(1) & 0xff) << 8) | (s.charAt(0) & 0xff);
    }

    /** 调试用：命令值还原为 ASCII 名 */
    public static String cmdName(int cmd) {
        return "" + (char) (cmd & 0xff) + (char) ((cmd >>> 8) & 0xff)
                + (char) ((cmd >>> 16) & 0xff) + (char) ((cmd >>> 24) & 0xff);
    }

    public static final class Frame {
        public int cmd, arg0, arg1;
        public byte[] data;
    }

    public static void write(OutputStream out, int cmd, int arg0, int arg1, byte[] data)
            throws IOException {
        if (data == null) {
            data = new byte[0];
        }
        // ADB 协议 data_check = sum(payload) & 0xffffffff（字节求和，不是 CRC32！）
        // 参考：AOSP adb.h checksum() / Synacktiv ADB protocol 文档
        int check = 0;
        for (byte b : data) {
            check += (b & 0xff);
        }
        ByteBuffer bb = ByteBuffer.allocate(24 + data.length).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(cmd).putInt(arg0).putInt(arg1).putInt(data.length)
                .putInt(check).putInt(cmd ^ 0xffffffff);
        bb.put(data);
        out.write(bb.array());
        out.flush();
    }

    /** 调试：字节组转 hex（诊断非标准帧用） */
    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 3);
        for (byte value : b) {
            sb.append(String.format("%02x ", value));
        }
        return sb.toString().trim();
    }

    public static Frame read(InputStream in) throws IOException {
        byte[] h = readFully(in, 24);
        ByteBuffer bb = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN);
        Frame f = new Frame();
        f.cmd = bb.getInt();
        f.arg0 = bb.getInt();
        f.arg1 = bb.getInt();
        int len = bb.getInt();
        int check = bb.getInt();
        int magic = bb.getInt();
        if ((f.cmd ^ 0xffffffff) != magic) {
            throw new IOException("ADB 帧校验失败 cmd=" + cmdName(f.cmd)
                    + " 原始帧头=[" + hex(h) + "]");
        }
        if (len < 0 || len > MAX_PAYLOAD) {
            throw new IOException("ADB 帧长度异常 " + len + " cmd=" + cmdName(f.cmd)
                    + " 原始帧头=[" + hex(h) + "]");
        }
        f.data = len > 0 ? readFully(in, len) : new byte[0];
        return f;
    }

    private static byte[] readFully(InputStream in, int n) throws IOException {
        byte[] b = new byte[n];
        int off = 0;
        while (off < n) {
            int r = in.read(b, off, n - off);
            if (r < 0) {
                throw new java.io.EOFException("adbd 连接中断");
            }
            off += r;
        }
        return b;
    }
}
