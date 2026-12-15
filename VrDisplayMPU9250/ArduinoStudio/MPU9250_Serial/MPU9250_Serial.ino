/*
 * MPU6050 (или MPU9250 — см. ниже) VR Tracker — USB Serial версия.
 *
 * Протокол (ASCII, построчный, 115200 baud):
 *   ESP -> host:   {"pitch":12.34,"roll":-5.6,"yaw":89.0}
 *   host -> ESP:   {"type":"resetYaw"}
 *                  {"type":"recalibrate"}
 *
 * Для MPU9250: замените #include <Adafruit_MPU6050.h> на
 *   #include <Adafruit_MPU9250.h> и Adafruit_MPU6050 mpu; на Adafruit_MPU9250 mpu;
 *   (методы getEvent / setAccelerometerRange / setGyroRange / setFilterBandwidth — те же).
 */

#include <Wire.h>
#include <Adafruit_MPU6050.h>
#include <Adafruit_Sensor.h>

Adafruit_MPU6050 mpu;

// ---- Orientation state ----
float pitch = 0, roll = 0, yaw = 0;
float gyroOffsetX = 0, gyroOffsetY = 0, gyroOffsetZ = 0;
bool  calibrated = false;
unsigned long lastTime = 0;
unsigned long calibrationStart = 0;
const unsigned long calibrationTime = 3000;   // 3 секунды покоя

// ---- Smoothing ----
float smoothedPitch = 0, smoothedRoll = 0, smoothedYaw = 0;
const float smoothingFactor = 0.3f;

// ---- Sending ----
const unsigned long SEND_INTERVAL_MS = 15;    // ≈66 Гц
const float         CHANGE_THRESHOLD = 0.15f; // минимальная дельта, чтобы считать «изменилось»
unsigned long lastSendMs = 0;
float lastSentPitch = 0, lastSentRoll = 0, lastSentYaw = 0;

// ---- Yaw drift compensation ----
float yawDrift = 0;
const float YAW_DRIFT_COMPENSATION = 0.01f;

// ---- Serial command buffer ----
String cmdBuffer;

void setup() {
  Serial.begin(115200);
  // Ждём открытия порта (не блокируемся навсегда — max 2s)
  unsigned long t0 = millis();
  while (!Serial && (millis() - t0) < 2000) { delay(10); }

  // Короткая пауза, чтобы host успел подключиться к COM-порту
  delay(300);

  Wire.begin();

  if (!mpu.begin()) {
    // Если MPU9250 не найден — крутимся в бесконечном ожидании.
    // Раз в секунду пишем в Serial — Java это увидит в логах.
    while (1) {
      Serial.println("{\"error\":\"mpu_not_found\"}");
      delay(1000);
    }
  }

  mpu.setAccelerometerRange(MPU6050_RANGE_8_G);
  mpu.setGyroRange(MPU6050_RANGE_500_DEG);
  mpu.setFilterBandwidth(MPU6050_BAND_21_HZ);

  calibrationStart = millis();
  // ВАЖНО: никаких debug-строк — Java-парсер ждёт только JSON.
  // Если нужно отладить, раскомментируйте, но помните: строки не в формате
  // JSON будут пропускаться парсером.
  // Serial.println("Calibrating gyro... do not move sensor for 3 seconds");
}

void loop() {
  processSerialCommands();
  processSensorData();

  if (calibrated) {
    unsigned long now = millis();
    if (now - lastSendMs >= SEND_INTERVAL_MS) {
      bool changed =
          fabsf(smoothedPitch - lastSentPitch) >= CHANGE_THRESHOLD ||
          fabsf(smoothedRoll  - lastSentRoll)  >= CHANGE_THRESHOLD ||
          fabsf(smoothedYaw   - lastSentYaw)   >= CHANGE_THRESHOLD;

      // Отправляем если изменилось, либо раз в ~50 мс для «сердцебиения»
      if (changed || (now - lastSendMs >= 50)) {
        sendOrientationData();
        lastSentPitch = smoothedPitch;
        lastSentRoll  = smoothedRoll;
        lastSentYaw   = smoothedYaw;
      }
      lastSendMs = now;
    }
  }

  // Небольшой yield для стабильности USB-UART
  yield();
}

// ============================================================
// Калибровка
// ============================================================
void calibrateGyro() {
  static int sampleCount = 0;
  static float sumX = 0, sumY = 0, sumZ = 0;

  sensors_event_t a, g, temp;
  mpu.getEvent(&a, &g, &temp);

  if (millis() - calibrationStart < calibrationTime) {
    sumX += g.gyro.x;
    sumY += g.gyro.y;
    sumZ += g.gyro.z;
    sampleCount++;
  } else {
    if (sampleCount > 0) {
      gyroOffsetX = sumX / sampleCount;
      gyroOffsetY = sumY / sampleCount;
      gyroOffsetZ = sumZ / sampleCount;
    }
    yawDrift = gyroOffsetZ;
    calibrated = true;
    lastTime = millis();

    // Сообщаем Java, что калибровка завершена (JSON-событие)
    Serial.println("{\"event\":\"calibrated\"}");
  }
}

// ============================================================
// Обработка сенсора
// ============================================================
void processSensorData() {
  if (!calibrated) {
    calibrateGyro();
    return;
  }

  sensors_event_t a, g, temp;
  if (!mpu.getEvent(&a, &g, &temp)) {
    return;
  }

  unsigned long now = millis();
  float dt = (now - lastTime) / 1000.0f;
  lastTime = now;

  // Защита от больших dt (например, если loop подвис)
  if (dt > 0.1f) dt = 0.1f;

  float gyroX = g.gyro.x - gyroOffsetX;
  float gyroY = g.gyro.y - gyroOffsetY;
  float gyroZ = g.gyro.z - gyroOffsetZ;

  float accelPitch = atan2f(a.acceleration.y, a.acceleration.z) * 180.0f / PI;
  float accelRoll  = atan2f(-a.acceleration.x,
                            sqrtf(a.acceleration.y * a.acceleration.y +
                                  a.acceleration.z * a.acceleration.z)) * 180.0f / PI;

  if (fabsf(gyroZ) < 0.01f) {
    gyroZ -= yawDrift * YAW_DRIFT_COMPENSATION;
  }

  pitch += gyroX * dt * 180.0f / PI;
  roll  += gyroY * dt * 180.0f / PI;
  yaw   += gyroZ * dt * 180.0f / PI;

  // Complementary filter
  const float alpha = 0.96f;
  pitch = alpha * pitch + (1.0f - alpha) * accelPitch;
  roll  = alpha * roll  + (1.0f - alpha) * accelRoll;

  // Медленное затухание yaw при покое
  float totalAccel = sqrtf(a.acceleration.x * a.acceleration.x +
                           a.acceleration.y * a.acceleration.y +
                           a.acceleration.z * a.acceleration.z);
  if (fabsf(totalAccel - 9.8f) < 0.5f && fabsf(gyroZ) < 0.005f) {
    yaw *= 0.999f;
  }

  // Сглаживание для отправки
  smoothedPitch = smoothedPitch * (1.0f - smoothingFactor) + pitch * smoothingFactor;
  smoothedRoll  = smoothedRoll  * (1.0f - smoothingFactor) + roll  * smoothingFactor;
  smoothedYaw   = smoothedYaw   * (1.0f - smoothingFactor) + yaw   * smoothingFactor;
}

// ============================================================
// Отправка JSON
// ============================================================
void sendOrientationData() {
  // Компактный JSON, 2 знака после запятой
  Serial.print(F("{\"pitch\":"));
  Serial.print(smoothedPitch, 2);
  Serial.print(F(",\"roll\":"));
  Serial.print(smoothedRoll, 2);
  Serial.print(F(",\"yaw\":"));
  Serial.print(smoothedYaw, 2);
  Serial.println(F("}"));
}

// ============================================================
// Приём команд через Serial
// ============================================================
void processSerialCommands() {
  while (Serial.available() > 0) {
    char c = (char)Serial.read();
    if (c == '\n') {
      handleCommand(cmdBuffer);
      cmdBuffer = "";
    } else if (c != '\r') {
      cmdBuffer += c;
      if (cmdBuffer.length() > 128) cmdBuffer = ""; // защита от переполнения
    }
  }
}

void handleCommand(const String &line) {
  String s = line;
  s.trim();
  if (s.length() == 0) return;

  // Команда может прийти как "resetYaw" или как {"type":"resetYaw"}
  if (s.indexOf("resetYaw") >= 0) {
    yaw = 0;
    smoothedYaw = 0;
    lastSentYaw = 0;
    Serial.println(F("{\"event\":\"yawReset\"}"));
    return;
  }

  if (s.indexOf("recalibrate") >= 0) {
    calibrated = false;
    calibrationStart = millis();
    pitch = roll = yaw = 0;
    smoothedPitch = smoothedRoll = smoothedYaw = 0;
    gyroOffsetX = gyroOffsetY = gyroOffsetZ = 0;
    yawDrift = 0;
    Serial.println(F("{\"event\":\"recalibrating\"}"));
    return;
  }

  if (s.indexOf("ping") >= 0) {
    Serial.println(F("{\"event\":\"pong\"}"));
    return;
  }
}
