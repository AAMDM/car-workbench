# CarWorkbench 车控工作台

面向车机 Android 端的车控工作台应用（无 Gradle，纯 aapt2/javac/d8 命令行构建），通过常驻 root 引擎桥接车辆 HAL 属性，实现车控、行车记录仪、哨兵模式、自动化规则等能力。

> 仅供学习研究使用。应用依赖特定车型的车辆属性（HZ_*）与引擎服务，在其他设备上运行需要适配。

## 功能一览

- **车控**：快捷卡片（空调/充电/灯光/后视镜/无线充电等属性直写）、全屏/分屏切换、音频域控制
- **行车记录仪**：四路相机录制、分段/码率/分辨率/画幅可配、P 档停录联动（GearLink）、盲区借帧合成
- **哨兵模式**：锁车自动开录、六步整备（关空调/HUD/仪表/副屏/灯光）、驻车保电心跳、解锁自动退出恢复
- **盲区辅助**：转向灯联动后视窗画面，可独立开相机或借录制帧
- **自动化**：规则引擎（事件→动作）、按键捕获绑定、属性订阅工具
- **系统**：本地 ADB 协议客户端、引擎看门狗、悬浮球快捷菜单、日/夜主题、终端页（root shell）

## 构建

```bash
# 需要 Android SDK build-tools（aapt2/d8/zipalign/apksigner）与 JDK
bash build.sh
# 产物：app-debug.apk
```

签名密钥 `debug.keystore` 不入库，首次构建请自建：

```bash
keytool -genkeypair -keystore debug.keystore -alias androiddebugkey \
  -storepass android -keypass android -dname "CN=Android Debug,O=Android,C=US"
```

## 目录结构

```
src/    Java 源码（com.example.vehiclespeed）
res/    布局与资源
aidl/   引擎桥接接口
libs/   Shizuku / ZXing 等依赖 jar
hidl-*  HIDL 相关
```

## 安全说明

- 应用申请相机、存储等权限用于录制功能；root 能力经由用户主动开启的引擎/ADB 通道
- 不包含任何账号、密钥或遥测
