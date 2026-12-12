// Triangulito over BLE: the same dance, reached without a network.
//
// Why this replaces the WiFi panel. Everything wrong with the panel came from one decision:
// the phone was the ear, and for the ear to reach the robot a network had to sit in between.
// From that single cause came all of it - having to join the robot's own access point and
// lose internet, Android jumping back to the network that has internet and killing the
// connection, chasing an IP address that changes, and the browser tab being frozen the
// moment it stopped being the thing on screen. None of those were bugs to fix; they were
// the price of the architecture.
//
// Bluetooth Low Energy removes the network entirely. The phone keeps its own internet and
// talks to the robot in parallel. There is no IP to find and nothing to reconnect to.
//
// The protocol is the Nordic UART Service, the de facto standard for sending plain text over
// BLE, rather than something invented here. That choice buys a real thing: off-the-shelf
// apps (nRF Connect, Serial Bluetooth Terminal) speak it, so this firmware can be tested
// from the phone by typing "play" by hand, before any app of ours exists.
//
// Three modes, unchanged:
//   manual - sliders drive the servos directly, for fitting horns and finding limits
//   dance  - free-runs at a tempo you pick
//   listen - tempo and phase come from the phone's microphone
//
// The on-board INMP441 is deliberately not used. Measured on this robot: dancing in a silent
// room reads 188284, and music reads about the same. The microphone rides on the machine
// that makes the noise, so its level carries no information while it moves - the literature
// calls this ego noise.

#include <BLEDevice.h>
#include <BLEServer.h>
#include <BLEUtils.h>
#include <BLE2902.h>
#include <Preferences.h>

// ---------- bluetooth ----------
// Nordic UART Service. RX is what the phone writes to; TX is what the robot notifies on.
#define NUS_SERVICE "6E400001-B5A3-F393-E0A9-E50E24DCCA9E"
#define NUS_RX      "6E400002-B5A3-F393-E0A9-E50E24DCCA9E"
#define NUS_TX      "6E400003-B5A3-F393-E0A9-E50E24DCCA9E"

const char *BLE_NAME = "Triangulito";

// ---------- servos ----------
// Confirmed on the board, after a whole session lost to having them crossed in code: the
// symptom was not "it does not move" but the right arm taking a hard jump to 90 on every
// boot, which looks exactly like a seized servo.
const int PIN_ARM_L = 5;
const int PIN_ARM_R = 4;
const int PIN_LEGS  = 6;

const int      SERVO_FREQ_HZ  = 50;
const int      SERVO_RES_BITS = 14;      // 14 is the highest the S3 accepts at 50Hz
const uint32_t MAX_DUTY       = (1UL << SERVO_RES_BITS) - 1;
const uint32_t PERIOD_US      = 20000;
const int      PULSE_MIN_US   = 500;
const int      PULSE_MAX_US   = 2400;

const int   SERVO_COUNT  = 3;
const char *SERVO_NAME[] = { "brazo izq", "brazo der", "piernas" };

// Where each servo sits while the robot is being assembled, before anything is calibrated.
// The right arm's horn is fitted with the hand vertical at 0, so it must not be snapped to
// 90 on boot - it gets walked there instead.
const float MOUNT_ANGLE[] = { 90.0f, 0.0f, 90.0f };

// ---------- dance ----------
// Each servo swings between its own start and end. Phase offsets keep the arms opposed and
// the legs a quarter cycle behind, which is what makes it read as a dance and not a twitch.
const float PHASE_OFFSET[] = { 0.0f, PI, PI / 2.0f };

const float BEATS_PER_CYCLE = 2.0f;      // one full swing every two beats
const float BPM_MIN         = 50.0f;
const float BPM_MAX         = 200.0f;
const float BPM_DEFAULT     = 110.0f;
const float PERIOD_MIN_MS   = 650.0f;    // below about 600 the SG90 stops tracking
const float PERIOD_MAX_MS   = 2400.0f;
const float PERIOD_SMOOTH   = 0.15f;   // tempo changes glide instead of lurching
const float PHASE_PULL      = 0.20f;     // how hard a beat drags the dance into line

// ---------- staying inside what the supply can pay for ----------
// A servo's current draw goes with how fast it is asked to move, and the supply here is a
// phone charger: 3 A against roughly 4.5 A if all three accelerate at once. When the rail
// sags the ESP32 browns out and the Bluetooth link drops, which from the app looks exactly
// like "it danced for a while and then stopped".
//
// So the angle actually written to a servo chases its target at a bounded rate instead of
// jumping to it. The shape of the dance does not change; it only stops being able to demand
// an acceleration nobody can pay for. 4 degrees per 20 ms tick is 200 deg/s, above anything
// the choreography asks for at normal tempos and far below a snap.
const float MAX_STEP_DEG = 4.0f;

// Leaving standstill is the worst instant of all: three servos starting at once from rest,
// which is also when a servo draws closest to its stall current. The swing is walked up to
// full size over this long instead, around its own centre, so the first few are small.
const unsigned long SOFT_START_MS = 1500;

// A beat is a CORRECTION to the phase, not a heartbeat. In listen mode the dance free-runs at
// the current tempo and each beat nudges it into line, so beats going sparse - quiet passage,
// music with no kick in it - must not stop the dance. The real stop signal is the phone's
// explicit "stop", because the phone is the one that can hear. This timeout is only the
// fallback for a phone that went away without saying so, and at 2500 it was firing during
// ordinary music and stopping the robot while the phone still thought it was dancing.
const unsigned long BEAT_TIMEOUT_MS = 6000;
const unsigned long RAMP_MS         = 2000;
const unsigned long SERVO_TICK_MS   = 20;
const unsigned long PUSH_MS         = 250;    // how often the app is refreshed

enum Mode : uint8_t { MODE_MANUAL = 0, MODE_DANCE = 1, MODE_LISTEN = 2 };

// ---------- state ----------
Preferences prefs;

BLECharacteristic *txChar   = nullptr;
bool               linked   = false;     // a phone is connected
bool               subscribed = false;   // ...and listening for notifications

float startAngle[SERVO_COUNT] = {  60.0f,  60.0f,  58.0f };
float endAngle[SERVO_COUNT]   = { 120.0f, 120.0f, 122.0f };
float manualAngle[SERVO_COUNT];
float liveAngle[SERVO_COUNT];

Mode  mode       = MODE_MANUAL;
bool  playing    = false;
float bpm        = BPM_DEFAULT;
float periodMs   = 60000.0f / BPM_DEFAULT * BEATS_PER_CYCLE;
float dancePhase = 0.0f;

unsigned long playSinceMs = 0;   // when the current run of the dance started
unsigned long lastBeatMs  = 0;
unsigned long lastServoMs = 0;
unsigned long lastPushMs  = 0;

// ---------------------------------------------------------------- command log
// The user cannot be synchronised with a live serial capture and said so plainly; worse, the
// robot normally runs off its own charger with no cable to this machine at all. So the last
// commands are kept in RAM with their arrival time, and any character over USB dumps them.
// The test happens on their clock; the reading happens afterwards.
const int CMDLOG_SLOTS = 48;
char          cmdLog[CMDLOG_SLOTS][40];
unsigned long cmdLogMs[CMDLOG_SLOTS];
int           cmdLogN = 0;

void logCmd(const char *cmd) {
  int s = cmdLogN % CMDLOG_SLOTS;
  strncpy(cmdLog[s], cmd, sizeof(cmdLog[0]) - 1);
  cmdLog[s][sizeof(cmdLog[0]) - 1] = 0;
  cmdLogMs[s] = millis();
  cmdLogN++;
}

void dumpCmdLog() {
  int shown = cmdLogN < CMDLOG_SLOTS ? cmdLogN : CMDLOG_SLOTS;
  Serial.printf("\n--- %d commands received (clock %lu ms) ---\n", cmdLogN, millis());
  for (int k = cmdLogN - shown; k < cmdLogN; k++) {
    int s = k % CMDLOG_SLOTS;
    Serial.printf("%8lu  %s\n", cmdLogMs[s], cmdLog[s]);
  }
  Serial.printf("--- link=%d mode=%d playing=%d bpm=%.0f angles %.0f %.0f %.0f ---\n",
                (int)linked, (int)mode, (int)playing, bpm,
                liveAngle[0], liveAngle[1], liveAngle[2]);
}

// ---------------------------------------------------------------- servos

void servoWrite(int pin, float angle) {
  if (angle < 0)   angle = 0;
  if (angle > 180) angle = 180;
  uint32_t us   = PULSE_MIN_US + (uint32_t)(angle / 180.0f * (PULSE_MAX_US - PULSE_MIN_US));
  uint32_t duty = (uint32_t)(((uint64_t)us * MAX_DUTY) / PERIOD_US);
  ledcWrite(pin, duty);
}

int servoPin(int i) {
  return (i == 0) ? PIN_ARM_L : (i == 1) ? PIN_ARM_R : PIN_LEGS;
}

// Walk every servo from where it was physically mounted to the middle of its range instead
// of snapping. A hard jump on boot is how the right arm used to get its jolt every restart.
void rampToRest() {
  const int steps = RAMP_MS / SERVO_TICK_MS;
  for (int s = 0; s < steps; s++) {
    float t = (float)s / steps;
    for (int i = 0; i < SERVO_COUNT; i++) {
      float rest = (startAngle[i] + endAngle[i]) * 0.5f;
      servoWrite(servoPin(i), MOUNT_ANGLE[i] + (rest - MOUNT_ANGLE[i]) * t);
    }
    delay(SERVO_TICK_MS);
  }
  for (int i = 0; i < SERVO_COUNT; i++) {
    manualAngle[i] = (startAngle[i] + endAngle[i]) * 0.5f;
    liveAngle[i]   = manualAngle[i];
  }
}

// ---------------------------------------------------------------- settings

// Stop meaning stop.
//
// "playing = false" used to be enough to describe stopping, and it was not: with the dance
// off, every servo is written manualAngle, which is wherever a slider last left it and has
// nothing to do with where the dance happens to be at that instant. So the three servos all
// JUMPED from the dance to the rest angle inside one 20 ms tick - the largest current spike
// the robot can produce, larger than dancing, because a servo asked for a step it cannot
// take draws close to its stall current. The rail sagged, the ESP32 browned out and the
// Bluetooth link dropped. From the app it read as "it dances for a while and then
// disconnects", and in listen mode it fired on every dip in the music, because a dip sends a
// stop.
//
// Worse in one particular case: if a slider had ever been dragged to the end of its travel,
// the rest angle was a mechanical limit, and the servo sat against it drawing stall current
// continuously for as long as it was stopped.
//
// Holding the angle it already has costs nothing and is what every one of these places
// already claimed to do - onDisconnect even says "holding still" in its own comment.
void holdStill() {
  for (int i = 0; i < SERVO_COUNT; i++) manualAngle[i] = liveAngle[i];
}

void loadSettings() {
  for (int i = 0; i < SERVO_COUNT; i++) {
    char k[8];
    snprintf(k, sizeof(k), "s%d", i); startAngle[i] = prefs.getFloat(k, startAngle[i]);
    snprintf(k, sizeof(k), "e%d", i); endAngle[i]   = prefs.getFloat(k, endAngle[i]);
  }
  bpm = prefs.getFloat("bpm", BPM_DEFAULT);
}

void saveSettings() {
  for (int i = 0; i < SERVO_COUNT; i++) {
    char k[8];
    snprintf(k, sizeof(k), "s%d", i); prefs.putFloat(k, startAngle[i]);
    snprintf(k, sizeof(k), "e%d", i); prefs.putFloat(k, endAngle[i]);
  }
  prefs.putFloat("bpm", bpm);
  Serial.println("settings saved");
}

// ---------------------------------------------------------------- beats

void applyBpm(float v) {
  if (v < BPM_MIN) v = BPM_MIN;
  if (v > BPM_MAX) v = BPM_MAX;
  bpm = v;
}

// A beat arrived from the phone. Two things happen: the tempo estimate is nudged, and the
// dance is pulled into line with it. The pull is partial on purpose - snapping the phase
// would make the servos jump every time a packet arrived late.
void onPhoneBeat() {
  unsigned long now = millis();
  lastBeatMs = now;

  // The tempo is NOT worked out here any more. This used to nudge its own estimate 30% of the
  // way towards 60000/gap on every beat, which cannot be stable: one beat the phone missed
  // doubles the gap and halves the tempo, one counted twice does the reverse, and it wanders
  // for the rest of the song. The phone has the history to take a median and to fold the
  // octave errors, so it decides the tempo and sends "bpm". A beat, here, only corrects the
  // phase - which is all a beat ever was.

  // With one swing every two beats, a beat belongs at a multiple of PI.
  float anchor = roundf(dancePhase / PI) * PI;
  dancePhase += PHASE_PULL * (anchor - dancePhase);
}

// ---------------------------------------------------------------- link

void pushState() {
  // This used to also require `subscribed`, which deadlocked: the flag was only set once a
  // notification had succeeded, and no notification was ever attempted while it was false.
  // The app therefore never received any state at all - which is why its Play button never
  // learned the robot was dancing and never turned into Stop. Notifying with nobody
  // subscribed is harmless; the stack simply drops it.
  if (!txChar || !linked) return;
  char buf[160];
  snprintf(buf, sizeof(buf),
           "state %d %d %.1f %.1f %.1f %.1f %.0f %.0f %.0f %.0f %.0f %.0f %d\n",
           (int)mode, playing ? 1 : 0, bpm,
           liveAngle[0], liveAngle[1], liveAngle[2],
           startAngle[0], endAngle[0],
           startAngle[1], endAngle[1],
           startAngle[2], endAngle[2],
           (mode == MODE_LISTEN && (millis() - lastBeatMs) < BEAT_TIMEOUT_MS) ? 1 : 0);
  txChar->setValue((uint8_t *)buf, strlen(buf));
  txChar->notify();
}

void handleCommand(const char *cmd) {
  int   i;
  float a, b;

  // Telemetry arrives twice a second and would flush everything else out of the log.
  if (strncmp(cmd, "mic ", 4) != 0) logCmd(cmd);

  if (sscanf(cmd, "servo %d %f", &i, &a) == 2) {
    if (i >= 0 && i < SERVO_COUNT) { manualAngle[i] = a; mode = MODE_MANUAL; playing = false; }
  } else if (sscanf(cmd, "range %d %f %f", &i, &a, &b) == 3) {
    if (i >= 0 && i < SERVO_COUNT) { startAngle[i] = a; endAngle[i] = b; }
  } else if (sscanf(cmd, "bpm %f", &a) == 1) {
    applyBpm(a);
  } else if (strcmp(cmd, "play") == 0) {
    if (!playing) playSinceMs = millis();
    mode = MODE_DANCE; playing = true;
  } else if (strcmp(cmd, "stop") == 0) {
    holdStill();
    playing = false; mode = MODE_MANUAL;
  } else if (strcmp(cmd, "listen") == 0) {
    if (!playing) playSinceMs = millis();
    mode = MODE_LISTEN; playing = true;
    // Start the clock rather than zeroing it: the timeout below is skipped while it reads
    // zero, which once left nothing at all able to stop the dance if the phone went quiet.
    lastBeatMs = millis();
  } else if (strncmp(cmd, "mic ", 4) == 0) {
    // Telemetry from the phone's microphone, echoed to USB. Without it the phone side is a
    // black box seen only through someone describing it, and every fix is a guess.
    Serial.printf("[phone] %s\n", cmd + 4);
    return;                       // pure reporting, no state to push back
  } else if (strcmp(cmd, "beat") == 0) {
    if (mode == MODE_LISTEN) onPhoneBeat();
  } else if (strcmp(cmd, "save") == 0) {
    saveSettings();
  } else if (strcmp(cmd, "get") == 0) {
    // fall through to the push below
  } else {
    Serial.printf("unknown command: %s\n", cmd);
  }
  pushState();
}

class ServerCB : public BLEServerCallbacks {
  void onConnect(BLEServer *s) override {
    linked = true;
    Serial.println("phone connected");
  }
  void onDisconnect(BLEServer *s) override {
    linked = false;
    subscribed = false;
    // A disconnect must not leave the robot dancing forever with nobody listening.
    holdStill();
    playing = false;
    mode = MODE_MANUAL;
    Serial.println("phone gone - holding still, advertising again");
    BLEDevice::startAdvertising();
  }
};

class RxCB : public BLECharacteristicCallbacks {
  void onWrite(BLECharacteristic *c) override {
    String v = c->getValue();
    // One write can carry several newline-separated commands, and a generic terminal app
    // will append a line ending of its own. Split and trim rather than assume.
    int start = 0;
    while (start < (int)v.length()) {
      int nl = v.indexOf('\n', start);
      if (nl < 0) nl = v.length();
      String line = v.substring(start, nl);
      line.trim();
      if (line.length() > 0 && line.length() < 95) handleCommand(line.c_str());
      start = nl + 1;
    }
  }
};

// Kept only to report over USB whether notifications are actually landing. It must never
// gate pushState again - see the comment there.
class TxCB : public BLECharacteristicCallbacks {
  void onStatus(BLECharacteristic *c, Status s, uint32_t code) override {
    bool ok = (s == SUCCESS_NOTIFY);
    if (ok != subscribed) {
      subscribed = ok;
      Serial.printf("notifications %s\n", ok ? "flowing" : "not being delivered");
    }
  }
};

// ---------------------------------------------------------------- setup

void setup() {
  Serial.begin(115200);
#if ARDUINO_USB_CDC_ON_BOOT
  // Only exists on the USB CDC Serial, not on a UART. Without it the sketch stalls on the
  // first print when nothing is reading the USB. This board now has both paths available -
  // the native USB connector and a CH343 bridge on the other one - so the sketch has to
  // compile either way.
  Serial.setTxTimeoutMs(0);
#endif
  delay(300);
  Serial.println("\nTriangulito BLE");

  prefs.begin("triangulito", false);
  loadSettings();

  for (int i = 0; i < SERVO_COUNT; i++) {
    if (!ledcAttach(servoPin(i), SERVO_FREQ_HZ, SERVO_RES_BITS)) {
      Serial.printf("ERROR: LEDC refused pin %d\n", servoPin(i));
    }
    servoWrite(servoPin(i), MOUNT_ANGLE[i]);
  }
  delay(400);
  rampToRest();

  BLEDevice::init(BLE_NAME);
  // The state line is about 90 characters and the default MTU only carries 20. Asking for a
  // bigger one here lets the phone negotiate up; if it refuses, commands still work and only
  // the state notification would be clipped.
  BLEDevice::setMTU(185);

  BLEServer *server = BLEDevice::createServer();
  server->setCallbacks(new ServerCB());

  BLEService *svc = server->createService(NUS_SERVICE);

  BLECharacteristic *rxChar = svc->createCharacteristic(
      NUS_RX, BLECharacteristic::PROPERTY_WRITE | BLECharacteristic::PROPERTY_WRITE_NR);
  rxChar->setCallbacks(new RxCB());

  txChar = svc->createCharacteristic(
      NUS_TX, BLECharacteristic::PROPERTY_READ | BLECharacteristic::PROPERTY_NOTIFY);
  txChar->addDescriptor(new BLE2902());
  txChar->setCallbacks(new TxCB());

  svc->start();

  BLEAdvertising *adv = BLEDevice::getAdvertising();
  adv->addServiceUUID(NUS_SERVICE);
  adv->setScanResponse(true);
  BLEDevice::startAdvertising();

  Serial.printf("advertising as '%s' - pair from the app, no network involved\n", BLE_NAME);
  Serial.println("ready");
}

// ---------------------------------------------------------------- loop

void loop() {
  unsigned long now = millis();

  // Any character over USB dumps the command log. It is read without resetting the board:
  // open the port with DTR and RTS false and do not toggle RTS, or the history is lost.
  if (Serial.available()) {
    while (Serial.available()) Serial.read();
    dumpCmdLog();
  }

  // In listen mode the phone decides when there is music. If the beats stop arriving, so
  // does the dance - decided by the device that can actually hear.
  if (mode == MODE_LISTEN && playing && lastBeatMs > 0 &&
      (now - lastBeatMs) > BEAT_TIMEOUT_MS) {
    holdStill();
    playing = false;
    Serial.println("beats stopped - holding still");
    pushState();
  }

  unsigned long dt = now - lastServoMs;
  if (dt >= SERVO_TICK_MS) {
    lastServoMs = now;

    float target = 60000.0f / bpm * BEATS_PER_CYCLE;
    if (target < PERIOD_MIN_MS) target = PERIOD_MIN_MS;
    if (target > PERIOD_MAX_MS) target = PERIOD_MAX_MS;
    periodMs += (target - periodMs) * PERIOD_SMOOTH;

    bool moving = playing && (mode == MODE_DANCE || mode == MODE_LISTEN);

    // How much of the full swing is allowed right now.
    float soft = 1.0f;
    if (moving && playSinceMs > 0) {
      unsigned long since = now - playSinceMs;
      if (since < SOFT_START_MS) soft = (float)since / (float)SOFT_START_MS;
    }

    if (moving) {
      // Accumulated phase, not phase derived from absolute time: changing the tempo must
      // never make the angle jump.
      dancePhase += TWO_PI * ((float)dt / periodMs);
      while (dancePhase > TWO_PI) dancePhase -= TWO_PI;
    }

    for (int i = 0; i < SERVO_COUNT; i++) {
      float want;
      if (moving) {
        float u = 0.5f + 0.5f * sinf(dancePhase + PHASE_OFFSET[i]);
        want = startAngle[i] + (endAngle[i] - startAngle[i]) * u;
        // Grow the swing around its own centre, so a soft start never shifts where the
        // limb sits - only how far it travels.
        float mid = (startAngle[i] + endAngle[i]) * 0.5f;
        want = mid + (want - mid) * soft;
      } else {
        want = manualAngle[i];
      }

      // Bounded slew. This is the whole point: a target the servo cannot reach in one tick
      // is approached over several instead of being demanded at once.
      float step = want - liveAngle[i];
      if (step > MAX_STEP_DEG)       want = liveAngle[i] + MAX_STEP_DEG;
      else if (step < -MAX_STEP_DEG) want = liveAngle[i] - MAX_STEP_DEG;

      liveAngle[i] = want;
      servoWrite(servoPin(i), want);
    }
  }

  if (now - lastPushMs >= PUSH_MS) {
    lastPushMs = now;
    pushState();
  }
}
