# CarWorkbench 车控工作台

> **作者**：AAMDM (Awang) · **联系**：QQ 341078694
> **适用车型**：哪吒 S / L / GT（同源系统通用）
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
- **解除大喇叭限速（哪吒 S / L / GT）**：**即用即解，无需刷写**——引擎常驻线程按可设间隔（0=单次写入 / 1~60 秒循环）重写 AVAS 音频 mixer 控件，突破大喇叭音量限速；面板一键解除/恢复，恢复即回原状，**不影响其他功能**；另有「大嗓门」**麦克风外放增强**（setPersonalAVAS 3）
- **行车记录仪**：四路相机录制、分段/码率/分辨率/画幅可配、P 档停录联动（GearLink）、盲区借帧合成
- **哨兵模式**：锁车自动开录、六步整备（关空调/HUD/仪表/副屏/灯光）、驻车保电心跳、解锁自动退出恢复

> **适用范围标注**：带「智驾」包的车型，**哨兵模式与四路行车记录仪不可用**（其余功能均正常）；请以实车功能菜单为准。
- **盲区辅助**：转向灯联动后视窗画面，可独立开相机或借录制帧
- **自动化**：规则引擎（事件→动作）、按键捕获绑定、属性订阅工具
- **系统**：本地 ADB 协议客户端、引擎看门狗、悬浮球快捷菜单、日/夜主题、终端页（root shell）、关于页（签名防伪）

## 📸 应用截图

| | |
|---|---|
| <img src="docs/screenshots/01-状态首页.png" width="400"> | <img src="docs/screenshots/05-记录仪参数设置.png" width="400"> |
| **状态首页**（引擎/悬浮球/快捷操作） | **哨兵设置**（四路参数：分辨率/码率/格式） |
| <img src="docs/screenshots/06-记录仪循环控制.png" width="400"> | <img src="docs/screenshots/07-自动化规则.png" width="400"> |
| **记录仪循环控制**（分段/延时/断电保护） | **自动化规则**（事件→动作，可导入导出） |
| <img src="docs/screenshots/04-属性读写工具.png" width="400"> | <img src="docs/screenshots/10-显示与仪表设置.png" width="400"> |
| **属性读写工具**（GETPROP/SETPROP 实验） | **盲区设置**（主题/HUD/传感器） |
| <img src="docs/screenshots/03-终端页日志.png" width="400"> | <img src="docs/screenshots/08-终端一键权限.png" width="400"> |
| **工具页**（日志） | **终端一键权限**（appops 批量授权） |
| <img src="docs/screenshots/09-无线投屏.png" width="400"> | <img src="docs/screenshots/11-应用管理与悬浮球.png" width="400"> |
| **无线传输文件** | **应用管理 + 悬浮球快捷菜单** |

更多截图见 [docs/screenshots/](docs/screenshots/)。

## ✨ 优势与性能

| 维度 | 表现 |
|---|---|
| **体积** | **单 APK 仅约 1.6MB**——无 WebView、无广告 SDK、无推送 SDK，装完即用，不占车机存储 |
| **零网络依赖** | 全部功能**本地运行**：属性读写、车控、录制均在本机完成，不上传任何数据、无联网请求（在线更新为唯一可选网络功能） |
| **事件驱动架构** | 车控/联动/自动化全部由车辆事件回调驱动，**无轮询线程**；悬浮球仅状态变化时重绘，引擎看门狗 30 秒一跳且探活零开销——CPU 与耗电占用可忽略 |
| **内存精简** | App 常驻内存约几十 MB 级别；图片资源按需采样解码，引擎独立进程约 45MB（含 ART 运行时底仓），车机低配环境友好 |
| **故障自愈** | 引擎看门狗 + 探活自动识别断连/僵尸连接并重连；单例锁防多进程互踢；引擎死亡时受控循环自动停止（fail-safe 回安全侧） |
| **即用即解** | 大喇叭限速解除等测试能力**无需刷写、不改动系统分区**，恢复即回原状 |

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
