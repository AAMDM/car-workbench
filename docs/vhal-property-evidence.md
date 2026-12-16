# 车辆属性依据（外部真机资料交叉核对）

> 版本：v3.139
> 目的：记录本项目行程记录 / 能量监测所用属性的**存在性、类型、单位**依据，
> 区分「已由真机资料验证」与「仍无依据」两类，避免把未验证属性当事实。

## 一、资料来源

| 项 | 内容 |
|---|---|
| 项目 | [wudishiduomojimo324/uni-launcher-neta](https://github.com/wudishiduomojimo324/uni-launcher-neta) |
| 适配车型 | 哪吒 **HZEP32（哪吒 L）** —— 与本项目目标车型一致 |
| 关键文件 | `carprops.json`（792 条 VHAL 属性全量 dump）、`carprops_parsed.txt`、`src/smali/xyz/i4o/uni/launcher/NetaCarReader.smali` |
| 资料性质 | `NetaCarReader` 是**已在该车机上跑通**的读取实现，其输出字段标注 `unitVerified=true`；`carprops.json` 是该 ROM 的属性清单 dump |

### 关于 NetaGuard

用户提供的 `wudishiduomojimo324/NetaGuard` 仓库**返回 404（不存在或已删除/私有）**，
GitHub 全网搜索同名仓库仅有一个无关的 PHP 项目（`samekunDev/netaguard`）。

但 `uni-launcher-neta` 的 README 与 smali 注释中多次出现「**NetaGuard 校准值**」
「Property IDs verified against NetaGuard (VehicleCarProps)」，
说明 NetaGuard 是该作者的另一个项目（很可能已删除或转为私有），
其校准结论**已通过 `uni-launcher-neta` 的代码与注释保留下来**。
本次即依据这些留存结论。

## 二、本项目属性的存在性核对

用 `carprops.json` 的 792 条 dump 逐条核对本项目使用的属性：

| 属性 | 十进制 ID | 十六进制 | dump 中是否存在 | 访问模式 |
|---|---|---|---|---|
| `HZ_SPEED_STATUS` | 559941197 | `0x2160064D` | ✅ 存在 | READ_WRITE / ON_CHANGE |
| `HZ_STATE_CHARGE` | 559941152 | `0x21600620` | ✅ 存在 | READ_WRITE / ON_CHANGE |
| `HZ_GEAR_STATUS` | 557844012 | `0x2140062C` | ✅ 存在 | READ_WRITE / ON_CHANGE |
| `HZ_POWER_MODE` | 557844094 | `0x2140067E` | ✅ 存在 | READ_WRITE / ON_CHANGE |
| `HZ_ICU_ODOMETER` | 559941208 | `0x21600658` | ✅ 存在 | READ_WRITE / ON_CHANGE |
| `HZ_BMS8_STATEOFENERGY` | 559941213 | `0x2160065D` | ✅ 存在 | READ_WRITE / ON_CHANGE |
| `HZ_FUEL_LEVEL` | 559941122 | `0x21600602` | ✅ 存在 | READ_WRITE / ON_CHANGE |
| `HZ_FUEL_CONSUMPTION_THIS` | 559941221 | `0x21600665` | ✅ 存在 | READ_WRITE / ON_CHANGE |
| `HZ_CHARGE_STATE` | 557843992 | `0x21400618` | ✅ 存在 | READ_WRITE / ON_CHANGE |
| `INFO_EV_BATTERY_CAPACITY` | 291504390 | `0x11600106` | ✅ 存在 | READ / STATIC |
| `INFO_FUEL_CAPACITY` | 291504388 | `0x11600104` | ✅ 存在 | READ / STATIC |
| **`HZ_BDCS7_ODOMETER`** | 559941211 | `0x2160065B` | ❌ **不存在** | — |

### 由此产生的修正（v3.139）

1. **`HZ_BDCS7_ODOMETER` 已从 ODO 候选中移除**。该属性在真机 dump 中不存在，
   此前作为候选属于无效探测（`getRawProp` 必然返回空）。
2. **ODO 候选新增两个已验证后备**：
   - `HZ_PREM_MILEAGE_TOTLE` = 559941223 / `0x21600667`（NetaCarReader 第二顺位，单位 km）
   - `PERF_ODOMETER` = 291504644 / `0x11600204`（标准属性，NetaCarReader 兜底，单位 km）

## 三、已验证的类型与单位

以下来自 `NetaCarReader.smali` 的实现与注释（真机跑通）：

| 属性 | 类型 | 单位 | 依据（原文） |
|---|---|---|---|
| `HZ_STATE_CHARGE` `0x21600620` | FLOAT | **%**（百分比，直接使用） | `primary: HZ SOC direct 0x21600620 (FLOAT, percent) - NetaGuard-calibrated` |
| `HZ_SPEED_STATUS` `0x2160064D` | FLOAT | **km/h** | `primary: HZ_SPEED_STATUS 0x2160064d (FLOAT, km/h) - NetaGuard-calibrated` |
| `HZ_ICU_ODOMETER` `0x21600658` | FLOAT | **km**（未做换算） | `odometer: HZ 0x21600658 (NetaGuard-calibrated)`，输出 `addField(..., "km")` 且 `unitVerified=true` |
| `HZ_PREM_MILEAGE_TOTLE` `0x21600667` | FLOAT | **km** | 同上，第二顺位 |
| `PERF_ODOMETER` `0x11600204` | FLOAT | **km** | 同上，兜底 |
| `HZ_RESIDUAL_ODOMETER` `0x21400633` | FLOAT | **km**（续航） | `range: HZ_RESIDUAL_ODOMETER 0x21400633 (km)` |
| `EV_BATTERY_LEVEL` `0x11600309` | FLOAT | Wh | 与 `EV_BATTERY_CAPACITY` 比值作为 SOC 兜底 |
| `HZ_VEHICLE_REMAIN_KM` `0x214006B0` | INT32 | **km**（距保养） | README 特别注明「注意不是 0x21400698 请求通道」 |
| `HZ_BDCS4_TYRE_PRESSURE` `0x2161057F` | FLOAT[4] | **kPa**（÷100 → bar） | HAL 返回 boxed `Float[]`，顺序 `[FL, FR, RL, RR]` |
| `HZ_HVAC_PM25_STATUS` `0x214005FE` | FLOAT | µg/m³ | 空调关闭时常为 0 |
| `HZ_DRIVE_MODE_SET` `0x2140062A` | INT32 | 1=ECO 2=SPORT 3=COMFORT | — |

### 重要负面结论

- **`PERF_VEHICLE_SPEED`（`0x11600207`，标准车速 m/s）在该 HAL 上从不发布**
  （原文：`never publishes on this HAL (fallback only)`）。
  本项目车速直接用 `HZ_SPEED_STATUS`，未依赖该属性，故不受影响；
  但若将来要做车速兜底，**不要**用这个属性。

## 四、仍无依据的属性（继续标「待实车标定」）

外部资料同样**未给出**以下属性的单位/枚举语义，故维持 v3.137 的保守处理
（页面显示原值、不参与判定或仅作佐证）：

| 属性 | 状态 |
|---|---|
| `HZ_CHARGE_STATE` `0x21400618` | 属性**确认存在**，但枚举语义无任何资料 → 能量模块继续仅作佐证 |
| `HZ_BMS8_STATEOFENERGY` `0x2160065D` | 属性存在，单位（kWh）仅来自本项目上游 `EngineCtl` 的显示约定，外部无佐证 |
| `HZ_FUEL_LEVEL` `0x21600602` | 属性存在，单位未知（%? L?） |
| `HZ_FUEL_CONSUMPTION_THIS` `0x21600665` | 属性存在，单位未知 |
| `HZ_GEAR_STATUS` / `HZ_POWER_MODE` | 语义来自本项目 `PropCatalog`（档位 `1=P 2=R 3=N 4=D 5=S`、电源 `0=OFF 1=ACC 2=ON 3=CRANK`），外部资料未涉及 |

## 五、通道差异说明（重要）

两个项目读取属性的**通道不同**，这一点不影响属性 ID 的正确性，但影响权限要求：

| | uni-launcher-neta | car-workbench（本项目） |
|---|---|---|
| 读取方式 | `CarPropertyManager.getProperty(propId, areaId)` | 常驻 **root 引擎**经 `IVehicle`（HIDL V2_0）`get()` |
| 权限要求 | 需 `pm grant`：`CAR_SPEED`、`CAR_ENERGY`、`CAR_ENERGY_BATTERY`、`CAR_MILEAGE`、`CAR_INFO`、`CAR_VENDOR_EXTENSION`、`CAR_DYNAMICS_STATE` | root 进程直连 HAL，**不依赖上述 car 权限** |
| 取值 | `Number.floatValue()` / `intValue()` | `int32Values` / `floatValues` 数组首元素 |

注意：本项目 `getRawProp` **不透传 `int64Values`**。若将来要接入
`HZ_VEHICLE_REMAIN_KM` 等可能为 int64 的属性，需先扩展引擎输出。

## 六、本次改动清单

| 文件 | 改动 |
|---|---|
| `TripRecorder.java` | ODO 候选移除 `HZ_BDCS7_ODOMETER`，新增 `HZ_PREM_MILEAGE_TOTLE` / `PERF_ODOMETER`；属性注释补充类型单位依据 |
| `TripEngine.java` | `resolveOdo` 移除 v3.137 的四尺度单位猜测（单位已确认 km），保留正向/量级/合理性三重校验 |
| `TripPage.java` | 页面文案：ODO 单位由「未标注」改为「km」 |
| `EnergyPage.java` | `HZ_CHARGE_STATE` 提示补充「属性存在」 |
| `test/TestTripEngine.java` | `[11]`/`[13]` 改写为验证「非 km 读数被拒绝」的新行为 |

---

## 七、第三方 APK 交叉验证（哪吒卫士 v1.0.4）

### 资料

| 项 | 内容 |
|---|---|
| 文件 | `app-release-nzws-v1.0.4.apk`（61.7 MB） |
| 包名 | `com.nezha.weishi`（哪吒卫士），versionCode 104 / versionName 1.0.4 |
| 目标车型 | 代码中明确含 **「车型 哪吒 L」**、四路摄像头默认 `前=17 后=15 左=18 右=19` |
| 属性目录类 | `com.nezha.weishi.vehicle.HzVehiclePropertyCatalog`（15 条定义） |
| 其他关键类 | `HzVehicleSocSource`、`HzVehicleMotionStateSource`、`HzGearMapping`、`RootVehicleProbeService`、`VehiclePropertyDiagProbe`、`RootVehicleReadOnlyProbe` |
| 读取通道 | ① `com.cicv.carautomotive.CarService`（CICV，AIDL `transact`）② root + `CarPropertyManager`（`getFloatProperty`/`getIntProperty`）③ root + HIDL |

> 注意：该 APK 同时适配 **HZEP40（哪吒 S）**，代码中大量 `HZEP40` 字样，
> 且 `assets/vhal/vehicle-hidl-stub.jar` 的 README 明确写「来自 HZEP40/哪吒 S 真机拉取」。
> 但它**同时含哪吒 L 的车型分支**，故属性 ID 结论对 EP32 有效；
> 涉及 HZEP40 专属的摄像头编号等结论不可套用到 EP32。

### 7.1 属性 ID 与类型：与本项目完全一致 ✅

| 属性 | 本项目 ID | 哪吒卫士中的常量名 | 值 | 类型 |
|---|---|---|---|---|
| 车速 | 559941197 | `HZ_SPEED_STATUS_ID` / `PRIVILEGED_SPEED_ID` | **559941197** | FLOAT |
| SOC | 559941152 | `BATTERY_SOC_ID` / `SOC_PROPERTY_ID` | **559941152** | FLOAT |
| 档位 | 557844012 | `HZ_GEAR_STATUS_ID` / `GEAR_ID` / `GEAR_PROPERTY_ID` | **557844012** | INT |

`HzVehiclePropertyCatalog.definition()` 的类型判定逻辑为：

```
if (propId == 0x11600207 || propId == 0x21600620) → FLOAT
else → INT
```

即**只有车速与 SOC 是 FLOAT，其余全部 INT**——与本项目 `PropCatalog` 的标注一致。

### 7.2 车速单位：三方一致确认 km/h ✅

`VehiclePropertyDiagProbe` 的诊断输出直接拼接单位：

```
"HZ_SPEED_STATUS id=0x" + Integer.toString(0x2160064d, 16) + 原始值 + "km/h"
```

**未做任何换算**。进一步在 `HzVehicleMotionStateSource` 中：

- 优先读 `cicvSpeed`（`0x11600207` 标准属性，已是 m/s）；
- 失败才回退 `PrivilegedSignalHooks.readSpeedRaw()`（即 `HZ_SPEED_STATUS`，**km/h**），
  并执行 `div-float 3.6` 转为 m/s，日志字段名为 `privKmh` 与 `speedMps`。

**结论**：`HZ_SPEED_STATUS`（559941197）单位为 **km/h**，与
`NetaCarReader`（「FLOAT, km/h」）和本项目现有假设三方一致。

### 7.3 档位枚举：确认并发现一处差异 ⚠️

`HzGearMapping.toVehicleGear(int)` 的映射：

| 原始值 | 哪吒卫士 | 本项目 `PropCatalog` |
|---|---|---|
| 1 | `PARK` | `1=P` ✅ |
| 2 | `REVERSE` | `2=R` ✅ |
| **3** | **`UNKNOWN`** | `3=N` ⚠️ |
| 4 | `DRIVE` | `4=D` ✅ |
| 5 | `UNKNOWN` | `5=S` ⚠️ |

`RootPowerManagerGuardProbe` 另有常量 `OEM_PARK_GEAR = 1`，与 P 档=1 吻合。

**差异说明**：哪吒卫士只映射 1/2/4，把 3 和 5 都归为 `UNKNOWN`——
这**不代表 3 不是 N 档**，而是该 App 只需要区分 P/R/D 三态（用于哨兵/行车判断），
未处理的取值一律 fail-safe 到 UNKNOWN。本项目的 `1=P 2=R 3=N 4=D 5=S`
与上游 `PropCatalog` 注释一致，且更完整，**无需修改**。

### 7.4 SOC 归一化：发现一处需注意的边界 ⚠️

`HzVehicleSocSource$Companion.normalizePercent$app_release(F)` 的判定：

```java
if (Float.isInfinite(v) || Float.isNaN(v)) return 0;
if (0 < v && v < 100.0f) return (int) v;   // 0x42c8 = 100.0f
return 0;
```

即**严格小于 100.0**，SOC 恰为 100.0 时会被判为无效并返回 0。

**对本项目的影响**：本项目 `EnergyMonitor`/`TripRecorder` 直接使用 SOC 原值，
**没有**这个 `v < 100` 的限制，因此满电 100% 可正常参与判定——
这是本项目的**优势**，不应照搬该限制。
但反过来说，该 App 的做法提示：**SOC 读数可能存在异常值**，
本项目 `EnergyGuard` 已有 `MIN_JUMP_PCT`/`RATE_LIMIT` 与窗口判定，
建议额外补一道 SOC 合法区间校验（`0 ≤ soc ≤ 100`）。

### 7.5 本项目属性在该 APK 中的覆盖情况

| 属性 | 是否出现 | 说明 |
|---|---|---|
| `HZ_SPEED_STATUS` 559941197 | ✅ | 常量 + 诊断输出，单位 km/h |
| `HZ_STATE_CHARGE` 559941152 | ✅ | 常量 + 归一化逻辑，单位 % |
| `HZ_GEAR_STATUS` 557844012 | ✅ | 常量 + 枚举映射 |
| `HZ_POWER_MODE` 557844094 | ✅ | 字符串出现（`HzCarPowerStateSource`），**无 ID 常量与枚举** |
| `HZ_ICU_ODOMETER` 559941208 | ❌ | 未出现——该 App 是哨兵/记录仪，不做里程统计 |
| `HZ_BMS8_STATEOFENERGY` 559941213 | ❌ | 未出现 |
| `HZ_FUEL_LEVEL` / `HZ_FUEL_CONSUMPTION_THIS` | ❌ | 未出现 |
| `HZ_CHARGE_STATE` 557843992 | ❌ | 未出现 |
| `INFO_EV_BATTERY_CAPACITY` / `INFO_FUEL_CAPACITY` | ❌ | 未出现 |

**结论**：该 APK **无法为 ODO、能量、油耗、充电状态提供任何新依据**——
它只用车速/SOC/档位/灯光/门锁/安全带等「哨兵模式」所需信号。
这些属性的「待实车标定」状态**维持不变**。

### 7.6 新发现的可用属性

| 属性 | ID | 说明 |
|---|---|---|
| `HZ_ICU_SPEED` | **559941267** / `0x21600693` | `RootVehicleProbeService` 中的车速候选之一。本项目未使用；`NetaCarReader` 的 792 条 dump 中该 ID 存在（`0x21600693`，READ_WRITE/ON_CHANGE），可作为车速的第二后备 |
| `HZ_BUCKLE_STATUS` | 624952957 / `0x2540067D` | 安全带，area 1/4/16/32/64 |
| `HZ_TURN_LIGHT_STATUS` | 641729837 / `0x2640052D` | 转向灯，area 1/4 |
| `HZ_DDCU1_DOORAJAR` | 641729875 / `0x26400553` | 门未关，area 1/4/16/64 |
| `HZ_LOW_BEAN_STATUS` | 557843760 / `0x21400530` | 近光 |
| `HZ_HIGHT_BEAN_STATUS` | 557843761 / `0x21400531` | 远光 |
| `HZ_HAZARD_LAMP_STATUS` | 557843856 / `0x21400590` | 双闪 |
| `HZ_DOOR_LOCK_STATUS` | 557843948 / `0x214005EC` | 门锁 |
| `HZ_CENTER_LOCK_ON` | 557843792 / `0x21400550` | 中控锁 |

以上均为 INT 类型（除车速/SOC 外全部 INT），与 `definition()` 判定一致。

### 7.7 读取通道对比（三方）

| 项目 | 通道 |
|---|---|
| 哪吒卫士 | ① CICV `com.cicv.carautomotive.CarService`（AIDL transact，SOC 用 `transaction=11`、`readFloat`）② root + `CarPropertyManager` ③ root + HIDL |
| uni-launcher-neta | `CarPropertyManager.getProperty(propId, areaId)` |
| **car-workbench（本项目）** | 常驻 **root 引擎** + `IVehicle`（HIDL V2_0）`get()`，经 `getRawProp` 输出 `int32Values`/`floatValues` |

三者最终都落到同一套 VHAL 属性 ID。本项目 root 引擎直连，
**不需要** `pm grant` 那些 car 权限（哪吒卫士需要 `CAR_SPEED`/`CAR_ENERGY` 等）。

### 7.8 本次验证的净结论

| 项 | 结论 |
|---|---|
| 车速 559941197 单位 km/h | ✅ 三方一致（原值直用，不换算） |
| SOC 559941152 单位 %、FLOAT | ✅ 三方一致 |
| 档位 557844012 枚举 | ✅ 1=P/2=R/4=D 一致；3/5 哪吒卫士未映射，不构成反证 |
| 类型判定（仅车速/SOC 为 FLOAT） | ✅ 与本项目 `PropCatalog` 一致 |
| ODO / 能量 / 油耗 / 充电状态 | ⚠️ **该 APK 无任何依据**，维持「待实车标定」 |
| 新增可用 | `HZ_ICU_SPEED` 559941267 可作车速第二后备 |
| SOC 合法性校验 | 本项目 `TripEngine`/`EnergyGuard` 已有 `isValidSoc`（**闭区间** `0 ≤ v ≤ 100`），比哪吒卫士的 `v < 100`（严格小于，满电被判无效）更合理，**无需改动** |

---

## 八、v3.140 电池容量读数修正（实车反馈）

### 现象
用户实车反馈：行程记录可用，但**电池容量显示明显错误的大值/小值**（被钳到 150 或 10 kWh）。

### 根因
v3.139 的 `TripRecorder.probeVehicleInfo()` 用**量级猜测**解析 `INFO_EV_BATTERY_CAPACITY`：

```
[1000, 300000] → 除以 1000（假设 Wh）
[5, 1000)      → 直接当 kWh   ← 错误根源
```

该 `[5,1000)→kWh` 分支会把车机可能返回的非 Wh 原值误判：
- `401.7`（若车机以 0.1kWh 为单位）→ 当成 401.7 kWh → clamp 到 150
- `110`（若车机返回安时 Ah）→ 当成 110 kWh
- 反之标准 Wh 值若因单位差异落在小值区，也会被 clamp 到 10

这与之前 ODO 单位判定被批评的"多尺度猜测"是同类错误——用未经证实的假设去猜单位。

### 修正（v3.140）
依据真机已验证的属性关系（`uni-launcher-neta/NetaCarReader`）：
`EV_BATTERY_LEVEL(0x11600309) / INFO_EV_BATTERY_CAPACITY(0x11600106) × 100 = SOC%`

即两者同单位（Wh）。因此反过来可用**剩余电量 ÷ SOC** 反推总容量作交叉校验。

`TripEngine.parseCapacityKwh(raw, levelWh, soc)` 纯静态方法：

| 步骤 | 判定 | 处理 |
|---|---|---|
| 1 | 有交叉校验源（level>0 且 SOC∈[5,100]） | 反推 `totalWh = level/(soc/100)`，落在 [10000,150000] Wh 才有效 |
| 2 | raw ≈ totalWh（比值 0.75~1.33） | 单位 Wh → `raw/1000` |
| 3 | raw ≈ totalWh/1000 | 单位 kWh 直给 → `raw` |
| 4 | 两者都不匹配 | **不采信**，返回 NaN（不再猜单位、不再错误 clamp） |
| 5 | 无交叉校验源（增程车可能无 EV_BATTERY_LEVEL） | 严格按 Wh：`raw∈[10000,150000]`→`/1000`，其余 NaN |

回退链不变：**手动 > 车机读取 > 默认 40kWh**。原值、level、SOC 与采信结果全部写入日志，便于实车核对。

### 单测
`TestTripEngine` 新增 `[15]` 段 13 条断言（总 131 条）：覆盖标准 Wh、40170Wh→40.17、401.7/Ah 误判拒绝、越界拒绝、交叉校验（Wh 与 kWh 直给两种）、SOC 满电边界、level 缺失降级、区间边界。全过。

### 仍需注意
若车机 `INFO_EV_BATTERY_CAPACITY` 返回的既非 Wh 也非 kWh（例如确为 Ah 且无 `EV_BATTERY_LEVEL` 可交叉校验），本版本会**保守拒绝**并显示「内置默认/手动值」——这是刻意的安全退化：宁可显示可手填的默认值，也不显示一个错误的 150 kWh。实车若发现总是退化，请在日志中查看「INFO 原值=」一行并告知，可据此补一条精确的换算规则。

---

## 九、属性名称表交叉核对（car_prop_names.txt）

### 资料

| 项 | 内容 |
|---|---|
| 文件 | `car_prop_names.txt`（1052 行） |
| 内容 | **802 条 `0xID → 属性名` 对照** + **250 条真机采样**（含 `floatValues`/`int32Values` 实际读数） |
| 车型 | 哪吒 L（EP32）——与本项目目标一致 |
| 价值 | 这是继 `carprops.json`（792 条）之后**第二份独立来源的属性清单**，且多了真机采样值 |

### 9.1 存在性核对：全面印证，无冲突 ✅

用 802 条名称表核对本项目全部属性：

| 属性 | 名称表中 | 真机采样 |
|---|---|---|
| `HZ_SPEED_STATUS` `0x2160064D` | ✅ | float=`[70.90625]` |
| `HZ_STATE_CHARGE` `0x21600620` | ✅ | float=`[47.9]` |
| `HZ_GEAR_STATUS` `0x2140062C` | ✅ | int32=`[4]` |
| `HZ_POWER_MODE` `0x2140067E` | ✅ | int32=`[2]` |
| `HZ_ICU_ODOMETER` `0x21600658` | ✅ | float=`[36758.7]` |
| `HZ_FUEL_LEVEL` `0x21600602` | ✅ | float=`[16.4]` |
| `HZ_BMS8_STATEOFENERGY` `0x2160065D` | ✅ | 无采样 |
| `HZ_FUEL_CONSUMPTION_THIS` `0x21600665` | ✅ | 无采样 |
| `HZ_CHARGE_STATE` `0x21400618` | ✅ | 无采样 |
| `INFO_EV_BATTERY_CAPACITY` `0x11600106` | ✅ | 静态属性无采样 |
| `INFO_FUEL_CAPACITY` `0x11600104` | ✅ | 静态属性无采样 |
| 后备 `HZ_PREM_MILEAGE_TOTLE` `0x21600667` / `PERF_ODOMETER` `0x11600204` / `EV_BATTERY_LEVEL` `0x11600309` | ✅ | 均无采样 |
| **`HZ_BDCS7_ODOMETER` `0x2160065B`** | ❌ **仍不存在** | — |

**结论**：与 `carprops.json` 完全一致——`0x2160065B` 在两份独立清单中都不存在，
v3.139 移除它的决定得到**二次印证**。

### 9.2 真机采样值：印证已确认的单位 ✅

采样值量级与已确认单位**自洽**，不构成新结论，但提供了独立佐证：

| 属性 | 采样值 | 量级判断 |
|---|---|---|
| `HZ_ICU_ODOMETER` | 36758.7 | 总里程 36758.7 km，符合 **km** 单位（若为 0.1km 则是 3675.87km，偏低但非不可能；结合 NetaCarReader 的 `unitVerified=true`，km 结论稳固） |
| `HZ_SPEED_STATUS` | 70.90625 | 车速 70.9，符合 **km/h** |
| `HZ_ICU_SPEED` `0x21600693` | 74.0 | 与同一时刻附近车速同量级 → **进一步支持它也是 km/h**（但见 9.4，仍不接入） |
| `HZ_STATE_CHARGE` | 47.9 | SOC 47.9%，符合 **%** |
| `HZ_GEAR_STATUS` | 4 | =D 档（行驶中），与 `PropCatalog` 枚举一致 ✅ |
| `HZ_POWER_MODE` | 2 | =ON（行驶中），与 `PropCatalog` 枚举一致 ✅ |
| `HZ_FUEL_LEVEL` | 16.4 | 油量 16.4，**L 与 % 均可能**，见 9.3 |

### 9.3 待实车标定属性：本资料仍无法升级 ⚠️

| 属性 | 本次核对结果 |
|---|---|
| `HZ_CHARGE_STATE` `0x21400618` | 名称表有此 ID，但**无采样、无枚举注释** → 维持「仅作佐证」 |
| `HZ_BMS8_STATEOFENERGY` `0x2160065D` | 名称表有此 ID，但**无采样、无单位注释** → 维持「显示原值」 |
| `HZ_FUEL_LEVEL` `0x21600602` | 有采样 16.4，但**16.4 既可能是 L（油箱约 50L 的 1/3）也可能是 %**；名称表无单位注释 → 维持「单位未知」 |
| `HZ_FUEL_CONSUMPTION_THIS` `0x21600665` | 名称表有此 ID，但**无采样、无单位注释** → 维持「显示原值」 |
| `HZ_FUEL_LEVEL_ESTIMATED` `0x21400F92` | 采样 int32=`[17]`，整数——与 `HZ_FUEL_LEVEL`(float 16.4) 量级接近但类型不同，进一步说明油量存在多套表示，单位仍需实车确认 |

**关键**：这份文件是**名称对照 + 采样快照**，**不含任何单位或枚举语义注释**。
因此第四章的「待实车标定」结论**全部维持不变**——不因"有采样值"就推断单位。

### 9.4 能量流属性族：新发现，仅记录不接入 📋

名称表中出现一族此前未关注的能量属性（真机存在）：

| 属性 | ID | 采样 |
|---|---|---|
| `HZ_ENERGY_FLOW_STATUS` | 557844076 / `0x2140066C` | int32=`[3]`（枚举含义未知） |
| `HZ_ENERGY_TOTAL` / `HZ_ENERGY_DRV` / `HZ_ENERGY_AC` / `HZ_ENERGY_ELC` / `HZ_ENERGY_REP` / `HZ_ENERGY_WID` | 559941238~243 | 无采样 |
| `HZ_ENERGY_CONSUMP` | 559941244 / `0x2160067C` | float=`[5.0]`（单位未知） |
| `HZ_BATTERY_VOLTAGE` / `HZ_BATTERY_CURRENT` / `HZ_DC_VOLTAGE` / `HZ_DC_CURRENT` | 559941219/220/215/216 | 无采样 |
| `HZ_AVERAGE_POWER` | 557844112 / `0x21400690` | 无采样 |
| `EV_BATTERY_INSTANTANEOUS_CHARGE_RATE` | 291504908 / `0x1160030C` | 无采样（标准属性，kW） |

**决定**：这些属性**单位/枚举均无注释**，按一贯原则**不接入代码**。
此处仅作清单记录，供将来若有单位文档时参考。特别注意 `HZ_ENERGY_FLOW_STATUS=3`
不能擅自解读为"充电中/放电中"——这正是之前批评的"枚举猜测"错误。

### 9.5 与旧 dump 的差异

新名称表 802 条 vs 旧 dump 792 条，**新增的 10 条全是标准 VHAL 属性**
（`AP_POWER_BOOTUP_REASON`、`DISPLAY_BRIGHTNESS`、`AP_POWER_STATE_*`、`HW_KEY_INPUT`、
`VEHICLE_MAP_SERVICE`、`OBD2_*`），与本项目两个模块**无关**；旧 dump 的 792 条全部被覆盖。

### 9.6 净结论

| 项 | 结论 |
|---|---|
| 属性存在性 | ✅ 两份独立清单一致，`0x2160065B` 双重确认不存在 |
| 已确认单位（车速/SOC/ODO/档位/电源） | ✅ 真机采样值量级自洽，额外佐证 |
| 待实车标定（充电状态/能量/油耗/油量） | ⚠️ **维持不变**——无单位/枚举注释 |
| 能量流属性族 | 📋 新发现，仅记录不接入 |
| 代码改动 | **无**（本次为纯核对，结论均「已一致」或「不接入」） |
