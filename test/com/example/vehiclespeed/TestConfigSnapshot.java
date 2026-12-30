package com.example.vehiclespeed;

/** host JVM 单测：C3 配置快照序列化、校验与差异 */
public final class TestConfigSnapshot {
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

    public static void main(String[] args) {
        ConfigSnapshot.Snapshot a = new ConfigSnapshot.Snapshot();
        a.createdAt = 1_700_000_000_000L;
        a.entries.put("quickops.st_mirror", "1");
        a.entries.put("quickops.st_fog", "0");
        a.entries.put("energy.enabled", "true");
        a.entries.put("rules.json", "line1\nline2\ttab\\slash");
        String text = ConfigSnapshot.serialize(a);
        ConfigSnapshot.Snapshot b = ConfigSnapshot.parse(text);
        eq("往返条目数", b.entries.size(), 4);
        eq("多行值往返", b.entries.get("rules.json"), "line1\nline2\ttab\\slash");
        eq("时间戳往返", b.createdAt, a.createdAt);
        eq("校验和一致", b.checksum, a.checksum);

        // 篡改检测
        String tampered = text.replace("quickops.st_mirror\t1", "quickops.st_mirror\t0");
        boolean threw = false;
        try {
            ConfigSnapshot.parse(tampered);
        } catch (IllegalArgumentException e) {
            threw = true;
        }
        eq("篡改被拒", threw, true);

        // 截断检测
        threw = false;
        try {
            ConfigSnapshot.parse("#CWCFG\nv=1\nts=1\nsha=deadbeef\n");
        } catch (IllegalArgumentException e) {
            threw = true;
        }
        eq("错误校验和被拒", threw, true);

        // 敏感键检测
        eq("敏感键 path", ConfigSnapshot.isSensitiveKey("share_root_path"), true);
        eq("敏感键 token", ConfigSnapshot.isSensitiveKey("api_token"), true);
        eq("敏感键 pass", ConfigSnapshot.isSensitiveKey("password"), true);
        eq("普通键", ConfigSnapshot.isSensitiveKey("quickops.st_mirror"), false);

        // 差异对比
        ConfigSnapshot.Snapshot c = new ConfigSnapshot.Snapshot();
        c.entries.put("quickops.st_mirror", "0"); // 修改
        c.entries.put("trip.auto", "1");          // 新增
        // energy.enabled 删除
        ConfigSnapshot.Diff d = ConfigSnapshot.diff(b, c);
        eq("新增数", d.added.size(), 1);
        eq("删除数", d.removed.size(), 3);
        eq("修改数", d.changed.size(), 1);
        eq("修改旧值", d.changed.get(0)[1], "1");
        eq("修改新值", d.changed.get(0)[2], "0");
        eq("差异摘要", d.brief(), "新增 1 / 删除 3 / 修改 1");
        eq("空差异", ConfigSnapshot.diff(b, b).isEmpty(), true);

        System.out.println("TestConfigSnapshot pass=" + pass + " fail=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }
}
