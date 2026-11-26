package com.example.vehiclespeed;

// App 进程实现的回调接口：引擎(root 进程)推属性事件给 App。
// 注：AIDL 方法统一指定 id；onEvent 固定 = 2（与已发布版本的 transaction code 一致）。
interface IVehicleEventCallback {
    // 收到属性事件，json = {"prop":..,"area":..,"value":..,"ts":..}
    void onEvent(String json) = 2;

    // v1.40：引擎播放动作改由 App 进程执行（root 进程无 /sdcard 权限且媒体栈
    // 受限）。App 端同步 prepare+start 后返回 true（已开始）/false（失败）。
    boolean onPlay(String path, int usage) = 3;

    // v1.47：引擎 TTS 播报动作回调到 App 进程（绑定车机语音服务
    // com.aispeech.lyra.adapter 的 AISpeechServices）。App 端发起播报后返回
    // true（已提交语音服务）/false（失败）；实际播报完成经 ITTSResultCallBack 异步通知。
    boolean onTts(String text, int priority) = 4;
}
