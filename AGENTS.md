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
- The build makes two apps from one source tree: the `akremote` flavor keeps `dev.signal.remote`, and the `tvcontroller` flavor uses `dev.signal.tvcontroller`. Both can be installed together. Do not change an existing application ID, or Android treats the update as a different app.
- Reuse saved credentials on reconnect and keep deliberate sleep and power actions separate from background retries.
- Keep PINs, tokens, private keys, signing passwords, local SDK configuration, and generated build outputs out of commits.

## Security rule for outside code

- Never paste code from the internet (Google, Stack Overflow, snippets, AI answers) straight into the project. Read every line first. Remove hidden network calls, obfuscated strings, extra permissions, analytics SDKs, and dynamic code loading. Then run `./gradlew guardSource guardApkRelease` and commit only when both tasks pass.
- A build APK goes to the user only after `guardSource` and `guardApkRelease` pass on that exact build.
- The guard also fails on a copied-code mark (Stack Overflow, a gist, an AI chat link, a foreign licence header), a long base64 blob, or a tracker host inside the APK. Read the flagged block, remove what you did not write, then run the guards again.
