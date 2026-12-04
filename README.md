# CarWorkbench 车控工作台

> **作者**：AAMDM (Awang) · **联系**：QQ 341078694
> **官方开源仓库（唯一发布渠道，永久免费）**：https://github.com/AAMDM/car-workbench
> **官方交流群（哪吒开源交流群）**：QQ 群 **1073716388**（见下方二维码）
> 本项目基于 **GPL-3.0** 开源（见 [LICENSE](LICENSE)），Copyright (C) 2026 AAMDM。

## ⚠️ 反倒卖声明

**如果你是花钱买来的，你被骗了。** 本应用永久免费开源，官方发布渠道仅有上述仓库。
任何修改/再分发必须依据 GPL-3.0 **保留原作者署名并同样开源**；闭源售卖即侵权。
App 内「关于」页内置签名防伪徽章：签名与官方不符的包会自动标注「非官方编译版（作者信息可能已被篡改）」。

面向车机 Android 端的车控工作台应用（无 Gradle，纯 aapt2/javac/d8 命令行构建），通过常驻 root 引擎桥接车辆 HAL 属性，实现车控、行车记录仪、哨兵模式、自动化规则等能力。

> 仅供学习研究使用。应用依赖特定车型的车辆属性（HZ_*）与引擎服务，在其他设备上运行需要适配。

## 功能一览

- **车控**：快捷卡片（空调/充电/灯光/后视镜/无线充电等属性直写）、全屏/分屏切换、音频域控制
- **解除大喇叭限速（哪吒 S）**：**即用即解，无需刷写**——引擎常驻线程按可设间隔（0=单次写入 / 1~60 秒循环）重写 AVAS 音频 mixer 控件，突破大喇叭音量限速；面板一键解除/恢复，恢复即回原状，**不影响其他功能**；另有「大嗓门」增强（setPersonalAVAS 3）
- **行车记录仪**：四路相机录制、分段/码率/分辨率/画幅可配、P 档停录联动（GearLink）、盲区借帧合成
- **哨兵模式**：锁车自动开录、六步整备（关空调/HUD/仪表/副屏/灯光）、驻车保电心跳、解锁自动退出恢复
- **盲区辅助**：转向灯联动后视窗画面，可独立开相机或借录制帧
- **自动化**：规则引擎（事件→动作）、按键捕获绑定、属性订阅工具
- **系统**：本地 ADB 协议客户端、引擎看门狗、悬浮球快捷菜单、日/夜主题、终端页（root shell）、关于页（签名防伪）

## 🚀 快速开始（首次安装）

1. 从 [Releases](https://github.com/AAMDM/car-workbench/releases) 下载 APK 安装到车机
2. 打开 App，**首次连接引擎**（按提示完成引擎拉起，状态显示「引擎已连接」）
3. 进入 **终端页**，点一下 **「一键权限」**——自动授予后台运行、电池优化白名单、悬浮窗、存储、相机等权限（输出区无 Error 即生效），保证悬浮球/哨兵/自启等能力稳定工作

之后即可正常使用各页面功能；引擎与权限配置完成后无需重复操作。

## 构建

```bash
# 需要 Android SDK build-tools（aapt2/d8/zipalign/apksigner）与 JDK
bash build.sh
# 产物：app-debug.apk
```

签名密钥 `debug.keystore` 不入库，首次构建请自建（自编译包的关于页会显示「社区编译版」，属正常现象）：

```bash
keytool -genkeypair -keystore debug.keystore -alias androiddebugkey \
  -storepass android -keypass android -dname "CN=Android Debug,O=Android,C=US"
```

## 目录结构

```
src/    Java 源码（com.example.vehiclespeed）
res/    布局与资源（drawable-nodpi 含打赏码）
docs/   文档素材
aidl/   引擎桥接接口
libs/   Shizuku / ZXing 等依赖 jar
hidl-*  HIDL 相关
```

## 💬 官方交流群（QQ）

**哪吒开源交流群：`1073716388`**

- 交流车控功能、反馈问题、获取最新版本动态
- App 内「关于」页也有群号（点按可复制）与入群二维码
- 注意：本群是唯一官方群，其他同名群与本作者无关

![QQ 交流群二维码](docs/qq-group.jpg)

## ☕ 打赏（自愿，不影响任何功能）

![微信打赏码](docs/donate-wechat.png)

## 许可证

GPL-3.0（见 [LICENSE](LICENSE) / [NOTICE.txt](NOTICE.txt)）。
任何再分发必须保留原作者署名与本声明；修改版必须以 GPL-3.0 同样开源。
