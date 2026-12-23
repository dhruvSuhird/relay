#!/usr/bin/env bash
# Prints the coverage of each module as a Markdown table. Run ./mvnw verify first.
set -euo pipefail
cd "$(dirname "$0")/.."

echo "| Module | Lines | Branches |"
echo "| --- | --- | --- |"
# Columns: 2 package, 6 and 7 branches missed and covered, 8 and 9 lines missed and covered.
awk -F, '
  function percent(covered, missed) {
    return covered + missed == 0 ? "–" : sprintf("%.0f%%", 100 * covered / (covered + missed))
  }
  NR > 1 && $2 != "dev.relay" {
    split($2, name, "."); module = name[3]
    branchesMissed[module] += $6; branches[module] += $7; missed[module] += $8; lines[module] += $9
  }
  END {
    for (m in lines)
      printf "| `%s` | %s | %s |\n", m, percent(lines[m], missed[m]), percent(branches[m], branchesMissed[m])
  }' target/site/jacoco/jacoco.csv | sort
