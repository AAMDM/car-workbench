# 行车行程记录模块（Trip Log）— 设计方案与五轮自主分析

- **基线代码**：AAMDM/car-workbench 最新 `main`（commit `9cb6c2f`，v3.133，2026-12-12）
- **目标**：新增「行车行程记录」模块，记录每次行驶的公里数、起止时间/时长、速度、电耗等；轨迹无数据不做
- **正文包含**：方案 v1 → 五轮自主评审（R1~R5）→ 定稿方案 → 实施与验证计划

---

## 0. 结论先行

### 0.1 能不能用现有的「工作流模块」来实现？—— 不能作为主实现

现有工作流模块 = `RuleEngine`（root 进程规则引擎）+ `RuleUi`（规则编辑/列表页），本质是 **ECA（事件-条件-动作）自动化**：

| 行程记录需要 | 工作流模块现状 | 能否满足 |
|---|---|---|
| 1Hz 周期采样、速度对时间积分算里程 | 只有「属性变化沿」触发（trigProp/op/value）+ 规则冷却；**没有周期定时触发器**（`delay` 只是动作序列里的等待步，不是定时触发） | ✗ |
| 记录起止时间戳、时长、最大速度、SOC 起止 | 全局变量仅 **int 标量**（set/add/sub），无浮点、无时间、无数组 | ✗ |
| 每次行程一条历史记录（列表/详情/统计） | 变量落盘 `vehicle_vars.json`，无记录列表结构，无行程 UI | ✗ |
| 行程起止状态机（起步滞回、等红灯不截断、P 档/下电收尾、异常断流收尾） | 条件只支持属性比较的 AND 组合 + 冷却；没有跨事件状态机与时间窗口 | ✗ |
| 页面在 App 进程展示 | RuleEngine 跑在 root 进程，要加 AIDL 协议（须升 ENGINE_VERSION）才能取数据 | 不必要地复杂 |

**结论**：行程记录不是「事件触发一次动作」的问题，而是「持续采样 + 积分 + 状态机 + 记录列表」的问题，与工作流模型不匹配。
**处理方式**：不复用工作流，保持 `RuleEngine/RuleUi` 零改动；仅复用它们共同的底层通道 `IVehicleBridge.getRawProp`（读取车辆属性）与 `AppCore` 的进程级生命周期（与 GearLink、DcPStop 同款接入）。这样「工作流模块」和「行程模块」完全解耦、互不影响。

### 0.2 数据可得性（决定范围）

| 数据 | 来源属性 | 可得性 |
|---|---|---|
| 车速 km/h | `HZ_SPEED_STATUS`（559941197，float） | ✅ 已有成熟用法（BlindPage 车速门禁） |
| 电池 SOC % | `HZ_STATE_CHARGE`（559941152，float） | ✅ SentryPage 已在用 |
| 档位 | `HZ_GEAR_STATUS`（557844012，int，1=P 2=R 3=N 4=D 5=S） | ✅ GearLink 已在用 |
| 电源模式 | `HZ_POWER_MODE`（557844094，int，0=OFF 2=ON/Ready） | ✅ 属性表已有 |
| 里程 | **无总里程/ODO 属性** → 用「车速 × 时间」积分估算 | ⚠️ 估算（写明） |
| 电耗 | 无直接电耗属性 → 用「(SOC 起始 − SOC 结束) × 电池容量」估算 | ⚠️ 估算（容量可配置） |
| 油耗 | **属性目录中无油量/燃油液位属性**（全仓库检索无果） | ✗ 不做数值，UI 明示「未提供油量属性」 |
| 轨迹 | 无 GPS/定位权限/定位数据 | ✗ **不做**（用户已允许） |

---

## 1. 方案 v1（初稿）

### 1.1 范围

**做**：自动识别每次行驶（起止）、记录起止时间/时长、行驶里程（估算）、平均/最高车速、电耗（估算）、SOC 起止；历史列表/详情/删除/清空/累计统计；自动记录开关；电池容量设置。
**不做**：轨迹、油耗数值、云端同步（全部本地）。

### 1.2 架构（解耦 + 最小接入）

```
                    ┌──────────────── 新增模块（4 个新文件，独立包内类）────────────────┐
   App 进程         │  TripEngine  纯 Java 状态机+积分（无 Android 依赖，可 host 单测）      │
                    │  TripStore   JSON 持久化（trips.json / trip_active.json / prefs）   │
                    │  TripRecorder 采样调度（HandlerThread 1Hz）→ TripEngine → TripStore  │
                    │  TripPage    UI（程序化构建到 llTrip）                              │
                    └────────────────────────────────────────────────────────────────┘
       │ 读取车辆属性（现有通道，不改协议）
       ▼
   AppCore.bridge.getRawProp(...)  ──▶  root 引擎（IVehicleBridge，零改动）
```

**对现有文件的改动（全部为「接入点」，不改原有逻辑）**
1. `res/layout/activity_main.xml`：+1 个导航项 `navTrip`（"记录与监控"分组）、+1 个页面容器 `pageTrip`（ScrollView + `llTrip`）
2. `MainActivity.java`：字段 2 个 + `findViewById` + 点击监听 + `TripPage.init()` + `showPage` 里 3 行（显隐/选中/`TripPage.setVisible`）
3. `AppCore.java`：`init()` 里 +1 行 `TripRecorder.init(sCtx)`（与 GearLink/DcPStop 同模式，进程级、幂等）
4. 不改：`RuleEngine/RuleUi`、AIDL、`EngineMain`（不涉及协议，无需升 `ENGINE_VERSION`）、`AndroidManifest`（无新权限）、`build.sh`

### 1.3 数据模型（每条行程）

| 字段 | 含义 |
|---|---|
| startWall / endWall | 起止时间（墙钟 ms） |
| durationMs / movingMs | 总时长 / 行驶时长（车速≥1km/h 的累计，单调时钟累计） |
| distanceKm | 里程（速度积分，梯形法） |
| maxSpeedKmh / avgSpeedKmh / movingAvgKmh | 最高速 / 全程均速 / 行驶均速 |
| socStart / socEnd / capacityKwh | SOC 起止% / 计算用电池容量 |
| energyKwh / kwhPer100km | 电耗 kWh / 百公里电耗 |
| endReason | 结束原因（P档驻车/静止超时/车辆下电/手动结束/数据超时/上次中断收尾） |

### 1.4 状态机（v1）
- 起步：车速 ≥ 3 km/h 连续 2 个采样点 → RUNNING（滞回防抖）
- 结束：idle 60s（v1 方案，待评审） / P 档 / 下电
- 里程：`distance += 均速 × dt`

### 1.5 持久化
`getFilesDir()/trips.json`（历史，最新在前）、`getFilesDir()/trip_active.json`（进行中现场，供崩溃恢复）；SharedPreferences `trip`（auto 开关、电池容量）。

### 1.6 UI（页签：记录与监控 → 「行程」）
状态卡（当前是否记录中 + 实时里程/时长/车速）｜操作（自动记录开关、结束当前行程、电池容量）｜累计卡｜历史行程列表（点开详情、长按删除）｜局限说明。

### 1.7 分支管理
`main` 保持上游最新（`9cb6c2f`）→ 新建 `feat/trip-log` 开发 → 提交分主题（设计文档 / 引擎+存储 / 采样器 / 页面+导航 / 构建版本）→ 构建验证后交付 APK。此前的 `feat/r3-theme` 单独保留不合入（基于旧版 v3.85，且上游 v3.122 已做 UI 美化，避免大范围冲突）。

---

## 2. 五轮自主分析（R1 ~ R5）

### R1 · 数据正确性与数据源边界

**审查视角**：属性含义/单位/异常值；有没有拿不到的数据被假装拿到。

**发现与决策**
1. 车速单位经 BlindPage 用法确认为 km/h；SOC 为 0–100 的百分比 float。
2. **无燃油液位属性**（PropCatalog 54 项 + 全仓库检索均无「油/燃油/续航」）：油耗不能伪造。→ 数据模型保留 `fuel` 语义位置但不产出数值；UI 明确显示「油耗 —（当前属性目录未提供油量属性）」；不做虚假估算。
3. **无定位/GPS**：轨迹不做（符合用户要求）。
4. `HZ_ENERGY_ELC`「电能量」数值语义未知（可能不是消耗量），不采用；电耗改为「SOC 差 × 可配置电池容量」，并标注为估算。
5. 脏数据防护：车速须有限、0≤v≤250，否则本采样点无效；SOC 须 0–100；齿轮只认 1–5（GearLink 已有 255/INT_MIN 无效值经验）；`getRawProp` 抛异常/JSON 异常 → 该次采样记 invalid，不更新积分。
6. SOC 量化误差：SOC 常见 1% 步进，短途 ΔSOC 小、波动的误差可达 ±1%×容量 → UI 把电耗标为「估算」，百公里电耗仅在里程 > 0.01 km 时给值。
7. 电池容量默认 **40.0 kWh**（哪吒 L 增程版约 40.3 kWh），可在页面修改（10–150 kWh），容量用于计算且随记录落盘，改容量只影响之后的行程。

### R2 · 状态机与里程积分的边界条件

**审查视角**：误触发/漏触发、等红灯、倒车、采样抖动、断流、重复起程。

**发现与决策（相对 v1 的修正）**
1. **v1 的 idle 60s 结束会截断等红灯** → 改为：`车速<1 km/h 持续 180s` 才结束；更优先的结束条件：**P 档持续 5s**、**电源 OFF 持续 30s**（三者任一满足即结束）。
2. 起步防抖：`车速≥3 km/h` **连续 2 个采样点**，且 `档位≠P`、`电源≠OFF`；结束后加 **5s 起程锁定**，避免停车瞬间又起新行程。
3. 积分用**单调时钟**（`SystemClock.elapsedRealtime`）算 dt，墙钟（`currentTimeMillis`）只做展示；`dt` 上限夹到 5s；**采样间隔 >30s 视为断流，该段不积分、不计时长**，并重置上一速度（不搞「跨断流猛加里程」）。
4. 里程用**梯形积分**：`(v_prev + v_cur)/2 × dt`，比矩形法稳。
5. maxSpeed 只统计本行程内有效样本；avgSpeed=里程/总时长；另算 movingAvg=里程/行驶时长（剔除等灯）。
6. **数据超时收尾**：连续 5 分钟没有有效车速（引擎断了/属性读不到）→ 以最后有效样本时间收尾，避免永久挂起。
7. **最短行程过滤**：结束时长 <30s 且里程 <0.02 km 的丢弃（防挪车/抖动产生垃圾记录）。
8. 倒车/低速：起步门槛 3 km/h 已滤掉绝大多数原地挪动；行程内低速照常按速度积分（不区分 R/D）。

### R3 · 架构解耦与生命周期

**审查视角**：接入点是否最小、是否碰了不该碰的协议、进程/线程与生命周期是否稳。

**发现与决策**
1. **纯逻辑抽离**：状态机+积分独立成 `TripEngine`（纯 Java、无 Android import）→ 可在本机 JVM 直接跑单测（本环境无法上真车，这是最有价值的验证手段）。
2. **不订阅事件**：若接 `AppCore.subAdd("trip")` 需改 `AppCore.eventCb` 分发链（现有多功能都挤在里面）；且订阅只在「变化沿」推送，无法做 1Hz 积分。→ 用 **1Hz `getRawProp` 轮询**（4 次/秒 IPC，开销可接受）；**空闲时 2s 一次**，自动记录关闭且无行程时不采样（零 IPC）。
3. **独立线程**：采样用独立 `HandlerThread("trip-sampler")`，不占 `AppCore.exe`（单线程，容易被长 shell 阻塞）。
4. **不碰 AIDL/EngineMain** → 无需改 `ENGINE_VERSION`，满足 AGENTS.md 的向后兼容要求；`RuleEngine/RuleUi` 零改动。
5. **生命周期**：`TripRecorder.init` 在 `AppCore.init` 内调用（MainActivity.onCreate 会调，重复调用由 `started` 幂等保护）；App 进程有 `SentryService.startResident` 常驻前台服务保活（现有机制）；开机由 `BootReceiver` 拉起 → 自动恢复。
6. **UI 刷新与可见性**：`TripPage.setVisible(true/false)` 在 `showPage` 切换时启停 1s UI ticker，避免页面不可见时空跑。
7. **并发**：`TripEngine` 方法 `synchronized`；UI 的结束/删除动作 post 到采样线程串行执行；`TripStore` 静态锁保护读写。

### R4 · 持久化、崩溃恢复与数据完整性

**审查视角**：断电/杀进程丢数据、文件损坏、文件无限增长、并发写。

**发现与决策**
1. **原子写**：先写 `*.tmp` 再 `renameTo` 覆盖，避免半截 JSON；读失败按空处理并记日志。
2. **进行中行程快照**：每 5s + 起止状态变化时写 `trip_active.json`（含 `lastWall`）。
3. **启动恢复**：`init` 时读 `trip_active.json`：
   - `lastWall` 距今 ≤10 分钟 → 用 `nowMono − (nowWall − lastWall)` 还原单调时钟进度，继续计程；
   - 超过 10 分钟 → 视为上次异常中断，按最后采样时间收尾并保存（过短则丢弃）。
4. **逐条容错**：`trips.json` 解析时每条 try/catch，坏条目跳过，不因一条坏数据丢全部。
5. **容量上限**：最多保留 300 条（超出丢最旧），预计 <100 KB；列表写入后按 startWall 倒序。
6. **统计口径**：累计次数/里程/电耗从历史列表即时汇总（不单独落盘，避免不一致）。
7. **删除**：单条按 startWall 精确删除；清空需二次确认；只动 `filesDir` 下本模块文件，不碰外部路径（符合 AGENTS.md 路径安全要求）。
8. 设置项：`trip` SharedPreferences（auto 默认 **开**；capKwh 默认 40.0、范围 10–150 校验）。

### R5 · 体验一致性、可测性与构建交付

**审查视角**：与现有页面风格一致、边界文案、如何证明做对了、如何构建交付。

**发现与决策**
1. **UI 风格**：复用现有 token（`@color/text_primary/secondary/quaternary`、`@drawable/shape_card`）与程序化构建方式（同 `llSfx` 容器思路，减少 XML 侵入）。
2. **文案诚实**：页面固定说明「里程由车速积分估算；电耗按 SOC 变化×电池容量估算；轨迹需定位数据（不采集）；油耗需油量属性（当前车型未提供）」。
3. **交互**：自动记录开/关（关时若正在记录则先结束并保存当前行程）；「结束当前行程」按钮仅在记录中显示；点卡片看详情、长按删除（确认）；清空历史（确认）；电池容量输入校验（10–150，非法不保存并提示）。
4. **可测性**：新增 host 单测（`/tmp` 下，不入仓库不进 APK）：用 `javac` 编译 `TripEngine.java` + 测试类，覆盖场景：
   - 正常行程：起步→巡航 60s@60km/h→停车 → 验证里程≈1km、max=60、均速、时长
   - 等红灯 120s 不结束；静止 181s 结束
   - P 档 6s 结束；下电 31s 结束
   - 断流 45s 不加里程；5 分钟无数据自动收尾
   - 短行程过滤；SOC 差→电耗/百公里电耗
   - 恢复现场（restore）继续积分；异常快照收尾
   - 连续采样 1Hz 的精度：60 个样本 60km/h → 恰好 1.000 km（梯形法）
5. **构建**：`build.sh` 的 `find src -name "*.java"` 自动编入新类（无需改脚本）；按既有方式同步到 `/workspace/vehicle-speed-app` 执行 `bash build.sh`；构建后校验：`BUILD OK` + `apksigner verify` + `dexdump` 确认 4 个新类进入 `classes.dex`。
6. **版本标识**：本地 `update.json` 的官方 versionCode 已到 649，而仓库 `.version_code` 只有 609 → 若不处理，装上我们的包会被官方更新「升级覆盖」。→ 本分支构建把 `.version_code` 基值提到 **700**（构建后 701），`versionName` 改为 **3.134-trip**，避免被官方包覆盖，同时在关于页可辨识。
7. **已知未验证项（如实声明）**：无真车/车机，无法验证实车 HAL 返回值与采样频率下的实际功耗；无法验证真机安装；状态机与积分逻辑以 host 单测 + 代码审阅为准。

---

## 3. 定稿方案（v6）关键参数

| 参数 | 取值 |
|---|---|
| 采样周期 | 行驶 1s / 空闲 2s（自动记录关闭且无行程时不采样） |
| 起步 | 车速≥3 km/h 连续 2 tick，且档位≠P、电源≠OFF |
| 结束 | P 档≥5s / 电源 OFF≥30s / 车速<1 持续 180s / 手动 |
| 数据超时 | 5 分钟无有效车速 → 自动收尾 |
| 断流 | 采样间隔>30s，该段不积分不计时；单次积分 dt 夹到 ≤5s |
| 最短行程 | 时长<30s 且里程<0.02km → 丢弃 |
| 里程 | 梯形积分 `(v_prev+v_cur)/2 × dt` |
| 电耗 | `(socStart−socEnd)/100 × 容量`；百公里=电耗/里程×100 |
| 容量 | 默认 40.0 kWh，可设 10–150 |
| 存储 | `filesDir/trips.json`（≤300 条，倒序）+ `filesDir/trip_active.json`；prefs `trip` |
| 文件 | 新增 `TripEngine.java` `TripStore.java` `TripRecorder.java` `TripPage.java` |
| 接入 | `activity_main.xml`（2 块）、`MainActivity.java`（约 10 行）、`AppCore.java`（1 行） |
| 不改 | AIDL / EngineMain / RuleEngine / RuleUi / Manifest 权限 / build.sh 逻辑 |

---

## 4. 实施与验证计划

1. `git checkout -b feat/trip-log`（基于 `main` `9cb6c2f`）
2. 提交：设计文档 → `TripEngine`+`TripStore` → `TripRecorder` → `TripPage`+布局+接入 → 构建版本元数据
3. host 单测：`javac` + `java` 运行 TripEngine 场景测试（全部通过）
4. 同步到 `/workspace/vehicle-speed-app` → `bash build.sh` → `BUILD OK` + `apksigner verify` + `dexdump` 查新类
5. 交付：源码分支（含 commit 列表）、APK、本方案文档
