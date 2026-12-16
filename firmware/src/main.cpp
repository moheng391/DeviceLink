#include <Arduino.h>
#include <BLE.h>
#include <freertos/FreeRTOS.h>
#include <freertos/semphr.h>
#include <math.h>

namespace {

// Nordic UART Service style UUIDs + one read-only INFO characteristic.
static const BLEUUID SERVICE_UUID("6E400001-B5A3-F393-E0A9-E50E24DCCA9E");
static const BLEUUID RX_UUID("6E400002-B5A3-F393-E0A9-E50E24DCCA9E");
static const BLEUUID TX_UUID("6E400003-B5A3-F393-E0A9-E50E24DCCA9E");
static const BLEUUID INFO_UUID("6E400004-B5A3-F393-E0A9-E50E24DCCA9E");

constexpr uint8_t CMD_SET_INTERVAL = 0x01;
constexpr uint8_t CMD_REQUEST_ONCE = 0x02;
constexpr uint8_t CMD_GET_INTERVAL = 0x03;
constexpr uint8_t CMD_DATA = 0x10;
constexpr uint8_t CMD_ACK = 0x81;
constexpr uint8_t CMD_NACK = 0x82;

constexpr uint8_t NACK_UNKNOWN_CMD = 0x01;
constexpr uint8_t NACK_INVALID_FRAME = 0x02;
constexpr uint8_t NACK_OUT_OF_RANGE = 0x03;

constexpr uint32_t MIN_INTERVAL_MS = 100;
constexpr uint32_t MAX_INTERVAL_MS = 5000;
constexpr uint32_t DEFAULT_INTERVAL_MS = 200;
constexpr uint32_t WAVEFORM_PERIOD_MS = 20000;
constexpr size_t MAX_FRAME_SIZE = 64;

BLEServer gServer;
BLECharacteristic gRx;
BLECharacteristic gTx;
BLECharacteristic gInfo;
SemaphoreHandle_t gTxMutex = nullptr;

volatile bool gConnected = false;
volatile bool gRequestOnce = false;
volatile uint32_t gIntervalMs = DEFAULT_INTERVAL_MS;
uint32_t gSequence = 0;
uint32_t gLastNotifyMs = 0;

uint8_t u16High(uint16_t value) {
  return static_cast<uint8_t>((value >> 8) & 0xFF);
}

uint8_t u16Low(uint16_t value) {
  return static_cast<uint8_t>(value & 0xFF);
}

void sendFrame(uint8_t cmd, const uint8_t *payload, size_t payloadLength) {
  // Header(2) + LEN(1) + CMD+PAYLOAD(1+payloadLength) + CHECKSUM(1)
  if (!gTx || payloadLength + 5 > MAX_FRAME_SIZE) {
    return;
  }

  uint8_t frame[MAX_FRAME_SIZE];
  const uint8_t length = static_cast<uint8_t>(1 + payloadLength);
  frame[0] = 0xAA;
  frame[1] = 0x55;
  frame[2] = length;
  frame[3] = cmd;
  if (payloadLength > 0) {
    memcpy(frame + 4, payload, payloadLength);
  }

  uint8_t checksum = 0;
  for (size_t i = 2; i < static_cast<size_t>(3 + length); ++i) {
    checksum ^= frame[i];
  }
  frame[3 + length] = checksum;
  const size_t total = static_cast<size_t>(4 + length);

  if (gTxMutex != nullptr &&
      xSemaphoreTake(gTxMutex, pdMS_TO_TICKS(20)) == pdTRUE) {
    // 传 payload 的 notify 不会与其他发送交叉覆盖内部 value；再用互斥锁串行化。
    gTx.notify(frame, total);
    xSemaphoreGive(gTxMutex);
  }
}

void sendAck(uint32_t intervalMs) {
  uint8_t payload[2] = {
      u16High(static_cast<uint16_t>(intervalMs)),
      u16Low(static_cast<uint16_t>(intervalMs))};
  sendFrame(CMD_ACK, payload, sizeof(payload));
}

void sendNack(uint8_t errorCode) {
  uint8_t payload[1] = {errorCode};
  sendFrame(CMD_NACK, payload, sizeof(payload));
}

void sendData() {
  const uint16_t seq = static_cast<uint16_t>(gSequence & 0xFFFF);
  // 数值由设备自身的运行时间决定，不依赖“第几帧”或 App 设置的发送间隔。
  // App 只是在不同时间点采样这条持续存在的 20 秒周期正弦信号。
  const uint32_t now = millis();
  const double phase =
      (2.0 * PI * static_cast<double>(now % WAVEFORM_PERIOD_MS)) /
      static_cast<double>(WAVEFORM_PERIOD_MS);
  const uint16_t value = static_cast<uint16_t>(60.0 + 20.0 * sin(phase) + 0.5);
  uint8_t payload[4] = {
      u16High(seq),
      u16Low(seq),
      u16High(value),
      u16Low(value)};
  sendFrame(CMD_DATA, payload, sizeof(payload));
  ++gSequence;
}

void handleCommand(const uint8_t *data, size_t length) {
  if (data == nullptr || length < 5) {
    sendNack(NACK_INVALID_FRAME);
    return;
  }
  if (data[0] != 0xAA || data[1] != 0x55) {
    sendNack(NACK_INVALID_FRAME);
    return;
  }

  const uint8_t lengthField = data[2];
  if (lengthField < 1) {
    sendNack(NACK_INVALID_FRAME);
    return;
  }

  const size_t expectedLength = static_cast<size_t>(4 + lengthField);
  if (length != expectedLength) {
    sendNack(NACK_INVALID_FRAME);
    return;
  }

  uint8_t checksum = 0;
  for (size_t i = 2; i < static_cast<size_t>(3 + lengthField); ++i) {
    checksum ^= data[i];
  }
  if (checksum != data[3 + lengthField]) {
    sendNack(NACK_INVALID_FRAME);
    return;
  }

  const uint8_t cmd = data[3];
  const uint8_t *payload = data + 4;
  const size_t payloadLength = static_cast<size_t>(lengthField - 1);

  switch (cmd) {
    case CMD_SET_INTERVAL: {
      if (payloadLength != 2) {
        sendNack(NACK_INVALID_FRAME);
        return;
      }
      const uint32_t interval =
          (static_cast<uint32_t>(payload[0]) << 8) | static_cast<uint32_t>(payload[1]);
      if (interval < MIN_INTERVAL_MS || interval > MAX_INTERVAL_MS) {
        sendNack(NACK_OUT_OF_RANGE);
        return;
      }
      gIntervalMs = interval;
      Serial.printf("[CMD] SET_INTERVAL %lu ms\n", static_cast<unsigned long>(interval));
      sendAck(interval);
      break;
    }
    case CMD_REQUEST_ONCE:
      if (payloadLength != 0) {
        sendNack(NACK_INVALID_FRAME);
        return;
      }
      Serial.println("[CMD] REQUEST_ONCE");
      gRequestOnce = true;
      break;
    case CMD_GET_INTERVAL:
      if (payloadLength != 0) {
        sendNack(NACK_INVALID_FRAME);
        return;
      }
      Serial.printf("[CMD] GET_INTERVAL %lu ms\n", static_cast<unsigned long>(gIntervalMs));
      sendAck(gIntervalMs);
      break;
    default:
      Serial.printf("[CMD] unknown opcode 0x%02X\n", cmd);
      sendNack(NACK_UNKNOWN_CMD);
      break;
  }
}

bool failAndHang(const char *message, const BTStatus &status) {
  Serial.printf("[FATAL] %s (%s)\n", message, status.toString());
  return false;
}

}  // namespace

void setup() {
  Serial.begin(115200);
  delay(300);
  Serial.println();
  Serial.println("DeviceLink ESP32-S3 starting...");

  gTxMutex = xSemaphoreCreateMutex();

  BTStatus status = BLE.begin("DeviceLink-S3");
  if (!status) {
    failAndHang("BLE.begin failed", status);
    while (true) {
      delay(1000);
    }
  }

  gServer = BLE.createServer();
  if (!gServer) {
    Serial.println("[FATAL] createServer failed");
    while (true) {
      delay(1000);
    }
  }

  gServer.onConnect([](BLEServer &server, const BLEConnInfo &conn) {
    (void)server;
    gConnected = true;
    gRequestOnce = false;
    Serial.printf("[BLE] client connected: %s (MTU %d)\n",
                  conn.getAddress().toString().c_str(), conn.getMTU());
  });

  gServer.onDisconnect([](BLEServer &server, const BLEConnInfo &conn, uint8_t reason) {
    (void)server;
    (void)conn;
    gConnected = false;
    gRequestOnce = false;
    Serial.printf("[BLE] client disconnected (reason 0x%02X); advertising again\n", reason);
    BLE.startAdvertising();
  });

  BLEService service = gServer.createService(SERVICE_UUID);
  if (!service) {
    Serial.println("[FATAL] createService failed");
    while (true) {
      delay(1000);
    }
  }

  gRx = service.createCharacteristic(RX_UUID, BLEProperty::Write, BLEPermission::WriteOpen);
  gTx = service.createCharacteristic(TX_UUID, BLEProperty::Notify, BLEPermission::None);
  gInfo = service.createCharacteristic(INFO_UUID, BLEProperty::Read, BLEPermission::ReadOpen);
  if (!gRx || !gTx || !gInfo) {
    Serial.println("[FATAL] createCharacteristic failed");
    while (true) {
      delay(1000);
    }
  }

  uint8_t firmwareVersion[3] = {0x01, 0x00, 0x00};
  gInfo.setValue(firmwareVersion, sizeof(firmwareVersion));

  gRx.onWrite([](BLECharacteristic &chr, const BLEConnInfo &conn) {
    (void)conn;
    size_t length = 0;
    const uint8_t *data = chr.getValue(&length);
    Serial.printf("[RX] %u bytes:", static_cast<unsigned>(length));
    for (size_t i = 0; i < length; ++i) {
      Serial.printf(" %02X", data[i]);
    }
    Serial.println();
    handleCommand(data, length);
  });

  gTx.onSubscribe([](BLECharacteristic &chr, const BLEConnInfo &conn, uint16_t subValue) {
    (void)chr;
    (void)conn;
    Serial.printf("[BLE] TX subscription=%u (1=notify, 2=indicate)\n", subValue);
  });

  status = gServer.start();
  if (!status) {
    failAndHang("server.start failed", status);
    while (true) {
      delay(1000);
    }
  }

  BLEAdvertising advertising = BLE.getAdvertising();
  advertising.addServiceUUID(SERVICE_UUID);
  advertising.setScanResponse(true);
  status = advertising.start();
  if (!status) {
    failAndHang("advertising.start failed", status);
    while (true) {
      delay(1000);
    }
  }

  Serial.printf("BLE device name: %s\n", BLE.getDeviceName().c_str());
  Serial.printf("Service UUID: %s\n", SERVICE_UUID.toString().c_str());
  Serial.println("BLE advertising started. Waiting for client...");
}

void loop() {
  // 只有至少一个客户端订阅了 Notify 时才生成数据，避免无意义的序号增长。
  if (gTx.getSubscribedCount() > 0) {
    const uint32_t now = millis();
    if (gRequestOnce || (now - gLastNotifyMs) >= gIntervalMs) {
      if (gRequestOnce) {
        gRequestOnce = false;
      }
      gLastNotifyMs = now;
      sendData();
    }
  }
  delay(5);
}
