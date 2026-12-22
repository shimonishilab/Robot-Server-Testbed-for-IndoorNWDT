# -*- coding: utf-8 -*-
"""Render analysis charts for the radiowave log using PIL only."""
import json
import os
import sys
from datetime import datetime
from PIL import Image, ImageDraw, ImageFont

LOG = sys.argv[1] if len(sys.argv) > 1 else \
    r"C:\000Nattaon_STUFF\#nec-共同研究\5g_sim_計測\Sony-Xperia電波計測\20260611_154844_radiowave.txt"
OUT = os.path.join(os.path.dirname(__file__), "charts")
os.makedirs(OUT, exist_ok=True)

records = []
with open(LOG, encoding="utf-8") as f:
    for line in f:
        line = line.strip()
        if line and "availableBands" not in line:
            records.append(json.loads(line))

def serving(r):
    return r.get("cells", {}).get("serving")

def all_cells(r):
    """Serving cell + neighbors, as one flat list."""
    cells = r.get("cells", {})
    s = cells.get("serving")
    return ([s] if s else []) + cells.get("neighbors", [])

t0 = datetime.fromisoformat(records[0]["timestamp"])
def tsec(r):
    return (datetime.fromisoformat(r["timestamp"]) - t0).total_seconds()

try:
    FONT = ImageFont.truetype("arial.ttf", 22)
    FONT_S = ImageFont.truetype("arial.ttf", 18)
    FONT_T = ImageFont.truetype("arialbd.ttf", 28)
except Exception:
    FONT = FONT_S = FONT_T = ImageFont.load_default()

AXIS = (70, 70, 70)
GRID = (225, 225, 225)

def rsrp_color(rsrp):
    """Green (good) -> yellow -> red (bad) for RSRP -70..-110."""
    if rsrp is None:
        return (160, 160, 160)
    x = max(0.0, min(1.0, (-70 - rsrp) / 40.0))  # 0 at -70, 1 at -110
    if x < 0.5:
        r = int(510 * x); g = 200
    else:
        r = 255; g = int(200 * (1 - (x - 0.5) * 2))
    return (r, g, 40)

# ---------------------------------------------------------------- chart 1: RSRP time series
W, H = 1500, 700
L, R, T, B = 90, 30, 60, 70
img = Image.new("RGB", (W, H), "white")
d = ImageDraw.Draw(img)

lte = [(tsec(r), ss["rsrp"]) for r in records for ss in r.get("servingSignal", [])
       if ss["rat"] == "LTE" and ss.get("rsrp") is not None]
nr = [(tsec(r), ss["rsrp"]) for r in records for ss in r.get("servingSignal", [])
      if ss["rat"] == "NR" and ss.get("rsrp") is not None]
srv = [(tsec(r), serving(r)["rsrp"]) for r in records
       if serving(r) and serving(r).get("rsrp") is not None]

tmax = max(t for t, _ in lte + nr)
ymin, ymax = -115, -60
def X(t): return L + (W - L - R) * t / tmax
def Y(v): return T + (H - T - B) * (ymax - v) / (ymax - ymin)

for v in range(ymin, ymax + 1, 10):
    d.line([(L, Y(v)), (W - R, Y(v))], fill=GRID)
    d.text((L - 10, Y(v)), f"{v}", font=FONT_S, fill=AXIS, anchor="rm")
for t in range(0, int(tmax) + 1, 60):
    d.line([(X(t), T), (X(t), H - B)], fill=GRID)
    d.text((X(t), H - B + 8), f"{t//60}min", font=FONT_S, fill=AXIS, anchor="ma")
d.rectangle([L, T, W - R, H - B], outline=AXIS, width=2)

def polyline(pts, color, w=3):
    pix = [(X(t), Y(v)) for t, v in pts]
    if len(pix) > 1:
        d.line(pix, fill=color, width=w, joint="curve")

polyline(srv, (120, 170, 255), 2)          # cells.serving RSRP (light blue)
polyline(lte, (20, 90, 200), 3)            # LTE RSRP (blue)
for t, v in nr:                            # NR SS-RSRP (red dots; NR comes and goes)
    d.ellipse([X(t) - 4, Y(v) - 4, X(t) + 4, Y(v) + 4], fill=(220, 50, 50))

d.text((W // 2, 18), "Serving-cell RSRP over the 9.8 min walk  (2026-06-11 15:48–15:58)",
       font=FONT_T, fill=(20, 20, 20), anchor="ma")
d.text((L, H - 30), "Time from start", font=FONT, fill=AXIS)
d.text((18, T - 35), "RSRP [dBm]", font=FONT, fill=AXIS)
lx = W - 470
for label, col, yy in [("LTE RSRP (SignalStrength)", (20, 90, 200), 0),
                       ("NR SS-RSRP (when EN-DC active)", (220, 50, 50), 30),
                       ("Serving cell RSRP (cells)", (120, 170, 255), 60)]:
    d.line([(lx, T + 18 + yy), (lx + 40, T + 18 + yy)], fill=col, width=5)
    d.text((lx + 50, T + 18 + yy), label, font=FONT_S, fill=(20, 20, 20), anchor="lm")
img.save(os.path.join(OUT, "rsrp_timeseries.png"))

# ---------------------------------------------------------------- chart 2: GPS track colored by RSRP
W, H = 1100, 900
img = Image.new("RGB", (W, H), "white")
d = ImageDraw.Draw(img)
pts = []
for r in records:
    g = r.get("location", {})
    if g.get("latitude") is not None:
        s = serving(r)
        pts.append((g["latitude"], g["longitude"], (s or {}).get("rsrp")))
lats = [p[0] for p in pts]; lons = [p[1] for p in pts]
la0, la1, lo0, lo1 = min(lats), max(lats), min(lons), max(lons)
pad_la = (la1 - la0) * 0.08 or 1e-4
pad_lo = (lo1 - lo0) * 0.08 or 1e-4
la0 -= pad_la; la1 += pad_la; lo0 -= pad_lo; lo1 += pad_lo
M, T2 = 70, 60
import math
aspect = math.cos(math.radians((la0 + la1) / 2))
def PX(lon): return M + (W - 2 * M) * (lon - lo0) / (lo1 - lo0)
def PY(lat): return T2 + (H - T2 - 110) * (la1 - lat) / (la1 - la0)
# path line
d.line([(PX(lo), PY(la)) for la, lo, _ in pts], fill=(200, 200, 200), width=3, joint="curve")
for la, lo, rsrp in pts:
    c = rsrp_color(rsrp)
    d.ellipse([PX(lo) - 6, PY(la) - 6, PX(lo) + 6, PY(la) + 6], fill=c)
# start / end markers
d.ellipse([PX(pts[0][1]) - 12, PY(pts[0][0]) - 12, PX(pts[0][1]) + 12, PY(pts[0][0]) + 12],
          outline=(0, 0, 0), width=4)
d.text((PX(pts[0][1]) + 16, PY(pts[0][0])), "START", font=FONT, fill=(0, 0, 0), anchor="lm")
d.rectangle([PX(pts[-1][1]) - 10, PY(pts[-1][0]) - 10, PX(pts[-1][1]) + 10, PY(pts[-1][0]) + 10],
            outline=(0, 0, 0), width=4)
d.text((PX(pts[-1][1]) + 16, PY(pts[-1][0])), "END", font=FONT, fill=(0, 0, 0), anchor="lm")
d.text((W // 2, 16), "GPS track coloured by serving-cell RSRP", font=FONT_T, fill=(20, 20, 20), anchor="ma")
# color scale
sx, sy, sw = M, H - 70, W - 2 * M
for i in range(sw):
    rsrp = -70 - 40 * i / sw
    d.line([(sx + i, sy), (sx + i, sy + 24)], fill=rsrp_color(rsrp))
d.rectangle([sx, sy, sx + sw, sy + 24], outline=AXIS, width=2)
for frac, lab in [(0, "-70 dBm (good)"), (0.5, "-90 dBm"), (1, "-110 dBm (poor)")]:
    d.text((sx + sw * frac, sy + 30), lab, font=FONT_S, fill=AXIS,
           anchor="ma" if 0 < frac < 1 else ("la" if frac == 0 else "ra"))
img.save(os.path.join(OUT, "gps_track.png"))

# ---------------------------------------------------------------- chart 3: band observation counts
W, H = 1300, 650
img = Image.new("RGB", (W, H), "white")
d = ImageDraw.Draw(img)
from collections import Counter
band_counts = Counter()
srv_counts = Counter()
for r in records:
    for c in all_cells(r):
        if c.get("band"):
            band_counts[c["band"]] += 1
    s = serving(r)
    if s and s.get("band"):
        srv_counts[s["band"]] += 1
order = ["B1", "B3", "B19", "B21", "B42", "n78", "n79"]
bands = [b for b in order if b in band_counts]
L3, B3, T3 = 100, 110, 70
bw = (W - L3 - 60) / len(bands)
vmax = max(band_counts.values())
def Y3(v): return T3 + (H - T3 - B3) * (1 - v / vmax)
for v in range(0, vmax + 1, 200):
    d.line([(L3, Y3(v)), (W - 40, Y3(v))], fill=GRID)
    d.text((L3 - 10, Y3(v)), str(v), font=FONT_S, fill=AXIS, anchor="rm")
for i, b in enumerate(bands):
    x0 = L3 + i * bw + bw * 0.18
    x1 = L3 + i * bw + bw * 0.82
    col = (220, 60, 60) if b.startswith("n") else (60, 110, 220)
    d.rectangle([x0, Y3(band_counts[b]), x1, H - B3], fill=col)
    if srv_counts.get(b):
        d.rectangle([x0, Y3(srv_counts[b]), x1, H - B3], fill=None,
                    outline=(255, 200, 0), width=5)
        d.text(((x0+x1)/2, Y3(srv_counts[b]) - 8), f"serving {srv_counts[b]}",
               font=FONT_S, fill=(160, 110, 0), anchor="mb")
    d.text(((x0 + x1) / 2, H - B3 + 12), b, font=FONT, fill=(20, 20, 20), anchor="ma")
    d.text(((x0 + x1) / 2, Y3(band_counts[b]) - 30), str(band_counts[b]),
           font=FONT_S, fill=AXIS, anchor="mb")
d.rectangle([L3, T3, W - 40, H - B3], outline=AXIS, width=2)
d.text((W // 2, 14), "Cell observations per band (all 364 records, serving+neighbor cells)",
       font=FONT_T, fill=(20, 20, 20), anchor="ma")
d.text((L3, H - 50), "blue = LTE band   red = 5G NR band   yellow box = times it was the serving cell",
       font=FONT_S, fill=AXIS)
img.save(os.path.join(OUT, "bands.png"))
print("charts written to", OUT)
