# host JVM 单测（纯 Java，不依赖 Android）

以下核心类均为纯 Java 实现（无 Android 依赖），可直接在 host JVM 编译运行。
本目录不在 APK 编译范围内（`build.sh` 只编 `src/`）。

## 运行

```bash
cd test
javac -nowarn -d out \
  ../src/com/example/vehiclespeed/{TripEngine,EnergyGuard,PavasValue,LedgerExporter,TripStats,ChargeCycleLedger,ConfigSnapshot,EventTimeline,PropRecorderCore,EdgeFilter,StorageLimitPolicy,RecoveryPolicy,WallpaperUpload}.java \
  com/example/vehiclespeed/Test*.java
for t in TestTripEngine TestEnergyGuard TestPavasValue TestLedgerExporter \
         TestTripStats TestChargeCycleLedger TestConfigSnapshot TestEventTimeline \
         TestPropRecorderCore TestEdgeFilter TestStorageLimitPolicy TestRecoveryPolicy \
         TestWallpaperUpload; do
  java -cp out com.example.vehiclespeed.$t
done
```

所有测试都以 `fail=0` 为通过（失败时 `System.exit(1)`）。

## 覆盖

| 测试 | 场景 | 断言数 |
|---|---|---|
| `TestTripEngine` | 起步防抖/红灯不截断/P档/下电/断流/数据超时/短行程丢弃/崩溃恢复/过期收尾/车机电量与油耗来源/ODO 单位判定/电耗符号/电池容量交叉校验 | 131 |
| `TestEnergyGuard` | 慢充与放电不误报/各类跳变/噪声过滤/长间隔不判/车机状态仅作佐证/同类冷却/reset/v3.138 监测窗口 | 77 |
| `TestPavasValue` | v3.141 外放真值解析：0~3 合法值、中英文枚举名、**越界值拒绝**（不再 clamp 成 3 或 0） | 22 |
| `TestLedgerExporter` | C4 CSV 转义/BOM/CRLF/NaN 空串/表头列数 | 15 |
| `TestTripStats` | C1 按周/月聚合、加权百公里电耗、短途/长途分布、离群识别、净回充负号 | 15 |
| `TestChargeCycleLedger` | C2 SOC 上升段识别、抖动容忍、幅度/时长/间隔过滤、等效满充汇总 | 14 |
| `TestConfigSnapshot` | C3 快照往返、SHA-256 篡改/截断检测、敏感键拒绝、差异对比 | 17 |
| `TestEventTimeline` | C5 多源倒序合并、类型/时间窗筛选、分页与文本渲染 | 15 |
| `TestPropRecorderCore` | C6 白名单、≥1s 限频、行数/字节上限、CSV 行转义 | 18 |
| `TestEdgeFilter` | v3.144 同值重复事件沿过滤、按键连按保留、area 区分、统计口径 | 15 |
| `TestStorageLimitPolicy` | v3.144 独立上限、满盘删到仅剩当前、keepDir 保护、stillFull 上报 | 11 |
| `TestRecoveryPolicy` | v3.144 录制失败自愈冷却、递增退避、连续失败上限与清零 | 9 |
| `TestWallpaperUpload` | v3.145 互传壁纸：文件名净化剥路径、图片扩展名口径、重名 (1)(2) 递增、空洞补位、大小写不敏感、目录自动 mkdirs | 49 |

> 注意：`TripStore`/`TripRecorder`/`TripPage`/`EnergyStore`/`EnergyMonitor`/`EnergyPage`/
> `InsightsPage`/`LedgerToolsPage`/`PropCapture`/`LedgerExport`/`ConfigSnapshotStore`/
> `StorageLimitUi`/`RuleEngine`/`DashcamPage`/`SentryCore`
> 依赖 Android API，无法在 host JVM 测试，只能靠静态检查 + 完整 APK 编译 + 实车验证。
