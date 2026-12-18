#!/usr/bin/env python3
"""Builds the app's airport assets from OurAirports (public domain, ourairports.com/data).

Usage: python3 tools/make_airport_data.py <dir with airports.csv runways.csv airport-frequencies.csv>
Writes app/src/main/assets/{airports,runways,freqs}.tsv.

Kept: large and medium airports worldwide, plus small airports and seaplane bases in North
America. Heliports, balloonports and closed fields are dropped.
"""
import csv, os, sys

src = sys.argv[1]
out = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "assets")
os.makedirs(out, exist_ok=True)
KIND = {"large_airport": "L", "medium_airport": "M", "small_airport": "S", "seaplane_base": "W"}

def clean(s):
    return (s or "").replace("\t", " ").replace("\n", " ").strip()

keep = set()
with open(os.path.join(src, "airports.csv"), newline="", encoding="utf-8") as f, \
        open(os.path.join(out, "airports.tsv"), "w", encoding="utf-8") as o:
    for r in csv.DictReader(f):
        k = KIND.get(r["type"])
        if not k:
            continue
        if k in "SW" and r["continent"] != "NA":
            continue
        try:
            lat, lon = float(r["latitude_deg"]), float(r["longitude_deg"])
        except ValueError:
            continue
        ident = clean(r["ident"])
        keep.add(ident)
        o.write("\t".join([ident, k, clean(r["name"]), f"{lat:.5f}", f"{lon:.5f}", clean(r["elevation_ft"]),
                           clean(r["municipality"]), clean(r["iso_country"]), clean(r["iata_code"]),
                           "1" if r["scheduled_service"] == "yes" else "0"]) + "\n")

def num(s, fmt):
    try:
        return fmt.format(float(s))
    except ValueError:
        return ""

with open(os.path.join(src, "runways.csv"), newline="", encoding="utf-8") as f, \
        open(os.path.join(out, "runways.tsv"), "w", encoding="utf-8") as o:
    for r in csv.DictReader(f):
        if r["airport_ident"] not in keep or r["closed"] == "1":
            continue
        o.write("\t".join([r["airport_ident"], clean(r["le_ident"]), clean(r["he_ident"]),
                           clean(r["length_ft"]), clean(r["width_ft"]), clean(r["surface"]), clean(r["lighted"]),
                           num(r["le_latitude_deg"], "{:.5f}"), num(r["le_longitude_deg"], "{:.5f}"),
                           num(r["he_latitude_deg"], "{:.5f}"), num(r["he_longitude_deg"], "{:.5f}"),
                           num(r["le_heading_degT"], "{:.0f}")]) + "\n")

with open(os.path.join(src, "airport-frequencies.csv"), newline="", encoding="utf-8") as f, \
        open(os.path.join(out, "freqs.tsv"), "w", encoding="utf-8") as o:
    for r in csv.DictReader(f):
        if r["airport_ident"] not in keep:
            continue
        o.write("\t".join([r["airport_ident"], clean(r["type"]), clean(r["description"]),
                           num(r["frequency_mhz"], "{:.3f}")]) + "\n")
