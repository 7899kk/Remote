# AK Remote

AK Remote is a Kotlin and Jetpack Compose Android app that controls Android TV, Samsung TV, and Fire TV over the local network. Use JDK 17, the Gradle wrapper, and Android SDK Platform 36. The app supports Android 8.0 (API 26) and later.

## Project structure

- `app/src/main/java/dev/signal/remote/discovery` contains local-network discovery and routing.
- `protocol/androidtv`, `protocol/samsung`, and `protocol/firetv` define the device-specific pairing and command implementations.
- `service` and `storage` manage connection state, the foreground service, and saved pairings.
- `ui` contains the Compose remote and device controls. Launcher artwork lives in `app/src/main/res`, and Play Store assets and instructions live in `release`.

## Verification

- Run `./gradlew assembleDebug` to build an installable debug APK.
- Run `./gradlew lintRelease bundleRelease` when changing release code, dependencies, the manifest, or packaging. The release bundle is unsigned unless an upload signing configuration is supplied.
- For protocol changes, check the new wire behavior and verify the affected TV model when available. Report protocol fixture results separately from physical-device results.

## Working conventions

- Keep device-specific behavior in its protocol implementation and surface device capabilities and connection failures to the UI. Display power, volume, and text entry can depend on the TV, connected equipment, and the active app.
- Preserve existing pairings and the application ID (`dev.signal.remote`) across app updates. Reuse saved credentials on reconnect and keep deliberate sleep and power actions separate from background retries.
- Keep PINs, tokens, private keys, signing passwords, local SDK configuration, and generated build outputs out of commits.
