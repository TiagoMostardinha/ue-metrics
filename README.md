# ue-metrics

Android probe (`ulr`) that measures the maximum UL and DL throughput a phone gets on a private 5G SA cell during coverage walks. While a run is active it repeats short iperf3 TCP tests (UL 4 s, then DL 3 s by default) and samples NR radio and GPS at 1 Hz.

- Every record goes first to an append-only JSONL file on the phone, numbered by a gap-free `seq`. That file is the complete record of the run.
- Each record is also published best-effort over MQTT (`ulr/v1/{dev}/…`) for live viewing on the box.
- Every test slot gets exactly one outcome code, so coverage loss can be told apart from failed tests.

## Layout

| Path | What |
|---|---|
| `core/` | Pure Kotlin/JVM module: record schema, iperf3 `--json-stream` parser, outcome codes, run journal, scheduler. No Android dependencies, so it is unit-tested on the JVM. |
| `app/` | Android app (added with the Android stories). |
| `schema/v1/` | Record JSON Schema and example records shared with the box tool. |
| `fixtures/` | Captured iperf3 outputs used by the parser tests. |

## Building

The dev shell provides the JDK (NixOS):

```bash
nix develop
./gradlew :core:test
```
