// Full choreography: two arms + legs moving at once, each with its own phase.
// Non-blocking (millis()-paced), hardware PWM via LEDC direct - see Robotica_02_PWM_Solucion.md.
//
// Each servo now carries its own MOUNT and CENTER angle, because the horns did not
// all end up installed at the same reference. On boot every servo ramps slowly from
// where its horn physically sits to its working centre, instead of snapping there.

const int PIN_ARM_L = 5;   // physically the LEFT arm
const int PIN_ARM_R = 4;   // physically the RIGHT arm (horn fitted vertical at 0)
const int PIN_LEGS  = 6;

const int      SERVO_FREQ_HZ  = 50;
const int      SERVO_RES_BITS = 14;      // highest resolution the probe marked OK on this board
const uint32_t MAX_DUTY       = (1UL << SERVO_RES_BITS) - 1;
const uint32_t PERIOD_US      = 20000;   // 20ms at 50Hz

const int PULSE_MIN_US = 500;            // 0 degrees
const int PULSE_MAX_US = 2400;           // 180 degrees

// ---------- Where each horn was physically installed ----------
// Angle the servo is commanded to when the limb sits in its as-mounted rest pose.
const float MOUNT_ARM_L = 90.0;   // left arm horn fitted at the centred position
const float MOUNT_ARM_R =  0.0;   // right arm horn fitted with the hand vertical at 0
const float MOUNT_LEGS  = 90.0;   // legs horn fitted at the centred position

// ---------- Working centre each limb oscillates around ----------
const float CENTER_ARM_L = 90.0;
const float CENTER_ARM_R = 90.0;  // 90 deg forward from the vertical mounting position
const float CENTER_LEGS  = 90.0;

// ---------- Motion parameters (tune these) ----------
const float PERIOD_MS = 950.0;    // one full back-and-forth cycle, shared by all three
                                  // (700 was the stress-test speed; below ~600 the SG90 cannot keep up)

const float ARM_AMPLITUDE_DEG = 20.0;   // swing away from centre, both directions
const float PHASE_ARM_R       = PI;     // right arm offset: PI = half cycle behind (opposite)

// Mirrors the right arm around its own centre, for when the horn is installed facing
// the other way. Careful: this and PHASE_ARM_R produce the same visual effect and
// cancel each other out if both are applied. Trust the bench, not this value.
const bool INVERT_ARM_R = false;

const float LEGS_AMPLITUDE_DEG = 32.0;  // opened up from 24 - with the 16-tooth module-2 pinion
                                        // that is about 17.9mm of vertical body travel
const float PHASE_LEGS         = PI / 2.0; // offset so the legs don't move in lockstep

const unsigned long STEP_MS      = 20;     // matches the 50Hz servo refresh rate
const unsigned long RAMP_MS      = 2000;   // slow move from MOUNT to CENTER on boot
const unsigned long HEARTBEAT_MS = 30000;  // proof-of-life, tells a silent port apart
                                           // from a brownout reset

unsigned long lastStep = 0;
unsigned long lastHeartbeat = 0;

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

// Target angle for a given timestamp, centre, amplitude and phase offset.
float servoAngle(unsigned long now, float center, float amplitude, float phase) {
  float cycles = (float)now / PERIOD_MS;
  return center + amplitude * sin(TWO_PI * cycles + phase);
}

// Walks all three servos from their mounted pose to their working centre together,
// so nothing jerks through 90 degrees under load at power-on.
void rampToCenters() {
  const int steps = RAMP_MS / STEP_MS;
  for (int i = 0; i <= steps; i++) {
    float t = (float)i / steps;
    servoWrite(PIN_ARM_L, MOUNT_ARM_L + (CENTER_ARM_L - MOUNT_ARM_L) * t);
    servoWrite(PIN_ARM_R, MOUNT_ARM_R + (CENTER_ARM_R - MOUNT_ARM_R) * t);
    servoWrite(PIN_LEGS,  MOUNT_LEGS  + (CENTER_LEGS  - MOUNT_LEGS)  * t);
    delay(STEP_MS);
  }
}

void setup() {
  Serial.begin(115200);
  delay(500);

  bool okArmL = servoAttach(PIN_ARM_L);
  bool okArmR = servoAttach(PIN_ARM_R);
  bool okLegs = servoAttach(PIN_LEGS);

  if (!okArmL || !okArmR || !okLegs) {
    Serial.println("ERROR: a pin/resolution combination was refused.");
    return;
  }

  Serial.println("Ramping from mounted pose to centres...");
  rampToCenters();
  delay(300);

  Serial.println("Dance running: arms + legs.");
}

void loop() {
  unsigned long now = millis();

  if (now - lastStep < STEP_MS) return;
  lastStep = now;

  float angleArmL = servoAngle(now, CENTER_ARM_L, ARM_AMPLITUDE_DEG, 0.0);
  float angleArmR = servoAngle(now, CENTER_ARM_R, ARM_AMPLITUDE_DEG, PHASE_ARM_R);
  float angleLegs = servoAngle(now, CENTER_LEGS,  LEGS_AMPLITUDE_DEG, PHASE_LEGS);

  // Mirror around the right arm's own centre, so INVERT stays independent of CENTER.
  if (INVERT_ARM_R) {
    angleArmR = 2.0 * CENTER_ARM_R - angleArmR;
  }

  servoWrite(PIN_ARM_L, angleArmL);
  servoWrite(PIN_ARM_R, angleArmR);
  servoWrite(PIN_LEGS,  angleLegs);

  if (now - lastHeartbeat >= HEARTBEAT_MS) {
    lastHeartbeat = now;
    Serial.print("Still dancing, uptime: ");
    Serial.print(now / 1000);
    Serial.println(" s");
  }
}
