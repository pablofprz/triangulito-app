// Standalone motion test for the legs servo (MG996R) - NOT yet synced with the
// arms. Goal here is just to confirm direction and feel of the movement before
// combining everything into one choreography. Same sine approach as the arms:
// smooth swing away from center and back. Shaping this into a sharper
// "brief kick" instead of a smooth sine, and syncing the phase to the arms,
// is the fine-tuning pass to do once this feels right on the bench.

const int PIN_LEGS = 6;

const int      SERVO_FREQ_HZ  = 50;
const int      SERVO_RES_BITS = 14;
const uint32_t MAX_DUTY       = (1UL << SERVO_RES_BITS) - 1;
const uint32_t PERIOD_US      = 20000;   // 20ms at 50Hz

const int PULSE_MIN_US = 500;            // 0 degrees
const int PULSE_MAX_US = 2400;           // 180 degrees

// ---------- Motion parameters (tune these) ----------
const float CENTER_DEG    = 90.0;   // neutral / rest position
const float AMPLITUDE_DEG = 25.0;   // swing away from center, both directions - start small
const float PERIOD_MS     = 800.0;  // one full back-and-forth cycle - shorter than the arms' 1200ms for a snappier feel

const unsigned long STEP_MS = 20;   // matches the 50Hz servo refresh rate

unsigned long lastStep = 0;

bool servoAttach(int pin) {
  return ledcAttach(pin, SERVO_FREQ_HZ, SERVO_RES_BITS);
}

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

  if (!servoAttach(PIN_LEGS)) {
    Serial.println("ERROR: pin/resolution combination refused.");
    return;
  }

  servoWrite(PIN_LEGS, CENTER_DEG);
  delay(1000);

  Serial.println("Legs running.");
}

void loop() {
  unsigned long now = millis();

  if (now - lastStep < STEP_MS) return;
  lastStep = now;

  float cycles = (float)now / PERIOD_MS;
  float angle  = CENTER_DEG + AMPLITUDE_DEG * sin(TWO_PI * cycles);

  servoWrite(PIN_LEGS, angle);
}
