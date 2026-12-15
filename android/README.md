# Android App（DeviceLink）

用 Android Studio 打开本目录即可；Gradle Wrapper 已包含在项目中。

## 环境

- Android Studio（本机已安装）
- JDK 17（本机 `JAVA_HOME` 已指向 JDK 17）
- Android SDK：`D:\soft\Android\Sdk`（`local.properties` 已写入本机路径；该文件不提交 Git）
- 真机：Redmi K60（Android 12+，需要开启 USB 调试）

## 构建与测试

```powershell
cd DeviceLink/android
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:testDebugUnitTest
```

Debug APK 位置：`app/build/outputs/apk/debug/app-debug.apk`。

## 运行

1. Android Studio 打开 `DeviceLink/android`，等待 Gradle Sync；
2. 连接 Redmi K60，开启“开发者选项 → USB 调试”，选择设备运行；
3. 首次启动允许“附近设备/蓝牙”权限；
4. 确认 ESP32-S3 已烧录固件并上电，点击“开始扫描”；
5. 看到 `DeviceLink-S3` 后点击进入设备页：应显示连接状态、固件版本、实时数值和波形；
6. 设备页可设置上报间隔（100–5000ms）、读取一次、断开连接。

## 当前代码结构

- `ble/`：BleScanner、BleClient、连接状态、GATT 常量；
- `protocol/`：FrameCodec、FrameAssembler、协议常量；
- `ui/scan/`：扫描页、RecyclerView Adapter；
- `ui/device/`：设备页、ViewModel；
- `ui/view/`：WaveformView（Canvas 绘制）；
- `src/test/.../FrameCodecTest.kt`：协议编码/解析/半包/粘包/坏校验测试。

## 当前限制（P1 待做）

- 还没有 Room 历史记录；
- 波形暂不支持触摸拖动；
- 还没有 GitHub Actions 和完整 FakeTransport 状态机测试；
- 连接期间需保持 App 在前台。
