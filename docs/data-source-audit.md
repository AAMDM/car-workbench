# 两大新增模块 · 数据来源复查报告（v3.136）

> 复查对象：`feat/energy-guard` 分支上的「行车行程记录」与「能量流跳电监测」两个模块
> 复查标准：主要数据是否通过 `getRawProp` → 引擎桥 → 车机 Vehicle HAL 读取，而非本地默认值/推断值

## 一、结论总览

**核心驾驶数据全部来自车机 HAL**（车速、SOC、档位、电源、ODO 里程），但上一版有 **3 处不是从车机读的**，
本次已全部改为车机属性优先，车机未提供时才回退：

| # | 数据项 | 复查前（v3.135） | 复查后（v3.136） |
|---|---|---|---|
| 1 | 电池容量（算电耗用） | 内置默认 40.0 kWh / 用户手填 | 读车机 `INFO_EV_BATTERY_CAPACITY`(291504390, Wh) 优先；手动覆盖仍在 |
| 2 | 充电中/放电场景（能量模块） | 纯靠 SOC 趋势推断 | 读车机 `HZ_CHARGE_STATE`(557843992) 优先；未提供才回退推断 |
| 3 | 油耗 | 完全未采集（误判"无油量属性"） | 读 `HZ_FUEL_CONSUMPTION_THIS`(559941221) / `HZ_FUEL_LEVEL`(559941122)，油箱容量读 `INFO_FUEL_CAPACITY`(291504388) |
| 4 | 电耗数值 | (SOC起−SOC止)×本地容量 | 优先取车机剩余电量 `HZ_BMS8_STATEOFENERGY`(559941213) 起止差；无则回退 SOC×容量 |

## 二、逐字段核查表

### 行程记录模块

| 字段 | 来源 | 读取属性 | 判定 |
|---|---|---|---|
| 车速、最高车速、均速 | 车机 HAL | `HZ_SPEED_STATUS` 559941197 | ✅ 车辆读取 |
| SOC 起止 | 车机 HAL | `HZ_STATE_CHARGE` 559941152 | ✅ 车辆读取 |
| 档位、电源模式 | 车机 HAL | `HZ_GEAR_STATUS` 557844012 / `HZ_POWER_MODE` 557844094 | ✅ 车辆读取 |
| 里程 | 车机 HAL | `HZ_ICU_ODOMETER` 559941208 / `HZ_BDCS7_ODOMETER` 559941211 / `HZ_ICU_TRIP` 559941266；无则车速积分 | ✅ 车辆读取（积分同为车辆信号派生） |
| 电耗 | 车机 HAL | `HZ_BMS8_STATEOFENERGY` 559941213 起止差；回退 SOC×容量 | ✅ 车辆读取（回退派生） |
| 电池容量 | 车机 HAL | `INFO_EV_BATTERY_CAPACITY` 291504390（Wh，标准 INFO） | ✅ 车辆读取（缺省手填/默认） |
| 油耗 | 车机 HAL | `HZ_FUEL_CONSUMPTION_THIS` 559941221 / `HZ_FUEL_LEVEL` 559941122 + `INFO_FUEL_CAPACITY` 291504388 | ✅ 车辆读取（纯电版无此属性显示—） |
| 起止时间、时长 | 系统时钟 | `System.currentTimeMillis` / `elapsedRealtime` | 设备系统时间（车辆属性表无时钟字段） |
| 轨迹 | 不采集 | 车辆属性表无经纬度（仅 GPS 天线/卫星状态） | 原始需求允许"无数据可不做" |

### 能量监测模块

| 数据项 | 来源 | 读取属性 | 判定 |
|---|---|---|---|
| SOC 序列（跳变判定依据） | 车机 HAL | `HZ_STATE_CHARGE` 559941152 | ✅ 车辆读取 |
| 行驶/驻车判断 | 车机 HAL | `HZ_SPEED_STATUS` 559941197 | ✅ 车辆读取 |
| 充电中/充电后场景 | 车机 HAL | `HZ_CHARGE_STATE` 557843992（1=充电中 2=已充满 3=未充电）；未知回退 SOC 趋势 | ✅ 车辆读取优先 |
| 异常事件时间 | 系统时钟 | `System.currentTimeMillis` | 设备系统时间 |

## 三、v3.136 代码改动

- `TripEngine`：新增 `energyStartKwh/energyEndKwh/energySource`、`fuelLevelStart/End`、`fuelConsumeThis`、`fuelLPer100km`、`fuelSource`、`fuelTankL`；`finalizeDerived` 电耗先算车机剩余电量差、油耗先取车机本次油耗。
- `TripRecorder`：新增 `probeVehicleInfo()` 读 `INFO_EV_BATTERY_CAPACITY` / `INFO_FUEL_CAPACITY`（10 分钟重试一次）；采样新增 `P_ENERGY_KWH` / `P_FUEL_LEVEL` / `P_FUEL_CONSUME`（起步必读，行驶每 ~10s 读一次）。
- `TripStore`：持久化新增字段；容量优先级 `手动 > 车机INFO > 默认`，支持清除手动恢复"跟随车机"。
- `TripPage`：说明文案/详情/容量对话框显示真实来源（车机剩余电量差 / SOC×容量；车机油耗 / 油量差估算）。
- `EnergyGuard`：`Sample.chargeState` + `chargeHint()`，车机充电状态优先、趋势推断兜底。
- `EnergyMonitor`：新增读取 `HZ_CHARGE_STATE` 并记录状态切换日志；`EnergyPage` 状态卡显示车机充电状态原值。
- 未改 AIDL / EngineMain / RuleEngine / RuleUi / Manifest。

## 四、验证

- host JVM 单测：`TripEngine` 106 断言全过（含车机电量差、车机油耗、油量差回退、SOC×容量回退）；
  `EnergyGuard` 44 断言全过（含充电状态=1/2/3、行驶优先、未知回退趋势）。
- `bash build.sh` 全量编译通过；versionCode **721**（`.version_code` 720），versionName **3.136-vehicle**。

## 五、仍需实车确认的两点

1. 车机是否实现 `INFO_EV_BATTERY_CAPACITY` / `INFO_FUEL_CAPACITY` 两个标准 INFO 属性（部分定制 VHAL 不暴露）。读不到时页面会显示「默认/手动」，日志有「车机未提供」记录。
2. `HZ_CHARGE_STATE` 的枚举是否与标准一致（本实现按 1=充电中、2=已充满、3=未充电 解读）。若实车枚举不同，能量页会显示原值，日志也有记录，届时按实际值改 `EnergyGuard.chargeHint()` 一行即可。


---

## v3.137 审核复查（修正 v3.136 的过度断言）

### 一、属性注释查找结果

对仓库全部文档与代码做了穷尽查找（README.md / AGENTS.md / docs/ / PropCatalog / 上游调用点 / git 历史）：

| 属性 | 依据 | 结论 |
|---|---|---|
| `HZ_SPEED_STATUS` 559941197 | PropCatalog「车速状态」`isFloat=true`；BlindPage/SentryPage 既有用法 | ✅ float km/h，已验证 |
| `HZ_STATE_CHARGE` 559941152 | PropCatalog「动力电池SOC」`isFloat=true`；SentryPage 既有用法 | ✅ float %，已验证 |
| `HZ_GEAR_STATUS` 557844012 | PropCatalog 枚举「0=维持,1=P,2=R,3=N,4=D,5=S」；GearLink/DcPStop | ✅ 已验证 |
| `HZ_POWER_MODE` 557844094 | PropCatalog 枚举「0=OFF,1=ACC,2=ON,3=CRANK」 | ✅ 已验证 |
| `HZ_BMS8_STATEOFENERGY` 559941213 | PropCatalog「能量状态」`isFloat=true`；EngineCtl 上游按 `%.1f kWh` 格式化显示 | ✅ float kWh，**上游已实测** |
| `INFO_EV_BATTERY_CAPACITY` 291504390 | AOSP 标准属性，单位 Wh | ✅ 标准可依 |
| `INFO_FUEL_CAPACITY` 291504388 | AOSP 标准属性，单位 mL | ✅ 标准可依 |
| `HZ_ICU_ODOMETER` 559941208 | **无任何注释**，仅 HIDL 常量 | ⚠️ 单位未知 |
| `HZ_BDCS7_ODOMETER` 559941211 | **无任何注释** | ⚠️ 单位未知 |
| `HZ_ICU_TRIP` 559941266 | **无任何注释**，名称暗示小计里程 | ⚠️ 可被清零，已移除 |
| `HZ_FUEL_LEVEL` 559941122 | **无任何注释**，PropCatalog 未收录 | ⚠️ 单位未知 |
| `HZ_FUEL_CONSUMPTION_THIS` 559941221 | **无任何注释**，PropCatalog 未收录 | ⚠️ 单位/语义未知 |
| `HZ_CHARGE_STATE` 557843992 | **无任何注释**，PropCatalog 未收录 | ⚠️ 枚举未知 |
| `HZ_CHARGE_CONNECT_STATUS` 557843990 | **无任何注释** | ⚠️ 未使用 |
| `HZ_BATTERY_CURRENT` / `HZ_BATTERY_VOLTAGE` / `HZ_AVERAGE_POWER` | **无任何注释**，代码中完全未使用 | ⚠️ 待接入 |

**重要限制**：这些 HZ_* 属性的 ID 类型位是 `0x21xxxxxx`/`0x11xxxxxx`，**不属于 AOSP 标准类型编码**
（标准 FLOAT=`0x60000000`、INT32=`0x40000000`）。而引擎侧 `RealVehicleHal.getRawProp`
**只输出 `int32Values` 和 `floatValues`，不透传 `int64Values`**。
若属性在车机上实际是 INT64/BYTES 类型，`readFloat` 会静默返回 NaN，
且**无法从现象区分"车机没这个属性"和"通道丢了这个类型"**。

### 二、v3.136 过度断言的修正

v3.136 报告称"数据全部来自车机"，其中 3 项实际上依赖未验证假设。本次修正：

1. **充电状态**：v3.136 按「1=充电中 2=已充满 3=未充电」直接采信并覆盖 SOC 趋势推断。
   现改为 **SOC 趋势为主、车机值仅作佐证**；不一致时按趋势判定并在事件中标 `chargeStateConflict=true`，
   页面与日志显示原值供标定。采样频率也只由趋势决定。
2. **ODO 单位**：v3.135 用「与车速积分取最接近」定单位，属循环论证（积分本身是待验证的估算值，
   4 个 scale 跨 3 个数量级几乎总能匹配）。现改为**保守判定**：仅当某单位假设下 ODO 里程
   落在积分里程的 [0.8, 1.25] 倍内才采信，否则一律回退积分，绝不猜测。
3. **`HZ_ICU_TRIP` 已从 ODO 候选移除**：小计里程可被用户清零，行车途中清零会产生错误正值。
4. **起止补读**：电量/油耗原只在 `nearStart || tick%5==0` 读，收尾时最后值可能滞后 10s。
   现新增 `TripEngine.isAboutToEnd()`，收尾 tick 强制补读。
5. **电耗保留符号**：原 `Math.max(0, ...)` 把净回充压成 0，丢失能量回收信息；现保留负值。

### 三、能量模块误报修正

- **充电末段白名单**：`CHARGE_TAIL_SOC_PCT = 97.0`。充电场景下 SOC ≥97% 的上跳是
  BMS 主动降流+校准的正常行为，原实现会把「98%→100%」必然报成异常。
- **同类事件冷却**：`ALERT_COOLDOWN_MS = 60_000`。SOC 连续跳水时原实现会连续弹多次通知、
  堆多条重复记录；现 60s 内同类只报一次，事件带 `suppressedBefore` 记录被抑制次数。

### 四、验证

- `TripEngine` host 单测 **116 断言全过**（新增 ODO 单位判定 4 场景、电耗符号 2 场景）
- `EnergyGuard` host 单测 **51 断言全过**（新增末段白名单、车机状态仅作佐证、冷却 3 组场景；
  并改写了 v3.136 断言"车机枚举覆盖趋势"的 7 条错误测试）
- 单测已入库 `test/`（附 `test/README.md` 运行说明），此前仅存在于临时目录
- 全量 `javac` 0 error

---

## v3.137 审核复查（修正 v3.136 的过度断言）

### 一、属性注释查找结果

对仓库全部文档与代码做了穷尽查找（README.md / AGENTS.md / docs/ / PropCatalog / 上游调用点 / git 历史）：

| 属性 | 依据 | 结论 |
|---|---|---|
| `HZ_SPEED_STATUS` 559941197 | PropCatalog「车速状态」`isFloat=true`；BlindPage/SentryPage 既有用法 | float km/h，已验证 |
| `HZ_STATE_CHARGE` 559941152 | PropCatalog「动力电池SOC」`isFloat=true`；SentryPage 既有用法 | float %，已验证 |
| `HZ_GEAR_STATUS` 557844012 | PropCatalog 枚举「0=维持,1=P,2=R,3=N,4=D,5=S」；GearLink/DcPStop | 已验证 |
| `HZ_POWER_MODE` 557844094 | PropCatalog 枚举「0=OFF,1=ACC,2=ON,3=CRANK」 | 已验证 |
| `HZ_BMS8_STATEOFENERGY` 559941213 | PropCatalog「能量状态」`isFloat=true`；EngineCtl 上游按 `%.1f kWh` 格式化显示 | float kWh，**上游已实测** |
| `INFO_EV_BATTERY_CAPACITY` 291504390 | AOSP 标准属性，单位 Wh | 标准可依 |
| `INFO_FUEL_CAPACITY` 291504388 | AOSP 标准属性，单位 mL | 标准可依 |
| `HZ_ICU_ODOMETER` 559941208 | **无任何注释**，仅 HIDL 常量 | 单位未知 |
| `HZ_BDCS7_ODOMETER` 559941211 | **无任何注释** | 单位未知 |
| `HZ_ICU_TRIP` 559941266 | **无任何注释**，名称暗示小计里程 | 可被清零，已移除 |
| `HZ_FUEL_LEVEL` 559941122 | **无任何注释**，PropCatalog 未收录 | 单位未知 |
| `HZ_FUEL_CONSUMPTION_THIS` 559941221 | **无任何注释**，PropCatalog 未收录 | 单位/语义未知 |
| `HZ_CHARGE_STATE` 557843992 | **无任何注释**，PropCatalog 未收录 | 枚举未知 |
| `HZ_CHARGE_CONNECT_STATUS` 557843990 | **无任何注释** | 未使用 |
| `HZ_BATTERY_CURRENT` / `HZ_BATTERY_VOLTAGE` / `HZ_AVERAGE_POWER` | **无任何注释**，代码中完全未使用 | 待接入 |

**重要限制**：这些 HZ_* 属性的 ID 类型位是 `0x21xxxxxx`/`0x11xxxxxx`，**不属于 AOSP 标准类型编码**
（标准 FLOAT=`0x60000000`、INT32=`0x40000000`）。而引擎侧 `RealVehicleHal.getRawProp`
**只输出 `int32Values` 和 `floatValues`，不透传 `int64Values`**。
若属性在车机上实际是 INT64/BYTES 类型，`readFloat` 会静默返回 NaN，
且**无法从现象区分「车机没这个属性」和「通道丢了这个类型」**。

### 二、v3.136 过度断言的修正

v3.136 报告称「数据全部来自车机」，其中 3 项实际上依赖未验证假设。本次修正：

1. **充电状态**：v3.136 按「1=充电中 2=已充满 3=未充电」直接采信并覆盖 SOC 趋势推断。
   现改为 **SOC 趋势为主、车机值仅作佐证**；不一致时按趋势判定并在事件中标 `chargeStateConflict=true`，
   页面与日志显示原值供标定。采样频率也只由趋势决定。
2. **ODO 单位**：v3.135 用「与车速积分取最接近」定单位，属循环论证（积分本身是待验证的估算值，
   4 个 scale 跨 3 个数量级几乎总能匹配）。现改为**保守判定**：仅当某单位假设下 ODO 里程
   落在积分里程的 [0.8, 1.25] 倍内才采信，否则一律回退积分，绝不猜测。
3. **`HZ_ICU_TRIP` 已从 ODO 候选移除**：小计里程可被用户清零，行车途中清零会产生错误正值。
4. **起止补读**：电量/油耗原只在 `nearStart || tick%5==0` 读，收尾时最后值可能滞后 10s。
   现新增 `TripEngine.isAboutToEnd()`，收尾 tick 强制补读。
5. **电耗保留符号**：原 `Math.max(0, ...)` 把净回充压成 0，丢失能量回收信息；现保留负值。

### 三、能量模块误报修正

- **充电末段白名单**：`CHARGE_TAIL_SOC_PCT = 97.0`。充电场景下 SOC >= 97% 的上跳是
  BMS 主动降流+校准的正常行为，原实现会把「98%→100%」必然报成异常。
- **同类事件冷却**：`ALERT_COOLDOWN_MS = 60_000`。SOC 连续跳水时原实现会连续弹多次通知、
  堆多条重复记录；现 60s 内同类只报一次，事件带 `suppressedBefore` 记录被抑制次数。

### 四、验证

- `TripEngine` host 单测 **116 断言全过**（新增 ODO 单位判定 4 场景、电耗符号 2 场景）
- `EnergyGuard` host 单测 **51 断言全过**（新增末段白名单、车机状态仅作佐证、冷却 3 组场景；
  并改写了 v3.136 断言「车机枚举覆盖趋势」的 7 条错误测试）
- 单测已入库 `test/`（附 `test/README.md` 运行说明），此前仅存在于临时目录
- 全量 `javac` 0 error

---

## 七、v3.139 外部真机资料交叉核对（修订）

本节**修订上文第二/三/四章中关于 ODO 的结论**。依据见
[`docs/vhal-property-evidence.md`](vhal-property-evidence.md)。

### 修订点

| 上文结论 | v3.139 修订后 |
|---|---|
| `HZ_ICU_ODOMETER` 559941208「无任何注释，单位未知」 | **单位确认为 km**。外部项目 `uni-launcher-neta` 的 `NetaCarReader` 在哪吒 HZEP32 真机上读取该属性并以 `km` 直接输出（未做换算），标注 `unitVerified=true` |
| `HZ_BDCS7_ODOMETER` 559941211「无任何注释，单位未知」 | **该属性在真机 792 条 VHAL dump 中不存在**，已从 ODO 候选移除（此前属无效探测） |
| ODO 单位「保守判定：四种单位假设与积分比对」 | **移除多尺度猜测**（单位已确认 km）。保留正向、量级、合理性 `[0.8,1.25]` 三重校验，用于防跳变/防属性语义不符 |

### 新增 ODO 后备候选

- `HZ_PREM_MILEAGE_TOTLE` 559941223 / `0x21600667`（单位 km，NetaCarReader 第二顺位）
- `PERF_ODOMETER` 291504644 / `0x11600204`（单位 km，NetaCarReader 兜底）

### 仍未变更的保守结论

`HZ_CHARGE_STATE`、`HZ_BMS8_STATEOFENERGY`、`HZ_FUEL_LEVEL`、
`HZ_FUEL_CONSUMPTION_THIS` 的单位/枚举语义在外部资料中**同样没有依据**，
继续按「显示原值、不参与判定或仅作佐证」处理。

### 负面结论（避免误用）

`PERF_VEHICLE_SPEED`（`0x11600207`，标准车速 m/s）**在该 HAL 上从不发布**，
不可作为车速兜底。本项目车速直接用 `HZ_SPEED_STATUS`，未受影响。
