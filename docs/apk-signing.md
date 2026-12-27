# APK signing

Every CI build of the Astra Agent app (the debug APK uploaded as a CI artifact and
attached to GitHub Releases, plus the release APK) is signed with one long-lived
key, the **Astra stable signing key**. Android only allows an in-place update
(`adb install -r`) when the new APK is signed with the same certificate as the
installed one, so a stable key means new versions install over old ones without
uninstalling and without losing app data.

## How it works

- The key lives in a PKCS12 keystore (RSA 4096, alias `astra`,
  `CN=Astra Agent Stack, O=Konrad Kern`). It is **not** stored in this repository.
- GitHub Actions secrets hold it:
  - `ASTRA_KEYSTORE_B64`: base64-encoded keystore
  - `ASTRA_KEYSTORE_PASSWORD`: keystore password
  - `ASTRA_KEY_ALIAS`: key alias (`astra`)
  - `ASTRA_KEY_PASSWORD`: key password
- The `android` job in `.github/workflows/ci.yml` decodes the keystore into
  `$RUNNER_TEMP`, exports the signing variables, and builds `assembleDebug` and
  `assembleRelease`. Unit tests run before this step, so test code never sees the
  signing credentials. Pull requests from forks cannot read secrets and build with
  the default debug key; pushes to `main` and version tags fail if the keystore
  secret is missing.
- `app/app/build.gradle.kts` defines the signing config `astra`, which reads these
  environment variables:
  - `ASTRA_KEYSTORE_FILE`
  - `ASTRA_KEYSTORE_PASSWORD`
  - `ASTRA_KEY_ALIAS`
  - `ASTRA_KEY_PASSWORD`

  When all four are set, both the `debug` and `release` build types use `astra`.
  When they are not set (local development, pull requests from forks, which cannot
  read repository secrets), the build falls back to the default Android debug key.
- After building, CI runs `apksigner verify --print-certs` and prints only the
  signing certificate SHA-256 digest, so each build's signer can be checked in the
  job log. For stably signed builds, CI fails if the digest of the debug or the
  release APK differs from the fingerprint below.

## Stable signing certificate

SHA-256:

```
6A:CA:79:60:49:D2:6E:7A:F8:92:C8:61:55:9A:12:DC:7C:1B:1E:40:71:B0:77:1B:A6:7D:A9:5C:BC:F4:E3:5B
```

## Verify an APK

```bash
# Android SDK build-tools; prints the signer certificate fingerprints.
"$ANDROID_HOME/build-tools/35.0.0/apksigner" verify --print-certs app-debug.apk
```

The `Signer #1 certificate SHA-256 digest` line must match the fingerprint above
(case-insensitive, colons optional).

To check the app installed on the tablet, pull its APK and verify that file:

```bash
adb pull "$(adb shell pm path com.buberlo.astraagent | head -1 | sed 's/^package://' | tr -d '\r')" installed-astra.apk
"$ANDROID_HOME/build-tools/35.0.0/apksigner" verify --print-certs installed-astra.apk
```

## One-time migration from v1.0 / v1.1

The APKs published with **v1.0.0 and v1.1.0** (and earlier CI artifacts) were signed
with ephemeral debug keys generated on the CI runner, so each build had a different
certificate. Android rejects an update signed with a different key
(`INSTALL_FAILED_UPDATE_INCOMPATIBLE`). Before installing the first build signed
with the stable key, uninstall the old app once:

```bash
adb uninstall com.buberlo.astraagent
adb install app-debug.apk
```

Uninstalling removes the app's local data (settings). After that, every later
stably signed build installs in place:

```bash
adb install -r app-debug.apk
```

## Building locally with the stable key

Only needed if you hold the keystore. Point the variables at it:

```bash
export ASTRA_KEYSTORE_FILE=/path/to/astra-release.p12
export ASTRA_KEYSTORE_PASSWORD=...   # keystore password
export ASTRA_KEY_ALIAS=astra
export ASTRA_KEY_PASSWORD=...        # key password
cd app && ./gradlew assembleDebug assembleRelease
```

Without these variables, local builds use `~/.android/debug.keystore`. An APK
signed with a local debug key cannot update an APK signed with the stable key, and
vice versa.

## Key custody

Keep at least one offline backup of the keystore and its password. If the key is
lost, future builds can no longer update installed apps in place and users must
uninstall again. If it leaks, anyone can sign an APK that installs as an update
over Astra Agent.
