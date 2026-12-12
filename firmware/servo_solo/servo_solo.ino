// Isolation test. Drives ONE servo at a time, then all three together, in a loop.
// Between phases the idle servos are fully detached (no PWM at all), so they draw
// nothing and cannot load the rail. That separates three different failures:
//
//   works alone but not together  -> power: the shared 5V rail sags under load
//   never works, alone or not     -> that channel: wire, pin or servo
//   works alone AND together      -> mechanical binding in the printed harness
//
// Sweep range matches the real choreography, so this exercises the motion that fails.

const int PIN_ARM_L = 5;   // physically the LEFT arm
const int PIN_ARM_R = 4;   // physically the RIGHT arm
const int PIN_LEGS  = 6;

const int      SERVO_FREQ_HZ  = 50;
const int      SERVO_RES_BITS = 14;
const uint32_t MAX_DUTY       = (1UL << SERVO_RES_BITS) - 1;
const uint32_t PERIOD_US      = 20000;

const int PULSE_MIN_US = 500;
const int PULSE_MAX_US = 2400;

const float CENTER_DEG    = 90.0;
const float ARM_AMP_DEG   = 20.0;   // same as the dance
const float LEGS_AMP_DEG  = 24.0;   // same as the dance
const float SWEEP_MS      = 1500.0; // slow enough to watch clearly

const unsigned long PHASE_MS = 6000;
const unsigned long STEP_MS  = 20;

unsigned long lastStep  = 0;
int  phase      = -1;
unsigned long phaseStart = 0;

void servoWrite(int pin, float angle) {
  if (angle < 0)   angle = 0;
  if (angle > 180) angle = 180;
  uint32_t us   = PULSE_MIN_US + (uint32_t)(angle / 180.0 * (PULSE_MAX_US - PULSE_MIN_US));
  uint32_t duty = (uint32_t)(((uint64_t)us * MAX_DUTY) / PERIOD_US);
  ledcWrite(pin, duty);
}

float sweep(unsigned long now, float amp) {
  return CENTER_DEG + amp * sin(TWO_PI * (float)now / SWEEP_MS);
}

void detachAll() {
  ledcDetach(PIN_ARM_L);
  ledcDetach(PIN_ARM_R);
  ledcDetach(PIN_LEGS);
}

void enterPhase(int p) {
  detachAll();
  phase = p;
  phaseStart = millis();

  switch (p) {
    case 0:
      ledcAttach(PIN_ARM_L, SERVO_FREQ_HZ, SERVO_RES_BITS);
      Serial.println(">>> FASE 1/4: SOLO BRAZO IZQUIERDO (GPIO 5)");
      break;
    case 1:
      ledcAttach(PIN_ARM_R, SERVO_FREQ_HZ, SERVO_RES_BITS);
      Serial.println(">>> FASE 2/4: SOLO BRAZO DERECHO (GPIO 4)");
      break;
    case 2:
      ledcAttach(PIN_LEGS, SERVO_FREQ_HZ, SERVO_RES_BITS);
      Serial.println(">>> FASE 3/4: SOLO PIERNAS (GPIO 6)");
      break;
    case 3:
      ledcAttach(PIN_ARM_L, SERVO_FREQ_HZ, SERVO_RES_BITS);
      ledcAttach(PIN_ARM_R, SERVO_FREQ_HZ, SERVO_RES_BITS);
      ledcAttach(PIN_LEGS,  SERVO_FREQ_HZ, SERVO_RES_BITS);
      Serial.println(">>> FASE 4/4: LOS TRES JUNTOS");
      break;
  }
}

void setup() {
  Serial.begin(115200);
  delay(500);
  Serial.println();
  Serial.println("Prueba de aislamiento - 6 segundos por fase, en bucle.");
  enterPhase(0);
}

void loop() {
  unsigned long now = millis();

  if (now - phaseStart >= PHASE_MS) {
    enterPhase((phase + 1) % 4);
    return;
  }

  if (now - lastStep < STEP_MS) return;
  lastStep = now;

  float arm  = sweep(now, ARM_AMP_DEG);
  float legs = sweep(now, LEGS_AMP_DEG);

  switch (phase) {
    case 0: servoWrite(PIN_ARM_L, arm); break;
    case 1: servoWrite(PIN_ARM_R, arm); break;
    case 2: servoWrite(PIN_LEGS, legs); break;
    case 3:
      servoWrite(PIN_ARM_L, arm);
      servoWrite(PIN_ARM_R, arm);
      servoWrite(PIN_LEGS,  legs);
      break;
  }
}
