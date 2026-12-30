package com.example.vehiclespeed;

import android.content.Context;
import android.os.Environment;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;

import java.io.File;

/**
 * 哨兵-P3~P6：录像保存目录探测 + 会话目录管理 + 滚动清理。
 *
 * 探测顺序（P6 定稿目录结构：Android/Sentry/<会话时间戳>/front.mp4 ...）：
 *   0. 手动目录（P3b 设置项，用户填什么用什么，终极兜底）
 *   1. StorageManager 可移动卷（标准 ROM 路径）
 *   2. /storage 与 /mnt/media_rw 下逐目录实测可写（跳过 emulated/self/sdcard0
 *      等内部存储别名；车机 ROM 挂载点命名不猜，mkdir+canWrite 实测谁真能写用谁）
 *   3. 内部私有目录（无 U 盘时的最终兜底）
 *
 * 每个卷两级尝试（P6：首选 Android/Sentry，与用户文件管理习惯一致）：
 *   <mount>/Android/Sentry → <mount>/Android/data/<pkg>/files/Sentry（根目录写受限时）
 *
 * P6 存储管理：
 *   - 会话目录 = 一轮「全部录制」/一个分段切片，内含四路固定名 mp4
 *   - cleanupSessions：按目录名时间戳从旧到新整目录删除，双红线
 *     （目录数上限 + 可用空间下限），只动 Sentry 根下时间戳目录，不碰其他文件
 */
public final class SentryStorage {

    /** 探测结果：目录 + 人读标签（用于状态行/日志展示） */
    public static final class Dir {
        public final File dir;
        public final String label;

        Dir(File dir, String label) {
            this.dir = dir;
            this.label = label;
        }
    }

    /** 内部存储别名黑名单：这些不是 U 盘，跳过 */
    private static final String[] SKIP_NAMES = {"emulated", "self", "sdcard0", "sdcard", "enc_emulated"};

    /** P6 滚动清理：会话目录保留上限（3 分钟/段 ≈ 10 小时滚动窗） */
    private static final int KEEP_SESSIONS = 200;
    /** P6 滚动清理：清理后要求的最小可用空间（MB），不到则继续删最旧目录 */
    private static final long MIN_FREE_MB = 2048;

    private SentryStorage() {
    }

    /**
     * 探测可用目录。manual 非空时直接用（不可写也返回，label 带警告让日志可见）；
     * 否则走自动探测链，永不返回 null（最差落内部私有目录）。
     */
    public static Dir pickDir(Context c, String manual) {
        // 0) 手动目录优先。v2.05 修复：填的路径已以 /Sentry 结尾 → 直接当 Sentry 根，
        //    不再追加一层（此前 /storage/usb1/Android/Sentry 被套成 …/Android/Sentry/Sentry）
        if (manual != null && !manual.trim().isEmpty()) {
            String m = manual.trim();
            File root = m.endsWith("/Sentry") ? new File(m) : new File(m, "Sentry");
            if (tryMkdir(root) && root.canWrite()) {
                return new Dir(root, "手动目录 " + root.getAbsolutePath());
            }
            return new Dir(root, "⚠ 手动目录不可写 " + root.getAbsolutePath());
        }
        String pkg = c.getPackageName();

        // 1) StorageManager 枚举可移动卷
        try {
            StorageManager sm = (StorageManager) c.getSystemService(Context.STORAGE_SERVICE);
            for (StorageVolume v : sm.getStorageVolumes()) {
                Dir d = tryVolume(v.isRemovable(), v.getDirectory(), v.getState(), pkg);
                if (d != null) {
                    return d;
                }
            }
        } catch (Throwable ignore) {
        }

        // 2) 车机 ROM 实测扫描：挂载点命名不猜（usb1/udisk1/sda1…），逐目录验证可写
        String[] scanRoots = {"/storage", "/mnt/media_rw"};
        for (String rn : scanRoots) {
            File[] vols = new File(rn).listFiles();
            if (vols == null) {
                continue;
            }
            for (File v : vols) {
                if (isSkipped(v.getName())) {
                    continue;
                }
                Dir d = tryVolume(true, v, Environment.MEDIA_MOUNTED, pkg);
                if (d != null) {
                    return d;
                }
            }
        }

        // 3) 内部私有兜底
        File base = c.getExternalFilesDir(null);
        if (base == null) {
            base = c.getFilesDir();
        }
        File inner = new File(base, "Sentry");
        tryMkdir(inner);
        return new Dir(inner, "内部存储（未检测到U盘）");
    }

    /**
     * v3.146：哨兵存储可选列表（本机存储 + 已挂载 U 盘，含实际可写根目录），
     * 供哨兵页下拉选择，替代手写路径。顺序：本机存储在前，其后 U 盘卷。
     */
    public static java.util.List<Dir> listChoices(Context c) {
        java.util.List<Dir> out = new java.util.ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        String pkg = c.getPackageName();
        // 1) 本机存储：应用外部私有目录（Android 11 分区存储下免权限必可写）
        File base = c.getExternalFilesDir(null);
        if (base == null) {
            base = c.getFilesDir();
        }
        File inner = new File(base, "Sentry");
        if (tryMkdir(inner) && seen.add(canon(inner))) {
            out.add(new Dir(inner, "本机存储（" + inner.getAbsolutePath() + "）"));
        }
        // 2) U 盘：StorageManager 可移动卷
        try {
            StorageManager sm = (StorageManager) c.getSystemService(Context.STORAGE_SERVICE);
            for (StorageVolume v : sm.getStorageVolumes()) {
                Dir d = tryVolume(v.isRemovable(), v.getDirectory(), v.getState(), pkg);
                if (d != null && seen.add(canon(d.dir))) {
                    out.add(new Dir(d.dir, "U盘（" + d.dir.getAbsolutePath() + "）"));
                }
            }
        } catch (Throwable ignore) {
        }
        // 3) 车机 ROM 挂载点扫描（与 pickDir 同口径，命名不猜逐目录实测）
        String[] scanRoots = {"/storage", "/mnt/media_rw"};
        for (String rn : scanRoots) {
            File[] vols = new File(rn).listFiles();
            if (vols == null) {
                continue;
            }
            for (File v : vols) {
                if (isSkipped(v.getName())) {
                    continue;
                }
                Dir d = tryVolume(true, v, Environment.MEDIA_MOUNTED, pkg);
                if (d != null && seen.add(canon(d.dir))) {
                    out.add(new Dir(d.dir, "U盘（" + d.dir.getAbsolutePath() + "）"));
                }
            }
        }
        return out;
    }

    private static String canon(File f) {
        try {
            return f.getCanonicalPath();
        } catch (Throwable t) {
            return f.getAbsolutePath();
        }
    }

    private static boolean isSkipped(String name) {
        for (String s : SKIP_NAMES) {
            if (s.equals(name)) {
                return true;
            }
        }
        return false;
    }

    /** 对单个卷做两级尝试：Android/Sentry → 应用私有/Sentry；不可用返回 null */
    private static Dir tryVolume(boolean removable, File mount, String state, String pkg) {
        if (!removable || mount == null || !Environment.MEDIA_MOUNTED.equals(state)) {
            return null;
        }
        // P6 定稿：首选 <mount>/Android/Sentry（与系统 Android 目录并排，用户指定结构）
        File root = new File(mount, "Android/Sentry");
        if (tryMkdir(root) && root.canWrite()) {
            return new Dir(root, "U盘 " + mount.getAbsolutePath() + "/Android/Sentry");
        }
        // 根目录写受限（Android 11 scoped storage 对部分卷生效）→ 应用私有目录必可写
        File priv = new File(mount, "Android/data/" + pkg + "/files/Sentry");
        if (tryMkdir(priv) && priv.canWrite()) {
            return new Dir(priv, "U盘应用目录 " + mount.getAbsolutePath());
        }
        return null;
    }

    private static boolean tryMkdir(File d) {
        try {
            return d.isDirectory() || d.mkdirs();
        } catch (Throwable t) {
            return false;
        }
    }

    // ================= P6：会话目录 + 滚动清理 =================

    /** 新会话目录：<Sentry根>/yyyyMMdd_HHmmss（秒级，排序即时间线） */
    public static File newSessionDir(File sentryRoot) {
        String ts = new java.text.SimpleDateFormat("yyyyMMdd_HHmmss")
                .format(new java.util.Date());
        File d = new File(sentryRoot, ts);
        tryMkdir(d);
        return d;
    }

    /** v3.27 行车记录仪根目录：与 Sentry 根平级的 <同级>/Dashcam */
    public static File dashcamRoot(File sentryRoot) {
        File root = sentryRoot != null && sentryRoot.getParentFile() != null
                ? new File(sentryRoot.getParentFile(), "Dashcam")
                : new File("Dashcam");
        tryMkdir(root);
        return root;
    }

    /** v3.27 行车记录仪分段会话目录（时间戳命名，清理规则与哨兵一致） */
    public static File newDashcamSession(File dcRoot) {
        return newSessionDir(dcRoot);
    }

    /** 会话目录清理：删 0 字节残段；目录已空则连同删除（防垃圾空目录堆积） */
    public static void tidySession(File sessionDir) {
        if (sessionDir == null || !sessionDir.isDirectory()) {
            return;
        }
        File[] fs = sessionDir.listFiles();
        boolean anyLeft = false;
        if (fs != null) {
            for (File f : fs) {
                if (f.isFile() && f.length() == 0 && f.delete()) {
                    continue;
                }
                anyLeft = true;
            }
        }
        if (!anyLeft) {
            sessionDir.delete();
        }
    }

    /**
     * 滚动清理（起新会话前调用）：Sentry 根下时间戳目录按名从旧到新整目录删除，
     * 直到「目录数 ≤ KEEP_SESSIONS 且可用空间 ≥ MIN_FREE_MB」或只剩当前会话。
     * 只删 14 位数字命名的目录，U 盘其他内容一律不碰。
     *
     * @return 日志摘要（无清理动作返回 null）
     */
    public static String cleanupSessions(File sentryRoot, File keepDir) {
        return enforceLimit(sentryRoot, 0L, keepDir);
    }

    /**
     * v3.144：按实际字节上限强制滚动删旧（哨兵/记录仪各自传入 limitMb）。
     * 只删 14 位数字命名的会话目录，U 盘其他内容一律不碰；
     * 修复「满盘不删旧」：不再按目录数停手，删到仅剩 keepDir 仍不足时如实告警。
     */
    public static String enforceLimit(File sentryRoot, long limitMb, File keepDir) {
        if (sentryRoot == null || !sentryRoot.isDirectory()) {
            return null;
        }
        File[] dirs = sentryRoot.listFiles();
        if (dirs == null) {
            return null;
        }
        java.util.List<File> sessions = new java.util.ArrayList<>();
        java.util.List<StorageLimitPolicy.Session> policies = new java.util.ArrayList<>();
        long used = 0;
        for (File d : dirs) {
            if (d.isDirectory() && d.getName().matches("\\d{14}")) {
                long bytes = dirBytes(d);
                sessions.add(d);
                policies.add(new StorageLimitPolicy.Session(d.getName(), bytes));
                used += bytes;
            }
        }
        String keepName = keepDir == null ? null : keepDir.getName();
        long freeMb = freeMbOf(sentryRoot);
        if (!StorageLimitPolicy.needCleanup(used, limitMb, freeMb)) {
            return null;
        }
        java.util.List<String> victims = StorageLimitPolicy.pickVictims(
                policies, keepName, limitMb, freeMb);
        long freed = 0;
        int deleted = 0;
        java.util.HashMap<String, File> byName = new java.util.HashMap<>();
        for (File d : sessions) {
            byName.put(d.getName(), d);
        }
        for (String name : victims) {
            File d = byName.get(name);
            if (d != null) {
                freed += deleteDir(d);
                deleted++;
            }
        }
        long stillUsed = Math.max(0L, used - freed);
        long stillFreeMb = freeMb + freed / (1024L * 1024L);
        boolean stillFull = StorageLimitPolicy.stillFull(stillUsed, limitMb, stillFreeMb);
        if (deleted == 0 && !stillFull) {
            return null;
        }
        return StorageLimitPolicy.summary(deleted, freed / (1024L * 1024L), stillFull);
    }

    /** 统计目录总字节（不删任何文件） */
    private static long dirBytes(File d) {
        long bytes = 0;
        File[] fs = d.listFiles();
        if (fs != null) {
            for (File f : fs) {
                bytes += f.isDirectory() ? dirBytes(f) : f.length();
            }
        }
        return bytes;
    }

    /** 删除整个目录（含内容），返回释放字节数 */
    private static long deleteDir(File d) {
        long bytes = 0;
        File[] fs = d.listFiles();
        if (fs != null) {
            for (File f : fs) {
                if (f.isDirectory()) {
                    bytes += deleteDir(f);
                } else {
                    bytes += f.length();
                    f.delete();
                }
            }
        }
        d.delete();
        return bytes;
    }

    private static long freeMbOf(File d) {
        try {
            return d.getUsableSpace() / (1024L * 1024L);
        } catch (Throwable t) {
            return Long.MAX_VALUE; // 查不到可用空间时不因容量红线误删
        }
    }
}
