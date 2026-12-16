# DeviceLink

**Android BLE 设备连接与调试 App（ESP32-S3 作为 BLE 外设）**

> **项目状态：MVP 骨架已生成（2026-12-15）。** Android 工程已生成、Debug 构建与协议单元测试通过；ESP32-S3 固件已烧录，并通过电脑 BLE 完成扫描/连接/读 INFO/Notify/写命令验证；App 已在 Redmi K60 上验证扫描、连接、固件版本、实时数值和波形；显式连接、命令按钮、当前间隔与数据展示已通过真机验证；异常断线自动重连已验证（断电后需等 BLE 链路超时检测，重连提示不是瞬间出现）。本 README 同时作为项目规格和当前实现记录。
> **项目类型：** 个人项目 / 求职作品
> **目标场景：** 蓝牙耳机、智能穿戴、IoT 设备的配套 App 连接、数据监控与调试
> **开发记录 / STAR 素材：** [docs/DEVELOPMENT_LOG.md](docs/DEVELOPMENT_LOG.md)

---

## 0. 当前实现状态（2026-12-15）

- [x] Android Studio 工程已生成在 `android/`，可打开、可编译；
- [x] `:app:assembleDebug` 构建成功；
- [x] `:app:lintDebug` 通过（修复了 4 个蓝牙权限相关的 Lint 错误；仍有弃用/文案等非阻断警告）；
- [x] 协议编解码单元测试通过（`FrameCodecTest`）；
- [x] ESP32-S3 固件代码已写入 `firmware/src/main.cpp`（PlatformIO 工程）；
- [x] ESP32-S3 固件通过 PlatformIO 编译（`esp32-s3-devkitc-1` + Arduino core 4.x 新 BLE API）；
- [x] ESP32-S3 固件已烧录，并通过 BLE 实测：广播 `DeviceLink-S3`、读 INFO `01 00 00`、订阅 Notify、写 SET_INTERVAL 收到 ACK、REQUEST_ONCE 成功；
- [x] App 安装到 Redmi K60，完成扫描/连接/读取固件版本/订阅 Notify/实时数值与波形显示；
- [x] App 发送间隔后显示“设备已确认间隔：1000 ms”（ACK 修复已在真机验证）；
- [x] 显式连接流程：点击设备进入详情页后再连接；断开后同页重连；
- [x] 当前设备间隔查询与显示、最近接收数据列表、读取一次的具体结果提示；
- [x] 手机蓝牙关闭/打开状态提示；关闭状态下点击连接会请求开启蓝牙；蓝牙关闭时停止重连；
- [x] 扫描页蓝牙关闭后清空旧设备、重新打开后正常扫描；扫描失败（1）自动重试；
- [x] 异常断线自动重连（开发板断电再上电，重连提示可能因 BLE 链路检测延迟几秒出现）；
- [x] 时间波形在 200ms/5000ms 等不同采样间隔下的真机效果（采样规律正常）；
- [ ] P1：Room 历史记录、波形触摸/事件分发实验、FakeTransport 单测、GitHub Actions、博客。

> 未验证的按钮和 P1 项，**不要**提前写进简历；等实际验证通过后再写。

---

## 1. 这是什么项目

DeviceLink 是一个 **Android 端 BLE（低功耗蓝牙）设备连接与调试工具**，配套一个由 **ESP32-S3 开发板模拟的 BLE 外设**。

手机 App 负责扫描、连接、读取设备信息、订阅数据通知、发送控制命令、断线重连和数据展示；ESP32-S3 负责广播、提供 GATT 服务，并按协议持续发送模拟传感器数据和响应命令。

项目不是为了做一个正式上线的产品，而是为了：

- 用真实硬件跑通 Android BLE 的完整链路（扫描 → 连接 → 发现服务 → 读/写/Notify → 断开/重连）；
- 在真实功能中练习 RecyclerView、自定义 View、事件分发、协程/Flow、Room、单元测试和工程化；
- 作为 Android / 客户端实习的作品项目，面试时能讲清楚“做了什么、为什么这样做、踩了什么坑”。

**一句话概括：** 用一台 Android 手机连接自己烧录的 ESP32-S3，实时查看它通过 BLE 发来的数据，并下发命令控制它。

### 这个项目具体在做什么（以及不做什么）

- **ESP32-S3 做的事**：作为 BLE 外设广播、提供 GATT 服务；连接后每 200ms 生成一个模拟数值和序号，按自定义协议通过 Notify 发给手机；手机写入命令时修改发送间隔、立即发送一帧，并回复 ACK/NACK。
- **Android App 做的事**：扫描并识别 `DeviceLink` 服务（不是通用蓝牙扫描器，其他没有这个服务的设备不会出现在扫描列表）；连接设备；读固件版本；订阅 Notify；解析数据帧；显示数值和波形；写命令；处理断开/重连。
- **当前数据的来源**：ESP32 固件里的 `sin()` 模拟值，用来验证“设备连接 → 数据发送 → 协议解析 → UI 显示”的完整链路；**不是读取真实传感器**。
- **如果以后接真实传感器**：只需改 ESP32 的数据来源（例如温度/加速度/心率传感器），协议和 Android 端基本不用变。

### 数据是怎么生成的（重要）

- ESP32 端有一个持续存在的 20 秒周期正弦波形，数值按**设备运行时间**计算：
  `value = round(60 + 20 * sin(2π * (millis() % 20000) / 20000))`
- `SET_INTERVAL` 只决定 App/设备**多久采样并发送一次**，不改变波形本身的周期：200ms 采样一次很平滑，5000ms 采样一次会很粗（每个周期只有约 4 个采样点）。
- `seq` 仍然是每一帧的序号，用于区分帧/观察是否丢帧，但它不再决定波形相位；相同 `seq` 在不同时间不保证相同数值。
- `REQUEST_ONCE` 是“立刻在当前时间取一个样本”，不会推进或重置波形；连续快速点两次，可能得到相同或非常接近的数值。
- 因为按真实时间采样，不同间隔下相邻帧的数值差不再固定为 1：200ms 时最大约 1.3，5000ms 时一次可能跳过约 20。
- **数据链路本身是真实的**：Android 的 `BleClient` 只消费 ESP32 发来的 Notify 帧，不在本地生成数值；断开 ESP32 电源后 App 会停止收到数据/进入重连，用 nRF Connect 或电脑 BLE 也能独立看到相同帧。
- **当前限制**：波形仍是固件 `sendData()` 中按时间生成的正弦模拟源，不是真实传感器；如果以后接温湿度、加速度、心率等传感器，只需替换 `sendData()` 的数据来源，协议和 Android 端不用改。

---

## 2. 项目速览

| 项目 | 内容 |
|---|---|
| 项目名 | DeviceLink |
| App 包名（暂定） | `com.example.devicelink` |
| 外设 | ESP32-S3 开发板（BLE 外设，GATT Server） |
| 手机 | 一台 Android 真机（BLE Central），不需要第二台手机 |
| 最低系统 | Android 8.0（API 26）；重点适配 Android 12+ 蓝牙权限 |
| 开发工具 | Android Studio（Kotlin，工程在 `android/`）；VS Code + PlatformIO IDE（固件，工程在 `firmware/`） |
| 核心 UI | RecyclerView 设备列表、自定义波形 View、设备详情页 |
| 核心链路 | 扫描 → 连接 → 发现服务 → 读 INFO → 订阅 Notify → 解析帧 → 实时曲线 → 写命令 → 断线重连 |
| 当前阶段 | Android 已构建/单测通过；固件已烧录并 BLE 验证；下一步把 App 装到 Redmi K60 做真机联调 |

---

## 3. 开发目标与范围

### 3.1 MVP（先跑通，用来投递和面试）

**ESP32-S3 固件**

- BLE 广播：设备名 `DeviceLink-S3`，广播 DeviceLink Service UUID；
- 提供 DeviceLink GATT 服务：RX（写）、TX（Notify）、INFO（读）；
- 每 200ms 发送一帧模拟传感器数据（带序号和校验）；
- 支持手机写入命令：设置上报间隔、立即请求一帧数据；固件返回 ACK/NACK；
- 串口日志便于调试；上电即可工作，不需要连接外部传感器。

**Android App**

- Android 12+ 的 `BLUETOOTH_SCAN` / `BLUETOOTH_CONNECT` 权限申请与拒绝处理；兼容 Android 11 及以下旧权限；
- 蓝牙开关检测；
- 手机蓝牙关闭/打开的状态监听：关闭时停止连接/重连并提示，连接前检查蓝牙状态；
- 扫描页蓝牙状态处理：关闭时停止扫描、清空旧设备并提示；打开后点击扫描会自动清理残留状态，扫描失败（1/3）时自动重试一次；
- 按 DeviceLink Service UUID 过滤扫描，按 MAC 去重、按 RSSI 排序，扫描结果用 **RecyclerView** 展示；
- 点击扫描结果进入设备页；在设备页点击“连接”后才发起连接并完成 GATT 服务发现；
- 读取 INFO 特征，显示固件版本；
- 订阅 TX 的 Notify，接收并解析数据帧；
- 实时显示当前数值，并用**自定义 View（Canvas）**绘制波形；
- 连接后自动查询并显示当前设备上报间隔（与“要设置的间隔”输入框分开）；
- 最近接收的数据单独展示（时间/序号/数值），不与命令提示混在一起；
- 写入 RX 命令：修改上报间隔、请求一次数据，并显示 ACK/NACK；
- 连接状态机：断开 → 连接中 → 发现服务 → 就绪 → 重连中 → 断开；
- GATT 操作串行化、操作超时、异常断线与指数退避重连；
- 处理页面销毁时的资源释放，避免重复连接和回调泄漏；
- 解析器用纯 Kotlin 实现，至少能处理半包、粘包和校验错误。

**交付物**

- 可烧录到 ESP32-S3 的固件代码；
- 可用 Android Studio 打开、构建并在真机运行的 Android 工程；
- 真机演示 GIF/视频；
- 本 README + 架构/协议说明；
- 至少一个可公开的 GitHub 仓库（代码 + 演示）。

### 3.2 完善版（投递后继续做，用于强化简历和面试）

- Room 持久化设备与采样记录，历史记录列表（RecyclerView）；
- 波形 View 支持横向拖动查看某个采样点；处理曲线拖动与页面滚动的事件冲突。
- 单元测试：协议解析、命令编码、连接状态机、重连退避逻辑；
- 使用 `FakeBleTransport` 隔离硬件，让核心逻辑可单测；
- GitHub Actions：自动执行单元测试和 Debug 构建；
- 技术博客一篇：例如《Android BLE 实战：GATT 操作队列、状态机与 GATT 133 踩坑》；
- README 补充架构图、权限说明、GATT 操作时序和演示。

### 3.3 明确不做（Non-goals）

- 不做经典蓝牙 / 蓝牙音频 / A2DP；**ESP32-S3 只支持 BLE**；
- 不针对任何真实品牌耳机或设备做协议适配，不声称兼容韶音等品牌；
- 不做 OTA/DFU 固件升级；
- 不做多设备同时连接；
- 不做账号、登录、云服务、后端；
- 不做 iOS、Flutter、React Native、KMP；
- v1 不做 Compose/Hilt（为了把经典 View、RecyclerView、事件分发练扎实，减少工程复杂度）；
- v1 不做后台长期连接（"前台使用"即可；后续如需要再加前台服务）。

---

## 4. 用户流程

```
ESP32-S3 上电
      │  广播 DeviceLink-S3 + Service UUID
      ▼
App 扫描页
      │  申请权限 → 扫描 → RecyclerView 列出设备
      ▼
点击目标设备
      │  进入设备页（未连接，显示“连接”按钮）
      ▼
设备页：点击“连接”
      │  连接 → 发现服务 → 读 INFO（固件版本）
      │  订阅 TX Notify
      ├─ ESP32 持续发送数据帧 → 实时数值 + 波形
      ├─ 用户修改上报间隔 → 写 RX 命令 → 收到 ACK
      └─ 用户点击“读取一次” → 写 RX 命令 → 立即收到一帧数据
      ▼
手动断开 → 同页按钮变成“连接”，可直接重连
异常断线 → 自动重连（指数退避） → 重新订阅 Notify
```

---

## 5. 系统架构

```
┌─────────────────────────────┐
│   ESP32-S3（BLE 外设）       │
│  DeviceLink GATT Service     │
│  RX(write) / TX(notify) / INFO(read) │
└──────────────┬──────────────┘
               │ BLE
┌──────────────▼──────────────┐
│  Android App                 │
│  ScanActivity                │
│    ScanViewModel             │
│    DeviceListAdapter         │
│  DeviceActivity              │
│    DeviceViewModel           │
│    WaveformView              │
│  BleClient / BleTransport    │
│    GATT 状态机 + 操作串行队列  │
│  FrameCodec（协议解析）       │
│  DeviceRepository            │
│    Room / StateFlow          │
└─────────────────────────────┘
```

**设计原则：**

- UI 只观察 `StateFlow` 的界面状态，不直接操作 BLE；
- BLE 回调在 binder 线程，不直接碰 Room/UI；通过协程与 StateFlow 把结果带到上层；
- GATT 读、写、订阅、发现服务等操作同一时刻只执行一个，用 `Mutex`（或 Channel）串行化并加超时；
- 核心解析和状态逻辑尽量写成纯 Kotlin，能脱离手机 BLE 硬件单测；
- 不使用 Hilt，采用简单的 Application 级单例/手动构造，降低工程负担。

### 5.1 BLE 连接状态机

```
Disconnected
    │ connect()
    ▼
Connecting
    │ onConnectionStateChange(CONNECTED)
    ▼
Discovering
    │ onServicesDiscovered
    ▼
Ready ─────────── 数据读写 / Notify 订阅
    │ 意外断开
    ▼
Reconnecting（指数退避，有上限）
    │ 重连成功 → Discovering → Ready
    │ 用户主动断开 / 重试耗尽 → Disconnected
```

### 5.2 GATT 操作与异常处理

- `connectGatt(autoConnect=false, TRANSPORT_LE)`；
- 连接成功后 `discoverServices`，再读取 INFO、开启 TX 的 Notify；
- 开启 Notify 需要 `setCharacteristicNotification(true)` 并写 CCCD（`0x2902`）；
- 所有 GATT 操作串行化，带超时；超时/失败要关闭旧连接，避免僵尸 GATT；
- 对 133 等常见错误做**有限次**关闭-重试，不要无限重试；
- 手动断开时取消重连；页面销毁时 `close()` 释放 GATT；
- 重连成功后重新发现服务并重新订阅 Notify；
- 页面不可见时停止扫描，避免后台耗电和生命周期泄漏。

---

## 6. 硬件与固件规格

### 6.1 硬件

- **YD-ESP32-S3 Type-A V1.5**（VCC-GND Studio，源地工作室；ESP32-S3-WROOM-1），两个 USB-C 口：
  - 一个经 CH343P 的 **USB 转串口（COM）**；
  - 一个 ESP32-S3 原生 **USB（GPIO19/GPIO20）**；
  - 烧录/串口日志优先用 **CH343 的 COM 口**，不要选错成原生 USB/JTAG 口；
  - 如果设备管理器只看到 **“USB 串行设备 (COMx)”**，说明插的是原生 USB 口；若无法打开/烧录，换到 CH343 口并安装驱动；
  - 如果电脑没有识别到 COM 口，先安装 WCH CH343 驱动；
- USB-C 数据线（能传数据，不只是充电）；
- 一台 **Redmi K60**（Android 真机，按 Android 12+ 权限流程处理；不需要第二台手机）；
- 不需要额外传感器/连线；数据由固件模拟生成。

> BLE 无法在 Android 模拟器上可靠验证，必须用真机。手机安装 nRF Connect 可用于先验证固件，再排查 App。

### 6.2 固件工具链

- VS Code + **PlatformIO IDE** 扩展（已安装；当前工程使用 PlatformIO 的 Arduino 框架）；
- 打开 `firmware/` 文件夹后，PlatformIO 读取 `platformio.ini`：
  - `board = esp32-s3-devkitc-1`（YD-ESP32-S3 兼容该板定义）；
  - `platform = espressif32@9.0.0`（Arduino core 4.x，使用新的 `BLE.h` API，不是旧的 `BLEDevice.h` 示例）；
  - `framework = arduino`；
  - 默认 Flash 按 8MB 配置，N8R2/N8R8/N16R8 都可以运行；如烧录提示 Flash 大小不匹配，再按模块丝印调整；
  - 串口波特率 115200，用于打印连接、订阅、命令和发送日志；
- 安装/连接步骤：
  1. 打开 VS Code 的 `DeviceLink/firmware` 文件夹；
  2. 首次使用 PlatformIO 需要联网下载 platform/toolchain（等待扩展初始化完成）；
  3. 插上开发板，在设备管理器确认出现 **含 CH343 的 COM 口**；
 4. PlatformIO 侧栏选择 `yd-esp32-s3` 环境，点 Upload；再打开 Serial Monitor（115200）；
 5. 如自动识别失败，在 `platformio.ini` 中填写 `upload_port = COMx` / `monitor_port = COMx`。

> 实测说明：ESP32-S3 的**原生 USB 口**也能烧录（电脑上显示为 `USB 串行设备 (COMx)`，硬件 ID `VID_303A&PID_1001`）；换一根能传数据的线即可。原生 USB 口下 Arduino `Serial` 日志可能不输出（默认走 UART），此时可用 CH343 口看串口日志，或者直接用 App/nRF Connect/电脑 BLE 验证。CH343 口安装驱动后通常显示为 `USB-Enhanced-SERIAL CH343 (COMx)`。

### 6.3 GATT 服务

采用 **“NUS 风格 + INFO 只读特征”** 的自定义服务（不使用经典蓝牙）：

| 角色 | UUID | 属性 | 方向 | 用途 |
|---|---|---|---|---|
| Service | `6E400001-B5A3-F393-E0A9-E50E24DCCA9E` | — | — | DeviceLink Service |
| RX | `6E400002-B5A3-F393-E0A9-E50E24DCCA9E` | Write | 手机 → ESP32 | 控制命令 |
| TX | `6E400003-B5A3-F393-E0A9-E50E24DCCA9E` | Notify | ESP32 → 手机 | 数据帧/ACK |
| INFO | `6E400004-B5A3-F393-E0A9-E50E24DCCA9E` | Read | 手机 ← ESP32 | 3 字节固件版本，例如 `01 00 00` = v1.0.0 |

- 广播包含设备名 `DeviceLink-S3` 和 Service UUID；
- MVP 不做配对/绑定/加密；帧都很小（< 20 字节），不需要主动协商 MTU；
- TX 特征需要带 CCCD，客户端写 `0x0001` 开启通知。

### 6.4 协议帧格式

所有数据帧和命令帧使用同一个信封：

```
AA 55 | LEN | CMD | PAYLOAD ... | CHECKSUM
```

| 字段 | 长度 | 说明 |
|---|---|---|
| 帧头 | 2 字节 | 固定 `AA 55` |
| LEN | 1 字节 | 后面 `CMD + PAYLOAD` 的总字节数 |
| CMD | 1 字节 | 命令/帧类型 |
| PAYLOAD | LEN-1 字节 | 参数或数据；可以为 0 字节 |
| CHECKSUM | 1 字节 | 从 LEN 到 PAYLOAD 逐字节异或（XOR） |

**命令与数据：**

| CMD | 名称 | 方向 | PAYLOAD | 说明 |
|---|---|---|---|---|
| `0x01` | `SET_INTERVAL` | 手机 → ESP32 | 2 字节大端毫秒值 | 设置上报间隔，范围 100–5000ms |
| `0x02` | `REQUEST_ONCE` | 手机 → ESP32 | 无 | 立即发送一帧数据 |
| `0x03` | `GET_INTERVAL` | 手机 → ESP32 | 无 | 查询当前上报间隔，ESP32 用 ACK 返回 |
| `0x10` | `DATA` | ESP32 → 手机 | 2 字节序号 + 2 字节数值（均大端） | 模拟传感器数据 |
| `0x81` | `ACK` | ESP32 → 手机 | 2 字节已生效的间隔 | 对 SET_INTERVAL / GET_INTERVAL 的确认 |
| `0x82` | `NACK` | ESP32 → 手机 | 1 字节错误码 | 错误：`01` 未知命令，`02` 帧格式/长度/校验错误，`03` 范围错误 |

**示例：**

- 设置 200ms 间隔：`AA 55 03 01 00 C8 CA`
  - `LEN=03`；`CMD=01`；`PAYLOAD=00 C8`；`CHECKSUM=03^01^00^C8=CA`
- 数据帧（序号 1，数值 60）：`AA 55 05 10 00 01 00 3C 28`
  - `LEN=05`；`CMD=10`；`PAYLOAD=00 01 00 3C`；`CHECKSUM=05^10^00^01^00^3C=28`
- INFO 读取结果：`01 00 00`（不是信封格式，是只读特征的原始 3 字节）。

**固件行为：**

- 默认间隔 200ms；上电后持续生成模拟值（例如 `round(60 + 20*sin(t))`）；每生成一帧，序号递增；
- 收到 `SET_INTERVAL` 后更新间隔并返回 ACK；非法命令/长度/范围返回 NACK；
- 收到 `GET_INTERVAL` 时返回当前间隔的 ACK（供 App 连接后同步显示）；
- 收到 `REQUEST_ONCE` 时额外立即发送一帧 DATA；
- 没有外部传感器时也完全可运行；如果板上有 LED，可用 LED 表示连接/订阅状态（可选）。

**App 解析要求：**

- Notify 回调可能一次收到多个帧，也可能一个帧被拆到多次回调里，必须用缓冲区累积后按帧解析；
- 要校验帧头、LEN、CHECKSUM，非法帧丢弃并记录日志；
- 解析器不依赖 Android 类，纯 Kotlin，便于 JUnit 测试。

---

## 7. Android App 设计

### 7.1 技术选型

| 方面 | 选型 |
|---|---|
| 语言 | Kotlin |
| UI | 经典 View 体系 + ViewBinding（v1 不用 Compose） |
| 架构 | ViewModel + StateFlow + Repository（轻量 MVVM） |
| 异步 | Kotlin Coroutines + Flow/StateFlow |
| BLE | Android BluetoothLeScanner / BluetoothGatt（原生 API） |
| 本地存储 | Room（P1），注意不是必须先用 |
| 列表 | RecyclerView + ListAdapter/DiffUtil |
| 曲线 | 自定义 View + Canvas（P1 增加触摸查看/滑动冲突处理） |
| 测试 | JUnit4 + kotlinx-coroutines-test；`BleTransport` 抽象 + Fake（P1） |
| CI | GitHub Actions（P1） |
| 构建 | Gradle KTS；JDK 17；minSdk 26；compile/target 使用 Android Studio 当前稳定默认值 |

**为什么不用 Compose/Hilt：** 这个项目的目的之一是练 RecyclerView、自定义 View、事件分发这些经典 View 体系知识（面试和现有项目都更贴近），也避免在几天内同时学习 Compose + BLE 两套复杂度。后续可以作为 P2 迁移。

### 7.2 页面与功能

**扫描页 `ScanActivity`**

- 顶部：标题、蓝牙状态、扫描按钮（开始/停止）；
- 权限未授予时：展示说明并申请权限；永久拒绝时引导去系统设置；
- 蓝牙未开启时：提示并跳转系统蓝牙设置；
- RecyclerView：设备名、MAC、RSSI、连接/扫描状态；
- 点击设备：只进入设备页，不自动连接；设备页点击“连接”后才开始连接；
- 页面不可见自动停止扫描；手动刷新/重新扫描；
- 扫描结果更新要节流合并，避免每个信号回调都刷新整张列表。

**设备页 `DeviceActivity`**

- 顶部：设备名/MAC、连接状态（未连接/连接中/就绪/重连中/断开）；
- 设备信息：固件版本（读取 INFO）；
- 数据区：当前数值 + 最近 N 个点的自定义波形；
- 操作区：连接/断开同一个按钮随状态切换；上报间隔、读取一次；
- 断开后同一页面按钮变回“连接”，可以直接重连，不需要返回扫描页；
- 状态提示：ACK/NACK、授权失败、超时、重连中、重连失败等；
- 可选：可展开的调试日志（只用于开发，不一定要进最终 UI）。

**P1 追加：**

- 历史记录：Room 存采样，RecyclerView 展示；
- 波形 View 横向拖动查看采样点；在可滚动父容器里处理滑动冲突；
- 断线重连的状态与测试。

### 7.3 Android 权限

Manifest 计划：

```xml
<!-- Android 12+ -->
<uses-permission
    android:name="android.permission.BLUETOOTH_SCAN"
    android:usesPermissionFlags="neverForLocation" />
<uses-permission android:name="android.permission.BLUETOOTH_CONNECT" />

<!-- Android 11 及以下 -->
<uses-permission
    android:name="android.permission.BLUETOOTH"
    android:maxSdkVersion="30" />
<uses-permission
    android:name="android.permission.BLUETOOTH_ADMIN"
    android:maxSdkVersion="30" />
<uses-permission
    android:name="android.permission.ACCESS_FINE_LOCATION"
    android:maxSdkVersion="30" />

<uses-feature
    android:name="android.hardware.bluetooth_le"
    android:required="true" />
```

处理要点：

- Android 12+ 用 `BLUETOOTH_SCAN` + `BLUETOOTH_CONNECT`；使用 `neverForLocation` 不申请定位权限；
- Android 11 及以下扫描需要定位权限和定位开关；
- 权限被拒绝要能提示；永久拒绝要去设置页；
- 页面启动时检测蓝牙是否开启，未开启给出提示；
- 不要在未授权时调用扫描/连接 API，避免 `SecurityException`。

### 7.4 目录结构（当前已生成）

```
DeviceLink/
├─ README.md
├─ android/                      # Android Studio 工程：直接用 Android Studio 打开这个目录
│  ├─ README.md                  # Android 快速上手
│  ├─ build.gradle.kts
│  ├─ settings.gradle.kts
│  ├─ gradle/wrapper/            # Gradle Wrapper
│  ├─ local.properties           # 本机 SDK 路径，不提交 Git
│  └─ app/
│     ├─ build.gradle.kts
│     └─ src/
│        ├─ main/
│        │  ├─ AndroidManifest.xml
│        │  ├─ java/com/example/devicelink/
│        │  │  ├─ ble/           # BleClient、BleScanner、常量/状态
│        │  │  ├─ protocol/      # FrameCodec、FrameAssembler、Protocol
│        │  │  ├─ ui/scan/       # ScanActivity、ScanViewModel、Adapter
│        │  │  ├─ ui/device/     # DeviceActivity、DeviceViewModel
│        │  │  └─ ui/view/       # WaveformView
│        │  └─ res/              # 布局、主题、字符串、图标
│        └─ test/java/com/example/devicelink/protocol/  # 协议单测
├─ firmware/                     # PlatformIO 工程：用 VS Code 打开这个目录
│  ├─ README.md                  # 烧录与 nRF Connect 验证步骤
│  ├─ platformio.ini
│  └─ src/main.cpp               # DeviceLink BLE 外设固件
```

---

## 8. 如何运行（当前已有代码）

### 8.1 Android

1. 用 Android Studio 打开 `DeviceLink/android` 目录；
2. 等待 Gradle Sync（本机 SDK 在 `D:\soft\Android\Sdk`，项目已写入 `local.properties`）；
3. 连接 Redmi K60，开启“开发者选项 → USB 调试”，在 Android Studio 选择设备后运行；
4. 也可以命令行验证：

```powershell
cd DeviceLink/android
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:testDebugUnitTest
```

生成的 Debug APK 在 `android/app/build/outputs/apk/debug/app-debug.apk`。

### 8.2 ESP32-S3 固件

1. 用 VS Code 打开 `DeviceLink/firmware`；
2. 确认 PlatformIO 已加载 `yd-esp32-s3` 环境；
3. 插上开发板，确认 CH343 COM 口；
4. PlatformIO 侧栏点 Upload，然后打开 Serial Monitor（115200）；
5. 用手机上的 nRF Connect 先验证：能扫描到 `DeviceLink-S3`，连接后能看到 RX/TX/INFO，订阅 TX 后有 Notify 数据；
6. 固件验证通过后，再用 App 联调。

> 如果上传失败：确认用的是 CH343 COM 口；按住 BOOT 再点一下 RESET 进入下载模式；检查 USB 数据线是否是纯充电线；必要时在 `platformio.ini` 手动设置 `upload_port`。

---

## 9. 开发里程碑

> Android 代码已写完并完成构建/单测；下面的复选项以**真机验证**为准，未验证前不要写进简历。

### M0：先验证硬件（约 0.5 天）

- [ ] 确认 PlatformIO IDE、CH343 串口驱动、CH343 COM 口；
- [ ] 烧录一个最小串口/LED 示例，确认开发板正常；
- [ ] 烧录 DeviceLink BLE 外设固件；
- [ ] 用手机 nRF Connect 扫描到 `DeviceLink-S3`，连接后能看到 RX/TX/INFO 特征；
- [ ] 订阅 TX，看到 Notify 数据；写 RX，串口日志能看到命令收到。

### M1：Android 骨架 + 扫描（约 0.5–1 天）

- [ ] Android Studio 打开已生成的 `android/` 工程（Kotlin、ViewBinding、minSdk 26）；
- [ ] 配权限、蓝牙状态检测、权限请求流程；
- [ ] BLE 扫描（按 Service UUID 过滤、去重、RSSI 排序、节流）；
- [ ] 扫描页 RecyclerView + Adapter + 点击；
- [ ] 真机验证：能稳定列出 `DeviceLink-S3`。

### M2：连接、读/写/Notify、解析、曲线（约 1–1.5 天）

- [ ] 连接、发现服务、读 INFO、显示固件版本；
- [ ] 订阅 TX Notify（写 CCCD）；
- [ ] 帧解析器（半包、粘包、校验、错误丢弃）；
- [ ] 实时数值 + 自定义波形 View；
- [ ] 写 RX：设置间隔、读取一次；显示 ACK/NACK；
- [ ] 连接状态机、GATT 操作串行化、超时/异常处理、重连；
- [ ] 真机端到端 Demo。

### M3：收尾 + 投递（约 0.5 天）

- [ ] 录 30–60 秒演示；
- [ ] README/架构说明；代码提交到 GitHub；
- [ ] 更新简历（只写真实完成的部分）；
- [ ] 投递韶音等 BLE/智能硬件方向岗位。

### M4：完善版（投递后继续）

- [ ] Room 历史记录 + RecyclerView；
- [ ] 波形触摸查看 + 事件分发/滑动冲突实验；
- [ ] `BleTransport` + Fake + 单元测试；
- [ ] GitHub Actions 自动构建/单测；
- [ ] 技术博客。

---

## 10. 验收清单（MVP）

- [ ] ESP32-S3 上电后能被手机扫描到 `DeviceLink-S3`；
- [ ] 固件可通过串口输出日志；nRF Connect 能独立验证 RX/TX/INFO；
- [ ] App 在 Android 12+ 真机上正确申请权限、检测蓝牙开关；
- [ ] RecyclerView 展示扫描结果，能按 Service UUID 过滤并去重排序；
- [ ] 能连接设备并发现服务；
- [ ] 能读到 INFO 固件版本；
- [ ] 能订阅 TX 并显示实时数值/波形；
- [ ] 能写入间隔命令并收到 ACK；能请求一次并收到额外数据帧；
- [ ] 断线后能显示重连状态并自动重连；手动断开不会误重连；
- [ ] 连续接收 100+ 帧解析正确；解析器能处理半包、粘包和坏校验；
- [ ] 退出页面/销毁 Activity 正确释放资源，无重复连接；
- [ ] GitHub 仓库包含代码、README 和 Demo。

---

## 11. 已确定的假设与待确认项

**默认假设：**

- ESP32-S3 开发板为 **YD-ESP32-S3 Type-A V1.5**（VCC-GND Studio），PlatformIO + Arduino 框架；
- 烧录/串口使用板载 **CH343P 的 COM 口**；手机为 **Redmi K60**（Android 12+），只用一台手机；
- v1 采用经典 View 体系（RecyclerView + ViewBinding），不用 Compose；
- 包名暂定 `com.example.devicelink`。

**还需要在真机联调时确认：**

- 模组实际 Flash/PSRAM 版本（N8R2/N8R8/N16R8；固件按 8MB 配置，一般都能运行）；
- 设备管理器中 CH343 COM 口是否已正常出现；
- Redmi K60 的 USB 调试授权、Android 版本与系统权限弹窗；
- 如有需要，是否改用 `upload_port = COMx` 手动指定串口。

---

## 12. 面试可用素材（完成后再写进简历）

> 以下条目必须等真正实现并验证后再写，不要提前声称。

- BLE 扫描、GATT 连接、特征读写、Notify 订阅、断线重连；
- GATT 并发操作串行化（Mutex/队列 + 超时）；133 异常处理；
- 自定义二进制协议解析（帧头、长度、异或校验、半包/粘包）；
- RecyclerView 设备列表（ListAdapter/DiffUtil、RSSI 高频更新节流）；
- 自定义 View 波形绘制（Canvas、触摸查看、滑动冲突）；
- Kotlin Coroutines/Flow、ViewModel、StateFlow；
- Room、单元测试、Git 分支、GitHub Actions；
- 真实硬件联调与问题排查（ESP32-S3 + Android 真机）。

**常见面试追问（后续随着项目推进补充真实细节）：**

- 为什么 GATT 操作要串行？133 怎么排查？
- Notify 怎么写 CCCD？半包/粘包怎么处理？
- 为什么 RecyclerView 可以复用？Cache 和 Pool 的区别？
- 自定义 View 怎么测量/绘制？触摸事件冲突怎么解决？
- RSSI 高频更新怎么避免列表卡顿？
- 断线重连怎么避免重连风暴和重复连接？
- 哪些逻辑适合单测？怎么用 Fake 隔离真实硬件？

---

## 13. 免责声明

- 本项目为个人学习与作品展示，不是任何厂商的官方 App；
- 协议为自定义协议，不针对任何真实品牌耳机/设备做适配；
- 不声称兼容任何具体型号的蓝牙耳机；
- 项目未上线，不面向真实用户提供服务。
