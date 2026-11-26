package com.example.vehiclespeed;

import android.util.Size;

import java.io.File;

/**
 * P6.5 解耦：哨兵相机引擎共享回调（预览引擎 SentryPreview 与录制引擎
 * SentryRecorder 共用同一接口形状，MainActivity 一套回调处理两路）。
 * 预览引擎只会触发 onOpened/onError；录制引擎五条全会用。
 */
public interface SentryCamListener {

    /** 相机出流就绪（主线程）。预览引擎 size=预览分辨率；录制引擎 size=null（无预览流） */
    void onOpened(String camId, Size size);

    /** 引擎失败（主线程），msg 为原因摘要 */
    void onError(String camId, String msg);

    /** 开始录制成功（主线程），size=实际录制分辨率 */
    void onRecordStarted(String camId, File file, Size size);

    /** 停止成功（主线程）。stop 失败（无有效帧）也走此回调并置 ok=false */
    void onRecordStopped(String camId, File file, boolean ok);

    /** 录制启动/运行失败（主线程），可能留下未完成文件由调用方决定删除 */
    void onRecordError(String camId, String msg, File partial);
}
