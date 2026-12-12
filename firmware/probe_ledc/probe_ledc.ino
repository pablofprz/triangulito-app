// LEDC capability probe.
// Finds which PWM resolutions this board can actually use to produce 50Hz,
// which is the refresh rate every hobby servo expects.
//
// Expected result on an ESP32-S3: 8 bits FAILS, everything else is OK.
// If every resolution fails, hardware PWM is unusable here and the fallback
// is either bit-banging or a PCA9685 module.

const int TEST_PIN   = 4;
const int SERVO_FREQ = 50;

const int RESOLUTIONS[] = {8, 10, 12, 14, 16};
const int N_RES = 5;

void setup() {
  Serial.begin(115200);
  delay(1000);

  Serial.println("\n=== LEDC PROBE ===");

  Serial.print("Arduino-ESP32 core: ");
  Serial.print(ESP_ARDUINO_VERSION_MAJOR); Serial.print(".");
  Serial.print(ESP_ARDUINO_VERSION_MINOR); Serial.print(".");
  Serial.println(ESP_ARDUINO_VERSION_PATCH);

  Serial.print("Probing GPIO ");
  Serial.print(TEST_PIN);
  Serial.print(" at ");
  Serial.print(SERVO_FREQ);
  Serial.println("Hz:");

  for (int i = 0; i < N_RES; i++) {
    int  res = RESOLUTIONS[i];
    bool ok;

#if ESP_ARDUINO_VERSION_MAJOR >= 3
    ok = ledcAttach(TEST_PIN, SERVO_FREQ, res);
    if (ok) ledcDetach(TEST_PIN);
#else
    double actual = ledcSetup(0, SERVO_FREQ, res);
    ok = (actual > 0);
#endif

    Serial.print("  ");
    Serial.print(res);
    Serial.print(" bits: ");
    Serial.println(ok ? "OK" : "FAILED");
  }

  Serial.println("\nUse the highest resolution marked OK in servo_ledc.");
}

void loop() {
}
