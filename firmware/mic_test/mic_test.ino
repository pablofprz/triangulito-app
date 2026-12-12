// INMP441 bring-up test. Reads the I2S mic and prints a level meter over Serial.
//
// Wiring: VDD->3V3 (NOT 5V), GND->GND, SCK->GPIO15, WS->GPIO16, SD->GPIO17, L/R->GND.
// L/R tied to GND makes the mic talk on the LEFT slot, hence I2S_STD_SLOT_LEFT below.
//
// The INMP441 sends 24-bit samples left-justified inside a 32-bit slot, so every
// raw word is shifted right by 8 to recover the actual sample value.

#include <ESP_I2S.h>

const int PIN_I2S_SCK = 15;   // bit clock, driven by the ESP32
const int PIN_I2S_WS  = 16;   // word select / left-right clock
const int PIN_I2S_SD  = 17;   // data out of the mic, into the ESP32

const uint32_t SAMPLE_RATE   = 16000;
const int      BLOCK_SAMPLES = 512;
const int32_t  FULL_SCALE_24 = 8388608L;   // 2^23
const int      BAR_WIDTH     = 30;
const unsigned long PRINT_MS = 200;

I2SClass i2s;

int32_t block[BLOCK_SAMPLES];
unsigned long lastPrint  = 0;
unsigned long zeroBlocks = 0;
unsigned long allBlocks  = 0;
bool warned = false;

void setup() {
  Serial.begin(115200);
  delay(500);
  Serial.println();
  Serial.println("INMP441 I2S test");

  i2s.setPins(PIN_I2S_SCK, PIN_I2S_WS, -1 /* no output */, PIN_I2S_SD);

  if (!i2s.begin(I2S_MODE_STD, SAMPLE_RATE, I2S_DATA_BIT_WIDTH_32BIT,
                 I2S_SLOT_MODE_MONO, I2S_STD_SLOT_LEFT)) {
    Serial.println("ERROR: i2s.begin() failed - the pin/mode combination was refused.");
    while (true) delay(1000);
  }

  Serial.println("I2S up. Talk, clap, play music.");
}

void loop() {
  size_t got = i2s.readBytes((char *)block, sizeof(block));
  int n = got / sizeof(int32_t);
  if (n == 0) return;

  allBlocks++;

  int32_t peak = 0;
  double  sumsq = 0.0;
  bool    allZero = true;

  for (int i = 0; i < n; i++) {
    int32_t s = block[i] >> 8;          // 24-bit sample out of the 32-bit slot
    if (s != 0) allZero = false;
    int32_t a = (s < 0) ? -s : s;
    if (a > peak) peak = a;
    sumsq += (double)s * (double)s;
  }
  if (allZero) zeroBlocks++;

  unsigned long now = millis();
  if (now - lastPrint < PRINT_MS) return;
  lastPrint = now;

  int32_t rms  = (int32_t)sqrt(sumsq / n);
  int     bars = (int)((double)BAR_WIDTH * peak / FULL_SCALE_24);
  if (bars > BAR_WIDTH) bars = BAR_WIDTH;

  Serial.printf("peak %8ld  rms %8ld  |", (long)peak, (long)rms);
  for (int i = 0; i < BAR_WIDTH; i++) Serial.print(i < bars ? '#' : '.');
  Serial.println('|');

  // A mic that is wired wrong reads exactly zero forever, which looks the same
  // as a quiet room on the meter. Call it out explicitly.
  if (!warned && allBlocks > 25 && zeroBlocks == allBlocks) {
    warned = true;
    Serial.println("  >> every sample is exactly 0. That is not silence, that is no data.");
    Serial.println("  >> check: SD on GPIO17, VDD on 3V3 (not 5V), L/R tied to GND.");
  }
}
