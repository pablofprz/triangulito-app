// Centers the legs servo (MG996R) and holds. Run this BEFORE screwing the legs
// onto the horn - same reasoning as arms_center.ino: mounting at an arbitrary
// position risks jamming the servo against its mechanical end stop.

const int PIN_LEGS = 6;

const int      SERVO_FREQ_HZ  = 50;
const int      SERVO_RES_BITS = 14;      // same resolution verified OK with probe_ledc
const uint32_t MAX_DUTY       = (1UL << SERVO_RES_BITS) - 1;
const uint32_t PERIOD_US      = 20000;   // 20ms at 50Hz

const int PULSE_MIN_US = 500;            // 0 degrees
const int PULSE_MAX_US = 2400;           // 180 degrees

const float CENTER_DEG = 90.0;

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

  Serial.println("Legs servo centered at 90 deg. Safe to mount the horn now.");
}

void loop() {
  // Nothing here on purpose: the servo must stay still while the horn gets mounted.
}
