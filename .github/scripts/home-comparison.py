"""Read only numeric probe output, never the full network test log."""
import csv
import os
from pathlib import Path
from statistics import median
from xml.etree import ElementTree

report, = Path("composeApp/build/test-results").glob("**/TEST-*.HomeComparisonTest.xml")
data = []
for line in ElementTree.parse(report).findtext("system-out", "").splitlines():
    if line.startswith("HOME_PAIR "):
        name, *values = line.removeprefix("HOME_PAIR ").strip().split(",")
        data.append([name, *map(int, values)])
expected = {(case, i, v) for case in ("single", "split", "slow", "busy") for i in range(3) for v in (188, 189)}
assert len(data) == len(expected) and {tuple(row[:3]) for row in data} == expected
with (Path(os.environ["RUNNER_TEMP"]) / "home-comparison.csv").open("w", newline="") as output:
    writer = csv.writer(output)
    writer.writerow(["scenario", "iteration", "version_code", "first_ms", "initial_ms", "initial_rows", "total_ms", "requests", "other_origin_ms"])
    writer.writerows(data)
with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as summary:
    print("### Home scheduler comparison · shared local transport, median of three runs", file=summary)
    print("| Scenario | Version code | First row (ms) | Initial load (ms) | Initial rows | All rows (ms) | Requests | First from B (ms) |", file=summary)
    print("|---|---|---|---|---|---|---|---|", file=summary)
    for name in ("single", "split", "slow", "busy"):
        for version in (188, 189):
            rows = [row for row in data if row[0] == name and row[2] == version]
            metrics = [median(col) for col in list(zip(*rows))[3:]]
            assert metrics[2] == 4
            assert all((row[-1] >= 0) == (name == "busy") for row in rows)
            print("", name, version, *metrics, "", sep=" | ", file=summary)
            print(f"::notice title=Home comparison::{name} build {version} first/initial/rows/full/requests/other {metrics}")
