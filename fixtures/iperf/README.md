# iperf3 `--json-stream` fixtures

**These are hand-written stand-ins** in the iperf3 3.17+ `--json-stream` format (one `{"event": ..., "data": ...}` object per line), modelled on iperf3 3.20 output. Replace them with real captures from the phone's `libiperf3.so` and the box's iperf3 during the first-use static test, and record the iperf3 version in the file name or here.

| File | Case |
|---|---|
| `ul_ok.jsonl` | UL `-t 4 -O 1`, complete, with `server_output_json` from `--get-server-output` |
| `dl_ok.jsonl` | DL `-R -t 3 -O 1`, complete |
| `ul_truncated_midline.jsonl` | Output cut in the middle of a line (process killed / radio lost) |
| `ul_no_end_stall.jsonl` | No `end` event; last two intervals carry zero bytes |
| `dl_error_mid.jsonl` | `error` event after one interval (control connection timed out) |
| `empty_hang.jsonl` | No output at all (hang, killed by watchdog) |
| `server_busy.jsonl` | "the server is busy running a test" |
| `connect_refused.jsonl` | Connection refused (no server on the port) |
| `connect_timeout.jsonl` | Connection timed out (no route / data session down) |
| `ul_trailing_sliver.jsonl` | Complete UL test with a 0.03 s final interval carrying 12 kB |
| `ul_trailing_zero_sliver.jsonl` | Complete UL test with a 0.03 s final interval carrying 0 bytes |
| `ul_real_text_server.jsonl` | **Real capture** (phone iperf 3.20 → 172.17.0.1:5202, 2026-12-03): UL `-t 2 -O 1` with `--get-server-output` against a server run without `-J`, so the server report arrives as `server_output_text` |
| `ul_noise_line.jsonl` | A non-JSON line mixed into the stream |
