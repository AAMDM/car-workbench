package com.example.vehiclespeed;

import com.example.vehiclespeed.IVehicleEventCallback;

// Shizuku UserService <-> App 的 AIDL 桥接：全部以 String(JSON) 进出
// 注：AIDL 要求所有方法统一指定 id（destroy 的 id 是 Shizuku server 约定的
//     固定 transaction code，见官方 demo IUserService.aidl）
interface IVehicleBridge {
    // 读取驾驶模式（JSON: {"mode":3,"label":"舒适"}）
    String getMode() = 1;
    // 设置驾驶模式（1=节能 2=运动 3=舒适）
    String setMode(int mode) = 2;
    // 读取任意原始属性（JSON，int32Values/floatValues 均返回）
    String getRawProp(long propId, int areaId) = 3;
    // Shizuku server 约定的销毁方法：unbind 时 server 以固定 code 调用，
    // 实现里应做清理并 System.exit() 结束 root 进程
    void destroy() = 16777114;
    // 环境探测（JSON: {"hal":"real"|"mock"|"failing"|"none","pid":..}）
    // 在服务端进程内判断 HAL 是否真实可用，App 端自己判不准
    String info() = 4;
    // 订阅属性事件（HAL 原生 push，ON_CHANGE 用 sampleRate=0；无轮询兜底）
    // propsJson: [{"prop":557844010,"areaId":0,"sampleRate":0}, ...]（多属性预留）
    // 事件经 IVehicleEventCallback 反向回调到 App；返回 {"ok":true,"count":N} 或 {"error":..}
    String subscribe(String propsJson, IVehicleEventCallback cb) = 5;
    // 退订全部已订阅属性
    String unsubscribe() = 6;
    // 泛化写入任意属性：valuesJson 如 {"int32":[1]} 或 {"float":[75.5]}
    String writeProp(long propId, int areaId, String valuesJson) = 7;
    // 音频域（IHzAudioControl DSP HAL）：op="get"/"set"/"params"
    //   set: arg="方法名:整数值"（如 "setPersonalAVAS:1"）
    //   get: arg="方法名"（如 "getAVASMode"）
    String audioExec(String op, String arg) = 8;
    // ---- v1.26 规则引擎（P1：引擎常驻 root 进程，App 只负责启停与监视）----
    // 启动引擎（重建硬编码规则并订阅触发属性）；幂等，可重复调用
    String startEngine() = 9;
    // 停止引擎（退订阅+清规则，root 进程保留，binder 仍通，可再次 start 秒级恢复）
    String stopEngine() = 10;
    // 引擎状态（JSON: {"state":"running|stopped|error","rules":N,"hits":N,"recent":[...]}）
    String engineStatus() = 11;
    // ---- v1.27 规则管理（P2：自建工作流。规则标识=name，同名 add 即更新）----
    // 新增/更新规则。ruleJson 格式：
    //   {"name":"..","enabled":true,"trigProp":N,"trigVal":N,
    //    "conds":[{"label":"..","prop":N,"value":N}],
    //    "actions":[{"type":"vehicle","prop":N,"area":N,"value":N}
    //              |{"type":"audio","method":"..","value":N}]}
    String addRule(String ruleJson) = 12;
    // 按名删除规则
    String removeRule(String name) = 13;
    // 启用/禁用规则
    String setRuleEnabled(String name, boolean enabled) = 14;
    // 全部规则 JSON 数组
    String listRules() = 15;
    // ---- v1.37 手动触发（快捷任务卡）----
    // 跳过触发匹配与条件评估、绕过冷却，直接执行指定规则的动作序列（同步等待 ≤15s）。
    // 返回 {"ok":true,"fails":N} 或 {"error":..}；写入照常登记防环。
    String triggerRule(String name) = 16;
    // ---- v1.45 方向盘按键捕获（引擎 evdev 直读）----
    // 开启捕获：引擎把下一个按下事件的扫描码经回调 onEvent 推送 {"t":"keycap","code":N}
    // 返回 {"ok":true} 或 {"error":..}
    String startKeyCapture() = 17;
    // 取消捕获（对话框关闭/再点取消都要调，否则引擎残留一次性 sink）
    String stopKeyCapture() = 18;
    // ---- v2.51 引擎文件服务（回放列表/删除走引擎 root 进程，免 adb）----
    // 递归枚举 rootsJson 下的文件（depth 限制层级；extsJson 如 [".mp4","events.txt"]，
    // 空=全部）。root 进程不受 sdcardfs readdir 拦截。返回 {"ok":true,"files":[{p,s,m}]}
    String fsFind(String rootsJson, int maxDepth, String extsJson) = 19;
    // 受控删除：path 必须在 rootsJson 某个根的规范路径之下（防越权），目录递归删
    // 返回 {"ok":true} 或 {"error":..}
    String fsRm(String path, String rootsJson) = 20;
    // ---- v2.52 引擎通用 shell（收编 adb 依赖：相机 uid 保险/媒体暂停等 root 命令）----
    // root 进程执行任意命令（仅本 App 自身调用；每条命令 Trace 留痕）
    // 返回 {"ok":true,"exit":N,"out":"..."} 或 {"error":..}；超时 8s
    String shell(String cmd) = 21;
}
