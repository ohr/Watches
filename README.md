# Coach Stopwatch (Multi-Stopwatch Android App)

**Coach Stopwatch** is a practical, ad-free multi-stopwatch utility designed for coaches and trainers tracking multiple athletes simultaneously during races, training sessions, and time trials.

## Overview & Value Proposition

In fast-paced race environments, coaches need to measure precise timing for multiple athletes without navigating complex menus or dealing with touch response lag. **Coach Stopwatch** delivers a streamlined, high-reliability interface that allows seamlessly starting, stopping, split-timing, and resetting multiple stopwatches in parallel. With instant touch-down triggering, physical volume key shortcuts, smart focus prediction, local persistence and optional timing across several devices, it ensures timing accuracy and efficiency when every millisecond counts.

---

## Core Features

- **Multi-Stopwatch Grid**: Run and display multiple stopwatches concurrently on a single screen with clear layout, dynamic sizing, and individual names and colors per athlete.
- **Instant Touch-Down Control**: Start, Stop and Lap trigger on touch-down (`PointerEventType.Press`) rather than on release, eliminating release lag.
- **Hardware Volume Keys with Smart Focus**: Volume Up starts all watches, then records a lap for the highlighted watch. Volume Down stops it; when nothing is running, *holding* Volume Down resets all watches (a short press only shows a hint). Focus automatically moves to the watch expected to finish its next lap soonest, also across staggered starts.
- **Running Notification**: While a watch runs, a foreground service keeps timing alive in the background and shows an ongoing, silent notification with a live timer and Lap / Stop / Stop all actions. Can be switched off in the settings, or shown with normal importance (status bar icon, still silent).
- **Persistent Timing State**: Stopwatches, laps and run history survive app restarts and process death. After a device reboot, running watches are stopped with their duration estimated from wall-clock time.
- **Runs**: Timing is grouped into named runs to organize history and splits. Stop and Start continue the current run; a short Reset begins the next run.
- **Minimizing Watches**: Collapse a watch to its title row (with its time); minimized watches move to the end of the list and are skipped by the volume keys and the notification. Useful when several coaches share the athletes.
- **Long-Press Reset**: A short press on Reset clears the current time; a long press clears the full history.
- **Detail View, Sharing & CSV Export**: Per-stopwatch lap breakdown (with the station that took each time in shared watches); share results as text or CSV spreadsheet.
- **Backup Export & Import**: Export all stopwatches as a `*.watches.json` file and import it again via the in-app import or by opening the file from another app.
- **Shared Watches (optional)**: Several devices time the same athletes from different spots, e.g. start and 200 m on a track. One device hosts, the others join with a short code; no server or account needed. See below.
- **Localization**: English, German and French; integrates with the Android 13+ per-app language setting.
- **Theme & Text Scaling**: Material 3 with light/dark/system theme, optional dynamic colors and adjustable text size.
- **Accessibility**: All controls are labeled and operable with TalkBack and Switch Access (including the long-press actions); tile colors meet WCAG AA contrast.

---

## Shared Watches

Off by default; switch on "Shared watches" in the settings. When off, no session controls are shown and no network or nearby-device features are used.

- **Hosting and joining**: One device starts the connection as host and shows a code; the others join with that code. The code itself is never sent: the host advertises only a hash of it, host and client prove to each other that they know the code, and everything after that is encrypted (key exchange bound to the code), over Wi-Fi as well as Nearby. Data from other devices is checked and bounded (sizes, counts, text), and a device can only record times under its own name. Each device enters a station name (e.g. "Start", "200 m"), which is recorded with every time it takes. Joining replaces the client's watches with the host's.
- **Who may do what**: Every device may start, stop and take laps; when two devices start or stop the same watch, the earliest action wins. Only the host adds, edits or removes watches.
- **Clock sync**: Clients sync their clock with the host NTP-style (bursts of 16 pings, fastest quarter, drift estimate). Accuracy is about ±1 ms on Wi-Fi; via Bluetooth the round trip is about 50 ms, which the sync compensates for. Laps taken before a good sync are marked as provisional until they are corrected.
- **Transport**: Wi-Fi (local network, found via NSD) when available, otherwise Google Nearby Connections (Bluetooth / Wi-Fi Direct; requires Google Play Services). Messages stay below 30 KB.
- **Robust to lost connections**: Devices keep timing while out of range and exchange everything when they meet again. The session survives app restarts; a host that rebooted cannot continue (its clock was the reference) and tells returning clients that the session has ended.
- **Ending**: When the host ends the connection, the clients get a notice and leave; all devices keep their watches.
- **Permissions**: Local network access (Android 17), and for Nearby the Bluetooth, nearby Wi-Fi devices and location permissions; requested only when hosting or joining.

---

## Tech Stack

- **Language**: [Kotlin](https://kotlinlang.org/) with Coroutines and Flow
- **UI Framework**: [Jetpack Compose](https://developer.android.com/jetpack/compose) with [Material 3](https://m3.material.io/)
- **Architecture**: MVVM; a single process-wide `StopwatchViewModel` (owned by `WatchesApplication`) shared by the UI and the foreground service
- **Modules**: `:app` (phone app), `:wear` (Wear OS remote for the paired phone) and `:core` (stopwatch models, time formatting, clock sync, shared sessions, remote protocol), used by both
- **Persistence**: [Jetpack DataStore](https://developer.android.com/topic/libraries/architecture/datastore) with kotlinx.serialization JSON (separate stores for settings and timing state); the shared session is saved in its own file
- **Shared watches**: event-sourced timeline (`session/timeline`), clock sync (`session/sync`), JSON protocol (`session/protocol`), TCP/NSD and [Nearby Connections](https://developers.google.com/nearby/connections/overview) transports (`session/transport`)
- **Testing**: JUnit 5 unit tests (JVM); JUnit 4 + Compose UI instrumented tests (device/emulator)
- **CI/CD**: GitHub Actions workflow building the debug APK and running the unit tests

---

## Build & Run Instructions

### Prerequisites

- **JDK**: 17 or newer
- **Android Studio**: a version supporting Android Gradle Plugin 9.x
- **Android SDK**: compile SDK 37.1, target SDK 37 (Android 17), minimum SDK 30 (Android 11)

### Commands

Execute the following commands from the project root directory:

- **Assemble Debug Build**:
  ```bash
  ./gradlew assembleDebug
  ```
  *(Outputs `watches-debug.apk` in `app/build/outputs/apk/debug/`)*

- **Assemble Release Build** (minified with R8, signed with the key from `keystore.properties`):
  ```bash
  ./gradlew assembleRelease
  ```
  *(Outputs `watches-release.apk` in `app/build/outputs/apk/release/`; it cannot be installed over a debug build, since the signatures differ)*

- **Run Unit Tests**:
  ```bash
  ./gradlew testDebugUnitTest
  ```

- **Run Instrumented Tests** (requires a connected device or emulator; note that this installs and afterwards *uninstalls* the app, deleting its data on that device):
  ```bash
  ./gradlew connectedDebugAndroidTest
  ```

- **Install Debug APK to Connected Device/Emulator**:
  ```bash
  ./gradlew installDebug
  ```

### Versioning

`versionCode` is derived from the number of commits (`git rev-list --count HEAD`), so builds from later commits always install over earlier ones. `versionName` is set manually in `app/build.gradle.kts`. CI checks out the full history for this reason.

### Release Notes for Google Play

The foreground service uses the `specialUse` type (there is no dedicated stopwatch type), which requires a short justification in the Play Console. Language splits are disabled in the app bundle so that the in-app language picker works for all bundled languages.

---

## License & Contributing

### License
This project is open-source software licensed under the **GNU General Public License v3.0 (GPLv3)**. See the [LICENSE](LICENSE) file for details.

### Contributing
Contributions, bug reports, and feature requests are welcome. Feel free to open an issue or submit a pull request!
