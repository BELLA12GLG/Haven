# Release signing

Haven's GitHub `v0.1.4` release notes disclose that its APK was signed with a local
debug keystore for testing. That key is not included in this repository, and a
debug signing key is not a reliable update identity for future releases.

The SHA-256 certificate digest of the published `v0.1.4` APK is
`269d7b79cfb9760d4bf9e404f377c01877cf02ec29feeba3f7fb3d1a5c90aa20`.
This identifies that APK's Android Debug certificate; it does not establish a
stable production signing identity for later releases.

Version `0.1.5` is signed with the new Haven release key. Its certificate SHA-256
is `3f041588698bcd386a9f9bc0ab06ef0cf6b32f226e1cb53510a48bbb3f6cfef5`.
This key does not match the published `v0.1.4` APK. Android rejects an in-place update
between those builds. Keep the installed owner in place if you need the
existing work profile and see the migration requirements below.

The private release keystore is stored outside Git at `release/haven-release.jks`.
Keep it backed up securely and configure `release/keystore.properties` with:

```properties
storeFile=haven-release.jks
storePassword=...
keyAlias=haven
keyPassword=...
```

Place the keystore at `release/haven-release.jks`. Both the directory and the
properties file are ignored by Git. Do not put credentials in CI logs or commit
them. A release build fails at packaging time if the signing properties are
missing; debug builds do not need the release key.

Before publishing, verify the APK and record the certificate fingerprint in the
GitHub release description:

```sh
apksigner verify --print-certs app-release.apk
# or
scripts/print-apk-certificate.sh app-release.apk
```

Publish the full SHA-256 certificate digest and state which APK it belongs to.
Users can run the same command on a downloaded APK and compare the digest. Keep
the keystore backed up securely; losing it prevents in-place updates. The
published `v0.1.4` APK uses a different certificate from `v0.1.5`, so users on
`v0.1.4` must uninstall before installing `v0.1.5`.

## Release `v1.0.0` signing identity

Version `1.0.0` (`applicationId = com.arcturus.haven`, `versionCode = 10`) is signed
with the Haven release keystore stored locally at `release/haven-release.jks`.
Its certificate SHA-256 digest is:
`304c04d39ad4cd0b45c8d368521a87edec6bbaf75bb1420166a48108a55bea67`.

Future releases under `com.arcturus.haven` must keep using this signing
identity or provide a supported signing lineage to preserve in-place updates.

## Personal fork releases

A personal release can use a separate signing key. Keep that keystore and its
configuration outside Git and back them up securely. Use the same personal
key for each future update. A personal build signed with a new key cannot
update an installation signed with the upstream release key or the previous
debug key.

### Publishing from GitHub Actions

Configure the `haven-release` environment for the fork with two secrets and one
variable. The CI key must be the same key used for local builds you intend to
update in place.

- `HAVEN_RELEASE_KEYSTORE_BASE64` is the base64-encoded PKCS#12 keystore
  containing the `haven-personal` key.
- `HAVEN_RELEASE_PASSWORD` is the key and keystore password. The personal
  signing flow generates a 64-character hexadecimal password.
- `HAVEN_RELEASE_CERT_SHA256` is the lowercase SHA-256 fingerprint of the
  signing certificate, without separators. Store it as an environment variable.

The **Android Stable Release** workflow runs automatically on pushes to `main`
and can also be dispatched manually. Bump `versionName` in `app/build.gradle`
for a new stable release (for example, `1.0.18`) and increase `versionCode`.
If that version does not already have a GitHub Release, the workflow runs the
unit tests, Android Lint and the complete instrumentation suite on an API 35
emulator, then builds, verifies, signs and publishes the APK as a stable GitHub
Release. Ordinary pushes that keep the current version skip publication.

Before publishing, the workflow checks the HaveS label, production package ID,
signing certificate continuity and higher Android version code. The latest
release must contain one matching APK named `HaveS-*.apk` or `Haven-*.apk` for
this comparison. Each release includes the verified APK, its SHA-256 checksum
and the signing certificate fingerprint. The tag points to the exact source
commit selected for the run. Keep the private key and password out of Git and
keep a secure backup.

## Keeping a legacy work profile

Haven 0.1.x used `io.github.kennethchoinfosec.haven`. Haven 1.x installs under
`com.arcturus.haven`. Android keeps the existing profile bound to its original
owner even if both apps are installed. Keep the legacy owner installed while
you still need the profile. Removing the work profile erases its apps, accounts,
and local data.

A data-preserving migration requires an update to the installed legacy owner
under its original application ID and signing identity, or an Android-supported
signing lineage for that same ID. The legacy owner must explicitly transfer
ownership to a receiver in the new package inside the work profile on Android 9
or later. This source registers the receiving admin and initializes the adopted
profile. The existing 0.1.x releases lack the initiating bridge. Upstream
[PR #38](https://github.com/Kenneth-Cho-InfoSec/Haven/pull/38) proposes a bridge.
Both builds and signing identities need verification together before release.
Export data from individual work apps wherever possible before starting over
with a new profile.
