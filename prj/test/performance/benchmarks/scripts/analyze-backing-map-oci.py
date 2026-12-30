#!/usr/bin/env python3
# Copyright (c) 2026, Oracle and/or its affiliates.
#
# Licensed under the Universal Permissive License v 1.0 as shown at
# https://oss.oracle.com/licenses/upl.
"""Derive per-window costs without pooling client percentiles."""
import argparse, csv, json, pathlib, statistics

def measurements(path):
    manifest = json.loads(path.read_text())
    assert any(e["event"] == "PASS" for e in manifest["events"]), str(path)
    exits = [e for e in manifest["events"] if e["event"] == "exit"]
    args = manifest["arguments"]
    clusters = args["rounds"]
    if args.get("fresh_profiles", False):
        clusters *= 1 if args.get("only_profile") else sum(
            m != "cache" or p == "off" for m in args["maps"] for p in args["policies"])
    assert len(exits) == 5 * clusters and all(e["code"] == 0 for e in exits)
    final = [e for e in manifest["events"] if e["event"] == "final_processes"]
    assert len(final) == 4 and all(e["code"] == 0 and not e["output"].strip() for e in final)
    retired = [e for e in manifest["events"] if e["event"] == "retired_staging_jar"]
    assert len(retired) == 4 and all(e["sha256"] == manifest["jar"] for e in retired)
    return measurement_rows(manifest, path.parent.name)

def measurement_rows(manifest, run):
    """Derive rows; callers must independently qualify the selected source events."""
    rows = []
    for e in manifest["events"]:
        if e["event"] != "measurement":
            continue
        n = sum(r[1] for r in e["results"])
        elapsed = max(r[0] for r in e["results"]) / 1e9
        m = e["metrics"]
        rows.append(dict(run=run, jar=manifest["jar"], round=e["round"],
            backing=e["backing"], policy=e["policy"], shape=e["shape"], operation=e["operation"],
            window=e["window"], rate=e["rate"], count=n, elapsed=elapsed, throughput=n/elapsed,
            storage_cpu_us=sum(x[1] for x in m[:3])/n/1000,
            client_cpu_us=sum(x[1] for x in m[3:])/n/1000,
            storage_cpu_cores=sum(x[1] for x in m[:3])/max(x[0] for x in m[:3]),
            client_cpu_cores=sum(x[1] for x in m[3:])/max(x[0] for x in m[3:]),
            storage_alloc_bytes=sum(x[2] for x in m[:3])/n,
            client_alloc_bytes=sum(x[2] for x in m[3:])/n,
            storage_gc_ms=sum(x[3] for x in m[:3]),
            p50_max_ms=max(r[2] for r in e["results"])/1e6,
            p95_max_ms=max(r[3] for r in e["results"])/1e6,
            p99_max_ms=max(r[4] for r in e["results"])/1e6,
            hits=sum(x[6] for x in m[:3]), misses=sum(x[7] for x in m[:3]),
            bypasses=sum(x[8] for x in m[:3]), copies=sum(x[10] for x in m[:3]),
            private_conversions=sum(x[11] for x in m[:3]),
            evictions=sum(x[4] for x in m[:3]), rejections=sum(x[5] for x in m[:3]),
            admissions=sum(x[9] for x in m[:3]), occupancy=sum(x[-1] for x in m[:3])))
    return rows

def main():
    p=argparse.ArgumentParser()
    p.add_argument("manifests", nargs="+", type=pathlib.Path)
    p.add_argument("--csv", required=True, type=pathlib.Path)
    a=p.parse_args()
    rows=[r for path in a.manifests for r in measurements(path)]
    with a.csv.open("w") as f:
        writer=csv.DictWriter(f, fieldnames=list(rows[0]))
        writer.writeheader()
        writer.writerows(rows)
    print(json.dumps({"windows":len(rows), "requests":sum(r["count"] for r in rows),
                      "csv":str(a.csv)}))
    groups={}
    for r in rows:
        key=tuple(r[x] for x in ["jar","backing","policy","shape","operation","window"])
        groups.setdefault(key,[]).append(r)
    for key, values in groups.items():
        med=statistics.median(r["throughput"] for r in values)
        spread=(max(r["throughput"] for r in values)-min(r["throughput"] for r in values))/med
        print(json.dumps(dict(zip(["jar","backing","policy","shape","operation","window"],key)) |
            {"samples":len(values),"throughput_median":med,"throughput_range_fraction":spread,
             "storage_cpu_us_median":statistics.median(r["storage_cpu_us"] for r in values),
             "storage_alloc_bytes_median":statistics.median(r["storage_alloc_bytes"] for r in values),
             "p99_max_ms_median":statistics.median(r["p99_max_ms"] for r in values)}))

if __name__ == "__main__":
    main()

