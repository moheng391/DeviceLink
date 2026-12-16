# Firmware（ESP32-S3 BLE 外设）

本目录是 PlatformIO 工程，固件把 YD-ESP32-S3 变成一个 BLE 外设，供 Android App 扫描、连接和收发数据。

> 当前工程固定使用 `espressif32@9.0.0`（Arduino core 4.x 的新 BLE API，`#include <BLE.h>`）。不要照抄网上旧的 `BLEDevice.h` / `BLE2902.h` 教程，否则会编译不过。

## 硬件

- 开发板：**YD-ESP32-S3 Type-A V1.5**（VCC-GND Studio，源地工作室），ESP32-S3-WROOM-1；
- 两个 USB-C 口：
  - **CH343P USB 转串口**：烧录/串口日志优先用这个口；
  - ESP32-S3 原生 USB（GPIO19/GPIO20）：不要选错；
- 设备管理器中端口名通常含 **CH343**；如果没出现，安装 WCH CH343 驱动；
- 不需要额外传感器；数据由固件模拟生成。
- 模拟波形按设备 `millis()` 时间生成（20 秒周期）；`SET_INTERVAL` 只改变采样/发送频率，`REQUEST_ONCE` 取当前时刻的一个样本。

## 烧录（VS Code + PlatformIO）

1. 用 VS Code 打开本目录 `DeviceLink/firmware`；
2. 首次打开时 PlatformIO 会联网安装 platform、toolchain 和框架依赖，等待完成；
3. 开发板插上电脑，确认 CH343 COM 口出现；
4. 在 PlatformIO 侧栏选择环境 `yd-esp32-s3`，点击 **Upload**；
5. 烧录完成后打开 **Serial Monitor**，波特率 115200；
6. 如自动识别串口失败，在 `platformio.ini` 取消注释并填写实际端口：

```ini
upload_port = COMx
monitor_port = COMx
```

也可以命令行（若已安装 PlatformIO CLI）：

```powershell
cd DeviceLink/firmware
pio run -e yd-esp32-s3
pio run -e yd-esp32-s3 -t upload
pio device monitor -b 115200
```

## 预期日志

```
DeviceLink ESP32-S3 starting...
BLE device name: DeviceLink-S3
Service UUID: 6E400001-B5A3-F393-E0A9-E50E24DCCA9E
BLE advertising started. Waiting for client...
[BLE] client connected
[RX] 7 bytes: AA 55 03 01 00 C8 CA
[CMD] SET_INTERVAL 200 ms
```

- 连接成功后 App/调试工具订阅 TX，会持续收到 Notify 数据帧，例如：
  `AA 55 05 10 00 01 00 3C 28`（序号 1，数值 60）；
- 写 RX 设置 200ms 间隔：`AA 55 03 01 00 C8 CA`，预期收到 ACK（0x81）；
- 写 RX 请求一帧：`AA 55 01 02 03`。
- 写 RX 查询当前间隔：`AA 55 01 03 02`，预期收到 ACK（0x81，payload 为当前间隔）。

## 先用 nRF Connect 验证

1. 手机安装 nRF Connect，扫描 `DeviceLink-S3`；
2. 连接后确认 Service `6E400001-...` 下有 RX/TX/INFO；
3. 读取 INFO：应返回 `01 00 00`（固件 v1.0.0）；
4. 打开 TX Notify，等待看到 `AA 55 05 10 ...` 数据；
5. 写 RX 上面的命令，确认串口日志和 ACK/NACK；
6. 固件没问题后，再打开 Android App 联调。

## 常见问题

- **上传失败/超时**：确认使用 CH343 串口而不是原生 USB；按住 BOOT 再点一下 RESET 进入下载模式；检查 USB 线是否支持数据传输。
- **设备管理器只出现 “USB 串行设备 (COMx)”**：这是 ESP32-S3 原生 USB 口（VID_303A），用能传数据的线也可以烧录；但 Arduino `Serial` 日志默认走 UART，原生 USB 下可能看不到，需要串口日志时请换 CH343 口并安装驱动。
- **能看到设备但收不到 Notify**：确认在 TX 特征上开启了通知（写 CCCD `0x2902` 为 `0x0001`）；确认设备已连接。
- **Flash 大小不匹配**：`platformio.ini` 默认按 8MB 配置；查看模块丝印是 N8R2/N8R8/N16R8，按实际调整。
- **烧录后无串口日志**：确认串口波特率 115200、选了正确端口；烧录后按一下 RESET。
