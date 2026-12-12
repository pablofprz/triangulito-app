// Two arms swinging back-and-forth, out of phase. Non-blocking (millis()-paced),
// hardware PWM via LEDC direct - see Robotica_02_PWM_Solucion.md.
// Run arms_center.ino first and mount the horns at that centered position.

const int PIN_ARM_L = 4;
const int PIN_ARM_R = 5;

const int      SERVO_FREQ_HZ  = 50;
const int      SERVO_RES_BITS = 14;      // highest resolution the probe marked OK on this board
const uint32_t MAX_DUTY       = (1UL << SERVO_RES_BITS) - 1;
const uint32_t PERIOD_US      = 20000;   // 20ms at 50Hz

const int PULSE_MIN_US = 500;            // 0 degrees
const int PULSE_MAX_US = 2400;           // 180 degrees

// ---------- Motion parameters (tune these) ----------
const float CENTER_DEG    = 90.0;   // neutral / rest position
const float AMPLITUDE_DEG = 20.0;   // swing away from center, both directions - start small
const float PERIOD_MS     = 1200.0; // duration of one full back-and-forth cycle
const float PHASE_R       = PI;     // right arm offset: PI = half cycle behind (opposite)

// If the right servo is mounted mirrored relative to the left one, the same
// commanded angle moves the arm the opposite physical way. This flips it back
// so PHASE_R stays a purely temporal parameter. Flip if the motion looks wrong.
const bool INVERT_R = false;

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

// Target angle for a given timestamp and phase offset.
float armAngle(unsigned long now, float phase) {
  float cycles = (float)now / PERIOD_MS;
  return CENTER_DEG + AMPLITUDE_DEG * sin(TWO_PI * cycles + phase);
}

void setup() {
  Serial.begin(115200);
  delay(500);

  bool okL = servoAttach(PIN_ARM_L);
  bool okR = servoAttach(PIN_ARM_R);

  if (!okL || !okR) {
    Serial.println("ERROR: a pin/resolution combination was refused.");
    return;
  }

  // Park at center and let the servos physically get there before dancing.
  servoWrite(PIN_ARM_L, CENTER_DEG);
  servoWrite(PIN_ARM_R, CENTER_DEG);
  delay(1000);

  Serial.println("Arms running.");
}

void loop() {
  unsigned long now = millis();

  if (now - lastStep < STEP_MS) return;
  lastStep = now;

  float angleL = armAngle(now, 0.0);
  float angleR = armAngle(now, PHASE_R);

  if (INVERT_R) {
    angleR = 180.0 - angleR;
  }

  servoWrite(PIN_ARM_L, angleL);
  servoWrite(PIN_ARM_R, angleR);
}
