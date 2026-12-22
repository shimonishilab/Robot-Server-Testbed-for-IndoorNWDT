# -*- coding: utf-8 -*-
"""Analyze a radiowave measurement log and print summary stats as JSON."""
import json
import sys
from collections import Counter
from datetime import datetime

LOG = sys.argv[1] if len(sys.argv) > 1 else \
    r"C:\000Nattaon_STUFF\#nec-共同研究\5g_sim_計測\Sony-Xperia電波計測\20260611_154844_radiowave.txt"

records = []
available_bands = None
with open(LOG, encoding="utf-8") as f:
    for line in f:
        line = line.strip()
        if not line:
            continue
        obj = json.loads(line)
        if "availableBands" in obj:
            available_bands = obj["availableBands"]
        else:
            records.append(obj)

n = len(records)
t0 = datetime.fromisoformat(records[0]["timestamp"])
t1 = datetime.fromisoformat(records[-1]["timestamp"])
duration_s = (t1 - t0).total_seconds()

nettype = Counter(r["networkType"] for r in records)

# Serving cell stats from the cells path, servingSignal path stats too
def serving(r):
    return r.get("cells", {}).get("serving")

def all_cells(r):
    """Serving cell + neighbors, as one flat list."""
    cells = r.get("cells", {})
    s = cells.get("serving")
    return ([s] if s else []) + cells.get("neighbors", [])

srv_rsrp, srv_band = [], Counter()
ss_lte_rsrp, ss_lte_snr, ss_nr_rsrp, ss_nr_snr = [], [], [], []
ncells = []
nr_records = 0
gps_pts = []  # (lat, lon, serving_rsrp, ts)
band_counter = Counter()

for r in records:
    s = serving(r)
    if s and s.get("rsrp") is not None:
        srv_rsrp.append(s["rsrp"])
    if s and s.get("band"):
        srv_band[s["band"]] += 1
    cells = all_cells(r)
    for c in cells:
        if c.get("band"):
            band_counter[c["band"]] += 1
    ncells.append(len(cells))
    has_nr = False
    for ss in r.get("servingSignal", []):
        if ss["rat"] == "LTE":
            if ss.get("rsrp") is not None: ss_lte_rsrp.append(ss["rsrp"])
            if ss.get("snr") is not None: ss_lte_snr.append(ss["snr"])
        elif ss["rat"] == "NR":
            has_nr = True
            if ss.get("rsrp") is not None: ss_nr_rsrp.append(ss["rsrp"])
            if ss.get("snr") is not None: ss_nr_snr.append(ss["snr"])
    if has_nr or any(c.get("rat") == "NR" for c in cells):
        nr_records += 1
    g = r.get("location", {})
    if g.get("latitude") is not None:
        rsrp = (s or {}).get("rsrp")
        gps_pts.append((g["latitude"], g["longitude"], rsrp, r["timestamp"]))

def stats(v):
    if not v: return None
    sv = sorted(v)
    return {"n": len(v), "min": sv[0], "max": sv[-1],
            "mean": round(sum(v)/len(v), 1), "median": sv[len(sv)//2]}

out = {
    "n_records": n,
    "t_start": records[0]["timestamp"], "t_end": records[-1]["timestamp"],
    "duration_s": duration_s,
    "network_types": dict(nettype),
    "nr_records": nr_records,
    "available_bands_summary_line": available_bands,
    "serving_rsrp": stats(srv_rsrp),
    "serving_band_counts": dict(srv_band),
    "all_cell_band_counts": dict(band_counter),
    "ss_lte_rsrp": stats(ss_lte_rsrp),
    "ss_lte_snr": stats(ss_lte_snr),
    "ss_nr_rsrp": stats(ss_nr_rsrp),
    "ss_nr_snr": stats(ss_nr_snr),
    "cells_per_record": stats(ncells),
    "n_gps": len(gps_pts),
    "gps_first": gps_pts[0][:2] if gps_pts else None,
    "gps_last": gps_pts[-1][:2] if gps_pts else None,
    "wifi_rssi_always_disconnected":
        all(r.get("wifi", {}).get("rssi", 255) in (-127, 255) for r in records),
}
print(json.dumps(out, ensure_ascii=False, indent=1))
