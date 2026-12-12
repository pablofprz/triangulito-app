// Bit-banged servo control - KNOWN WORKING as of 2026-08-26.
//
// Generates the servo pulse by hand instead of using the PWM peripheral.
// It only relies on digitalWrite, which is verified working on this board.
//
// LIMITATION: this blocks the CPU almost 100% of the time. Fine for one servo
// as a proof of life, unusable once WiFi, audio and three servos coexist.
// See servo_ledc for the version that should replace this one.

const int SERVO_PIN = 4;
const int PERIOD_US = 20000;   // 20ms between pulses = 50Hz

int currentPulse = 1500;       // 1500us = center position

unsigned long lastChange = 0;
int step = 0;

void setup() {
  pinMode(SERVO_PIN, OUTPUT);
  digitalWrite(SERVO_PIN, LOW);

  Serial.begin(115200);
  delay(500);
  Serial.println("=== BIT-BANGED SERVO ===");
}

void loop() {
  // Every 3 seconds, jump to the next position.
  if (millis() - lastChange > 3000) {
    lastChange = millis();
    step = (step + 1) % 3;

    if (step == 0) { currentPulse = 1000; Serial.println("LEFT   (1000us)"); }
    if (step == 1) { currentPulse = 1500; Serial.println("CENTER (1500us)"); }
    if (step == 2) { currentPulse = 2000; Serial.println("RIGHT  (2000us)"); }
  }

  // Emit one pulse of the current width, then idle for the rest of the period.
  digitalWrite(SERVO_PIN, HIGH);
  delayMicroseconds(currentPulse);
  digitalWrite(SERVO_PIN, LOW);
  delayMicroseconds(PERIOD_US - currentPulse);
}
