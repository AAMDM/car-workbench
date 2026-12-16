# host JVM 单测（纯 Java，不依赖 Android）

`TripEngine` 与 `EnergyGuard` 是纯 Java 实现（无 Android 依赖），可直接在 host JVM 编译运行。
本目录不在 APK 编译范围内（`build.sh` 只编 `src/`）。

## 运行

```bash
cd test
javac -nowarn -d out \
  ../src/com/example/vehiclespeed/TripEngine.java \
  ../src/com/example/vehiclespeed/EnergyGuard.java \
  com/example/vehiclespeed/TestTripEngine.java \
  com/example/vehiclespeed/TestEnergyGuard.java
java -cp out com.example.vehiclespeed.TestTripEngine
java -cp out com.example.vehiclespeed.TestEnergyGuard
```

两个测试都以 `pass=0 fail=0` 为通过（失败时 `System.exit(1)`）。

## 覆盖

| 测试 | 场景 | 断言数 |
|---|---|---|
| `TestTripEngine` | 起步防抖/红灯不截断/P档/下电/断流/数据超时/短行程丢弃/崩溃恢复/过期收尾/车机电量与油耗来源/ODO 单位判定/电耗符号 | 116 |
| `TestEnergyGuard` | 慢充与放电不误报/各类跳变/噪声过滤/长间隔不判/车机状态仅作佐证/同类冷却/reset/**v3.138 监测窗口**（充电≥90%、放电≤20/25/30 三档、跨边界、窗口外不告警、车机提示并集、全区间开关、currentWindow） | 77 |

> 注意：`TripStore`/`TripRecorder`/`TripPage`/`EnergyStore`/`EnergyMonitor`/`EnergyPage`
> 依赖 Android API，无法在 host JVM 测试，只能靠编译检查 + 实车验证。
