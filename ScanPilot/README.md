# ScanPilot — ELM327 OBD2 diagnostics for Android (and Windows 11)

Kotlin Multiplatform app: one shared core + one shared Compose UI, with thin Android and Windows layers.

| | |
|---|---|
| **Read / clear codes** | Stored, pending and permanent engine codes (modes 03/07/0A), clear (04), freeze frame, readiness monitors |
| **Live data** | Gauges, graphs, CSV logging, trip computer (instant/average L/100 km or mpg), multi-PID requests for speed |
| **Vehicle info** | VIN, calibration IDs, ECU names, protocol, battery voltage |
| **Modules** | Scan 11-bit / 29-bit addresses, read identification, read and clear module fault codes (UDS 19/14, KWP 18/14) |
| **Make-specific** | Honda, Toyota, Nissan, Generic and Demo profiles (JSON). Coding features, actions (door lock/unlock, actuator tests), service notes |
| **Discovery tools** | DID Explorer (snapshot → change a setting in the car's menu → snapshot → diff → save as a feature), raw terminal, CAN bus monitor |
| **Demo mode** | Built-in simulated ELM327 + car, so every screen can be tried without a vehicle |

## Building the APK

**GitHub (no local setup):** push this folder to a GitHub repo. The workflow in `.github/workflows/build.yml`
runs the core tests, then builds `ScanPilot-android-apk` (debug + release APK) and a Windows `.msi`.
Download them from the workflow run's **Artifacts** section.

**Android Studio:** open the folder (Ladybug or newer, JDK 17). Then pick **Build → Build App Bundle(s)/APK(s) → Build APK(s)**,
or from a terminal:

```
./gradlew :composeApp:assembleDebug        # → composeApp/build/outputs/apk/debug/composeApp-debug.apk
./gradlew :core:desktopTest                # core tests against the simulator
```

Install it with `adb install composeApp-debug.apk`, or copy the APK to the phone and allow "install unknown apps".
Minimum Android 8.0 (API 26).

**Windows 11 version** (same source):

```
gradlew.bat :composeApp:run                # run it
gradlew.bat :composeApp:packageMsi         # installer → composeApp/build/compose/binaries/main/msi/
```

On Windows, pair the Bluetooth ELM327 in *Settings → Bluetooth*. It appears as an **outgoing COM port**
(*More Bluetooth settings → COM Ports*). Pick that port in the app. USB adapters show up as COM ports too.

## Using it with a 2016 Honda Accord

1. Pair the ELM327 in Android Bluetooth settings (PIN is usually `1234` or `0000`).
2. Ignition ON, then open ScanPilot → **Connect** → pick the adapter. If auto-detect is slow, set protocol **6 (CAN 11-bit 500k)**.
3. The Honda profile is picked automatically from the VIN (`1HG…`, `2HG…`, `JHM…`).
4. **Vehicle → Module scan → 29-bit** shows which Honda modules your adapter can reach.
5. **Features** shows the Honda notes. Most 9th-gen Accord customizations (door lock modes, auto lock/unlock, light timers, relock timer)
   are in the car's own *Settings → Vehicle* menu. Maintenance Minder reset and TPMS calibration are done from the dash as well.
6. To control a setting from the app: **Tools → DID Explorer** on a body module → snapshot A → change that one setting in the
   car → snapshot B → **Save as feature**. With Advanced mode on, you can then switch it from **Features**.

## Safety policy (enforced in code, `core/.../coding/WriteGuard.kt`)

* Writes only go to modules categorised **body / comfort / infotainment**. Engine, transmission, ABS/VSA, steering, radar/camera (ADAS),
  airbag, immobiliser and gateway modules are **read-only**. Standard powertrain addresses (7E0–7E7, 18DA00F1–18DA1FF1) are always treated
  as powertrain, whatever a profile file says.
* Allowed services: write DID (2E), write local ID (3B), I/O control (2F), routine (31), default/extended session, tester present,
  clear DTCs. **Never sent:** programming session, ECU reset, security access, communication control, DTC-setting control, memory writes, flashing.
* The vehicle must read **0 km/h** from the engine ECU. Coding writes also need **engine off** (RPM 0). If either can't be read, the write is refused.
* The original data is **backed up** before every coding write, then read back to verify. Restore it from *Features → Backups*.
* Actions always run their `restore` steps (return control to the module) and leave the extended session, even after an error or cancel.
* Community / experimental definitions are read-only until **Advanced mode** is switched on.
* Clearing engine codes resets readiness monitors (the app warns first).

### Why there are no pre-made Honda/Toyota/Nissan coding bytes

The exact identifiers and bit positions for coding, and the body-module actuator commands for lock/unlock, aren't officially published.
They also vary by model and year. Shipping guessed bytes that get written to a body module is exactly the risk this app is built to avoid.
Instead, the profiles have:
* the module address maps (Honda from openpilot's firmware-query list; Toyota/Nissan from community tools), marked "community — verify",
* the DID Explorer workflow, which finds the real location on *your* car using read-only requests,
* the JSON format to add verified features and actions (`profiles/*.json`, or *Settings → My definitions*).

The **Demo** profile shows complete working examples of both a coding feature and lock/unlock actions.

## Adapter notes

* Cheap "v1.5"/"v2.1" clones often lack `AT CEA` (extended addressing). Toyota body ECUs need it, so the app reports when it's missing.
  OBDLink, Vgate iCar Pro, or a genuine PIC18F25K80-based clone work best.
* Bus monitor on clones overflows ("BUFFER FULL") on busy buses. Set a filter ID + mask.

## Project layout

```
core/                       Pure Kotlin, no UI (shared by Android and Windows)
  elm/                      ELM327 driver, ISO-TP parser, protocol handling
  obd/                      J1979 services, PID formulas, DTC decoding + descriptions
  uds/                      ISO 14229 / KWP2000 client, negative-response decoding
  profile/                  JSON vehicle profiles (BundledProfiles.kt is generated)
  coding/                   WriteGuard, CodingEngine (backup/verify/restore), actions
  live/                     Live data polling, trip computer, CSV sink interface
  scan/                     Module scanner, DID Explorer
  sim/                      ELM327 + car simulator (demo mode and tests)
  jvmSharedMain/            Stream + TCP (Wi-Fi) transports
composeApp/
  commonMain/               AppController + all Compose screens (shared UI)
  androidMain/              Bluetooth SPP transport, permissions, file sharing
  desktopMain/              Windows entry point, COM-port transport (jSerialComm)
profiles/                   Editable profile JSON → run tools/gen_profiles.py after editing
```

## Adding a definition

```json
{
  "id": "auto_lock", "name": "Auto door lock", "module": "body",
  "read": "22XXXX", "writePrefix": "2EXXXX", "session": "03",
  "byte": 0, "mask": "03",
  "options": [ { "label": "Off", "value": "00" }, { "label": "On", "value": "01" } ],
  "confidence": "experimental"
}
```

Hex strings are used for byte values (`"03"`), and plain JSON numbers for indexes (`"byte": 0`).
Live-data PIDs use the formula language: `A`–`H` are data bytes, plus `+ - * / % & | ^ << >>`, `signed8()`, `signed16()` and `bit(x,n)`.
