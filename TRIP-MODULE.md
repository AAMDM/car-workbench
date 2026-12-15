# 行车行程记录模块（feat/trip-log）

> 版本：v3.137-audit（v3.134 基底 → v3.135 降频/ODO → v3.136 数据源复查 → v3.137 审核修正） ｜ 基线：main@9cb6c2f(v3.133) + fix(upstream) 80a3aac ｜ 分支：`feat/trip-log` → `feat/energy-guard`

## 1. 模块目标

每次行驶结束后自动生成一条记录：**起止时间、行驶时长、里程、平均/最高车速、SOC 起止、电耗**；
可选记录**轨迹（无定位数据，不采集）**与**油耗（无油量属性，不记录）**，页面上如实标注数据来源与局限。

## 2. 数据可得性判定（决定字段边界）

| 目标字段 | 数据源 | 结论 |
| --- | --- | --- |
| 车速 | `HZ_SPEED_STATUS`(559941197, float km/h) | 直接采样 |
| 档位 | `HZ_GEAR_STATUS`(557844012, 1=P 2=R 3=N 4=D 5=S) | 用于起停判定 |
| 电源态 | `HZ_POWER_MODE`(557844094, 0=OFF 1=ACC 2=ON 3=CRANK) | 用于结束判定 |
| 电量 | `HZ_STATE_CHARGE`(559941152, float %) | 用于电耗估算 |
| 里程 | `HZ_ICU_ODOMETER`(559941208) / `HZ_BDCS7_ODOMETER`(559941211) / `HZ_ICU_TRIP`(559941266) | 起动优先读车机 ODO，与车速积分交叉校验；读不到才回退积分（v3.135） |
| 剩余电量 | `HZ_BMS8_STATEOFENERGY`(559941213, float kWh) | v3.136 起**电耗优先取车机剩余电量起止差**，更准且不依赖容量 |
| 电池容量 | `INFO_EV_BATTERY_CAPACITY`(291504390, float Wh，标准 INFO) | v3.136 起从车机读取（Wh→kWh）；读不到才用手动值/默认 40kWh |
| 电耗 | 车机剩余电量差；回退 `(SOC起−SOC止)×电池容量` | 来源标记 `energySource=bms/soc` |
| 油耗 | `HZ_FUEL_CONSUMPTION_THIS`(559941221) / `HZ_FUEL_LEVEL`(559941122) / `INFO_FUEL_CAPACITY`(291504388, mL) | v3.136 起从车机读取（增程版）；纯电版读不到显示「—」 |
| 轨迹 | 车辆属性表无经纬度（仅有 GPS 天线/卫星状态） | **不做**，页面标注 |

## 3. 为什么不用现有「工作流」模块实现

`RuleEngine`/`RuleUi` 是 ECA（事件-条件-动作）规则引擎，与行程记录的需求模型有三处硬缺口：

1. **无周期触发器**：工作流只有属性变化/按键/手动触发，没有「每 1 秒采样一次」的时钟源，
   而积分里程必须按固定周期采样；
2. **无可累积变量**（仅有 int 标量）：里程/时长/SOC 需要 float 累加与多字段会话状态；
3. **无记录列表持久化**：无「一条行程 = 多字段对象、可查询/详情/删除」的结构。

结论：**不能作为主实现**。复用点仅两处——底层的 `getRawProp` 属性通道（同一套 `IVehicleBridge`）
与 `AppCore` 的进程级生命周期（与 `GearLink`/`DcPStop` 同款 init 挂载）。

## 4. 架构与解耦

```
TripEngine   ← 纯 Java（无 android.* 依赖）：状态机 + 梯形积分，可脱离设备跑 JVM 单测
TripStore    ← 持久化：trips.json(≤300 条) / trip_active.json(崩溃现场) / SharedPreferences("trip")
TripRecorder ← 采样调度与生命周期：独立 HandlerThread("trip-sampler")，
               v3.135 起 2s 行驶 / 3s 空闲 / 4s 驻车下电；巡航不读档位电源、驻车不读 SOC/ODO
TripPage     ← UI：状态卡 + 开关/结束/容量/清空 + 累计卡 + 历史列表(详情/长按删除)
```

接入面只有 3 处、共 ~15 行，**不动** AIDL、EngineMain、RuleEngine、RuleUi、Manifest：

- `AppCore.init()` 末尾：`TripRecorder.init(sCtx);`（幂等）
- `MainActivity`：字段 `navTrip`/`pageTrip` + 绑定 + 点击 `showPage("trip")` + `TripPage.init(this)` + `showPage` 里显隐与 `TripPage.setVisible(this, "trip".equals(which))`
- `res/layout/activity_main.xml`：导航加 `navTrip`、页面区加 `pageTrip`

关闭自动记录且无进行中行程时**零采样**（不进采样线程，不读属性）。

## 4.2 v3.136 数据来源复查（全部来自车机属性）

| 字段 | 读取属性 | 来源 |
|---|---|---|
| 车速/最高车速/均速 | `HZ_SPEED_STATUS` 559941197 | 车机 HAL（`getRawProp`） |
| SOC 起止 | `HZ_STATE_CHARGE` 559941152 | 车机 HAL |
| 档位/电源 | `HZ_GEAR_STATUS` 557844012 / `HZ_POWER_MODE` 557844094 | 车机 HAL |
| 里程 | `HZ_ICU_ODOMETER` 559941208 等 3 候选 → 失败回退车速积分 | 车机 HAL |
| 电耗 | `HZ_BMS8_STATEOFENERGY` 559941213 起止差（回退 SOC×容量） | 车机 HAL |
| 电池容量 | `INFO_EV_BATTERY_CAPACITY` 291504390（标准 INFO，Wh） | 车机 HAL |
| 油耗 | `HZ_FUEL_CONSUMPTION_THIS` 559941221（回退油量差×`INFO_FUEL_CAPACITY`） | 车机 HAL |
| 时间 | 系统墙钟/单调钟 | 车机系统时间 |

- 电池容量优先级：手动手改 > 车机 INFO > 内置默认 40kWh；页面标注来源，可点「跟随车机」清除手动值。
- **v3.137 审核修正**：`HZ_FUEL_LEVEL` / `HZ_FUEL_CONSUMPTION_THIS` / `HZ_ICU_ODOMETER` 等属性
  在仓库内**无任何注释**（HIDL 表只有常量），单位与枚举语义未验证。页面改为显示**原始值**并标注
  「单位待实车标定」，不再断言为 L/100km。已验证的只有：`HZ_BMS8_STATEOFENERGY`（上游 EngineCtl
  按 `%.1f kWh` 显示，实测 kWh）与两个 AOSP 标准 INFO 属性（Wh / mL）。
- 油耗优先级：车机本次油耗属性 >（油量起止差% × 油箱容量 L）估算；纯电版无油量属性显示「—」。
- 电量/油耗采样：起步瞬间必读，行驶中每 5 个 tick（约 10s）读一次，避免增加 IPC。

## 4.1 v3.135 省电与里程来源（实测/定稿）

- 采样：行驶 2s（原 1s）/ 空闲 3s（原 2s）/ 驻车下电 4s；巡航（车速≥5）只读 车速+SOC+ODO（3 次 IPC/2s），
  驻车只读 车速+档位+电源（3 次 IPC/4s），比 v3.134 的 4 次 IPC/1s 常驻降低 65%~80%。
  起步判定改时间窗（车速≥3 持续 2s，不再依赖 tick 数），对任意采样周期稳定。
- 平均车速 = 里程 ÷ 时长（`Trip.avgSpeedKmh = distanceKm / durationMs`，本来就是除出来的，不是对车速取平均）。
- 里程：车机 HIDL 有 ODO 类属性（HZ_ICU_ODOMETER / HZ_BDCS7_ODOMETER），v3.135 起
  TripRecorder 自动探测并读取原始值。**v3.137 审核修正**：原「4 种单位与积分取最接近」属循环论证
  （积分本身是待验证估算值，且几乎总能匹配到某个 scale），现改为保守判定——
  仅当某单位假设下 ODO 里程落在积分里程的 [0.8, 1.25] 倍内才采信（`distanceSource=odo`），
  否则一律回退车速积分（`integral`），绝不猜测。`HZ_ICU_TRIP`（小计里程可被清零）已从候选移除。
  页面详情显示 ODO 起止原值供核对。

## 5. 状态机与积分定稿参数

- 起步：车速≥3km/h 连续 2 tick，且非 P 档、非 OFF
- 结束：P 档持续 5s / 电源 OFF 30s / 静止 180s / 5 分钟无有效车速 / 手动点「结束当前行程」
- 采样断流 >30s 不积分（停车熄火熄屏导致的长空白不产生假里程），dt 夹至 5s
- 积分：梯形 `(v_prev+v_cur)/2 × dt`；无效车速（<0 或 >250km/h）丢弃
- 过滤：时长<30s 且 里程<0.02km 的抖动行程丢弃
- 结束后 5s 起程锁定，防重复建行程
- 持久化：`trips.json` 倒序保留 300 条（tmp→rename 原子写，坏条目逐条容错）；
  进行中行程每 5s 写 `trip_active.json` 快照，进程被杀后回读恢复，超过 10 分钟视为过期自动收尾

## 6. 验证

- host JVM 单测（`TestTripEngine`，不入库）：14 个场景 144 条断言全过，覆盖正常行程、
  红灯 120s 不截断、静止超时、P 档 5s、下电 30s、断流不积分、5 分钟数据超时、短行程丢弃、
  SOC→电耗换算、restore 恢复、staleFinalize、无效值过滤。
- 构建：`aapt2 compile/link + aidl + javac + d8 + zipalign + apksigner` 全链路通过，
  `apksigner verify` 三套签名正常，`dexdump` 确认 `TripEngine/TripStore/TripRecorder/TripPage` 已进 classes.dex。

## 7. 已知局限

- 里程为积分估算，坡道/低速蠕动/急加速会有百分之几误差；只做相对趋势与记账参考，不作计费依据。
- 电耗按 SOC 线性折算，未扣除空调/附件损耗与充放电效率。
- 无轨迹、无油耗（数据通道不存在，非实现取舍）。
