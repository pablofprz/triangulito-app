// Servo control via LEDC hardware PWM - non-blocking.
// NOT YET VERIFIED ON THE BOARD. Run probe_ledc first and set
// SERVO_RES_BITS to the highest resolution it reports as OK.
//
// Motion is computed as a function of time rather than swept with delays,
// so adding the second arm and the legs is just a matter of extra phase
// offsets - see the commented block at the bottom.

const int SERVO_PIN = 4;

const int      SERVO_FREQ_HZ  = 50;
const int      SERVO_RES_BITS = 14;      // set from probe_ledc output
const uint32_t MAX_DUTY       = (1UL << SERVO_RES_BITS) - 1;
const uint32_t PERIOD_US      = 20000;   // 20ms at 50Hz

const int PULSE_MIN_US = 500;            // pulse width for 0 degrees
const int PULSE_MAX_US = 2400;           // pulse width for 180 degrees

// ---------- Motion parameters ----------
const float CENTER_DEG    = 90.0;        // rest position
const float AMPLITUDE_DEG = 35.0;        // swing this far to each side
const float CYCLE_MS      = 1200.0;      // duration of one full back-and-forth

const unsigned long STEP_MS = 20;        // matches the 50Hz refresh rate
unsigned long lastStep = 0;

// Configure a pin as a servo output. Returns false if the board refuses
// this frequency/resolution combination.
bool servoAttach(int pin) {
#if ESP_ARDUINO_VERSION_MAJOR >= 3
  return ledcAttach(pin, SERVO_FREQ_HZ, SERVO_RES_BITS);
#else
  ledcSetup(0, SERVO_FREQ_HZ, SERVO_RES_BITS);
  ledcAttachPin(pin, 0);
  return true;
#endif
}

// Send an angle (0-180) to a servo pin.
void servoWrite(int pin, float angle) {
  if (angle < 0.0)   angle = 0.0;
  if (angle > 180.0) angle = 180.0;

  uint32_t us   = PULSE_MIN_US + (uint32_t)(angle / 180.0 * (PULSE_MAX_US - PULSE_MIN_US));
  uint32_t duty = (uint32_t)(((uint64_t)us * MAX_DUTY) / PERIOD_US);

#if ESP_ARDUINO_VERSION_MAJOR >= 3
  ledcWrite(pin, duty);
#else
  ledcWrite(0, duty);
#endif
}

// Angle for a given moment in time, with an optional phase offset in radians.
float angleAt(unsigned long now, float phase) {
  float cycles = (float)now / CYCLE_MS;
  return CENTER_DEG + AMPLITUDE_DEG * sin(TWO_PI * cycles + phase);
}

void setup() {
  Serial.begin(115200);
  delay(500);

  if (!servoAttach(SERVO_PIN)) {
    Serial.println("ERROR: pin/resolution combination refused.");
    Serial.println("Run probe_ledc and pick a resolution marked OK.");
    return;
  }

  servoWrite(SERVO_PIN, CENTER_DEG);
  delay(1000);                 // let the servo physically reach center

  Serial.println("Servo running on hardware PWM.");
}

void loop() {
  unsigned long now = millis();

  // Non-blocking pacing: return immediately until the next update is due.
  if (now - lastStep < STEP_MS) return;
  lastStep = now;

  servoWrite(SERVO_PIN, angleAt(now, 0.0));
}

// ---------------------------------------------------------------------------
// To scale up to the full robot, attach each servo in setup() and give each
// one its own phase offset in loop():
//
//   servoWrite(PIN_ARM_L, angleAt(now, 0.0));
//   servoWrite(PIN_ARM_R, angleAt(now, PI));       // half a cycle behind
//   servoWrite(PIN_LEGS,  angleAt(now, PI / 2));
//
// CAREFUL: phase offset (time) and mirrored mounting (space) produce the same
// visual effect and cancel each other out if applied together. Test on the
// bench before deciding which one you need.
// ---------------------------------------------------------------------------
