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
expected = {(case, i, v) for case in ("single", "split", "slow") for i in range(3) for v in (18, 19)}
assert len(data) == len(expected) and {tuple(row[:3]) for row in data} == expected
with (Path(os.environ["RUNNER_TEMP"]) / "home-comparison.csv").open("w", newline="") as output:
    writer = csv.writer(output)
    writer.writerow(["scenario", "iteration", "beta", "first_ms", "initial_ms", "initial_rows", "total_ms", "requests"])
    writer.writerows(data)
with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as summary:
    print("### Home scheduler comparison · shared local transport, median of three runs", file=summary)
    print("| Scenario | Beta | First row (ms) | Initial load (ms) | Initial rows | All rows (ms) | Requests |", file=summary)
    print("|---|---|---|---|---|---|---|", file=summary)
    for name in ("single", "split", "slow"):
        for version in (18, 19):
            rows = [row for row in data if row[0] == name and row[2] == version]
            metrics = [median(col) for col in list(zip(*rows))[3:]]
            assert metrics[2] == (metrics[4] if version == 18 else 4)
            print("", name, version, *metrics, "", sep=" | ", file=summary)
            print(f"::notice title=Home comparison::{name} beta.{version} first/initial/rows/full/requests {metrics}")
