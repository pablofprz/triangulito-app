// Beat-reactive choreography. Listens on the INMP441, estimates the tempo of whatever
// music is playing, and drives the three servos at that tempo. Goes still in silence.
//
// Signal chain:
//   I2S block -> DC removal -> ~150Hz low-pass (kick drum band) -> energy
//   energy vs. its own recent average -> beat onsets
//   median of the inter-beat intervals -> BPM -> dance period
//
// Pins: arms on 5 (left) and 4 (right), legs on 6. Mic SCK 15 / WS 16 / SD 17.

#include <ESP_I2S.h>

// ---------- servos ----------
const int PIN_ARM_L = 5;
const int PIN_ARM_R = 4;
const int PIN_LEGS  = 6;

const int      SERVO_FREQ_HZ  = 50;
const int      SERVO_RES_BITS = 14;
const uint32_t MAX_DUTY       = (1UL << SERVO_RES_BITS) - 1;
const uint32_t PERIOD_US      = 20000;
const int      PULSE_MIN_US   = 500;
const int      PULSE_MAX_US   = 2400;

const float MOUNT_ARM_L  = 90.0;
const float MOUNT_ARM_R  =  0.0;   // right horn fitted with the hand vertical at 0
const float MOUNT_LEGS   = 90.0;

const float CENTER_ARM_L = 90.0;
const float CENTER_ARM_R = 90.0;
const float CENTER_LEGS  = 90.0;

const float ARM_AMPLITUDE_DEG  = 30.0;  // arms swing free, so this can be generous
// legs stay at 32: they drive the rack, and more travel risks bottoming it out
const float LEGS_AMPLITUDE_DEG = 32.0;
const float PHASE_ARM_R        = PI;
const float PHASE_LEGS         = PI / 2.0;

// ---------- microphone ----------
const int PIN_I2S_SCK = 15;
const int PIN_I2S_WS  = 16;
const int PIN_I2S_SD  = 17;

const uint32_t SAMPLE_RATE   = 16000;
const int      BLOCK_SAMPLES = 256;          // 16ms per block, close to the 20ms servo tick

// ---------- beat detection ----------
const float LPF_ALPHA         = 0.059;       // one-pole low-pass, corner around 150Hz at 16kHz
const int   ENERGY_HISTORY    = 64;          // about one second of context
const float BEAT_FACTOR       = 1.35;        // energy must beat its recent average by this much
const unsigned long BEAT_REFRACTORY_MS = 250; // ignore onsets closer than this (240 BPM ceiling)

const int   INTERVAL_SLOTS    = 16;          // inter-beat intervals kept for the median
const float BPM_MIN           = 60.0;
const float BPM_MAX           = 180.0;
const float BEATS_PER_CYCLE   = 2.0;         // one full arm swing every two beats

const float PERIOD_MIN_MS     = 650.0;       // below about 600 the SG90 stops tracking
const float PERIOD_MAX_MS     = 2000.0;
const float PERIOD_DEFAULT_MS = 1000.0;
const float PERIOD_SMOOTH     = 0.06;        // low-pass on tempo changes, avoids lurching

// ---------- silence gate ----------
const unsigned long CALIBRATE_MS    = 2000;  // measure the room noise floor at boot
const unsigned long SETTLE_MS       = 400;   // let the servos stop humming after the ramp
const int           DISCARD_BLOCKS  = 12;    // first I2S blocks are DMA garbage
const int           FLOOR_SLOTS     = 300;   // room for CALIBRATE_MS worth of block levels
const float         FLOOR_PERCENTILE = 0.50; // median: robust to a door slam, matches the smoothed level
const float         SILENCE_MARGIN  = 2.2;   // music must exceed the floor by this factor to start
const float         RMS_SMOOTH      = 0.05;  // ~0.3s average, tames the per-block spikes
const unsigned long FLOOR_WINDOW_MS = 3000;  // floor is revised once per window
const float         FLOOR_RISE      = 0.25;  // and only toward that window's quietest moment
const float         FLOOR_MIN       = 8000.0; // never trust a floor below this
const unsigned long SILENCE_HOLD_MS = 1500;  // quiet for this long -> park
const unsigned long RAMP_MS         = 2000;
const unsigned long SELF_TEST_MS    = 5000;  // visible proof of the choreography at boot
const float SELF_TEST_PERIOD_MS     = 900.0;
const unsigned long REPORT_MS       = 1000;

// ---------- listening windows ----------
// The level only means anything with the mechanism held still, so the stop decision is
// taken in short freezes rather than continuously.
const unsigned long LISTEN_EVERY_MS   = 4000;  // how often to stop and take a clean reading
const unsigned long LISTEN_SETTLE_MS  = 250;   // servos need a moment to actually come to rest
const int           LISTEN_LOG_SLOTS  = 24;    // recent window readings kept for the dump
const unsigned long LISTEN_MEASURE_MS = 300;   // then this much honest audio
const unsigned long LISTEN_LATEST_MS  = 6000;  // freeze anyway if no good moment showed up

// ---------- flight recorder ----------
const int LOG_SLOTS = 1200;                  // one entry per second: 20 minutes of history

I2SClass i2s;

int32_t block[BLOCK_SAMPLES];
float   energyHist[ENERGY_HISTORY];
int     energyIdx = 0;
bool    histReady = false;

float dcEstimate = 0.0f;
float lpState    = 0.0f;

unsigned long beatTimes[INTERVAL_SLOTS];
int  beatCount = 0;
unsigned long lastBeatMs = 0;

float periodMs       = PERIOD_DEFAULT_MS;
float targetPeriodMs = PERIOD_DEFAULT_MS;
float dancePhase     = 0.0f;
float currentBpm     = 0.0f;

float silenceThreshold = 0.0f;
float noiseFloor       = 0.0f;  // tracked live, not just measured once at boot
float windowMin        = 1e30f; // quietest smoothed level seen in the current window
unsigned long windowStart = 0;
float lastRms   = 0.0f;        // most recent block level, raw
float smoothRms = 0.0f;        // low-passed level: what the gates actually compare
bool  listening = false;
unsigned long listenStartMs = 0, lastListenMs = 0;
double listenSum = 0.0; long listenCnt = 0;
float lastQuietLevel = 0.0f;   // level measured with the servos held still
float    listenLog[LISTEN_LOG_SLOTS];
uint32_t listenLogAt[LISTEN_LOG_SLOTS];
uint32_t listenLogIdx = 0;
unsigned long lastLoudMs = 0;
bool  dancing = false;

unsigned long lastServoMs  = 0;
unsigned long lastReportMs = 0;

// ---------------------------------------------------------------- servos

void servoWrite(int pin, float angle) {
  if (angle < 0)   angle = 0;
  if (angle > 180) angle = 180;
  uint32_t us   = PULSE_MIN_US + (uint32_t)(angle / 180.0 * (PULSE_MAX_US - PULSE_MIN_US));
  uint32_t duty = (uint32_t)(((uint64_t)us * MAX_DUTY) / PERIOD_US);
  ledcWrite(pin, duty);
}

void rampToCenters() {
  const int steps = RAMP_MS / 20;
  for (int i = 0; i <= steps; i++) {
    float t = (float)i / steps;
    servoWrite(PIN_ARM_L, MOUNT_ARM_L + (CENTER_ARM_L - MOUNT_ARM_L) * t);
    servoWrite(PIN_ARM_R, MOUNT_ARM_R + (CENTER_ARM_R - MOUNT_ARM_R) * t);
    servoWrite(PIN_LEGS,  MOUNT_LEGS  + (CENTER_LEGS  - MOUNT_LEGS)  * t);
    delay(20);
  }
}

// Cut the PWM for a listening window. Holding the pose is not enough: a loaded servo buzzes
// standing still, and the MG996R carries the whole body through the rack. Measured - a held
// pose read 46914 in silence and 47754 with music, which is no measurement at all. With no
// pulses they fall silent, and the roughly 1:250 gearbox holds position for the third of a
// second this takes. The pin is driven LOW, not left floating, or the servo picks up noise
// and twitches on its own.
void servosQuiet() {
  ledcDetach(PIN_ARM_L); pinMode(PIN_ARM_L, OUTPUT); digitalWrite(PIN_ARM_L, LOW);
  ledcDetach(PIN_ARM_R); pinMode(PIN_ARM_R, OUTPUT); digitalWrite(PIN_ARM_R, LOW);
  ledcDetach(PIN_LEGS);  pinMode(PIN_LEGS,  OUTPUT); digitalWrite(PIN_LEGS,  LOW);
}

void servosLive() {
  ledcAttach(PIN_ARM_L, SERVO_FREQ_HZ, SERVO_RES_BITS);
  ledcAttach(PIN_ARM_R, SERVO_FREQ_HZ, SERVO_RES_BITS);
  ledcAttach(PIN_LEGS,  SERVO_FREQ_HZ, SERVO_RES_BITS);
}

// ---------------------------------------------------------------- audio

// Returns the bass-band energy of the block, and writes the broadband RMS to rmsOut.
float analyseBlock(int n, float *rmsOut) {
  double sum = 0.0;
  for (int i = 0; i < n; i++) sum += (double)(block[i] >> 8);
  float mean = (float)(sum / n);
  dcEstimate += (mean - dcEstimate) * 0.05f;

  double energy = 0.0, sumsq = 0.0;
  for (int i = 0; i < n; i++) {
    float s = (float)(block[i] >> 8) - dcEstimate;
    sumsq += (double)s * s;
    lpState += LPF_ALPHA * (s - lpState);   // keep the kick, drop the hats and the voices
    energy += (double)lpState * lpState;
  }
  *rmsOut = sqrtf((float)(sumsq / n));
  return (float)(energy / n);
}

// Classic energy-versus-local-average onset test.
bool isOnset(float energy) {
  if (!histReady) return false;
  float avg = 0.0f;
  for (int i = 0; i < ENERGY_HISTORY; i++) avg += energyHist[i];
  avg /= ENERGY_HISTORY;
  if (avg <= 0.0f) return false;
  return energy > avg * BEAT_FACTOR;
}

void pushEnergy(float e) {
  energyHist[energyIdx] = e;
  energyIdx = (energyIdx + 1) % ENERGY_HISTORY;
  if (energyIdx == 0) histReady = true;
}

// Median of the recent inter-beat intervals, converted to BPM. Returns 0 if not confident.
float estimateBpm() {
  if (beatCount < 4) return 0.0f;
  float iv[INTERVAL_SLOTS];
  int m = 0;
  int have = (beatCount < INTERVAL_SLOTS) ? beatCount : INTERVAL_SLOTS;
  for (int i = 1; i < have; i++) {
    int a = (beatCount - i - 1) % INTERVAL_SLOTS;
    int b = (beatCount - i)     % INTERVAL_SLOTS;
    if (a < 0) a += INTERVAL_SLOTS;
    if (b < 0) b += INTERVAL_SLOTS;
    long d = (long)beatTimes[b] - (long)beatTimes[a];
    if (d <= 0) continue;
    float bpm = 60000.0f / (float)d;
    if (bpm >= BPM_MIN && bpm <= BPM_MAX) iv[m++] = (float)d;
  }
  if (m < 3) return 0.0f;
  for (int i = 1; i < m; i++) {          // insertion sort, m is tiny
    float k = iv[i]; int j = i - 1;
    while (j >= 0 && iv[j] > k) { iv[j+1] = iv[j]; j--; }
    iv[j+1] = k;
  }
  return 60000.0f / iv[m / 2];
}

// ---------------------------------------------------------------- flight recorder
//
// Calibrating live forces whoever is testing to be watching at the exact second a capture
// runs. Instead the sketch keeps its own history in RAM: play music whenever, for as long
// as you like, then connect later and it reports what happened. Send any character to dump.

struct LogEntry {
  uint32_t t;       // seconds since boot
  uint32_t level;   // smoothed rms
  uint32_t thresh;  // silence threshold at that moment
  uint16_t bpm10;   // bpm x10, 0 when not locked
  uint16_t beats;
  uint8_t  state;   // 0 = quiet, 1 = dancing
};

LogEntry logBuf[LOG_SLOTS];
uint32_t logWritten = 0;          // total entries ever written; wraps into the ring
unsigned long lastLogMs = 0;

void logTick(unsigned long now) {
  LogEntry &e = logBuf[logWritten % LOG_SLOTS];
  e.t      = now / 1000;
  e.level  = (uint32_t)smoothRms;
  // record the gate actually in force, so the transitions in the dump can be read back
  e.thresh = (uint32_t)silenceThreshold;
  e.bpm10  = (uint16_t)(currentBpm * 10.0f);
  e.beats  = (uint16_t)beatCount;
  e.state  = dancing ? 1 : 0;
  logWritten++;
}

void dumpLog() {
  uint32_t have  = (logWritten < LOG_SLOTS) ? logWritten : LOG_SLOTS;
  uint32_t start = (logWritten < LOG_SLOTS) ? 0 : (logWritten % LOG_SLOTS);

  Serial.println();
  Serial.println("================ FLIGHT RECORDER ================");
  if (have == 0) { Serial.println("Nothing recorded yet."); return; }

  uint32_t dancingSecs = 0, transitions = 0, run = 0, longestRun = 0;
  uint32_t levelMin = 0xFFFFFFFF, levelMax = 0;
  float bpmMin = 1e9, bpmMax = 0.0f, bpmSum = 0.0f;
  int bpmCount = 0, lastState = -1;
  uint16_t beatsMax = 0;

  for (uint32_t i = 0; i < have; i++) {
    const LogEntry &e = logBuf[(start + i) % LOG_SLOTS];

    if (e.state) { dancingSecs++; run++; if (run > longestRun) longestRun = run; }
    else run = 0;

    if (lastState >= 0 && e.state != lastState) {
      transitions++;
      Serial.printf("  %5lus  %s   level %7lu  threshold %7lu\n",
                    (unsigned long)e.t,
                    e.state ? "-> dancing" : "-> quiet  ",
                    (unsigned long)e.level, (unsigned long)e.thresh);
    }
    lastState = e.state;

    if (e.level < levelMin) levelMin = e.level;
    if (e.level > levelMax) levelMax = e.level;
    if (e.beats > beatsMax) beatsMax = e.beats;

    if (e.state && e.bpm10 > 0) {
      float b = e.bpm10 / 10.0f;
      if (b < bpmMin) bpmMin = b;
      if (b > bpmMax) bpmMax = b;
      bpmSum += b; bpmCount++;
    }
  }

  Serial.println("-------------------------------------------------");
  Serial.printf("Recorded        %lu s (uptime %lu s)\n",
                (unsigned long)have, (unsigned long)(millis() / 1000));
  Serial.printf("Dancing         %lu s  (%.0f%% of the time)\n",
                (unsigned long)dancingSecs, 100.0 * dancingSecs / have);
  Serial.printf("Longest stretch %lu s uninterrupted\n", (unsigned long)longestRun);
  Serial.printf("Start/stops     %lu\n", (unsigned long)transitions);
  Serial.printf("Level range     %lu .. %lu\n",
                (unsigned long)levelMin, (unsigned long)levelMax);
  Serial.printf("Most beats held %u\n", beatsMax);
  if (bpmCount > 0)
    Serial.printf("BPM             %.0f .. %.0f, average %.0f\n",
                  bpmMin, bpmMax, bpmSum / bpmCount);
  else
    Serial.println("BPM             never locked");
  // The listening windows are where the stop decision is actually made, so their readings
  // are the ones worth seeing: a working gate shows two clearly separated clusters.
  uint32_t lh = (listenLogIdx < (uint32_t)LISTEN_LOG_SLOTS) ? listenLogIdx : LISTEN_LOG_SLOTS;
  if (lh > 0) {
    uint32_t ls = (listenLogIdx < (uint32_t)LISTEN_LOG_SLOTS)
                    ? 0 : (listenLogIdx % LISTEN_LOG_SLOTS);
    Serial.printf("Listening windows (threshold %.0f):\n", silenceThreshold);
    for (uint32_t i = 0; i < lh; i++) {
      uint32_t k = (ls + i) % LISTEN_LOG_SLOTS;
      Serial.printf("  %5lus  %8.0f  %s\n", (unsigned long)listenLogAt[k], listenLog[k],
                    listenLog[k] > silenceThreshold ? "music" : "silence");
    }
  }
  Serial.println("=================================================");
}

// Dance for a few seconds with the microphone out of the picture. Without this there is no
// way to tell "the choreography is too small" apart from "it never detected any music".
void selfTest() {
  Serial.println("SELF TEST: 5s of dancing, microphone ignored. This is full amplitude.");
  Serial.println("Keep the room QUIET for these 10 seconds - it is also a measurement.");

  // Measure how loud the machine is to its own microphone. The mic rides on the robot, so
  // the servos are a signal source sitting centimetres away from it. If moving is loud
  // enough, the robot hears itself, believes the music never stopped, and dances forever.
  unsigned long t0 = millis(), last = t0;
  float phase = 0.0f;
  double movingSum = 0.0, movingBass = 0.0; long movingCnt = 0;

  while (millis() - t0 < SELF_TEST_MS) {
    unsigned long n = millis();
    unsigned long d = n - last;
    if (d >= 20) {
      last = n;
      phase += TWO_PI * ((float)d / SELF_TEST_PERIOD_MS);
      while (phase > TWO_PI) phase -= TWO_PI;
      servoWrite(PIN_ARM_L, CENTER_ARM_L + ARM_AMPLITUDE_DEG  * sin(phase));
      servoWrite(PIN_ARM_R, CENTER_ARM_R + ARM_AMPLITUDE_DEG  * sin(phase + PHASE_ARM_R));
      servoWrite(PIN_LEGS,  CENTER_LEGS  + LEGS_AMPLITUDE_DEG * sin(phase + PHASE_LEGS));
    }
    size_t got = i2s.readBytes((char *)block, sizeof(block));
    int cnt = got / sizeof(int32_t);
    if (cnt > 0) { float r; float e = analyseBlock(cnt, &r); movingSum += r; movingBass += sqrt(e); movingCnt++; }
  }

  servoWrite(PIN_ARM_L, CENTER_ARM_L);
  servoWrite(PIN_ARM_R, CENTER_ARM_R);
  servoWrite(PIN_LEGS,  CENTER_LEGS);
  delay(600);                                   // let them arrive and stop humming
  for (int i = 0; i < 12; i++) i2s.readBytes((char *)block, sizeof(block));

  unsigned long t1 = millis();
  double stillSum = 0.0, stillBass = 0.0; long stillCnt = 0;
  while (millis() - t1 < 3000) {
    size_t got = i2s.readBytes((char *)block, sizeof(block));
    int cnt = got / sizeof(int32_t);
    if (cnt > 0) { float r; float e = analyseBlock(cnt, &r); stillSum += r; stillBass += sqrt(e); stillCnt++; }
  }

  float moving = movingCnt ? (float)(movingSum / movingCnt) : 0.0f;
  float still  = stillCnt  ? (float)(stillSum  / stillCnt)  : 0.0f;
  float mBass = movingCnt ? (float)(movingBass / movingCnt) : 0.0f;
  float sBass = stillCnt  ? (float)(stillBass  / stillCnt)  : 0.0f;
  Serial.printf("NOISE TEST broadband : moving %8.0f  still %8.0f  ratio %.1fx\n",
                moving, still, still > 0 ? moving / still : 0.0f);
  Serial.printf("NOISE TEST bass<150Hz: moving %8.0f  still %8.0f  ratio %.1fx\n",
                mBass, sBass, sBass > 0 ? mBass / sBass : 0.0f);
  Serial.println("SELF TEST done. If that looked small, the amplitudes are the problem.");
}

// ---------------------------------------------------------------- setup

void setup() {
  Serial.begin(115200);
  // Never block waiting for a USB host to drain the buffer: standing alone on a charger,
  // nobody is reading, and a blocking print would stutter the servos once a second.
  Serial.setTxTimeoutMs(0);
  delay(500);
  Serial.println();
  Serial.println("Dance-to-the-beat");

  if (!ledcAttach(PIN_ARM_L, SERVO_FREQ_HZ, SERVO_RES_BITS) ||
      !ledcAttach(PIN_ARM_R, SERVO_FREQ_HZ, SERVO_RES_BITS) ||
      !ledcAttach(PIN_LEGS,  SERVO_FREQ_HZ, SERVO_RES_BITS)) {
    Serial.println("ERROR: LEDC refused a pin/resolution combination.");
    while (true) delay(1000);
  }

  i2s.setPins(PIN_I2S_SCK, PIN_I2S_WS, -1, PIN_I2S_SD);
  if (!i2s.begin(I2S_MODE_STD, SAMPLE_RATE, I2S_DATA_BIT_WIDTH_32BIT,
                 I2S_SLOT_MODE_MONO, I2S_STD_SLOT_LEFT)) {
    Serial.println("ERROR: i2s.begin() failed.");
    while (true) delay(1000);
  }

  Serial.println("Parking servos...");
  rampToCenters();
  selfTest();

  // Let the servos settle and the I2S DMA fill before listening: the first blocks
  // after begin() are garbage and the servos are still humming right after the ramp.
  delay(SETTLE_MS);
  for (int i = 0; i < DISCARD_BLOCKS; i++) i2s.readBytes((char *)block, sizeof(block));

  // Learn the room instead of hardcoding a threshold: whatever is here now counts as silence.
  Serial.println("Measuring the noise floor - keep it quiet for 2 seconds.");
  unsigned long t0 = millis();
  static float samples[FLOOR_SLOTS];
  int cnt = 0;
  while (millis() - t0 < CALIBRATE_MS && cnt < FLOOR_SLOTS) {
    size_t got = i2s.readBytes((char *)block, sizeof(block));
    int n = got / sizeof(int32_t);
    if (n <= 0) continue;
    float rms;
    analyseBlock(n, &rms);
    samples[cnt++] = rms;
  }

  // Take a high percentile rather than the mean: one door slam should not set the
  // threshold for the whole session, but the loud end of "quiet" still has to clear it.
  float floorRms = 0.0f;
  if (cnt > 0) {
    for (int i = 1; i < cnt; i++) {           // insertion sort, a couple hundred entries
      float v = samples[i];
      int j = i - 1;
      while (j >= 0 && samples[j] > v) { samples[j + 1] = samples[j]; j--; }
      samples[j + 1] = v;
    }
    int idx = (int)(cnt * FLOOR_PERCENTILE);
    if (idx >= cnt) idx = cnt - 1;
    floorRms = samples[idx];
  }
  silenceThreshold = floorRms * SILENCE_MARGIN;
  if (silenceThreshold < 20000.0f) silenceThreshold = 20000.0f;

  Serial.printf("Noise floor rms %.0f -> music threshold %.0f\n", floorRms, silenceThreshold);
  noiseFloor = floorRms;  // boot measurement is only a seed; the tracker takes over
  smoothRms  = floorRms;
  windowStart = millis();
  windowMin   = 1e30f;
  Serial.println("Play something.");
  lastServoMs = millis();
}

// ---------------------------------------------------------------- loop

void loop() {
  size_t got = i2s.readBytes((char *)block, sizeof(block));
  int n = got / sizeof(int32_t);
  unsigned long now = millis();

  if (n > 0) {
    float rms;
    float energy = analyseBlock(n, &rms);
    lastRms = rms;

    // A single block's level swings by more than 20x within one steady condition, so
    // comparing it raw makes the gate flicker in and out. Compare the smoothed level.
    smoothRms += RMS_SMOOTH * (rms - smoothRms);

    // Track the floor from the QUIETEST moment of each window, never from the current level.
    // Creeping toward the current level is a trap: music that sits just under the threshold
    // drags the floor up behind it, the threshold rises twice as fast, and the gate locks
    // itself out permanently - the longer the song plays, the further away the bar gets.
    if (smoothRms < windowMin) windowMin = smoothRms;
    if (now - windowStart >= FLOOR_WINDOW_MS) {
      windowStart = now;
      if (windowMin < noiseFloor)  noiseFloor = windowMin;                        // drop at once
      else if (!dancing)           noiseFloor += FLOOR_RISE * (windowMin - noiseFloor);
      windowMin = 1e30f;
      if (noiseFloor < FLOOR_MIN) noiseFloor = FLOOR_MIN;
      silenceThreshold = noiseFloor * SILENCE_MARGIN;
    }

    // Only meaningful while parked: with the servos moving, this number is the robot
    // listening to itself. Stopping is decided in the listening windows further down.
    if (!dancing && smoothRms > silenceThreshold) lastLoudMs = now;

    // Only hunt for beats while music is actually playing. Room noise otherwise
    // fills the interval buffer and poisons the first BPM estimate.
    // While dancing, lastLoudMs is deliberately not refreshed - stopping is decided in the
    // listening windows instead. So it must not gate the beat detector here, or onsets die
    // 1.5s after the music starts and the tempo never locks.
    bool loudEnough = dancing || (now - lastLoudMs) < SILENCE_HOLD_MS;

    if (loudEnough && isOnset(energy) && (now - lastBeatMs) > BEAT_REFRACTORY_MS) {
      lastBeatMs = now;
      beatTimes[beatCount % INTERVAL_SLOTS] = now;
      beatCount++;
      float bpm = estimateBpm();
      if (bpm > 0.0f) {
        currentBpm = bpm;
        float p = (60000.0f / bpm) * BEATS_PER_CYCLE;
        if (p < PERIOD_MIN_MS) p = PERIOD_MIN_MS;
        if (p > PERIOD_MAX_MS) p = PERIOD_MAX_MS;
        targetPeriodMs = p;
      }
    }
    pushEnergy(energy);
  }

  // Starting is decided from the level while parked, which is an honest reading.
  if (!dancing && (now - lastLoudMs) < SILENCE_HOLD_MS) {
    dancing = true;
    lastListenMs = now;          // do not interrupt the first few seconds of dancing
    Serial.println(">>> music detected - dancing");
  }

  // ---- listening windows
  //
  // Stopping cannot be decided while moving. Measured on this robot: dancing in a silent
  // room reads 188284 at the microphone and music reads about the same, so the level says
  // nothing at all. The literature calls this ego noise. Without a second sensor to
  // subtract it, the honest move is to stop the mechanism and take one clean reading.
  //
  // The freeze is scheduled for the moment the legs are reversing: the MG996R is already
  // decelerating there, so the pause lands where the robot was nearly still anyway and
  // reads as a held pose rather than a stall.
  if (dancing && !listening && (now - lastListenMs) >= LISTEN_EVERY_MS) {
    bool legsTurning = fabsf(cos(dancePhase + PHASE_LEGS)) < 0.35f;
    bool overdue     = (now - lastListenMs) >= LISTEN_LATEST_MS;
    if (legsTurning || overdue) {
      listening     = true;
      listenStartMs = now;
      listenSum     = 0.0;
      listenCnt     = 0;
      servosQuiet();
    }
  }

  if (listening) {
    unsigned long elapsed = now - listenStartMs;
    if (elapsed >= LISTEN_SETTLE_MS && n > 0) { listenSum += lastRms; listenCnt++; }

    if (elapsed >= LISTEN_SETTLE_MS + LISTEN_MEASURE_MS) {
      listening      = false;
      lastListenMs   = now;
      lastQuietLevel = listenCnt ? (float)(listenSum / listenCnt) : 0.0f;
      servosLive();

      listenLog[listenLogIdx % LISTEN_LOG_SLOTS] = lastQuietLevel;
      listenLogAt[listenLogIdx % LISTEN_LOG_SLOTS] = now / 1000;
      listenLogIdx++;

      bool stillMusic = lastQuietLevel > silenceThreshold;
      Serial.printf("   [listen] %.0f / %.0f -> %s\n",
                    lastQuietLevel, silenceThreshold, stillMusic ? "music" : "silence");
      if (!stillMusic) {
        dancing    = false;
        beatCount  = 0;
        currentBpm = 0.0f;
        Serial.println(">>> silence - holding still");
      }
    }
  }

  // ---- servo update, paced independently of the audio blocks
  unsigned long dt = now - lastServoMs;
  if (dt >= 20) {
    lastServoMs = now;
    periodMs += (targetPeriodMs - periodMs) * PERIOD_SMOOTH;

    if (dancing && !listening) {
      // Advance an accumulated phase rather than deriving it from absolute time:
      // changing the period must not make the angle jump.
      dancePhase += TWO_PI * ((float)dt / periodMs);
      while (dancePhase > TWO_PI) dancePhase -= TWO_PI;
    } else if (!dancing) {
      // Walk the phase back towards zero so it settles at the centres
      // instead of freezing mid-swing.
      dancePhase *= 0.90f;
    }

    if (!listening) {          // the pins are detached during a window, do not drive them
      servoWrite(PIN_ARM_L, CENTER_ARM_L + ARM_AMPLITUDE_DEG  * sin(dancePhase));
      servoWrite(PIN_ARM_R, CENTER_ARM_R + ARM_AMPLITUDE_DEG  * sin(dancePhase + PHASE_ARM_R));
      servoWrite(PIN_LEGS,  CENTER_LEGS  + LEGS_AMPLITUDE_DEG * sin(dancePhase + PHASE_LEGS));
    }
  }

  if (now - lastLogMs >= 1000) {
    lastLogMs = now;
    logTick(now);
  }

  // Any keystroke asks for the recording. Nothing here resets state, so it can be pulled
  // as many times as you like, whenever you like.
  if (Serial.available()) {
    while (Serial.available()) Serial.read();
    dumpLog();
  }

  if (now - lastReportMs >= REPORT_MS) {
    lastReportMs = now;
    Serial.printf("%s  bpm %5.1f  period %6.0f ms  beats %2d  level %7.0f / %.0f  (raw %7.0f)\n",
                  dancing ? "DANCING" : "quiet  ", currentBpm, periodMs, beatCount,
                  smoothRms, silenceThreshold, lastRms);
  }
}
