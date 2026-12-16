# Android APK signing

## Unified release signing policy

All distributable `com.paab.app` builds (`release` build type across both local builds and GitHub Actions) require the private production signing keystore. The legacy `localRelease` variant signed with `app/debug.keystore` has been removed so that CI artifacts and GitHub Releases always share the exact same certificate and can update cleanly on-device without signature conflicts.

`app/debug.keystore` is used solely by the `debug` build type (`com.paab.app.test`) for development and instrumentation testing.

## Private release configuration

Building `:app:assembleRelease` (or bundling/installing `release`) requires a keystore outside Git and all four properties below. Missing values or a missing keystore fail the build via `validateReleaseSigning`; the checked-in debug certificate is rejected even if copied to another path.

| Variable / Property | Value |
|---|---|
| `PAAB_RELEASE_STORE_FILE` | Path to the private keystore (absolute or relative to repo root) |
| `PAAB_RELEASE_STORE_PASSWORD` | Keystore password |
| `PAAB_RELEASE_KEY_ALIAS` | Signing key alias |
| `PAAB_RELEASE_KEY_PASSWORD` | Signing key password |

Provide these via environment variables or the git-ignored `local.properties` file at the repository root (env vars take precedence). Do not commit the keystore, passwords, or secrets into Git, and do not pass passwords on the command line or enable Gradle debug logging for signing builds.

The `validateReleaseSigning` Gradle task runs before `release` APK/AAB packaging. It lists missing values, checks that the keystore file and alias exist, and verifies the selected certificate does not match `app/debug.keystore`. Debug builds, unit tests, and lint remain available without release secrets.

```sh
./gradlew :app:assembleRelease
```

### Automated CI & GitHub Releases

1. **Push to `main` (`.github/workflows/build-release.yml`):** decodes `PAAB_RELEASE_KEYSTORE_BASE64` and uses the four GitHub Secrets (`PAAB_RELEASE_KEYSTORE_BASE64`, `PAAB_RELEASE_STORE_PASSWORD`, `PAAB_RELEASE_KEY_ALIAS`, `PAAB_RELEASE_KEY_PASSWORD`) to run unit tests, Android test compilation, Debug/Release lint, and `./gradlew assembleRelease`, verifying that `app-release.apk` is `com.paab.app` and is not signed with the debug certificate, then uploads `paab-release-apk`.
2. **Tag push `v*` (`.github/workflows/release.yml`):** runs the same private-key verification and `assembleRelease`, and publishes a GitHub Release named `Paab <tag>` with `paab-<tag>.apk` attached (tags containing `-` are marked prerelease). Temporary keystore files are deleted afterwards (`if: always()`).

Do not uninstall an existing `com.paab.app` installation as a workaround for signing mismatches; ensure any distributed `com.paab.app` APK is built via `assembleRelease` with the same private keystore.

## If distribution through Google Play is planned

Revisit signing before the first Play release. Choose how the app signing key will be protected and whether Play App Signing or a signing-key rotation is needed for continuity with the existing `com.paab.app` installation. The checked-in local key must not be treated as a private production key. Test the chosen update path and data retention before delivering a replacement APK. The current local signing decision does not settle the Play Store signing plan.
