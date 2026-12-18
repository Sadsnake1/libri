# Releasing

A release has one number, n: the APK `Libri-<n>.apk`, the tag `v<n>`, version name `n`, version code `2000 + n`. It
is set once, `releaseNumber` in `app/build.gradle.kts`, and only goes up.

## The key

Every release is signed with the same key. `keystore.properties` names it; neither it nor the key is ever committed.
Certificate SHA-256:
`D4:53:76:E3:66:5C:0D:23:4E:F4:9D:BA:87:89:5F:A3:20:F2:D5:28:F5:74:AD:18:3A:88:B9:55:6B:93:B2:C0`

## Steps

1. Set `releaseNumber` and add the changes to `Strings.WhatsNew.RELEASES`.
2. Write `docs/releases/<n>.md`.
3. `tools/kc.sh test` and `./gradlew :app:lintRelease` pass.
4. Commit, push, then push the tag `v<n>`.

`.github/workflows/release.yml` then builds, checks the signature and publishes the release with the APK and the notes.
It needs the secrets `LIBRI_KEYSTORE` (the key in base64), `LIBRI_KEY_ALIAS` and `LIBRI_KEY_PASSWORD`.

## Updates

About › Check for updates asks GitHub for the newest release, only when tapped, and opens its page. Libri downloads
and installs nothing.
