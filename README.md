# PrintOnTheGo

PrintOnTheGo, or potg for short, is an Android app that prints PDFs and images to USB and network printers. Everything happens on the phone: potg turns pages into the printer's own language and sends them over the cable or your own network. It has no ads or tracking, and it never uses a server.

You can open files in the app or share them to it. potg also appears in Android's own print dialog, so other apps can print through it.

You need Android 9 or later. USB printing also needs a phone or tablet that can act as a USB host (OTG).

## Status

This is an early version. **It has been tried on one real printer**, a Brother MFC-L2800DW over USB. Its test page came out with the right layout and text, but grays were much too dark. Version 0.7.0 makes grays lighter to correct this, which has not been tried on paper yet. All other drivers and network printing have been checked with other software only; see [Testing](#testing).

## Printers

potg asks the printer which languages it understands and picks a driver. You can also choose one by hand.

| Driver | Printers | Notes |
|---|---|---|
| Brother laser (HBP) | Brother mono lasers that report `HBP` or `XL2HB` | Ported from [brlaser](https://github.com/Owl-Maintain/brlaser) |
| IPP | Most printers with AirPrint or Mopria, over the network or IPP over USB | Color or mono, using Apple raster or PWG raster |
| Epson ESC/P-R | About 580 newer Epson inkjets | Color or mono. Ported from Epson's Linux driver |
| HPLIP | About 740 HP inkjets and lasers | Color or mono. Uses the open source part of [HPLIP](https://developers.hp.com/hp-linux-imaging-and-printing) |
| Canon CAPT | Canon LBP2900, 3000, 3010, 3018, 3050, 3100, 3108, 3150, 6000 and 6018 | Mono, over USB only. Ported from [captdriver](https://github.com/mounaiban/captdriver) |
| [Gutenprint](https://gimp-print.sourceforge.io/) | About 3,400 models, among them many Epson and Canon inkjets and PCL lasers | Color or mono |
| [foo2zjs](https://github.com/OpenPrinting/foo2zjs) | About 90 lasers from HP, Samsung, Konica Minolta, Xerox, Dell, Oki, Lexmark and others that rely on the computer to draw the page | Mono only, also on color printers |
| PCL 5 | Many office lasers | Mono |
| PostScript | Many office lasers | Color or mono |
| AirPrint raster (URF) | Printers that accept URF without IPP | Color or mono |

The Brother MFC-L2800DW uses the HBP driver over USB.

Tray and paper type can be chosen in the app, as far as the driver supports them. Jobs from Android's print dialog always use the automatic tray and plain paper.

### Grays

Laser toner spreads a little around every dot, so grays come out darker than they should. Where potg makes the dots itself (HBP, PCL 5, foo2zjs, CAPT and HP lasers), it sends lighter grays to make up for that. How much toner spreads depends on the printer, so there is a **Gray level** slider in the print settings and on the printer's own page. It is saved per printer, and the test page uses it too. Text and other solid black do not change.

### Network printers

potg finds printers that announce themselves with mDNS (Bonjour), and you can also enter an address such as `192.168.1.20`, `ipps://printer.local/ipp/print` or `socket://192.168.1.20:9100`. It prints with IPP or by sending raw data, usually to port 9100.

- Android has no permission for just the local network, so potg needs the internet permission. It refuses to connect to addresses that are not private, link-local or in the range used by Tailscale.
- Printers sign their own certificates. potg remembers the first one it sees for a printer and refuses to print if it changes.
- Raw printing and plain IPP are not encrypted.

### Printers that do not work

- **Label and receipt printers** are out of scope by design. potg prints pages on sheets of paper, and these printers need other sizes, settings and languages.
- HP LaserJets that lose their firmware when switched off (1000, 1005, 1018, 1020, P1005 to P1008, P1505) only print after a computer has sent it. HP's firmware may not be redistributed, and potg does not send it.
- HP printers that need HP's closed plugin on Linux only work if they also understand another language, such as AirPrint or PCL.
- [SpliX](https://github.com/OpenPrinting/splix) cannot be included, because its license is GPL version 2 only. Some Samsung lasers work through foo2zjs instead.
- Other Canon lasers that only understand CAPT, and printers that only understand PCL XL, are not supported.

## Building

You need JDK 17 or later and the Android SDK with NDK 28.2.13676358 and CMake 3.22.1.

    ./gradlew :app:assembleDebug
    ./gradlew :core:test

Debug builds add a "File (debug)" printer, which writes the HBP data it would have sent to `files/output.prn` in the app's private storage. To look at the result, use brlaser's `brdecode`:

    adb exec-out run-as zone.ave.potg cat files/output.prn > output.prn
    brdecode output.prn page

For a signed release, put `storeFile`, `storePassword`, `keyAlias` and `keyPassword` in `keystore.properties` and run `./gradlew :app:assembleRelease`.

### Releases

When a release is published on GitHub, `.github/workflows/release.yml` builds its tag, signs the APK and attaches it to the release. The tag has to be `versionName` from `app/build.gradle.kts`, with or without a `v` in front. The workflow needs three repository secrets:

- `SIGNING_KEYSTORE_BASE64`: the keystore, encoded with `base64 -w0`
- `SIGNING_KEYSTORE_PASSWORD`: the password of both the keystore and the key
- `SIGNING_KEY_ALIAS`: the name of the key

## Code

- `core` is plain Kotlin without Android: device ID parsing, driver choice, encoders, the IPP client and network connections.
- `app` has USB connections (`Usb.kt`), the search for network printers (`Network.kt`), page rendering (`Documents.kt`), the job queue (`PrintJobs.kt`), the Android print service (`PotgPrintService.kt`) and the user interface. `App.kt` switches between the screens, and `MainViewModel.kt` holds their state.
- `app/src/main/cpp` has Gutenprint 5.3.5, foo2zjs and parts of hpcups from HPLIP 3.25.8. Each driver is built as a separate program that reads pages and writes printer data, so a crash in one only ends the job. Android only installs native files named `lib*.so`, hence their names.
- `app/src/main/assets` has Gutenprint's data and the lists of models. `tools/foo2zjs-table.py` makes the foo2zjs list from its source tree, `tools/hplip-table.py` makes the HP list from HPLIP's `hpcups.drv.in`, and `tools/escpr-table.py` makes the Epson list from the PPD files of Epson's driver.

To add a printer language, implement `PageEncoder` in `core`, add it to `Driver` and `Drivers.candidates`, and create it in `PrintJobs.rawEncoder`.

## Testing

- The HBP encoder has to write the same bytes as brlaser for a set of test pages.
- The ESC/P-R encoder writes the same bytes as Epson's own filter for one-sided pages and for two-sided pages that flip on the short edge. This test only runs if `POTG_ESCPR` is the path of that filter.
- The CAPT driver is tested against a simulated printer, which decompresses the pages and compares them with the input. The simulation follows captdriver's notes, so mistakes in those would not show.
- URF, PWG raster and PackBits output is decoded again and compared with the input. URF and PWG files have also been read with libcups.
- The IPP client is tested against scripted replies. It and raw network printing are also tested with local sockets that act like slow or broken printers.
- Gutenprint, foo2zjs and the HP driver are tested if they have been built for your computer:

      cmake -S app/src/main/cpp -B build/host && cmake --build build/host -j
      POTG_DRIVERS=$PWD/build/host ./gradlew :core:test

These were checked by hand:

- The test page on a Brother MFC-L2800DW over USB, with version 0.5.0.
- IPP, with and without encryption, in an emulator against `ippeveprinter` from CUPS.
- Every Gutenprint model that takes A4 produces output. Only one page, for the Epson Stylus Photo R300, was decoded and looked at.
- For 21 of the 23 kinds of foo2zjs printers, A4 pages decode to what was sent. The HP LaserJet P1102 family and the Konica Minolta magicolor 2480 MF could not be decoded, so they are unchecked.
- For every group of HP printers, the HP driver wrote the same bytes as HP's own CUPS filter for A4 pages on plain paper, apart from the names and times in the job header.
- PostScript output was viewed in Ghostscript.

PCL 5 output and mDNS discovery have not been checked, and the USB code has no automated tests.

## License

GPL-3.0-or-later; see [LICENSE](LICENSE). It includes or builds on:

- brlaser, copyright 2013 Peter De Wachter, GPL-2.0-or-later (the HBP encoder is a port of it)
- [captdriver](https://github.com/mounaiban/captdriver), copyright 2013 Alexey Galakhov and others, GPL-3.0-or-later (the CAPT driver is a port of it)
- Epson Inkjet Printer Driver (ESC/P-R), copyright Seiko Epson Corporation, GPL-2.0-or-later (the ESC/P-R encoder is a port of it)
- Gutenprint, GPL-2.0-or-later; see [AUTHORS](app/src/main/cpp/gutenprint/AUTHORS)
- foo2zjs by Rick Richardson, GPL-2.0-or-later
- the typeface [Schibsted Grotesk](https://github.com/schibsted/schibsted-grotesk), under the SIL Open Font License 1.1; see [its license](app/src/main/assets/licenses/OFL-1.1.txt)
- hpcups from [HPLIP](https://developers.hp.com/hp-linux-imaging-and-printing), copyright HP Co., [BSD license](app/src/main/assets/licenses/HPLIP-BSD.txt); its `ErnieFilter.cpp` is GPL-2.0-or-later
- JBIG-KIT by Markus Kuhn, GPL-2.0-or-later (part of foo2zjs)
- Mini-XML by Michael Sweet, LGPL-2.0-or-later (part of Gutenprint)
- a header from CUPS, copyright Easy Software Products, LGPL-2.0 (part of foo2zjs)
- AndroidX, Jetpack Compose, Kotlin and other libraries, Apache-2.0

The app shows these notices under Settings > Licenses. If you add something to the APK, add it to the list in `SettingsScreen.kt` too.
