// SPDX-License-Identifier: GPL-3.0-or-later
// Writes the golden files for HbpEncoderTest using brlaser itself. See README.md here.
#include "job.h"

static uint32_t seed;
static uint32_t next() { seed = seed * 1103515245u + 12345u; return (seed >> 16) & 0x7fff; }

static int y, kind;
static std::vector<uint8_t> prev;

// Keep in step with HbpEncoderTest.pattern().
static bool line(std::vector<uint8_t> &buf) {
  prev.resize(buf.size());
  for (size_t x = 0; x < buf.size(); x++) {
    uint32_t r = next();
    uint8_t v;
    switch (kind) {
      case 0: v = r; break;                                       // noise
      case 1: v = r % 16 == 0 ? (r >> 4) : prev[x]; break;        // small edits to the line above
      case 2: v = (y / 20) % 3 == 0 ? 0 : ((x / 40 + y / 8) % 3) * 85; break;  // runs and blank lines
      default: v = x % 4 == 0 ? prev[x] + 1 : prev[x]; break;     // more edits than fit in one line
    }
    buf[x] = v;
  }
  prev = buf;
  y++;
  return true;
}

int main(int argc, char **argv) {
  FILE *f = fopen(argv[1], "wb");
  {
    job j(f, "gol\"den");
    page_params p = {};
    p.num_copies = 1;
    p.resolution = 600;
    p.duplex = true;
    p.sourcetray = "AUTO";
    p.mediatype = "PLAIN";
    p.papersize = "A4";
    int widths[] = {60, 604, 604, 1240}, heights[] = {130, 150, 300, 70};
    for (kind = 0; kind < 4; kind++) {
      seed = kind + 1; y = 0; prev.assign(widths[kind], 0);
      j.encode_page(p, heights[kind], widths[kind], line);
    }
  }
  fclose(f);
}
