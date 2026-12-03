# ue-metrics

Android probe (`ulr`) that measures the maximum UL and DL throughput a phone gets on a private 5G SA cell during coverage walks. While a run is active it repeats short iperf3 TCP tests (UL 4 s, then DL 3 s by default) and samples NR radio and GPS at 1 Hz.

- The app's screen shows the values live while you walk.
- Every record is appended to a JSONL file on the phone, numbered by a gap-free `seq`. That file is the complete record of the run; nothing is sent over the network except the iperf3 tests.
- After you stop a run, copy the files off the phone with `adb pull`.
- Every test slot gets exactly one outcome code, so coverage loss can be told apart from failed tests.

## Layout

| Path | What |
|---|---|
| `core/` | Pure Kotlin/JVM module: record schema, iperf3 `--json-stream` parser, outcome codes, run journal, scheduler. No Android dependencies, so it is unit-tested on the JVM. |
| `app/` | Android app (`pt.ulr.probe`), built for one phone: Nothing A059P, Android 16 (minSdk 36), arm64. Ships iperf 3.20 as `libiperf3.so` (arm64, taken from npua). |
| `schema/v1/` | Record JSON Schema and example records, for anything that reads the pulled files. |
| `fixtures/` | Captured iperf3 outputs used by the parser tests. |

## Building

The Nix dev shell provides the JDK and the Android SDK (platform 36, build-tools 36.0.0, adb). The Android SDK license is accepted in `flake.nix`.

```bash
nix develop
./gradlew :core:test :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
scripts/device-prep.sh            # once per phone: permissions, Doze whitelist, Wi-Fi off
```

## After a walk

Press Stop in the app, then on the computer:

```bash
scripts/pull-runs.sh runs/        # adb pull every run, then check each file
```

Each `runs/<run_id>/phone.jsonl` is checked: valid records, `seq` 1..N with no gaps, starts with
`run_start`, ends with `run_stop`. Install `jsonschema` (`pip install jsonschema`) to also validate
every line against `schema/v1/record.schema.json`.

## Tests

```bash
nix develop --command ./gradlew :core:test :app:assembleDebug
python3 -m unittest discover -s scripts
```
