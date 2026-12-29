# PrintOnTheGo

PrintOnTheGo (`potg`) is an Android app for printing PDFs and images directly to USB and network printers. Everything runs on the phone with no cloud server, ads, or tracking.

Requires Android 9 or later. USB printing requires USB host (OTG) support, and most phones will need a USB-C to USB-A adapter.

> **Early release.** Real-hardware testing so far has been limited to one USB printer (Brother MFC-L2800DW); the other drivers and network printing have only been tested in software. Bug reports and [test results from other printers](https://github.com/s8n/potg/issues/new?template=printer-report.yml) are welcome.

| Print screen | Print settings | Test page |
|---|---|---|
| ![A document ready to print, with the pages, copies and settings below it](docs/screenshots/print.png) | ![Print settings, with paper, quality and the gray level slider](docs/screenshots/settings.png) | ![The test page, with a color wheel, gray steps, line widths and rulers](docs/screenshots/test-page.png) |

## Install

The recommended way is [Obtainium](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22zone.ave.potg%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Fs8n%2Fpotg%22%2C%22author%22%3A%22s8n%22%2C%22name%22%3A%22PrintOnTheGo%22%2C%22preferredApkIndex%22%3A0%2C%22additionalSettings%22%3A%22%7B%5C%22includePrereleases%5C%22%3Afalse%2C%5C%22includeDrafts%5C%22%3Afalse%2C%5C%22fallbackToOlderReleases%5C%22%3Atrue%2C%5C%22filterReleaseTitlesByRegEx%5C%22%3A%5C%22%5C%22%2C%5C%22invertReleaseTitlesFilter%5C%22%3Afalse%2C%5C%22filterReleaseNotesByRegEx%5C%22%3A%5C%22%5C%22%2C%5C%22invertReleaseNotesFilter%5C%22%3Afalse%2C%5C%22verifyLatestTag%5C%22%3Afalse%2C%5C%22sortMethodChoice%5C%22%3A%5C%22date%5C%22%2C%5C%22useLatestAssetDateAsReleaseDate%5C%22%3Afalse%2C%5C%22versionSource%5C%22%3A%5C%22source%5C%22%2C%5C%22versionExtractionRegEx%5C%22%3A%5C%22%5C%22%2C%5C%22matchGroupToUse%5C%22%3A%5C%22%5C%22%2C%5C%22apkFilterRegEx%5C%22%3A%5C%22%5C%22%2C%5C%22invertAPKFilter%5C%22%3Afalse%2C%5C%22autoApkFilterByArch%5C%22%3Atrue%2C%5C%22includeZips%5C%22%3Afalse%2C%5C%22zippedApkFilterRegEx%5C%22%3A%5C%22%5C%22%2C%5C%22includeTarballs%5C%22%3Afalse%2C%5C%22tarballedApkFilterRegEx%5C%22%3A%5C%22%5C%22%2C%5C%22minimumUpdateAgeDays%5C%22%3A%5C%22%5C%22%2C%5C%22exemptFromBackgroundUpdates%5C%22%3Afalse%2C%5C%22skipUpdateNotifications%5C%22%3Afalse%2C%5C%22refreshBeforeDownload%5C%22%3Afalse%2C%5C%22detectionDateAsReleaseDate%5C%22%3Afalse%2C%5C%22trackOnly%5C%22%3Afalse%2C%5C%22appName%5C%22%3A%5C%22%5C%22%2C%5C%22appAuthor%5C%22%3A%5C%22%5C%22%2C%5C%22installerMode%5C%22%3A%5C%22%5C%22%2C%5C%22shizukuPretendToBeGooglePlay%5C%22%3Afalse%2C%5C%22allowInsecure%5C%22%3Afalse%2C%5C%22allowedSigningCertHashes%5C%22%3A%5C%22%5C%22%2C%5C%22about%5C%22%3A%5C%22%5C%22%2C%5C%22updateHealthStaleRelease%5C%22%3A%5C%22%5C%22%2C%5C%22updateHealthStaleVersion%5C%22%3A%5C%22%5C%22%2C%5C%22updateHealthFailedChecks%5C%22%3A%5C%22%5C%22%2C%5C%22updateHealthArchived%5C%22%3A%5C%22%5C%22%2C%5C%22updateHealthFilteredReleases%5C%22%3A%5C%22%5C%22%2C%5C%22updateHealthMissingCertHash%5C%22%3A%5C%22%5C%22%2C%5C%22updateHealthMultipleApks%5C%22%3A%5C%22%5C%22%2C%5C%22releaseDateAsVersion%5C%22%3Afalse%2C%5C%22releaseTitleAsVersion%5C%22%3Afalse%2C%5C%22installedVersionMatch%5C%22%3A%5C%22name%5C%22%2C%5C%22versionDetection%5C%22%3Atrue%2C%5C%22useVersionCodeAsOSVersion%5C%22%3Afalse%7D%22%2C%22overrideSource%22%3Anull%7D), which installs PrintOnTheGo from this repository and keeps it up to date. If you don't have Obtainium yet, the link explains how to get it.

You can also download the APK from the [latest release](https://github.com/s8n/potg/releases/latest) and open it on your phone. Android may ask you to allow installs from your browser or file manager.

## Using the app

You can open PDFs and images directly in the app, share them from another app, or print from any app through Android's system print dialog.

In the app, you can configure:

- **Pages:** all, current page, odd/even, or a range such as `1-2, 5`
- **Copies:** 1–99
- **Paper & layout:** A4, A5, A6, B5, Letter, Legal, Executive, DL and C5 envelopes; fit to paper; one-sided or two-sided (long or short edge)
- **Quality:** 300 or 600 dpi, color or grayscale (on drivers that support color), and toner/ink saving (where supported)
- **Tray & paper type:** when supported by the driver (jobs sent through Android's print dialog always use the automatic tray and plain paper)

### Grays and toner spread

Laser toner spreads slightly around each dot, which can make grays print darker than intended. Where potg turns grays into dots itself (HBP, PCL 5, foo2zjs, CAPT, and HP lasers), it lightens them to compensate. For these drivers, print settings let you switch between **Fine detail** and **Smooth dots** and adjust the **Gray level** slider, which is also on the printer's setup page. Brother printers using HBP start at "Lighter by 2", which was chosen on a real MFC-L2800DW; other drivers start at "Normal", which is an estimate. The gray level is saved per printer and also applies to the test page, which has a bar for every combination of the two settings, so one print shows which suits your printer. Solid black text does not change.

## Supported printers

potg queries each printer for supported languages and picks a driver automatically. You can override the choice from the printer's page.

| Driver | Printers | Notes |
|---|---|---|
| Brother laser (HBP) | Brother mono lasers reporting `HBP` or `XL2HB` | Ported from [brlaser](https://github.com/Owl-Maintain/brlaser) |
| IPP | Most AirPrint/Mopria printers (network or IPP over USB) | Color or mono; Apple raster or PWG raster |
| Epson ESC/P-R | ~580 newer Epson inkjets | Color or mono; ported from Epson's Linux driver |
| HPLIP | ~740 HP inkjets and lasers | Color or mono; open-source part of [HPLIP](https://developers.hp.com/hp-linux-imaging-and-printing) |
| Canon CAPT | Canon LBP2900, 3000, 3010, 3018, 3050, 3100, 3108, 3150, 6000, 6018 | Mono, USB only; ported from [captdriver](https://github.com/mounaiban/captdriver) |
| [Gutenprint](https://gimp-print.sourceforge.io/) | ~3,400 models (many Epson/Canon inkjets and PCL lasers) | Color or mono |
| [foo2zjs](https://github.com/OpenPrinting/foo2zjs) | ~90 host-based lasers (HP, Samsung, Konica Minolta, Xerox, Dell, Oki, Lexmark, etc.) | Mono only, including color models |
| PCL 5 | Many office lasers | Mono |
| PostScript | Many office lasers | Color or mono |
| AirPrint raster (URF) | Printers accepting URF without IPP | Color or mono |

### Network printers

Printers advertising via mDNS (Bonjour) show up automatically under **Printers**. You can also add one by address, such as `192.168.1.20`, `ipps://printer.local/ipp/print`, or `socket://192.168.1.20:9100`. potg prints over IPP or raw TCP (usually port 9100).

A few notes on permissions and security:

- Android does not have a local-network-only permission, so potg requests internet permission. It refuses connections outside private, link-local, and Tailscale address ranges.
- For IPPS, potg pins a printer's self-signed certificate on first connection and refuses to print if it changes later.
- Raw TCP and plain `ipp://` are unencrypted.

### Unsupported printers

- Label and receipt printers are out of scope; potg targets sheet-fed page printing.
- Firmware-loading HP LaserJets (1000, 1005, 1018, 1020, P1005–P1008, P1505) require uploading HP's proprietary firmware after power-on, which potg cannot redistribute or send.
- HP printers requiring HP's closed plugin only work if they also speak another supported language (such as AirPrint or PCL).
- SpliX-only printers are not supported because SpliX is GPL-2.0-only. Some Samsung lasers are covered by foo2zjs instead.
- Other CAPT-only Canon lasers and PCL XL-only printers are not supported.

## Development

See [DEVELOPMENT.md](DEVELOPMENT.md) for building, testing, architecture, and release instructions.

## License

GPL-3.0-or-later; see [LICENSE](LICENSE).

PrintOnTheGo includes or ports code and assets from brlaser, [captdriver](https://github.com/mounaiban/captdriver), Epson's ESC/P-R driver, Gutenprint ([AUTHORS](app/src/main/cpp/gutenprint/AUTHORS)), foo2zjs, [HPLIP](https://developers.hp.com/hp-linux-imaging-and-printing) ([BSD notice](app/src/main/assets/licenses/HPLIP-BSD.txt)), JBIG-KIT, Mini-XML, CUPS, [Schibsted Grotesk](https://github.com/schibsted/schibsted-grotesk) ([OFL 1.1](app/src/main/assets/licenses/OFL-1.1.txt)), and AndroidX/Compose/Kotlin libraries. Full notices are available in the app under **Settings → Licenses**.
