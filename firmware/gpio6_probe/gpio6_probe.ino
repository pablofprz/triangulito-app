// Raw digitalWrite test on GPIO6 - no LEDC, no library. Isolates "pin is dead"
// from "LEDC peripheral won't attach to this pin", same method used for GPIO4
// during the original PWM investigation.

const int TEST_PIN = 6;

void setup() {
  Serial.begin(115200);
  delay(500);
  pinMode(TEST_PIN, OUTPUT);
  digitalWrite(TEST_PIN, HIGH);
  Serial.println("GPIO6 set HIGH. Should read ~3.3V.");
}

void loop() {
}
