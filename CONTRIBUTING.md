# Contributing

Rules for every change:

1. **MIT.** Everything here is written for Libri, under its MIT license.
2. **Nothing copied.** No code copied or translated from another project.
3. **Two dependencies:** Media3 and ML Kit. `engine` and `core` stay pure Kotlin.
4. **Nothing leaves the phone unasked.** No account, tracking, analytics or crash reporting.
5. **No real books.** Tests build their books in code.
6. **American spelling.** Every string the reader sees is in `libri.app.kit.Strings`.
7. **The main thread only draws.** Reading, layout and storage run off it.

Ask in an issue before a change larger than a fix. A fix comes with the test that shows the fault.

## Tests

    tools/kc.sh test          # engine, core and desk; no Android SDK needed
    ./gradlew test            # the same through Gradle
    ./gradlew :app:lintDebug  # the app's lint

An engine change shows `tools/kc.sh desk bench <book> <chapter>` before and after.

## Not planned

- AZW3, fixed-layout EPUB, vertical text, WOFF2 fonts, RAR and CB7
- Offline dictionary files
- Notes or Annotations
- Sync between devices, accounts, ads, tracking
- Editing a book's details or deleting its file
- Reading a book aloud with the phone's voice
- Android 12 and below
