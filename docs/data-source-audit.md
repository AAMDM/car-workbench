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
