# MiracleBook

A free sheet music organizer for Android phones and tablets, and for Windows.

- Import song PDFs and fakebooks, one at a time, many at once, or a whole folder
- Index a fakebook by reading its contents pages (with OCR for scanned books)
- Setlists, song folders, annotations, scanning
- Metronome, tuner, piano and audio practice tools

No music is included. Bring your own PDFs.

## Download

Get the Android APK or the Windows zip from the [Releases](../../releases) page.

- Android: open the APK and allow installing from this source. These are debug-signed builds, so
  to update you may need to uninstall the old version first, which removes its library.
  Export a backup in Settings before you do.
- Windows: unzip and run `MiracleBook.exe`.

Indexing scanned books is not perfect. Check the page offset and the song list on the review screen.

## Build

You need JDK 21 and the Android SDK.

    ./gradlew :shared:desktopTest :androidApp:assembleRelease :desktopApp:createDistributable

The Android release build signs with `~/.android/debug.keystore`.

## License

MIT, see [LICENSE](LICENSE). Libraries used keep their own licenses, including Apache PDFBox
(Apache 2.0), pdfbox-android (Apache 2.0), mp3spi (LGPL) and Google ML Kit (Google's terms, not open source).

## Support

If it's helping your playing, you can [leave a tip](https://paypal.me/paulmcevoyguitars).
