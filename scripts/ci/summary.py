#!/usr/bin/env python3
"""Prints a Markdown summary of the Maven run: tests per module and JaCoCo coverage.

Reads target/surefire-reports, target/failsafe-reports and target/site/jacoco/jacoco.csv under the
repository root. Maven's own exit code and gates decide the build; this script does not mask them. It
exits 1 (and prints a WARNING plus a `::error::` annotation on stderr) when a module reports no tests,
the reports contain failures or errors, or any test was skipped (EXPECTED_SKIPPED), so a suspicious run
is never shown as clean.
Usage: python3 scripts/ci/summary.py >> "$GITHUB_STEP_SUMMARY"
"""
import csv
import pathlib
import sys
import xml.etree.ElementTree as ET
from collections import defaultdict

ROOT = pathlib.Path(__file__).resolve().parents[2]
EXPECTED_MODULES = ("services/catalog-service", "services/booking-service", "services/notification-service")
# No @Disabled, assume*/Assumptions or conditional annotations exist in the tests (checked with git grep), and the
# Testcontainers start unconditionally, so without Docker the tests fail instead of being skipped. Any skip is a surprise.
EXPECTED_SKIPPED = 0


def module_of(path: pathlib.Path) -> str:
    parts = path.relative_to(ROOT).parts
    return "/".join(parts[: parts.index("target")])


def test_totals():
    totals = defaultdict(lambda: [0, 0, 0, 0])  # tests, failures, errors, skipped
    for kind in ("surefire-reports", "failsafe-reports"):
        for report in ROOT.glob(f"**/target/{kind}/TEST-*.xml"):
            suite = ET.parse(report).getroot()
            row = totals[module_of(report)]
            for i, attr in enumerate(("tests", "failures", "errors", "skipped")):
                row[i] += int(suite.get(attr, 0))
    return totals


def coverage():
    rows = {}
    for report in ROOT.glob("**/target/site/jacoco/jacoco.csv"):
        groups = defaultdict(lambda: [0, 0])  # missed, covered lines
        with report.open(newline="", encoding="utf-8") as handle:
            for record in csv.DictReader(handle):
                package = record["PACKAGE"]
                layer = "domain" if ".domain" in package else "application" if ".application" in package else "other"
                for key in (layer, "total"):
                    groups[key][0] += int(record["LINE_MISSED"])
                    groups[key][1] += int(record["LINE_COVERED"])
        rows[module_of(report)] = groups
    return rows


def pct(pair):
    missed, covered = pair
    return f"{100 * covered / (missed + covered):.1f} %" if missed + covered else "n/a"


def main() -> int:
    totals = test_totals()
    print("## Tests")
    print("| Module | Tests | Failures | Errors | Skipped |\n|---|---:|---:|---:|---:|")
    grand = [0, 0, 0, 0]
    for module, row in sorted(totals.items()):
        print(f"| {module} | " + " | ".join(map(str, row)) + " |")
        grand = [a + b for a, b in zip(grand, row)]
    print("| **Total** | " + " | ".join(f"**{n}**" for n in grand) + " |")
    print("\n## Line coverage (JaCoCo)")
    print("| Module | Domain | Application | Total |\n|---|---:|---:|---:|")
    for module, groups in sorted(coverage().items()):
        print(f"| {module} | {pct(groups['domain'])} | {pct(groups['application'])} | {pct(groups['total'])} |")

    problems = []
    empty = [m for m in EXPECTED_MODULES if totals.get(m, [0])[0] == 0]
    if grand[0] == 0:
        problems.append("No test reports were found: a build that ran no tests proves nothing.")
    elif empty:
        problems.append("No tests reported for: " + ", ".join(empty))
    if grand[1] + grand[2] > 0:
        problems.append(f"The reports contain {grand[1]} failure(s) and {grand[2]} error(s).")
    if grand[3] > EXPECTED_SKIPPED:
        problems.append(
            f"{grand[3]} test(s) were skipped (expected {EXPECTED_SKIPPED}): the codebase has no @Disabled or "
            "assumptions, so a skip means a test silently did not run."
        )
    for problem in problems:
        print(f"\n> **WARNING:** {problem}")
        # stdout feeds the step summary; the annotation has to reach the log, so it goes to stderr.
        print(f"::error::{problem}", file=sys.stderr)
    return 1 if problems else 0


if __name__ == "__main__":
    raise SystemExit(main())
