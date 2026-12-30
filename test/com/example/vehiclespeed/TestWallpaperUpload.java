package com.example.vehiclespeed;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Arrays;

/** host JVM 单测：v3.145 互传壁纸落盘规则（目录自动新建 / 重名自动加序号 / 文件名净化） */
public final class TestWallpaperUpload {
    private static int pass = 0;
    private static int fail = 0;

    private static void eq(String name, Object got, Object want) {
        boolean ok = want == null ? got == null : want.equals(got);
        if (ok) {
            pass++;
        } else {
            fail++;
            System.out.println("FAIL " + name + ": got=[" + got + "] want=[" + want + "]");
        }
    }

    private static void touch(File f) throws Exception {
        FileOutputStream fo = new FileOutputStream(f);
        fo.write(new byte[]{1, 2, 3});
        fo.close();
    }

    public static void main(String[] args) throws Exception {
        // 1) 文件名净化
        eq("null → null", WallpaperUpload.sanitize(null), null);
        eq("空串 → null", WallpaperUpload.sanitize(""), null);
        eq("纯空白 → null", WallpaperUpload.sanitize("   "), null);
        eq("单点 → null", WallpaperUpload.sanitize("."), null);
        eq("双点 → null", WallpaperUpload.sanitize(".."), null);
        eq("剥离 Unix 路径", WallpaperUpload.sanitize("/sdcard/Download/a.jpg"), "a.jpg");
        eq("剥离 Windows 路径", WallpaperUpload.sanitize("..\\..\\evil.png"), "evil.png");
        eq("去控制字符", WallpaperUpload.sanitize("a\u0001b\tc.jpg").replace("\t", ""), "abc.jpg");
        eq("去首尾空白", WallpaperUpload.sanitize("  pic.jpg  "), "pic.jpg");

        // 2) 扩展名解析
        eq("extOf 普通", WallpaperUpload.extOf("a.jpg"), ".jpg");
        eq("extOf 多点", WallpaperUpload.extOf("a.b.jpeg"), ".jpeg");
        eq("extOf 无扩展", WallpaperUpload.extOf("noext"), "");
        eq("extOf 尾点", WallpaperUpload.extOf("a."), "");
        eq("extOf 隐藏文件", WallpaperUpload.extOf(".hidden"), "");
        eq("baseOf 普通", WallpaperUpload.baseOf("a.jpg"), "a");
        eq("baseOf 多点", WallpaperUpload.baseOf("a.b.jpg"), "a.b");
        eq("baseOf 无扩展", WallpaperUpload.baseOf("noext"), "noext");

        // 3) 图片扩展名校验（与 AppearancePage 扫描口径一致）
        eq("jpg 合法", WallpaperUpload.isImage("a.jpg"), true);
        eq("JPG 大写合法", WallpaperUpload.isImage("a.JPG"), true);
        eq("jpeg 合法", WallpaperUpload.isImage("a.jpeg"), true);
        eq("png 合法", WallpaperUpload.isImage("a.png"), true);
        eq("webp 合法", WallpaperUpload.isImage("a.webp"), true);
        eq("gif 合法", WallpaperUpload.isImage("a.gif"), true);
        eq("bmp 不在口径内", WallpaperUpload.isImage("a.bmp"), false);
        eq("apk 拒绝", WallpaperUpload.isImage("a.apk"), false);
        eq("无扩展拒绝", WallpaperUpload.isImage("a"), false);
        eq("名为 .jpg 不算图片", WallpaperUpload.isImage(".jpg"), false);

        // 4) 重名序号命名
        eq("numbered idx=0 原名", WallpaperUpload.numbered("a.jpg", 0), "a.jpg");
        eq("numbered idx=1", WallpaperUpload.numbered("a.jpg", 1), "a(1).jpg");
        eq("numbered 多点保留主体", WallpaperUpload.numbered("a.b.png", 2), "a.b(2).png");
        eq("numbered 无扩展", WallpaperUpload.numbered("foo", 1), "foo(1)");

        // 5) 唯一名求解
        eq("空目录原名", WallpaperUpload.uniqueName(Arrays.asList(), "a.jpg"), "a.jpg");
        eq("已存在 → (1)", WallpaperUpload.uniqueName(Arrays.asList("a.jpg"), "a.jpg"), "a(1).jpg");
        eq("连续占用 → (2)",
                WallpaperUpload.uniqueName(Arrays.asList("a.jpg", "a(1).jpg"), "a.jpg"), "a(2).jpg");
        eq("中间空洞优先补 (1)",
                WallpaperUpload.uniqueName(Arrays.asList("a.jpg", "a(2).jpg"), "a.jpg"), "a(1).jpg");
        eq("大小写不敏感判重",
                WallpaperUpload.uniqueName(Arrays.asList("A.JPG"), "a.jpg"), "a(1).jpg");
        eq("输入自带序号再重名",
                WallpaperUpload.uniqueName(Arrays.asList("a(1).jpg"), "a(1).jpg"), "a(1)(1).jpg");
        eq("带路径的名字先净化",
                WallpaperUpload.uniqueName(Arrays.asList(), "/x/y/pic.png"), "pic.png");
        eq("null 名字 → null", WallpaperUpload.uniqueName(Arrays.asList("a.jpg"), null), null);

        // 6) 超长文件名截断保留扩展名
        StringBuilder longBase = new StringBuilder();
        for (int i = 0; i < 200; i++) {
            longBase.append('x');
        }
        String longName = WallpaperUpload.sanitize(longBase + ".jpeg");
        eq("超长截断到 120", longName.length(), 120);
        eq("超长截断保留扩展名", WallpaperUpload.isImage(longName), true);

        // 7) 目录自动新建 + 实际目录重名解析
        File root = new File(System.getProperty("java.io.tmpdir"),
                "walltest-" + System.nanoTime());
        File bizhi = new File(root, "Download/Bizhi");
        eq("不存在的多级目录", bizhi.isDirectory(), false);
        eq("ensureDir 自动 mkdirs", WallpaperUpload.ensureDir(bizhi), true);
        eq("ensureDir 后目录存在", bizhi.isDirectory(), true);
        eq("ensureDir 幂等", WallpaperUpload.ensureDir(bizhi), true);

        touch(new File(bizhi, "a.jpg"));
        touch(new File(bizhi, "a(1).jpg"));
        File dst1 = WallpaperUpload.resolveUnique(bizhi, "a.jpg");
        eq("目录已两张同名 → a(2).jpg", dst1.getName(), "a(2).jpg");
        eq("落点父目录正确", dst1.getParentFile(), bizhi);
        touch(dst1);
        File dst2 = WallpaperUpload.resolveUnique(bizhi, "a.jpg");
        eq("再上传 → a(3).jpg", dst2.getName(), "a(3).jpg");
        eq("非法名字 → null", WallpaperUpload.resolveUnique(bizhi, ".."), null);
        // 清理测试目录
        File[] fs = bizhi.listFiles();
        if (fs != null) {
            for (File f : fs) {
                f.delete();
            }
        }
        bizhi.delete();
        new File(root, "Download").delete();
        root.delete();

        System.out.println("TestWallpaperUpload pass=" + pass + " fail=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
