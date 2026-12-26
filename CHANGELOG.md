1.0.14
===

- Return the work-profile service from the result-compatible, signature-protected activity.
- Offer reconnection from the main screen if the work-profile service or app list becomes unavailable.
- Display the app list independently of whether optional profile policies can be read.

1.0.13
===

- Use a synchronous, permission-protected preparation call when Flyme skips the Shizuku setup broadcast.
- Require an acknowledgement from HaveS in the managed profile before asking Android to assign the profile owner.

1.0.12
===

- Fix Shizuku background monitoring startup on Android builds that print valid activity manager help and exit with status 255.
- Report activity command help failures, failed UID state queries, and unrecognized UID state output separately.

1.0.11
===

- Fix Shizuku background monitoring and work-profile verification on Android builds that list a profile owner and its active administrators under the same user ID.
- Require the profile-owner role and the exact HaveS administrator component before applying work-profile actions.
- Show separate errors for unreadable user or owner lists and profiles owned by another administrator.

1.0.10
===

- Removed weather, RSS, web search, store search and shortcuts, and gestures that opened websites or the digital assistant. Search runs on device.
- Drop network permissions from the app and verify their absence in the release APK.
- Clear retired launcher settings on upgrade, and stop adding cross-profile browser routes.
- Use Android user diagnostics when Shizuku's verbose list omits a profile type or parent. Keep unavailable profiles visible during verification.

1.0.9
===

- Renamed the app to HaveS and kept the existing Android package and release signing identity.
- Diagnose Shizuku startup, authorization, work-profile availability, and Android command failures separately.
- Give service binding and capability checks independent timeouts, and check UID-state support with a read-only command.
- Show when background rules are empty or only lock-screen cleanup can run.
- Open cleanup confirmation after the scope picker dismisses so the two dialogs can hand off focus.
- Verify the app label, package, signer, and increasing version code before publishing.

1.0.8
===

- Redesigned work-profile settings and app selection around grouped controls.
- Added editable cleanup and protection lists. Protected apps take precedence in both background and lock-screen cleanup.
- Synchronize confirmed settings with the work profile and cancel queued freeze actions before removing their targets.
- Limit concurrent inventory and icon work, keep recycled app rows accurate, and use a fallback icon when an app shortcut cannot load its icon.
- Enforce signature permission on cross-profile service calls and filter automation candidates to eligible work apps.

1.0.6
===

- Added work-app suspension for launchers that keep suspended app icons visible.
- Added an optional Shizuku action that suspends an eligible work app, force-stops it, and checks Android's stopped state. Standard suspension and freezing work without Shizuku.
- Distinguished suspended apps from hidden apps in the work profile list and retired the old app context-menu callbacks.

1.0.0
===

- Unified Haven into an Android Home Launcher & Work Profile Isolation suite under `com.arcturus.haven`.
- Added Modular Experience Modes (`Launcher & Isolation`, `Launcher only`, and `Isolation only`) switchable on first launch or in Settings.
- Added simplified default Home workspace (Dock + Haven Search, clean wallpaper canvas) with configurable clock/date/weather, battery tile, 4–8 column grid, Widget Stacks, built-in Battery/Icon Group/Vault Control widgets, workspace/icon gestures, and Your Feed RSS/Atom reader.
- Added high-performance Kotlin app drawer (`DrawerIconPipeline`, `CircularAppIconDrawable`), icon pack & adaptive shape support, launch views, sorting/categories, hidden apps, notification dots, and configurable Personal / Haven Vault tab switcher bar (disabled by default).
- Added Haven Search across on-device apps, contacts, media, calendar, app shortcuts, Android settings, web suggestions, and Play Store, plus JSON workspace/settings backup & restore.
- Streamlined the Kotlin/Java codebase across 84 Kotlin files, 29 Java files, and 11 AIDL interfaces on Android 17 (API 37), AGP 9.5.2, Gradle 9.9.2, and Kotlin 2.4.21.

0.1.5
===

- Updated the Android build to API 37, AGP 9.4.1, Gradle 9.8.2, and current AndroidX libraries.
- Replaced in-process local broadcasts with lifecycle-aware shared UI state and events.
- Hardened activity restart behavior so an incoming external intent is never replayed.
- Modernized activity results, package-manager flags, media thumbnails, and media scanning APIs.
- Added regression coverage for file-extension handling and sanitized activity restart intents.
- Added package visibility for Haven's cross-profile app-management workflow. `QUERY_ALL_PACKAGES` and `MANAGE_EXTERNAL_STORAGE` require distribution-policy review before Google Play publishing.
- Added a default-off system-picker option for user-selected files across profiles, plus managed app restrictions editing for supported manifest schema types.
- Deferred hiding Haven inside the Work Profile until provisioning completes, replaced the Android framework context menu with an anchored popup, and added provisioning diagnostics.
- Updated widget allowlisting for Android 17, report failed app-operation launches instead of dropping callbacks, and document release certificate verification.
- Corrected the Indonesian resource directory and removed blank Telugu overrides.

0.1.4
===

- Hardened cross-profile IPC against untrusted work-profile applications.
- Protected the exported cross-profile activity with a signature-level permission.
- Hardened authentication key initialization, action binding, timestamp validation, and signature comparison.

0.1.3
===

- Added Gradle release signing from the local ignored release keystore properties.
- Quieted the File Shuttle document provider unchecked AIDL collection warning.

1.9.1 (445)
===

- Hotfix crashes below Android 11.

1.9
===

- Updated targetSDK to 34 (Android 14) with compatibility fixes.
- More reliable delayed freezing using AlarmManager (thanks parmaster84).
- Support for cross-profile interactions allowlisting (e.g. for Gboard).
- Removed "Fake Camera" feature as it has not been supported since R.
- Version displayed within the app has now been changed to also reflect the exact Git commit when the app is built.
- File Shuttle no longer appends ".null" or ".bin" suffixes unnecessarily. This should make it work much better with file managers such as Material Files.
- File Shuttle now triggers media scanning much more robustly. Media files (pictures, videos, etc.) copied into the work profile should now show up much quicker in gallery apps.
- Added a fake NFC payment service to workaround a bug in Android that prevents payment apps inside the work profile from being used if none is present in the main profile.
- Fixed unintuitive colors of navigation icons under dark mode.

1.8
===

- Updated targetSDK to 33 (Android 13) with compatibility fixes.
- UI style revamp with Material You support on Android 12+.

1.7
===

- Revamped the initial setup process to include a full setup guide for better clarity and less confusion.
- Upgraded targetSDK to 31 (Android 12) with compatibility fixes.
- Upgraded dependencies.
- Translation updates thanks to our wonderful community.

1.6
===

- Start of in-repo changelogs
- Add support for Android 11 (c147377, 3852bd, and more) (__Note__: For now, File Shuttle is not available in the version on Google Play due to policy reasons, as they will not be allowing apps with All Files permission before 2021.)
- Haven can no longer be installed to external storage (removable SD cards) (9a6777 by Camilio Alejo)
- Allow more browsable intents to be passed across work / main profile boundary (43444b by Camilio Alejo)
- A new shortcut to Documents UI is available in the three-dot menu of Haven, because on Pixels the Google Files app may not be able to open File Shuttle correctly (a121ee)
- You can now choose to block or allow cross-profile contact access via a settings option (749ad1)
- Thanks to translators participating in our Weblate instance (https://weblate.typeblog.net), Haven is now available in more languages. You can now contribute translations easier than ever by using the Weblate interface.
