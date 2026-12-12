// Isolated diagnostic for the right arm servo only. Wide, slow sweep so that
// "it moved" and "it did not move" cannot possibly look the same - see the
// _center.ino warning in CLAUDE.md.
//
// Nothing else is driven: the other two servos get no signal at all, so any
// movement you see is unambiguously this pin.

const int PIN_ARM_R = 4;   // physically the RIGHT arm

const int      SERVO_FREQ_HZ  = 50;
const int      SERVO_RES_BITS = 14;
const uint32_t MAX_DUTY       = (1UL << SERVO_RES_BITS) - 1;
const uint32_t PERIOD_US      = 20000;

const int PULSE_MIN_US = 500;
const int PULSE_MAX_US = 2400;

const float SWEEP_MIN_DEG = 40.0;   // wide enough to be obvious, short of the stops
const float SWEEP_MAX_DEG = 140.0;
const float PERIOD_MS     = 3000.0; // slow on purpose - easy to watch, gentle on the linkage

const unsigned long STEP_MS   = 20;
const unsigned long REPORT_MS = 500;

unsigned long lastStep = 0;
unsigned long lastReport = 0;

void servoWrite(int pin, float angle) {
  if (angle < 0)   angle = 0;
  if (angle > 180) angle = 180;
  uint32_t us   = PULSE_MIN_US + (uint32_t)(angle / 180.0 * (PULSE_MAX_US - PULSE_MIN_US));
  uint32_t duty = (uint32_t)(((uint64_t)us * MAX_DUTY) / PERIOD_US);
  ledcWrite(pin, duty);
}

void setup() {
  Serial.begin(115200);
  delay(500);

  if (!ledcAttach(PIN_ARM_R, SERVO_FREQ_HZ, SERVO_RES_BITS)) {
    Serial.println("ERROR: LEDC refused this pin/resolution combination.");
    while (true) delay(1000);
  }

  Serial.print("Sweeping ONLY the right arm on GPIO ");
  Serial.println(PIN_ARM_R);
  Serial.println("It should travel 40 -> 140 -> 40 degrees every 3 seconds.");
}

void loop() {
  unsigned long now = millis();
  if (now - lastStep < STEP_MS) return;
  lastStep = now;

  float mid  = (SWEEP_MAX_DEG + SWEEP_MIN_DEG) / 2.0;
  float half = (SWEEP_MAX_DEG - SWEEP_MIN_DEG) / 2.0;
  float angle = mid + half * sin(TWO_PI * (float)now / PERIOD_MS);

  servoWrite(PIN_ARM_R, angle);

  if (now - lastReport >= REPORT_MS) {
    lastReport = now;
    Serial.print("commanded: ");
    Serial.print(angle, 1);
    Serial.println(" deg");
  }
}
