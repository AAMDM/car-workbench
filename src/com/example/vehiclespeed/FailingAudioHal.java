package com.example.vehiclespeed;

/**
 * 音频域 HAL 初始化失败的占位：进程活着、binder 通着，但调用如实报错（不造假数据）。
 */
public class FailingAudioHal implements AudioHal {

    private final Throwable cause;

    public FailingAudioHal(Throwable cause) {
        this.cause = cause;
    }

    private RuntimeException fail() {
        return new RuntimeException("音频域 HAL 初始化失败（IHzAudioControl）", cause);
    }

    @Override
    public String exec(String op, String arg) {
        throw fail();
    }

    @Override
    public String status() {
        return "failing";
    }
}
