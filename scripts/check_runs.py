#!/usr/bin/env python3
"""Check pulled run files: python3 scripts/check_runs.py <runs-dir-or-phone.jsonl>...

For every runs/<run_id>/phone.jsonl it checks that:
  - every line is a JSON object with the schema v1 envelope and a known record type,
  - all records belong to that run and seq goes 1..N with no gaps or repeats,
  - the first record is run_start and the last is run_stop with final_seq == N,
  - run_stop's "tests" count matches the number of test records.
If the `jsonschema` package is installed, every line is also validated against
schema/v1/record.schema.json. Prints one line per run; exits 1 if any run fails.
Only the standard library is required.
"""
import json
import pathlib
import sys

ENVELOPE = ("v", "type", "dev", "run_id", "seq", "ts", "mono_ms", "boot_id")
TYPES = {"run_start", "iv", "test", "radio", "gps", "event", "run_stop", "run_resume"}
SCHEMA = pathlib.Path(__file__).resolve().parent.parent / "schema" / "v1" / "record.schema.json"


def _schema_validator():
    try:
        import jsonschema  # optional
    except ImportError:
        return None
    return jsonschema.Draft202012Validator(json.loads(SCHEMA.read_text()))


def check_file(path, validator=None):
    """Returns (summary, problems) for one phone.jsonl."""
    path = pathlib.Path(path)
    problems = []
    records = []
    raw = path.read_bytes()
    if raw and not raw.endswith(b"\n"):
        problems.append("last line is cut off (no newline at end of file)")
    for n, line in enumerate(raw.decode("utf-8", errors="replace").splitlines(), 1):
        if not line.strip():
            continue
        try:
            r = json.loads(line)
        except ValueError:
            problems.append(f"line {n}: not JSON")
            continue
        if not isinstance(r, dict) or any(k not in r for k in ENVELOPE):
            problems.append(f"line {n}: missing envelope fields")
            continue
        if r["v"] != 1 or r["type"] not in TYPES:
            problems.append(f"line {n}: unknown version/type {r['v']}/{r['type']}")
            continue
        if validator is not None:
            errs = sorted(validator.iter_errors(r), key=lambda e: e.path)
            if errs:
                problems.append(f"line {n}: schema: {errs[0].message}")
        records.append(r)

    if not records:
        return "empty", problems + ["no records"]

    run_ids = {r["run_id"] for r in records}
    if len(run_ids) > 1:
        problems.append(f"records from {len(run_ids)} runs in one file")
    expected_id = path.parent.name
    if expected_id not in run_ids:
        problems.append(f"folder {expected_id} does not match run_id {sorted(run_ids)[0]}")

    seqs = [r["seq"] for r in records]
    expected = list(range(1, len(seqs) + 1))
    if seqs != expected:
        missing = sorted(set(range(1, max(seqs) + 1)) - set(seqs))
        dupes = sorted({s for s in seqs if seqs.count(s) > 1})
        detail = []
        if missing:
            detail.append(f"missing {_ranges(missing)}")
        if dupes:
            detail.append(f"repeated {_ranges(dupes)}")
        if not detail:
            detail.append("out of order")
        problems.append("seq not 1..N: " + ", ".join(detail))

    if records[0]["type"] != "run_start":
        problems.append("first record is not run_start")
    last = records[-1]
    tests = [r for r in records if r["type"] == "test"]
    if last["type"] != "run_stop":
        problems.append("run has no run_stop (still running, or the app was killed)")
    else:
        if last.get("final_seq") != last["seq"]:
            problems.append("run_stop.final_seq does not match its seq")
        if last.get("counts", {}).get("tests") != len(tests):
            problems.append(f"run_stop counts {last.get('counts', {}).get('tests')} tests, file has {len(tests)}")

    outcomes = {}
    for t in tests:
        outcomes[t.get("outcome")] = outcomes.get(t.get("outcome"), 0) + 1
    resumes = sum(1 for r in records if r["type"] == "run_resume")
    summary = (f"{len(records)} records, {len(tests)} tests"
               + (f", {resumes} resume(s)" if resumes else "")
               + ("" if not outcomes else " (" + ", ".join(f"{k} {v}" for k, v in sorted(outcomes.items())) + ")"))
    return summary, problems


def _ranges(nums):
    out, start, prev = [], None, None
    for x in nums:
        if start is None:
            start = prev = x
        elif x == prev + 1:
            prev = x
        else:
            out.append(f"{start}" if start == prev else f"{start}-{prev}")
            start = prev = x
    out.append(f"{start}" if start == prev else f"{start}-{prev}")
    return ",".join(out[:10]) + ("…" if len(out) > 10 else "")


def find_files(args):
    for a in args:
        p = pathlib.Path(a)
        if p.is_file():
            yield p
        else:
            yield from sorted(p.glob("**/phone.jsonl"))


def main(argv):
    if not argv:
        print(__doc__.strip().splitlines()[0], file=sys.stderr)
        return 2
    validator = _schema_validator()
    files = list(find_files(argv))
    if not files:
        print("no phone.jsonl files found", file=sys.stderr)
        return 1
    failed = 0
    for f in files:
        summary, problems = check_file(f, validator)
        status = "OK  " if not problems else "FAIL"
        print(f"{status} {f.parent.name}: {summary}")
        for p in problems:
            print(f"     - {p}")
        failed += bool(problems)
    if validator is None:
        print("(jsonschema not installed: checked envelope and seq only, not the full schema)")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
