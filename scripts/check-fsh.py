"""Compile the FSH that the runner jar generates from each fixture with SUSHI.

Each fixture gets its own SUSHI project, because fixtures reuse the same Ids.
Any error fails the check; warnings are only listed (ADR-0003 §1).
"""
import argparse
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
FIXTURES = ROOT / "src/test/resources/fixtures"
CONFIG = "canonical: https://example.org/sashimi\nfhirVersion: 4.0.1\nFSHOnly: true\nversion: 0.0.0\n"
SUMMARY = re.compile(r"(\d+) Errors?\s+(\d+) Warnings?")
MESSAGE = re.compile(r"^(?:error|warn) .*(?:\n +(?:File|Line).*)*", re.MULTILINE)
WORKERS = 4
TIMEOUT = 300  # seconds, per command
TIMED_OUT = 124  # same exit code as the timeout command


@dataclass
class Result:
    fixture: str
    errors: int | None = None  # None: SUSHI gave no result
    warnings: int = 0
    details: str = ""

    @property
    def passed(self):
        return self.errors == 0


def run(command, *args):
    """Return the exit code and the combined output. A timeout counts as a failed command."""
    try:
        process = subprocess.run([*command, *map(str, args)], stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                 encoding="utf-8", errors="replace", timeout=TIMEOUT)
    except subprocess.TimeoutExpired:
        return TIMED_OUT, f"timed out after {TIMEOUT} seconds"
    return process.returncode, process.stdout


def check_fixture(fixture, transcribe, sushi):
    with tempfile.TemporaryDirectory() as tmp:
        project = Path(tmp)
        output = project / "input/fsh"
        output.mkdir(parents=True)
        (project / "sushi-config.yaml").write_text(CONFIG, encoding="utf-8")
        dialect = fixture / "dialect.txt"
        options = ["--dialect", dialect.read_text(encoding="utf-8").strip()] if dialect.exists() else []
        code, log = run(transcribe, "-i", fixture / "input.sql", "-o", output, "--stub-missing-targets", *options)
        if code != 0:
            return Result(fixture.name, details=f"transcribe failed with exit code {code}\n{log}")
        # SUSHI accepts an empty project, so it would not notice.
        if not any(output.glob("*.fsh")):
            return Result(fixture.name, details=f"transcribe generated no FSH\n{log}")
        code, log = run(sushi, "build", project)
        # The exit code is the error count, which wraps around at 256: trust the summary first.
        summary = SUMMARY.search(log)
        if not summary or (code != 0 and summary[1] == "0"):
            return Result(fixture.name, details=f"SUSHI stopped with exit code {code}\n{log}")
        messages = "\n".join(MESSAGE.findall(log)).replace(f"{project}{os.sep}", "")
        return Result(fixture.name, int(summary[1]), int(summary[2]), messages)


def check(fixtures, transcribe, sushi):
    """Check every fixture; return whether all passed, and a Markdown report."""
    cases = sorted(path.parent for path in fixtures.glob("*/input.sql"))
    if not cases:
        return False, f"No fixture found in {fixtures}\n"
    code, version = run(sushi, "--version")
    if code != 0:
        return False, f"SUSHI does not start (exit code {code})\n{version}\n"
    # The first run alone fills the shared FHIR package cache; parallel downloads could clash.
    results = [check_fixture(cases[0], transcribe, sushi)]
    with ThreadPoolExecutor(WORKERS) as pool:
        results += pool.map(lambda case: check_fixture(case, transcribe, sushi), cases[1:])
    return all(result.passed for result in results), render(version.strip().splitlines()[-1], results)


def render(version, results):
    lines = [f"### FSH compiled with {version}", "", "| Fixture | Result | Errors | Warnings |", "|---|---|---|---|"]
    for result in results:
        errors = "?" if result.errors is None else result.errors
        lines.append(f"| {result.fixture} | {'pass' if result.passed else '**fail**'} | {errors} | {result.warnings} |")
    for result in results:
        if result.details:
            lines += ["", f"#### {result.fixture}", "", "```text", result.details.strip(), "```"]
    return "\n".join(lines) + "\n"


def executable(name):
    """Resolve the full path: on Windows, npx is a .cmd file that subprocess does not find by name."""
    path = shutil.which(name)
    if not path:
        sys.exit(f"{name} is not installed")
    return path


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jar", type=Path, help="Sashimi runner jar")
    args = parser.parse_args()
    if not args.jar.is_file():
        parser.error(f"no such jar: {args.jar}")
    passed, report = check(
        FIXTURES,
        [executable("java"), "-jar", str(args.jar), "transcribe"],
        [executable("npx"), "--yes", "fsh-sushi@latest"],
    )
    sys.stdout.reconfigure(encoding="utf-8")
    print(report)
    if summary := os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(summary, "a", encoding="utf-8") as file:
            file.write(report)
    return 0 if passed else 1


if __name__ == "__main__":
    sys.exit(main())
