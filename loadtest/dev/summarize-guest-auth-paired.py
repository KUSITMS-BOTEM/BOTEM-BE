#!/usr/bin/env python3
"""Validate and summarize paired service-level measurements from JUnit XML."""
import argparse
import ast
import json
import math
import re
import statistics
from pathlib import Path
import xml.etree.ElementTree as ET


def parse_run(path, environment):
    root = ET.parse(path).getroot()
    if any(root.get(key) != value for key, value in (("tests", "1"), ("skipped", "0"), ("failures", "0"), ("errors", "0"))):
        raise ValueError(f"test did not finish successfully: {path}")
    rows = []
    for line in (root.findtext("system-out") or "").splitlines():
        if not line.startswith("PAIRED_AUTH "):
            continue
        fields, raw = line.split(" rawMs=", 1)
        row = dict(re.findall(r"(\w+)=([^ ]+)", fields))
        row["rawMs"] = ast.literal_eval(raw)
        for key in ("pair", "order", "requests", "errors", "rowLockWaits", "rowLockTimeMs", "poolMaxActive", "poolMaxPending"):
            row[key] = int(row[key])
        for key in ("throughputPerSecond", "p50Ms", "p95Ms", "p99Ms"):
            row[key] = float(row[key])
        if row["errors"] or len(row["rawMs"]) != row["requests"]:
            raise ValueError(f"incomplete measurement: {environment} {row['scenario']} {row['pair']}")
        ordered = sorted(row["rawMs"])
        for metric, fraction in (("p50Ms", .50), ("p95Ms", .95), ("p99Ms", .99)):
            if not math.isclose(row[metric], ordered[math.ceil(len(ordered) * fraction) - 1], rel_tol=1e-12):
                raise ValueError(f"invalid {metric}: {environment} {row['scenario']} {row['pair']}")
        row["environment"] = environment
        rows.append(row)
    if len(rows) != 52 or sum(row["pair"] > 0 for row in rows) != 48:
        raise ValueError(f"unexpected round count in {path}: {len(rows)}")
    return {"environment": environment, "started_utc": root.get("timestamp"), "duration_seconds": float(root.get("time"))}, rows


def summarize(rows):
    result = []
    for scenario in ("concentrated", "distributed"):
        for requests in (32, 100):
            selected = [r for r in rows if r["pair"] > 0 and r["scenario"] == scenario and r["requests"] == requests]
            pairs = []
            for env in (1, 2):
                for pair in range(1, 7):
                    group = [r for r in selected if r["environment"] == env and r["pair"] == pair]
                    by_variant = {r["variant"]: r for r in group}
                    if len(group) != 2 or set(by_variant) != {"baseline", "improved"}:
                        raise ValueError(f"missing pair {env}/{scenario}/{requests}/{pair}")
                    before, after = by_variant["baseline"], by_variant["improved"]
                    if {before["order"], after["order"]} != {1, 2}:
                        raise ValueError("invalid execution order")
                    pairs.append({"environment": env, "pair": pair, "baseline_first": before["order"] == 1,
                                  "baseline_p95_ms": before["p95Ms"], "improved_p95_ms": after["p95Ms"],
                                  "p95_change_percent": 100 * (after["p95Ms"] - before["p95Ms"]) / before["p95Ms"]})
            if any(sum(p["baseline_first"] for p in pairs if p["environment"] == env) != 3 for env in (1, 2)):
                raise ValueError("unbalanced ordering within an environment")
            def median_for(variant, key):
                return statistics.median(r[key] for r in selected if r["variant"] == variant)
            changes = [p["p95_change_percent"] for p in pairs]
            result.append({"scenario": scenario, "requests": requests, "pairs": pairs,
                           "baseline_p95_median_ms": median_for("baseline", "p95Ms"),
                           "improved_p95_median_ms": median_for("improved", "p95Ms"),
                           "paired_change_median_percent": statistics.median(changes),
                           "paired_change_min_percent": min(changes), "paired_change_max_percent": max(changes),
                           "improved_lower_count": sum(x < 0 for x in changes),
                           "baseline_throughput_median": median_for("baseline", "throughputPerSecond"),
                           "improved_throughput_median": median_for("improved", "throughputPerSecond"),
                           "baseline_lock_waits_median": median_for("baseline", "rowLockWaits"),
                           "improved_lock_waits_median": median_for("improved", "rowLockWaits"),
                           "baseline_lock_time_median_ms": median_for("baseline", "rowLockTimeMs"),
                           "improved_lock_time_median_ms": median_for("improved", "rowLockTimeMs"),
                           "baseline_pool_pending_max": max(r["poolMaxPending"] for r in selected if r["variant"] == "baseline"),
                           "improved_pool_pending_max": max(r["poolMaxPending"] for r in selected if r["variant"] == "improved")})
    return result


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("xml", nargs=2, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    environments, rows = [], []
    for index, path in enumerate(args.xml, 1):
        environment, data = parse_run(path, index)
        environments.append(environment)
        rows.extend(data)
    data = {"format_version": 1, "environments": environments, "summary": summarize(rows), "measurements": rows}
    args.output.write_text(json.dumps(data, ensure_ascii=False, separators=(",", ":")) + "\n")


if __name__ == "__main__":
    main()
