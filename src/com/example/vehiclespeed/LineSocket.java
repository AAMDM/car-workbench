package com.example.vehiclespeed;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;

/**
 * JSON 行协议 socket 封装（v1.48 引擎 <-> App 共用）。
 * 每条消息一行 UTF-8 文本，'\n' 结尾（org.json 序列化保证字符串内不含裸换行）。
 * 契约：readLine 只允许唯一的读线程调用；writeLine 可多线程（内部加锁）。
 */
public final class LineSocket implements Closeable {

    private static final int MAX_LINE = 4 * 1024 * 1024;

    private final Socket sock;
    private final BufferedInputStream in;
    private final OutputStream out;

    public LineSocket(Socket sock) throws IOException {
        this.sock = sock;
        this.in = new BufferedInputStream(sock.getInputStream(), 16384);
        this.out = sock.getOutputStream();
    }

    public Socket sock() {
        return sock;
    }

    /** 读一行；返回 null = 对端关闭 */
    public String readLine() throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream(256);
        while (true) {
            int c = in.read();
            if (c < 0) {
                return buf.size() == 0 ? null : new String(buf.toByteArray(), "UTF-8");
            }
            if (c == '\n') {
                return new String(buf.toByteArray(), "UTF-8");
            }
            if (c != '\r') {
                buf.write(c);
            }
            if (buf.size() > MAX_LINE) {
                throw new IOException("协议行超长");
            }
        }
    }

    public synchronized void writeLine(String line) throws IOException {
        byte[] b = (line + "\n").getBytes("UTF-8");
        out.write(b);
        out.flush();
    }

    @Override
    public void close() {
        try {
            sock.close();
        } catch (IOException ignored) {
        }
    }
}
