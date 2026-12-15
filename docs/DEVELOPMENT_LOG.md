# DeviceLink 开发记录与 STAR 面试素材

> 用途：记录每次有意义的修改、排查过程和验证结果，面试时用 STAR 结构复述。
> 原则：只写真实发生的事实；没有验证的结果标“待验证”，不编数字。
> 最近更新：2026-12-15

---

## 1. 当前状态

**已验证**

- Android Debug 构建通过；协议单元测试通过（`FrameCodecTest`，8 个用例）；`lintDebug` 通过（权限相关错误已修复，仍有非阻断警告）；
- ESP32-S3 固件通过 PlatformIO 编译；
- 固件已烧录；电脑 BLE 实测：广播 `DeviceLink-S3`、连接、读 INFO `01 00 00`、订阅 TX Notify、收到 26 条数据帧、写 SET_INTERVAL 收到 ACK、REQUEST_ONCE 成功；
- Android App 已在 Redmi K60 真机显示：连接成功、固件版本 1.0.0、实时数值、序号、波形；
- 已用真机测试：断开连接后状态变为“已断开”、按钮置灰；超范围输入会被拦截。
- 已用真机验证 ACK 修复：设置间隔 1000ms 后，底部显示“设备已确认间隔：1000 ms”。

**待验证**

- 新 APK 下“读取一次”提示是否能正常收起；
- 断线自动重连能否在开发板断电再上电后稳定恢复（当前截图出现过“重连中… / 连接超时”，尚未确认最终是否恢复）；
- P1：Room、波形触摸/事件分发、FakeTransport 测试、GitHub Actions、技术博客。

---

## 2. 2026-12-15 开发时间线

| 阶段 | 做了什么 | 结果 |
|---|---|---|
| 项目初始化 | 确认定位为 Android BLE 调试工具；设计 GATT 协议、帧格式和状态机；创建 README | 明确 MVP 范围，避免做成大而全 |
| ESP32-S3 固件 | PlatformIO 工程，BLE 外设（RX/TX/INFO），每 200ms 发送模拟数据，支持命令和 ACK/NACK | 固件编译通过 |
| Android 工程 | Kotlin + ViewBinding + MVVM；扫描页（RecyclerView）+ 设备页（实时值/波形）；BleClient、FrameAssembler | Debug 构建通过，8 个单测通过 |
| 真机/BLE 验证 | 烧录固件；用电脑 BLE 扫描连接；读取 INFO、订阅 Notify、写命令；再用 Android 真机验证显示 | 端到端链路打通 |
| 问题修复 | 修复“读取一次”提示不消失、断开/重连时底部提示显示旧“已连接”；处理数据线/COM 口识别问题 | 新 APK 已重新构建；数据线问题已定位 |
| 竞态修复 | 真机设置间隔后波形已变化，但底部提示仍停在“等待设备确认”；分析 GATT 写回调与 Notify ACK 的先后顺序 | 已改为不覆盖已到达的 ACK 数据，APK 待重新安装验证 |
| Lint 权限修复 | Android Studio Problems 显示 `MissingPermission` 错误；定位到 `discoverServices`、`disconnect`、`close`、`stopScan` 调用 | 为这些调用补上 `SecurityException` 处理；`lintDebug` 通过 |
| 真机确认 ACK 修复 | 安装修复后的 APK，设置 1000ms 间隔并观察底部提示 | 显示“设备已确认间隔：1000 ms”，STAR 7 验证完成 |

---

## 3. STAR 故事（面试可直接用）

### STAR 1：从 0 打通 Android ↔ ESP32-S3 的 BLE 链路

- **S（背景）**：想做一个小而完整的 BLE 项目，能作为 Android/客户端实习作品，同时覆盖扫描、连接、GATT 读写/Notify、协议解析、页面显示等真实环节。
- **T（任务）**：在只有一块 ESP32-S3 开发板、没有现成外设固件的情况下，自己实现外设协议和 Android 客户端，并让数据真正显示到 App 上。
- **A（行动）**：
  - 定义 NUS 风格 GATT 服务和 INFO 只读特征；
  - 设计帧格式：`AA 55 | LEN | CMD | PAYLOAD | XOR`，覆盖半包/粘包；
  - ESP32-S3 每 200ms 发送带序号和校验的模拟数据，支持设置间隔、读取一次；
  - Android 端用 `BluetoothLeScanner` 扫描、`BluetoothGatt` 连接、读取 INFO、写 CCCD 开启 Notify；
  - 用 `FrameAssembler` 缓存字节流并按帧解析，`StateFlow` 驱动 UI。
- **R（结果）**：
  - 电脑 BLE 实测拿到 INFO=`01 00 00`、26 条 Notify、SET_INTERVAL 的 ACK；
  - Android 真机显示实时值、序号、波形；
  - 8 个协议单测通过。
- **L（反思）**：先把协议和传输层定义清楚，再分别验证固件和 App，比“两边一起猜”更快；硬件链路要能独立测试（nRF Connect/电脑 BLE）再合并。

### STAR 2：协议解析与单元测试

- **S**：BLE Notify 回调不保证一次拿到完整一帧，也可能一次拿到多帧。
- **T**：保证解析器能处理半包、粘包、坏校验，而且不依赖 Android 设备即可测试。
- **A**：把帧解析写成纯 Kotlin 的 `FrameAssembler`，用字节缓冲区累积、按 LEN 判断完整帧、XOR 校验；用 JUnit 覆盖编码、解析、半包、粘包、坏校验、ACK/NACK。
- **R**：8 个用例全部通过；之后真实 BLE 数据直接复用这套解析。
- **L**：把协议逻辑从 Android 中拆出来，测试成本和调试成本都低很多。

### STAR 3：板子有电，但电脑不识别串口

- **S**：开发板插上后电源灯亮，但电脑一开始看不到可用串口，无法烧录。
- **T**：判断是开发板、USB 线、端口还是驱动问题。
- **A**：
  - 先用设备管理器/硬件 ID 区分连接类型；
  - 发现只有 `VID_303A&PID_1001` 的 ESP32 原生 USB 口，且那根耳机配套线可能只有供电、没有数据；
  - 换手机数据线后，原生 USB（COM3）和 CH343（COM4，`VID_1A86&PID_55D3`）都能识别；
  - 用原生 USB 完成烧录，之后用 CH343 看串口日志。
- **R**：固件成功烧录，串口日志正常显示启动/BLE 广播；BLE 扫描、连接和数据都验证通过。
- **L**：LED 亮只证明供电（VBUS/GND）正常；USB 识别还要看数据线、端口类型和驱动，排查时要按层拆开。

### STAR 4：“读取一次”后提示卡住，以及断开后仍显示旧状态

- **S**：App 能收到数据，但点击“读取一次”后底部一直显示“正在请求一帧数据…”；断开连接后状态是“已断开”，底部却还留着“已连接”。
- **T**：让界面提示与真实状态一致，不再误导用户。
- **A**：
  - 发现固件对 `REQUEST_ONCE` 不返回 ACK，原来的实现只在写入成功后改了提示，没有等到数据帧就收回；
  - 收到 DATA 帧时清理“等待请求帧”的提示；
  - 将 `ConnectionState` 映射为提示文字：断开→“已断开”，重连→“连接已断开，正在重连…”。
- **R**：重新构建通过，单测通过；新 APK 待真机确认。
- **L**：协议设计里没有 ACK 的命令，客户端不能假设有确认；UI 的一次性提示要有明确的清除条件。

### STAR 5：迁移到 Arduino core 4.x 的新 BLE API

- **S**：PlatformIO 安装的 `espressif32@9.0.0` 使用 Arduino core 4.x，官方 API 与旧教程不同。
- **T**：让 `BLEDevice` / `BLE2902` 风格的示例代码在现有工具链上编译通过。
- **A**：
  - 阅读本地框架的 `BLE.h`、`BLECharacteristic.h` 和官方示例；
  - 改用 `BLE.begin()`、`BLE.createServer()`、`BLEProperty`/`BLEPermission`、`onWrite`/`onSubscribe` 回调；
  - 修复 Arduino `highByte`/`lowByte` 宏与自定义函数命名冲突。
- **R**：固件编译通过，烧录后 BLE 广播和 GATT 操作正常。
- **L**：遇到工具链升级带来的 API 变化，先读本地框架源码/示例，不要盲目照抄旧博客。

### STAR 6（待验证，暂不写成“已解决”）：断线自动重连

- **S**：设备异常断开后，App 设计为显示“重连中…”并自动重试。
- **T**：在开发板断电再上电后，App 能重新发现服务并订阅 Notify。
- **A**：`BleClient` 使用状态机和指数退避重试；当前真机截图出现过一次“连接超时”，尚未确认后续是否恢复。
- **R**：待真机验证后再补最终结果。

### STAR 7：GATT 回调顺序导致 ACK 提示被覆盖

- **S**：在真机上把上报间隔改成 1000ms 后，波形周期已经变化，但底部提示一直停在“间隔命令已发送，等待设备确认…”。
- **T**：判断是设备未回 ACK，还是客户端把 ACK 状态弄丢了，并让确认结果可靠地反馈给用户。
- **A**：
  - 协议里 ACK 由 ESP32 在收到 SET_INTERVAL 后通过 TX Notify 返回，命令写入本身也有 `onCharacteristicWrite` 回调；
  - 两个回调的到达顺序不保证：ACK 可能先于写回调完成；
  - 原实现是在写回调返回后无条件把提示改成“等待设备确认”，会覆盖已经到达的 ACK 消息；
  - 改为只有当前提示仍处于“正在发送…”时才更新，不覆盖已到达的 ACK/DATA 状态。
- **R**：重新构建通过、8 个单测通过；真机验证设置 1000ms 后显示“设备已确认间隔：1000 ms”。
- **L**：BLE 回调来自不同线程/不同事件顺序，UI 提示不能假设“请求完成”一定晚于“响应到达”；对一次性状态要用更稳妥的合并方式。

### STAR 8：编译通过但 Lint 报蓝牙权限错误

- **S**：项目 `assembleDebug` 能通过，但 Android Studio 的 Problems 面板显示多个 `MissingPermission` 红字错误。
- **T**：区分编译错误和静态检查错误，并让代码在权限被拒绝/撤销时不会因为未处理的 `SecurityException` 崩溃。
- **A**：查看 `lintDebug` 报告，定位到 `discoverServices()`、`Gatt.disconnect()`、`Gatt.close()` 和扫描器的 `stopScan()`；为这些调用补上 `SecurityException` 捕获，并保留错误日志。
- **R**：4 个 Lint 错误清零，`lintDebug` 通过，Debug 构建和单测继续通过。
- **L**：`assembleDebug` 成功不代表静态检查没问题；权限相关调用要在代码层显式处理异常，而不是只在入口 Activity 检查一次。

---

## 4. 以后每次修改怎么记录

每完成一次有意义的修改，按下面模板追加一条；不要每次 bug 都写成长篇：

```markdown
## YYYY-MM-DD 标题

### 问题/背景

### 我做了什么

### 验证结果

### 反思（可选）
```

同时：

- 每次提交只做一件事，commit message 采用 `feat:` / `fix:` / `docs:` / `test:` / `chore:` 前缀；
- 面试前从开发日志里挑 2–3 个故事，用“背景 → 问题 → 行动 → 结果 → 反思”各讲 60–90 秒；
- 没验证过的内容不要写进 STAR。
