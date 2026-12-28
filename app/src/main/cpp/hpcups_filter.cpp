// SPDX-License-Identifier: GPL-3.0-or-later
//
// Runs the printer languages of HP's hpcups without CUPS, as a separate process of potg.
//
//   hpcups_filter LANGUAGE WIDTH HEIGHT PAGES NAME=VALUE...
//       Reads pages from stdin and writes printer data to stdout. Each page is the letter P followed by
//       HEIGHT rows: WIDTH RGB pixels, or WIDTH / 8 bytes of bits with 1 for black if space=3. E ends the job.
//
// The settings are those that HPCupsFilter.cpp in HPLIP takes from the page header and the PPD file.

#include "CommonDefinitions.h"
#include "Job.h"
#include "LJColor.h"
#include "LJMono.h"
#include "Lidil.h"
#include "Pcl3.h"
#include "Pcl3Gui.h"
#include "Pcl3Gui2.h"
#include <unistd.h>
#include <string>
#include <vector>

static FILE *messages;

[[noreturn]] static void die(const char *message) {
  fprintf(messages, "%s\n", message);
  exit(1);
}

SystemServices::SystemServices(int, int, char *) : m_iLogLevel(0), m_fp(nullptr) {}
SystemServices::~SystemServices() {}

DRIVER_ERROR SystemServices::Send(const BYTE *data, int length) {
  if (length > 0 && fwrite(data, 1, length, stdout) != (size_t)length) exit(2);
  return NO_ERROR;
}

static Encapsulator *create(const std::string &language) {
  if (language == "pcl3") return new Pcl3();
  if (language == "pcl3gui") return new Pcl3Gui();
  if (language == "pcl3gui2") return new Pcl3Gui2();
  if (language == "lidil") return new Lidil();
  if (language == "ljmono") return new LJMono();
  if (language == "ljcolor") return new LJColor();
  die("Unknown printer language");
}

template <size_t N> static void copy(char (&to)[N], const char *from) { snprintf(to, N, "%s", from); }

int main(int argc, char **argv) {
  // HP's code writes debugging messages to stderr, which potg shows to people if something fails.
  messages = fdopen(dup(STDERR_FILENO), "w");
  if (!messages || !freopen("/dev/null", "w", stderr) || argc < 5) return 1;
  setvbuf(messages, nullptr, _IONBF, 0);

  const std::string language = argv[1];
  const int width = atoi(argv[2]), height = atoi(argv[3]);
  // HP's code writes whole bytes of pixels.
  if (width < 8 || width % 8 || width > 20000 || height < 1 || height > 40000) die("usage");

  JobAttributes job;
  memset(&job, 0, sizeof job);
  MediaAttributes &media = job.media_attributes;
  QualityAttributes &quality = job.quality_attributes;
  int space = 1;
  copy(job.printer_language, language.c_str());
  // HP's filter also tells the printer the names of the user, the computer and the document.
  copy(job.job_title, "PrintOnTheGo");
  copy(job.user_name, "potg");
  job.total_pages = atoi(argv[4]);
  media.printable_width = width;
  media.printable_height = height;
  // The default of the setting "Installed Cartridges", a black and a color one. Only LIDIL uses it.
  if (language == "lidil") job.integer_values[1] = 3;

  for (int i = 5; i < argc; i++) {
    char *value = strchr(argv[i], '=');
    if (!value) die("usage");
    const std::string name(argv[i], value++);
    const int number = atoi(value);
    if (name == "platform") copy(job.printer_platform, value);
    else if (name == "mode") copy(quality.print_mode_name, value);
    else if (name == "space") space = number;
    else if (name == "dpi") quality.horizontal_resolution = quality.vertical_resolution = quality.actual_vertical_resolution = number;
    else if (name == "quality") quality.print_quality = number;
    else if (name == "color") job.color_mode = number;
    else if (name == "integer2") job.integer_values[2] = number;
    else if (name == "type") quality.media_type = number;
    else if (name == "subtype") quality.media_subtype = number;
    else if (name == "source") job.media_source = number;
    else if (name == "duplex") job.e_duplex_mode = (DUPLEXMODE)number;
    else if (name == "offset") job.mech_offset = number;
    else if (name == "paper") media.pcl_id = number;
    else if (name == "left") media.printable_start_x = number;
    else if (name == "top") media.printable_start_y = number;
    else if (name == "paperwidth") media.physical_width = number;
    else if (name == "paperheight") media.physical_height = number;
    else die("usage");
  }
  if (!quality.horizontal_resolution) die("usage");

  const BYTE white = space == 3 ? 0 : 0xff;
  std::vector<BYTE> row(space == 3 ? width / 8 : width * 3);
  SystemServices system(0, 0, nullptr);
  Job printer;
  int command;
  bool started = false;
  while ((command = getchar()) == 'P') {
    if (!started && printer.Init(&system, &job, create(language)) != NO_ERROR) die("HP's driver does not accept these settings");
    started = true;
    if (printer.StartPage(&job) != NO_ERROR) die("HP's driver could not start the page");
    for (int y = 0; y < height; y++) {
      if (fread(row.data(), 1, row.size(), stdin) != row.size()) exit(3);
      // From HPCupsFilter.cpp: some lasers do not skip blank lines before the first line with something on it.
      if (y == 0 && language == "ljmono") row[0] |= 1;
      const bool blank = row[0] == white && !memcmp(row.data(), row.data() + 1, row.size() - 1);
      BYTE *data = blank ? nullptr : row.data();
      if (printer.SendRasters(space == 3 ? data : nullptr, space == 3 ? nullptr : data) != NO_ERROR) die("HP's driver could not print the page");
    }
    if (printer.NewPage() != NO_ERROR) die("HP's driver could not finish the page");
    if (fflush(stdout)) exit(2);
  }
  if (command != 'E') exit(3);
  if (started) printer.Cleanup();
  if (fflush(stdout)) exit(2);
  return 0;
}
