#!/usr/bin/env bash
# 手动构建 Vehicle Speed Demo APK（Android 11 / API 30）
# 工具链: aapt2 + aidl + javac + d8 + zipalign + apksigner
set -e

SDK=/opt/android-sdk
BT=$SDK/build-tools/android-37.0
PLAT=$SDK/platforms/android-11

ROOT=/workspace/vehicle-speed-app
BUILD=$ROOT/build
PKG=com/example/vehiclespeed

# 签名 keystore 必须持久化（放 build/ 会随 rm -rf 被删，
# 导致每次构建换密钥 => 覆盖安装被系统拒绝 INSTALL_FAILED_UPDATE_INCOMPATIBLE）
KEYSTORE=$ROOT/debug.keystore
VERSION_FILE=$ROOT/.version_code

echo "SDK=$SDK"
echo "build-tools=$BT"
echo "platform(api30)=$PLAT"

# 自动递增 versionCode，便于确认设备上装的是最新构建
if [ -f "$VERSION_FILE" ]; then
  VC=$(( $(cat "$VERSION_FILE") + 1 ))
else
  VC=1
fi
echo "$VC" > "$VERSION_FILE"
VNAME="3.136-vehicle"
echo "versionCode=$VC versionName=$VNAME"

rm -rf "$BUILD"
mkdir -p "$BUILD/gen" "$BUILD/obj" "$BUILD/out"

echo "[1/7] aapt2 compile 资源"
"$BT/aapt2" compile --dir "$ROOT/res" -o "$BUILD/res.zip"

echo "[2/7] aapt2 link 资源 + 生成 R.java"
# 用递增的 versionCode/versionName 覆盖清单里的静态值
sed -e "s/android:versionCode=\"[0-9]*\"/android:versionCode=\"$VC\"/" \
    -e "s/android:versionName=\"[^\"]*\"/android:versionName=\"$VNAME\"/" \
    "$ROOT/AndroidManifest.xml" > "$BUILD/AndroidManifest.xml"
"$BT/aapt2" link "$BUILD/res.zip" \
  -I "$PLAT/android.jar" \
  --manifest "$BUILD/AndroidManifest.xml" \
  --java "$BUILD/gen" \
  -o "$BUILD/out/app-unsigned.apk"

echo "[3/7] aidl 生成 IVehicleBridge / IVehicleEventCallback / ITTSResultCallBack"
"$BT/aidl" --lang=java \
  -o "$BUILD/gen" \
  -I "$ROOT/aidl" \
  "$ROOT/aidl/$PKG/IVehicleBridge.aidl"
"$BT/aidl" --lang=java \
  -o "$BUILD/gen" \
  -I "$ROOT/aidl" \
  "$ROOT/aidl/$PKG/IVehicleEventCallback.aidl"
"$BT/aidl" --lang=java \
  -o "$BUILD/gen" \
  -I "$ROOT/aidl" \
  "$ROOT/aidl/com/hozonauto/aispeech/ITTSResultCallBack.aidl"

# 依赖 jar（已落盘到 libs/）：shizuku 四件套（v13.1.5）+ 车机语音 SDK（思必驰 AISpeechManager）
DEP_JARS=$(ls "$ROOT"/libs/*.jar 2>/dev/null | tr '\n' ':')
DEP_JARS_INPUT=$(ls "$ROOT"/libs/*.jar 2>/dev/null | tr '\n' ' ')

echo "[4/7] javac 编译 Java（含车机 HIDL 源码 + android.os HIDL 运行时桩）"
javac -d "$BUILD/obj" \
  -cp "$PLAT/android.jar:$BUILD/gen:$DEP_JARS" \
  $(find "$ROOT/src" -name "*.java") \
  $(find "$BUILD/gen/$PKG" -name "*.java") \
  $(find "$ROOT/hidl-src" -name "*.java") \
  $(find "$ROOT/hidl-stub" -name "*.java")

echo "[5/7] d8 生成 classes.dex（含 Shizuku 依赖）"
mkdir -p "$BUILD/out/dexout"
"$BT/d8" --release \
  --lib "$PLAT/android.jar" \
  --output "$BUILD/out/dexout" \
  $(find "$BUILD/obj" -name "*.class") \
  $DEP_JARS_INPUT
mv "$BUILD/out/dexout/classes.dex" "$BUILD/out/classes.dex"

echo "[6/7] 打包 dex + zipalign 对齐"
cd "$BUILD/out"
# HIDL 源码已编译进 classes.dex（hidl-src + hidl-stub），不再需要外挂 dex
zip -q -0 app-unsigned.apk classes.dex
cd "$ROOT"
"$BT/zipalign" -p 4 "$BUILD/out/app-unsigned.apk" "$BUILD/out/app-aligned.apk"

echo "[7/7] 生成/复用 debug key 并签名（keystore 持久化，保证可覆盖安装）"
if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -v \
    -keystore "$KEYSTORE" \
    -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US"
else
  echo "复用已有 keystore: $KEYSTORE"
fi
# 显式指定 min-sdk-version=24 并开启 v1/v2/v3：
# manifest 里 minSdk=30 会让 apksigner 自动关掉 JAR(v1) 签名，某些定制 ROM
# / 低版本设备安装时会因缺少 v1 签名失败。这里强制三套签名全部写入。
"$BT/apksigner" sign \
  --min-sdk-version 24 \
  --ks "$KEYSTORE" \
  --ks-pass pass:android \
  --key-pass pass:android \
  --out "$ROOT/app-debug.apk" \
  "$BUILD/out/app-aligned.apk"

echo "=== 校验签名 ==="
"$BT/apksigner" verify --verbose "$ROOT/app-debug.apk" | head -20
echo ""
echo "BUILD OK -> $ROOT/app-debug.apk"
ls -la "$ROOT/app-debug.apk"
