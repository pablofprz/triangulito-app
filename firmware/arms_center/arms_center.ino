// Centers both arm servos and holds. Run this BEFORE mounting the horns:
// the SG90 has mechanical end stops, and mounting the arm at an arbitrary
// position risks jamming the servo against a stop when it later moves.
// Hardware PWM via LEDC direct (no ESP32Servo library - see Robotica_02_PWM_Solucion.md
// for why: the library uses MCPWM on the S3, which has its own bugs with multiple servos).

const int PIN_ARM_L = 4;
const int PIN_ARM_R = 5;

const int      SERVO_FREQ_HZ  = 50;
const int      SERVO_RES_BITS = 14;      // highest resolution the probe marked OK on this board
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

  bool okL = servoAttach(PIN_ARM_L);
  bool okR = servoAttach(PIN_ARM_R);

  if (!okL || !okR) {
    Serial.println("ERROR: a pin/resolution combination was refused.");
    Serial.println("Check PIN_ARM_L/PIN_ARM_R and SERVO_RES_BITS.");
    return;
  }

  servoWrite(PIN_ARM_L, CENTER_DEG);
  servoWrite(PIN_ARM_R, CENTER_DEG);

  Serial.println("Both arms centered at 90 deg. Safe to mount the horns now.");
}

void loop() {
  // Nothing here on purpose: the servos must stay still while horns get mounted.
}
