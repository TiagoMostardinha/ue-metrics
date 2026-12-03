"""Tests for check_runs.py: python3 -m unittest discover -s scripts"""
import json
import pathlib
import tempfile
import unittest

import check_runs

EXAMPLES = pathlib.Path(__file__).resolve().parent.parent / "schema" / "v1" / "examples" / "valid"


def _rec(type_, seq, **extra):
    base = json.loads((EXAMPLES / {
        "run_start": "run_start.json", "radio": "radio.json", "test": "test_ok.json",
        "run_stop": "run_stop.json", "run_resume": "run_resume.json"}[type_]).read_text())
    base.update(seq=seq, run_id="ue01-20261203T174005Z", **extra)
    return base


class CheckRunsTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.dir = pathlib.Path(self.tmp.name) / "ue01-20261203T174005Z"
        self.dir.mkdir()
        self.file = self.dir / "phone.jsonl"

    def tearDown(self):
        self.tmp.cleanup()

    def write(self, records, tail=""):
        self.file.write_text("".join(json.dumps(r) + "\n" for r in records) + tail)

    def good(self):
        return [_rec("run_start", 1), _rec("radio", 2), _rec("test", 3), _rec("radio", 4),
                _rec("run_stop", 5, final_seq=5, counts={"tests": 1, "OK": 1})]

    def test_a_complete_run_passes(self):
        self.write(self.good())
        summary, problems = check_runs.check_file(self.file)
        self.assertEqual([], problems)
        self.assertIn("5 records, 1 tests", summary)

    def test_a_gap_in_seq_is_reported_with_the_missing_range(self):
        recs = self.good()
        del recs[1:3]
        recs[-1].update(final_seq=3)
        for i, r in enumerate(recs, 1):
            r["seq"] = i
        recs[1]["seq"] = 4
        recs[2]["seq"] = 5
        recs[2]["final_seq"] = 5
        self.write(recs)
        _, problems = check_runs.check_file(self.file)
        self.assertTrue(any("missing 2-3" in p for p in problems), problems)

    def test_a_cut_off_last_line_and_missing_run_stop_fail(self):
        recs = self.good()[:-1]
        self.write(recs, tail='{"v":1,"type":"radio","dev":"ue01","run_')
        _, problems = check_runs.check_file(self.file)
        self.assertTrue(any("cut off" in p for p in problems))
        self.assertTrue(any("not JSON" in p for p in problems))
        self.assertTrue(any("no run_stop" in p for p in problems))

    def test_test_count_mismatch_fails(self):
        recs = self.good()
        recs[-1]["counts"] = {"tests": 7}
        self.write(recs)
        _, problems = check_runs.check_file(self.file)
        self.assertTrue(any("counts 7 tests, file has 1" in p for p in problems))

    def test_a_resumed_run_is_complete(self):
        recs = self.good()
        recs.insert(3, _rec("run_resume", 4))
        for i, r in enumerate(recs, 1):
            r["seq"] = i
        recs[-1]["final_seq"] = len(recs)
        self.write(recs)
        summary, problems = check_runs.check_file(self.file)
        self.assertEqual([], problems)
        self.assertIn("1 resume(s)", summary)

    def test_main_exit_code(self):
        self.write(self.good())
        self.assertEqual(0, check_runs.main([str(self.dir.parent)]))
        self.write(self.good()[:-1])
        self.assertEqual(1, check_runs.main([str(self.dir.parent)]))


if __name__ == "__main__":
    unittest.main()
