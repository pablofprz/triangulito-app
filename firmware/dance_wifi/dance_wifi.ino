// Triangulito over WiFi: a control panel served by the robot itself.
//
// Why the on-board microphone is not used here. Measured on this robot: dancing in a silent
// room reads 188284 at the INMP441, and music reads about the same. The mic rides on the
// machine that makes the noise, so the level carries no information while it moves - the
// literature calls this ego noise. Rather than fight it, the phone listens instead: it is
// not bolted to a servo, and it has far more DSP than this chip. The phone sends beats, the
// robot dances. A few bytes per beat, no audio streamed.
//
// Three modes:
//   manual - sliders drive the servos directly, for fitting horns and finding limits
//   dance  - free-runs at a tempo you pick
//   listen - tempo and phase come from the phone's microphone
//
// Networking: tries the saved network first. With none saved, or if it cannot connect, it
// raises its own access point so there is always a way in. Credentials live in NVS; they
// are typed on the phone and never travel anywhere else.

#include <WiFi.h>
#include <WebServer.h>
#include <WebSocketsServer.h>
#include <Preferences.h>
#include <ESPmDNS.h>
#include "page.h"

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

const int   SERVO_COUNT   = 3;
const char *SERVO_NAME[]  = { "brazo izq", "brazo der", "piernas" };

// Where each servo sits when the robot is being assembled, before anything is calibrated.
// The right arm's horn is fitted with the hand vertical at 0, so it must not be snapped to
// 90 on boot - it gets walked there instead.
const float MOUNT_ANGLE[] = { 90.0f, 0.0f, 90.0f };

// ---------- dance ----------
// Each servo swings between its own start and end. Phase offsets keep the arms opposed and
// the legs a quarter cycle behind, which is what makes it read as a dance and not a twitch.
const float PHASE_OFFSET[] = { 0.0f, PI, PI / 2.0f };

const float BEATS_PER_CYCLE   = 2.0f;    // one full swing every two beats
const float BPM_MIN           = 50.0f;
const float BPM_MAX           = 200.0f;
const float BPM_DEFAULT       = 110.0f;
const float PERIOD_MIN_MS     = 650.0f;  // below about 600 the SG90 stops tracking
const float PERIOD_MAX_MS     = 2400.0f;
const float PERIOD_SMOOTH     = 0.08f;   // tempo changes glide instead of lurching
const float PHASE_PULL        = 0.20f;   // how hard a beat drags the dance into line

const unsigned long BEAT_TIMEOUT_MS = 2500;  // no beats from the phone -> the music stopped
const unsigned long RAMP_MS         = 2000;
const unsigned long SERVO_TICK_MS   = 20;
const unsigned long PUSH_MS         = 250;   // how often the panel is refreshed

enum Mode : uint8_t { MODE_MANUAL = 0, MODE_DANCE = 1, MODE_LISTEN = 2 };

// ---------- state ----------
Preferences      prefs;
WebServer        http(80);
WebSocketsServer ws(81);

float startAngle[SERVO_COUNT] = {  60.0f,  60.0f,  58.0f };
float endAngle[SERVO_COUNT]   = { 120.0f, 120.0f, 122.0f };
float manualAngle[SERVO_COUNT];
float liveAngle[SERVO_COUNT];

Mode  mode      = MODE_MANUAL;
bool  playing   = false;
float bpm       = BPM_DEFAULT;
float periodMs  = 60000.0f / BPM_DEFAULT * BEATS_PER_CYCLE;
float dancePhase = 0.0f;

unsigned long lastBeatMs   = 0;
unsigned long lastServoMs  = 0;
unsigned long lastPushMs   = 0;
bool          apMode       = false;

String        savedSsid, savedPass;
unsigned long lastRetryMs = 0;
const unsigned long RETRY_EVERY_MS = 20000;  // keep looking for the saved network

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

// Walk every servo from where it was physically mounted to the middle of its range, instead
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
// would make the servos jump every time the network delivered a packet late.
void onPhoneBeat() {
  unsigned long now = millis();
  if (lastBeatMs > 0) {
    unsigned long d = now - lastBeatMs;
    if (d > 250 && d < 2000) applyBpm(bpm + 0.30f * ((60000.0f / d) - bpm));
  }
  lastBeatMs = now;

  // With one swing every two beats, a beat belongs at a multiple of PI.
  float anchor = roundf(dancePhase / PI) * PI;
  dancePhase += PHASE_PULL * (anchor - dancePhase);
}

// ---------------------------------------------------------------- websocket

void pushState(int client = -1) {
  char buf[220];
  snprintf(buf, sizeof(buf),
           "state %d %d %.1f %.1f %.1f %.1f %.0f %.0f %.0f %.0f %.0f %.0f %d",
           (int)mode, playing ? 1 : 0, bpm,
           liveAngle[0], liveAngle[1], liveAngle[2],
           startAngle[0], endAngle[0],
           startAngle[1], endAngle[1],
           startAngle[2], endAngle[2],
           (mode == MODE_LISTEN && (millis() - lastBeatMs) < BEAT_TIMEOUT_MS) ? 1 : 0);
  if (client < 0) ws.broadcastTXT(buf);
  else            ws.sendTXT(client, buf);
}

void handleCommand(int client, const char *cmd) {
  int   i;
  float a, b;

  if (sscanf(cmd, "servo %d %f", &i, &a) == 2) {
    if (i >= 0 && i < SERVO_COUNT) { manualAngle[i] = a; mode = MODE_MANUAL; playing = false; }
  } else if (sscanf(cmd, "range %d %f %f", &i, &a, &b) == 3) {
    if (i >= 0 && i < SERVO_COUNT) { startAngle[i] = a; endAngle[i] = b; }
  } else if (sscanf(cmd, "bpm %f", &a) == 1) {
    applyBpm(a);
  } else if (strcmp(cmd, "play") == 0) {
    mode = MODE_DANCE; playing = true;
  } else if (strcmp(cmd, "stop") == 0) {
    playing = false; mode = MODE_MANUAL;
  } else if (strcmp(cmd, "listen") == 0) {
    mode = MODE_LISTEN; playing = true;
    // Start the clock rather than zeroing it: the timeout below is skipped while it reads
    // zero, which left nothing at all able to stop the dance if the phone went quiet.
    lastBeatMs = millis();
  } else if (strncmp(cmd, "mic ", 4) == 0) {
    // Telemetry from the phone's microphone, echoed to USB. Without it the phone side is a
    // black box seen only through someone describing it, and every fix is a guess.
    Serial.printf("[phone] db=%s\n", cmd + 4);
    return;                      // pure reporting, no state to push back
  } else if (strcmp(cmd, "beat") == 0) {
    if (mode == MODE_LISTEN) onPhoneBeat();
  } else if (strcmp(cmd, "save") == 0) {
    saveSettings();
  } else if (strcmp(cmd, "get") == 0) {
    // fall through to the push below
  }
  pushState(client);
}

void onWsEvent(uint8_t client, WStype_t type, uint8_t *payload, size_t len) {
  if (type == WStype_CONNECTED) {
    Serial.printf("panel %u connected\n", client);
    pushState(client);
  } else if (type == WStype_TEXT) {
    char cmd[96];
    size_t n = len < sizeof(cmd) - 1 ? len : sizeof(cmd) - 1;
    memcpy(cmd, payload, n);
    cmd[n] = 0;
    handleCommand(client, cmd);
  }
}

// ---------------------------------------------------------------- http

void handleRoot()  {
  // Never cache the panel. Otherwise the phone can keep serving the previous build after a
  // reflash, and a fix that did land looks like a fix that did not.
  http.sendHeader("Cache-Control", "no-store");
  http.send_P(200, "text/html", PAGE_HTML);
}

void handleScan() {
  int n = WiFi.scanNetworks();
  String out = "[";
  for (int i = 0; i < n && i < 20; i++) {
    if (i) out += ",";
    out += "{\"ssid\":\"" + WiFi.SSID(i) + "\",\"rssi\":" + String(WiFi.RSSI(i)) + "}";
  }
  out += "]";
  http.send(200, "application/json", out);
}

void handleWifiSave() {
  String ssid = http.arg("ssid");
  String pass = http.arg("pass");
  if (ssid.length() == 0) { http.send(400, "text/plain", "ssid vacio"); return; }
  prefs.putString("ssid", ssid);
  prefs.putString("pass", pass);
  http.send(200, "text/plain", "guardado, reiniciando");
  delay(400);
  ESP.restart();
}

void handleForget() {
  prefs.remove("ssid");
  prefs.remove("pass");
  http.send(200, "text/plain", "olvidado, reiniciando");
  delay(400);
  ESP.restart();
}

// ---------------------------------------------------------------- wifi

void startNetwork() {
  String ssid = savedSsid = prefs.getString("ssid", "");
  String pass = savedPass = prefs.getString("pass", "");

  if (ssid.length() > 0) {
    Serial.printf("connecting to %s ...\n", ssid.c_str());
    WiFi.mode(WIFI_STA);
    // Announce a name, so the robot shows up as "triangulito" in the phone hotspot's
    // list of connected devices instead of as a bare address to be hunted for.
    WiFi.setHostname("triangulito");
    WiFi.begin(ssid.c_str(), pass.c_str());
    unsigned long t0 = millis();
    while (WiFi.status() != WL_CONNECTED && millis() - t0 < 15000) delay(250);
  }

  if (WiFi.status() == WL_CONNECTED) {
    apMode = false;
    Serial.printf("\nconnected. open http://%s\n", WiFi.localIP().toString().c_str());
  } else {
    // "It did not connect" has at least three different fixes, so say which one this is
    // rather than leaving it to be guessed at.
    if (ssid.length() > 0) {
      wl_status_t st = WiFi.status();
      Serial.printf("could not join '%s' (status %d: %s)\n", ssid.c_str(), (int)st,
                    st == WL_NO_SSID_AVAIL ? "network not visible" :
                    st == WL_CONNECT_FAILED ? "rejected, most likely a wrong password" :
                    st == WL_DISCONNECTED   ? "no answer" : "unknown");

      Serial.println("networks this chip can actually see (2.4GHz only):");
      WiFi.mode(WIFI_STA);
      int n = WiFi.scanNetworks();
      bool found = false;
      for (int i = 0; i < n; i++) {
        bool match = WiFi.SSID(i) == ssid;
        if (match) found = true;
        Serial.printf("  %-28s %4d dBm %s\n", WiFi.SSID(i).c_str(), WiFi.RSSI(i),
                      match ? "  <-- the saved one" : "");
      }
      if (!found)
        Serial.printf("'%s' is NOT among them: either it is 5GHz, or out of range.\n",
                      ssid.c_str());
    }
    // Always leave a way in, even with no router in reach.
    apMode = true;
    // AP_STA, not plain AP: scanning for networks from the setup page needs a station
    // interface, and in plain AP mode the scan drops the phone that is using the panel.
    WiFi.mode(WIFI_AP_STA);
    WiFi.softAP("Triangulito", "bailemos");
    Serial.printf("\nno network. access point 'Triangulito' (pass bailemos)\n");
    Serial.printf("open http://%s\n", WiFi.softAPIP().toString().c_str());
  }
}

// ---------------------------------------------------------------- setup

void setup() {
  Serial.begin(115200);
  Serial.setTxTimeoutMs(0);   // never stall the servos waiting for a USB host that is absent
  delay(300);
  Serial.println("\nTriangulito wifi panel");

  for (int i = 0; i < SERVO_COUNT; i++) {
    if (!ledcAttach(servoPin(i), SERVO_FREQ_HZ, SERVO_RES_BITS)) {
      Serial.printf("ERROR: LEDC refused pin %d\n", servoPin(i));
      while (true) delay(1000);
    }
    servoWrite(servoPin(i), MOUNT_ANGLE[i]);
  }

  prefs.begin("triangulito", false);
  loadSettings();
  rampToRest();

  startNetwork();

  http.on("/", handleRoot);
  http.on("/scan", handleScan);
  http.on("/wifi", HTTP_POST, handleWifiSave);
  http.on("/forget", HTTP_POST, handleForget);
  http.begin();

  // A name that survives the router handing out a different address next time.
  if (MDNS.begin("triangulito")) {
    MDNS.addService("http", "tcp", 80);
    Serial.println("also reachable at http://triangulito.local");
  }

  ws.begin();
  ws.onEvent(onWsEvent);

  Serial.println("ready");
}

// ---------------------------------------------------------------- loop

void loop() {
  http.handleClient();
  ws.loop();

  unsigned long now = millis();

  // Keep hunting for the saved network without ever taking the access point down. This is
  // what makes a phone hotspot workable: the phone cannot serve a hotspot and stay joined to
  // the robot's own network at the same time, so the credentials get typed in first and the
  // hotspot comes up afterwards. The robot simply waits and joins when it appears.
  if (apMode && savedSsid.length() > 0) {
    if (WiFi.status() == WL_CONNECTED) {
      apMode = false;
      WiFi.softAPdisconnect(true);
      Serial.printf("joined '%s'. open http://%s  (or http://triangulito.local)\n",
                    savedSsid.c_str(), WiFi.localIP().toString().c_str());
      MDNS.begin("triangulito");
    } else if (now - lastRetryMs >= RETRY_EVERY_MS) {
      lastRetryMs = now;
      wl_status_t st = WiFi.status();

      // WL_IDLE_STATUS means an attempt is still in flight. Calling begin() again on top of
      // it is rejected by the driver ("sta is connecting, cannot set config") and the retry
      // ends up cancelling itself, so let it finish instead.
      if (st == WL_IDLE_STATUS) {
        Serial.println("still trying...");
      } else {
        Serial.printf("looking for '%s' (last: %s)\n", savedSsid.c_str(),
                      st == WL_NO_SSID_AVAIL  ? "not visible - 5GHz or out of range" :
                      st == WL_CONNECT_FAILED ? "rejected - check the password" :
                      st == WL_DISCONNECTED   ? "no answer yet" : "idle");
        WiFi.disconnect();
        delay(20);
        WiFi.begin(savedSsid.c_str(), savedPass.c_str());
      }
    }
  }

  // In listen mode the phone decides when there is music. If the beats stop arriving, so
  // does the dance - which is the whole requirement, and now it is decided by the device
  // that can actually hear.
  if (mode == MODE_LISTEN && playing && lastBeatMs > 0 &&
      (now - lastBeatMs) > BEAT_TIMEOUT_MS) {
    playing = false;
    Serial.println("beats stopped - holding still");
    pushState();
  }

  // Any character over USB asks for a scan. The one run during boot came back empty even of
  // neighbours, so it proves nothing; this one can be fired at a moment when the network
  // being hunted is known to be switched on.
  if (Serial.available()) {
    while (Serial.available()) Serial.read();
    // The radio cannot scan while an association attempt is in flight, and the retry loop
    // keeps one in flight almost all the time - that is what made the last scan return -2.
    Serial.println("scanning...");
    WiFi.disconnect();
    delay(150);
    int n = WiFi.scanNetworks(false, true);      // blocking, include hidden
    if (n < 0) {
      Serial.printf("scan failed (%d)\n", n);
    } else {
      Serial.printf("%d networks visible to this radio (2.4GHz band only):\n", n);
    }
    for (int i = 0; i < n; i++) {
      String s = WiFi.SSID(i);
      Serial.printf("  %-30s ch%-3d %4d dBm%s\n",
                    s.length() ? s.c_str() : "(hidden)",
                    WiFi.channel(i), WiFi.RSSI(i),
                    s == savedSsid ? "   <-- the saved one" : "");
    }
    WiFi.scanDelete();
    lastRetryMs = millis();   // give the scan result a moment before hunting again
  }

  unsigned long dt = now - lastServoMs;
  if (dt >= SERVO_TICK_MS) {
    lastServoMs = now;

    float target = 60000.0f / bpm * BEATS_PER_CYCLE;
    if (target < PERIOD_MIN_MS) target = PERIOD_MIN_MS;
    if (target > PERIOD_MAX_MS) target = PERIOD_MAX_MS;
    periodMs += (target - periodMs) * PERIOD_SMOOTH;

    bool moving = playing && (mode == MODE_DANCE || mode == MODE_LISTEN);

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
      } else {
        want = manualAngle[i];
      }
      liveAngle[i] = want;
      servoWrite(servoPin(i), want);
    }
  }

  if (now - lastPushMs >= PUSH_MS) {
    lastPushMs = now;
    pushState();
  }
}
