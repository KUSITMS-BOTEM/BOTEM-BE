#!/usr/bin/env python3
"""Summarize isolated k6 guest-auth runs without persisting URLs or response bodies."""
import argparse
import json
import math
from pathlib import Path


def percentile(values, fraction):
    ordered = sorted(values)
    position = (len(ordered) - 1) * fraction
    low, high = math.floor(position), math.ceil(position)
    if low == high:
        return ordered[low]
    return ordered[low] * (high - position) + ordered[high] * (position - low)


def summarize(directory, path):
    profile = path.name.removesuffix("-summary.json")
    metrics = json.loads(path.read_text())["metrics"]
    metadata = dict(item.split("=", 1) for item in (directory / f"{profile}-metadata.txt").read_text().split())
    samples = {"guest_auth_duration": [], "public_detail_duration": []}
    with (directory / f"{profile}-samples.json").open() as stream:
        for line in stream:
            point = json.loads(line)
            if point.get("type") == "Point" and point.get("metric") in samples:
                data = point["data"]
                samples[point["metric"]].append([data["time"], data["value"]])
    result = {}
    for metric, counter, label in (("guest_auth_duration", "guest_auth_responses", "auth"),
                                   ("public_detail_duration", "public_detail_responses", "read")):
        points = samples[metric]
        values = [point[1] for point in points]
        if not values or len(values) != metrics[counter]["count"]:
            raise ValueError(f"missing/mismatched {metric}: {directory}/{profile}")
        result[label] = {"count": len(values), "p50_ms": percentile(values, .50),
                         "p95_ms": percentile(values, .95), "p99_ms": percentile(values, .99),
                         "samples": points}
    result.update({"profile": profile, "metadata": metadata,
                   "dropped_iterations": metrics["dropped_iterations"]["count"],
                   "unexpected_responses": metrics["unexpected_responses"]["count"]})
    return result


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("directories", nargs="+", type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    results = []
    for directory in args.directories:
        paths = sorted(directory.glob("*-summary.json"))
        if not paths:
            raise ValueError(f"no summaries in {directory}")
        for path in paths:
            record = summarize(directory, path)
            record["run"] = directory.name
            results.append(record)
    args.output.write_text(json.dumps({"format_version": 1, "runs": results}, ensure_ascii=False, separators=(",", ":")) + "\n")


if __name__ == "__main__":
    main()
