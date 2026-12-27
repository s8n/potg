# potg

An Android app that prints PDFs and images to USB printers. Everything happens on the phone: potg turns pages into the printer's own language and sends them over the cable. It has no ads or tracking, and no internet permission.

You can open files in the app or share them to it. potg also appears in Android's own print dialog, so other apps can print through it.

You need Android 9 or later, and a phone or tablet that can act as a USB host (OTG).

## Status

This is an early version, and **it has not been tried on a real printer yet**. The output has been checked with other software only; see [Testing](#testing).

## Printers

potg asks the printer which languages it understands and picks a driver. You can also choose one by hand.

| Driver | Printers | Notes |
|---|---|---|
| Brother laser (HBP) | Brother mono lasers that report `HBP` or `XL2HB` | Ported from [brlaser](https://github.com/Owl-Maintain/brlaser) |
| IPP over USB | Most printers with AirPrint or Mopria and an IPP-over-USB interface | Colour or mono, using Apple raster or PWG raster |
| PCL 5 | Many office lasers | Mono |
| AirPrint raster (URF) | Printers that accept URF on their normal USB interface | Colour or mono |

The first target is the Brother MFC-L2800DW, which uses the HBP driver.

These do not work yet: printers that only speak PostScript, PCL XL, ESC/P-R, SPL, CAPT or a label language, and HP LaserJets that need firmware sent to them after they are switched on.

## Building

You need JDK 17 or later and the Android SDK.

    ./gradlew :app:assembleDebug
    ./gradlew :core:test

Debug builds add a "File (debug)" printer, which writes the HBP data it would have sent to `files/output.prn` in the app's private storage. To look at the result, use brlaser's `brdecode`:

    adb exec-out run-as zone.ave.potg cat files/output.prn > output.prn
    brdecode output.prn page

For a signed release, put `storeFile`, `storePassword`, `keyAlias` and `keyPassword` in `keystore.properties`.

## Code

- `core` is plain Kotlin without Android: device ID parsing, driver choice, encoders and the IPP client.
- `app` has the USB connection (`Usb.kt`), page rendering (`Documents.kt`), the job queue (`PrintJobs.kt`), the Android print service (`UsbPrintService.kt`) and the user interface.

To add a printer language, implement `PageEncoder` in `core`, add it to `Driver` and `Drivers.candidates`, and create it in `PrintJobs.rawEncoder`.

## Testing

- The HBP encoder has to write the same bytes as brlaser for a set of test pages.
- URF, PWG raster and PackBits output is decoded again and compared with the input. URF and PWG files have also been read with libcups.
- The IPP client is tested against scripted replies.

The USB code has no automated tests.

## Licence

GPL-3.0-or-later; see [LICENSE](LICENSE). The HBP encoder is based on brlaser, copyright 2013 Peter De Wachter, GPL-2.0-or-later.
