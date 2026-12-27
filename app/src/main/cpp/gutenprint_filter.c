// SPDX-License-Identifier: GPL-3.0-or-later
//
// A small command-line front end to libgutenprint, run by potg as a separate process.
// STP_DATA_PATH has to point at Gutenprint's XML files.
//
//   gutenprint_filter list
//       One line per printer: driver, name and IEEE 1284 device ID, separated by tabs.
//   gutenprint_filter describe DRIVER PAPER
//       What the printer can do, one item per line.
//   gutenprint_filter print DRIVER WIDTH HEIGHT CHANNELS [NAME=VALUE...]
//       Reads pages from stdin and writes printer data to stdout. Each page is the letter P followed
//       by WIDTH * HEIGHT pixels of 8-bit gray or RGB covering the imageable area; E ends the job.

#include <gutenprint/gutenprint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static void die(const char *message) {
  fprintf(stderr, "%s\n", message);
  exit(1);
}

static void write_out(void *file, const char *data, size_t size) {
  if (fwrite(data, 1, size, (FILE *)file) != size) exit(2);
}

static void write_err(void *file, const char *data, size_t size) {
  fwrite(data, 1, size, (FILE *)file);
}

typedef struct {
  int width, height, channels, next;
  unsigned char *row;
} page_t;

static page_t *page_of(stp_image_t *image) { return (page_t *)image->rep; }

static void image_nothing(stp_image_t *image) { (void)image; }
static int image_width(stp_image_t *image) { return page_of(image)->width; }
static int image_height(stp_image_t *image) { return page_of(image)->height; }
static const char *image_appname(stp_image_t *image) {
  (void)image;
  return "potg";
}

static void read_row(page_t *page) {
  size_t size = (size_t)page->width * page->channels;
  if (fread(page->row, 1, size, stdin) != size) exit(3);
  page->next++;
}

static stp_image_status_t image_row(stp_image_t *image, unsigned char *data, size_t limit, int row) {
  page_t *page = page_of(image);
  size_t size = (size_t)page->width * page->channels;
  // Rows are asked for in order, but some may be skipped.
  while (page->next <= row && page->next < page->height) read_row(page);
  memcpy(data, page->row, limit < size ? limit : size);
  return STP_IMAGE_STATUS_OK;
}

static stp_vars_t *open_printer(const char *driver) {
  const stp_printer_t *printer = stp_get_printer_by_driver(driver);
  if (!printer) die("unknown printer");
  stp_vars_t *v = stp_vars_create_copy(stp_printer_get_defaults(printer));
  stp_set_printer_defaults_soft(v, printer);
  stp_set_outfunc(v, write_out);
  stp_set_outdata(v, stdout);
  stp_set_errfunc(v, write_err);
  stp_set_errdata(v, stderr);
  return v;
}

static int valid_choice(const stp_vars_t *v, const char *name, const char *value) {
  stp_parameter_t p;
  int found = 0;
  stp_describe_parameter(v, name, &p);
  if (p.is_active && p.p_type == STP_PARAMETER_TYPE_STRING_LIST && p.bounds.str)
    found = stp_string_list_is_present(p.bounds.str, value);
  stp_parameter_description_destroy(&p);
  return found;
}

static void list_choices(const stp_vars_t *v, const char *name) {
  stp_parameter_t p;
  stp_describe_parameter(v, name, &p);
  if (p.is_active && p.p_type == STP_PARAMETER_TYPE_STRING_LIST && p.bounds.str) {
    for (size_t i = 0; i < stp_string_list_count(p.bounds.str); i++) {
      const stp_param_string_t *choice = stp_string_list_param(p.bounds.str, i);
      printf("%s\t%s\t%s\n", name, choice->name, choice->text);
    }
  }
  stp_parameter_description_destroy(&p);
}

// Gutenprint refuses to print while a mandatory option that applies to the printer has no value.
static void fill_in_defaults(stp_vars_t *v) {
  stp_parameter_list_t all = stp_get_parameter_list(v);
  for (size_t i = 0; i < stp_parameter_list_count(all); i++) {
    const char *name = stp_parameter_list_param(all, i)->name;
    stp_parameter_t p;
    stp_describe_parameter(v, name, &p);
    if (p.is_active && p.is_mandatory && p.p_type == STP_PARAMETER_TYPE_STRING_LIST && p.deflt.str &&
        !stp_check_string_parameter(v, name, STP_PARAMETER_ACTIVE))
      stp_set_string_parameter(v, name, p.deflt.str);
    stp_parameter_description_destroy(&p);
  }
  stp_parameter_list_destroy(all);
}

static void list(void) {
  for (int i = 0; i < stp_printer_model_count(); i++) {
    const stp_printer_t *p = stp_get_printer_by_index(i);
    const char *id = stp_printer_get_device_id(p);
    printf("%s\t%s\t%s\n", stp_printer_get_driver(p), stp_printer_get_long_name(p), id ? id : "");
  }
}

static void describe(const char *driver, const char *paper) {
  stp_vars_t *v = open_printer(driver);
  if (!valid_choice(v, "PageSize", paper)) die("This printer does not take this paper size");
  stp_set_string_parameter(v, "PageSize", paper);
  stp_dimension_t left, right, bottom, top;
  stp_get_imageable_area(v, &left, &right, &bottom, &top);
  printf("Area\t%f\t%f\t%f\t%f\n", left, top, right, bottom);
  list_choices(v, "PrintingMode");
  list_choices(v, "Duplex");
  list_choices(v, "InputSlot");
  list_choices(v, "MediaType");
  list_choices(v, "Quality");
}

static void print(int argc, char **argv) {
  if (argc < 6) die("usage");
  stp_vars_t *v = open_printer(argv[2]);
  page_t page = {atoi(argv[3]), atoi(argv[4]), atoi(argv[5]), 0, NULL};
  if (page.width < 1 || page.height < 1 || page.width > 100000 || page.height > 100000 ||
      (page.channels != 1 && page.channels != 3))
    die("usage");
  page.row = malloc((size_t)page.width * page.channels);
  if (!page.row) die("Not enough memory");

  stp_set_string_parameter(v, "InputImageType", page.channels == 3 ? "RGB" : "Grayscale");
  stp_set_string_parameter(v, "ChannelBitDepth", "8");
  stp_set_string_parameter(v, "PrintingMode", page.channels == 3 ? "Color" : "BW");
  stp_set_string_parameter(v, "JobMode", "Job");
  stp_set_float_parameter(v, "AppGamma", 1.0);
  for (int i = 6; i < argc; i++) {
    char *value = strchr(argv[i], '=');
    if (!value) die("usage");
    *value++ = 0;
    if (!valid_choice(v, argv[i], value)) {
      fprintf(stderr, "This printer has no %s %s\n", argv[i], value);
      exit(1);
    }
    stp_set_string_parameter(v, argv[i], value);
  }

  fill_in_defaults(v);

  stp_dimension_t width, height, left, right, bottom, top;
  stp_get_media_size(v, &width, &height);
  stp_set_page_width(v, width);
  stp_set_page_height(v, height);
  stp_get_imageable_area(v, &left, &right, &bottom, &top);
  stp_set_left(v, left);
  stp_set_top(v, top);
  stp_set_width(v, right - left);
  stp_set_height(v, bottom - top);

  stp_image_t image = {image_nothing, image_nothing, image_width, image_height,
                       image_row, image_appname, image_nothing, &page};
  int number = 0, command;
  while ((command = getchar()) == 'P') {
    page.next = 0;
    stp_set_int_parameter(v, "PageNumber", number);
    if (!stp_verify(v)) die("Gutenprint does not accept these settings");
    if (number++ == 0) stp_start_job(v, &image);
    if (stp_print(v, &image) != 1) die("Gutenprint could not print the page");
    while (page.next < page.height) read_row(&page);
    fflush(stdout);
  }
  if (command != 'E') exit(3);
  if (number) stp_end_job(v, &image);
  if (fflush(stdout)) exit(2);
}

int main(int argc, char **argv) {
  if (argc < 2) die("usage");
  stp_init();
  if (!strcmp(argv[1], "list")) list();
  else if (!strcmp(argv[1], "describe") && argc == 4) describe(argv[2], argv[3]);
  else if (!strcmp(argv[1], "print")) print(argc, argv);
  else die("usage");
  return 0;
}
