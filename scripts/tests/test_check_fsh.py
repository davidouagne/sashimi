"""Tests for scripts/check-fsh.py, with stand-ins for the runner jar and SUSHI.

Run from the repository root: python -m unittest discover -s scripts/tests
"""
import importlib.util
from pathlib import Path
import sys
import tempfile
import unittest
from unittest import mock

SCRIPT = Path(__file__).resolve().parents[1] / "check-fsh.py"
spec = importlib.util.spec_from_file_location("check_fsh", SCRIPT)
check_fsh = importlib.util.module_from_spec(spec)
spec.loader.exec_module(check_fsh)

# Copies the input as FSH, so that each fixture's text drives the SUSHI stand-in.
TRANSCRIBE = """
import pathlib, sys
source = pathlib.Path(sys.argv[sys.argv.index("-i") + 1]).read_text()
output = pathlib.Path(sys.argv[sys.argv.index("-o") + 1])
assert "--stub-missing-targets" in sys.argv
if "ORACLE" in source:
    assert sys.argv[sys.argv.index("--dialect") + 1] == "ORACLE"
if "REJECTED" in source:
    sys.exit("SQL statement skipped")
if "NOTHING" not in source:
    (output / "model.fsh").write_text(source)
"""

# Prints SUSHI's own summary line. MANY mimics an exit code that wraps around to 0.
SUSHI = """
import pathlib, sys, time
if sys.argv[1:] == ["--version"]:
    print("SUSHI v9.9.9 (implements FHIR Shorthand specification v3.0.0)")
    sys.exit()
project = pathlib.Path(sys.argv[2])
assert (project / "sushi-config.yaml").is_file()
source = (project / "input/fsh/model.fsh").read_text()
if "HANG" in source:
    time.sleep(30)
if "CRASH" in source:
    sys.exit()
errors = 256 if "MANY" in source else source.count("BAD")
warnings = source.count("ODD")
for _ in range(source.count("BAD")):
    print("error No definition for the type\\n  File: model.fsh\\n  Line: 3")
for _ in range(warnings):
    print("warn  Something odd\\n  File: model.fsh")
print(f"| Fishy.   {errors} Error{'s' * (errors != 1)}      {warnings} Warning{'s' * (warnings != 1)} |")
sys.exit(errors % 256)
"""


class CheckFshTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.fixtures = self.root / "fixtures"
        self.fixtures.mkdir()

    def check(self, **fixtures):
        """Check one fixture per keyword; return (passed, report)."""
        for name, sql in fixtures.items():
            (self.fixtures / name).mkdir()
            (self.fixtures / name / "input.sql").write_text(sql)
        commands = []
        for name, code in (("transcribe", TRANSCRIBE), ("sushi", SUSHI)):
            (self.root / f"{name}.py").write_text(code)
            commands.append([sys.executable, str(self.root / f"{name}.py")])
        return check_fsh.check(self.fixtures, *commands)

    def test_passes_when_every_fixture_compiles(self):
        passed, report = self.check(one="fine", two="fine")
        self.assertTrue(passed, report)
        self.assertIn("SUSHI v9.9.9", report)
        self.assertIn("one", report)
        self.assertIn("two", report)

    def test_a_fixture_can_name_its_dialect(self):
        (self.fixtures / "typed").mkdir()
        (self.fixtures / "typed" / "input.sql").write_text("ORACLE")
        self.assertFalse(self.check()[0])
        (self.fixtures / "typed" / "dialect.txt").write_text("ORACLE\n")
        self.assertTrue(self.check()[0])

    def test_one_error_fails_and_is_reported_with_its_location(self):
        passed, report = self.check(broken="BAD", fine="fine")
        self.assertFalse(passed)
        self.assertIn("No definition for the type", report)
        self.assertIn("Line: 3", report)

    def test_warnings_are_listed_without_failing(self):
        passed, report = self.check(odd="ODD")
        self.assertTrue(passed, report)
        self.assertIn("Something odd", report)

    def test_errors_fail_even_with_a_zero_exit_code(self):
        self.assertFalse(self.check(many="MANY")[0])

    def test_missing_sushi_summary_fails(self):
        self.assertFalse(self.check(crash="CRASH")[0])

    def test_a_hung_command_fails_its_fixture_and_keeps_the_report(self):
        with mock.patch.object(check_fsh, "TIMEOUT", 3):
            passed, report = self.check(fine="fine", hung="HANG")
        self.assertFalse(passed)
        self.assertIn("| fine | pass |", report)
        self.assertIn("timed out after 3 seconds", report)

    def test_rejected_ddl_fails(self):
        passed, report = self.check(rejected="REJECTED")
        self.assertFalse(passed)
        self.assertIn("SQL statement skipped", report)

    def test_ddl_without_output_fails(self):
        self.assertFalse(self.check(empty="NOTHING")[0])

    def test_no_fixture_fails(self):
        self.assertFalse(self.check()[0])


if __name__ == "__main__":
    unittest.main()
