// v1.47：车机语音 SDK（思必驰）TTS 结果回调接口的规范 AIDL 源。
// 原 voice-sdk.jar 为反编译重编译产物，Stub 被拍平成顶层类导致嵌套引用失败，
// 故以本源码经 aidl 工具重新生成标准类（协议与原产物一致：DESCRIPTOR=
// "com.hozonauto.aispeech.ITTSResultCallBack"，transaction code 1/2/3 按方法声明顺序，
// onPlayBeginning 为 oneway——jar 字节码 transact flag=1 实证），构建时从 jar 剔除冲突类。
package com.hozonauto.aispeech;

interface ITTSResultCallBack {
    // jar 字节码实证 oneway（Proxy.transact flag=1）
    oneway void onPlayBeginning(String id);
    void onPlayEnd(String id, int code);
    void onPlayError(String id, String reason);
}
