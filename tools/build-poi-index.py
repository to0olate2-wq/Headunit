#!/usr/bin/env python3
"""Build an offline search index (SQLite + FTS5) for the launcher from an OSM .pbf extract.

Names: name:en wins, else a Latin-script name, else the Arabic name (name:ar or an Arabic-script name).
The Arabic name is also kept in a second column (alt), so typing in Arabic finds places that have an
English name too. Features with neither are skipped. Index format 2 (the launcher reads 1 and 2).
POIs (amenity/shop/tourism/...), places (city/suburb/...) and named streets are kept.
Streets are collapsed to one row per name per ~1 km cell, with a representative point.

Usage: python3 build-poi-index.py gcc-states-latest.osm.pbf poi-gcc.db [minLat maxLat minLon maxLon]

The optional box keeps only features inside it, e.g. a UAE-only index:
  python3 build-poi-index.py gcc-states-latest.osm.pbf poi-uae.db 22.5 26.4 51.4 56.7
"""
import sqlite3
import sys
import unicodedata

import osmium

POI_TAGS = ("amenity", "shop", "tourism", "leisure", "office", "craft", "healthcare",
            "emergency", "aeroway", "railway", "historic", "public_transport", "building", "man_made")
PLACE_TAGS = ("place",)
STREET = {"motorway", "trunk", "primary", "secondary", "tertiary", "unclassified",
          "residential", "living_street", "service", "motorway_link", "trunk_link",
          "primary_link", "secondary_link", "tertiary_link"}


def latin(s: str) -> bool:
    """Mostly Latin-script letters (so English readers can use it)."""
    letters = [c for c in s if c.isalpha()]
    if not letters:
        return False
    lat = sum(1 for c in letters if "LATIN" in unicodedata.name(c, ""))
    return lat * 100 >= len(letters) * 80


def arabic(s: str) -> bool:
    """Mostly Arabic-script letters."""
    letters = [c for c in s if c.isalpha()]
    if not letters:
        return False
    ar = sum(1 for c in letters if "ARABIC" in unicodedata.name(c, ""))
    return ar * 100 >= len(letters) * 80


def arabic_name(tags) -> str:
    for k in ("name:ar", "name"):
        v = (tags.get(k) or "").strip()
        if v and arabic(v):
            return v
    return ""


def english_name(tags) -> str:
    en = tags.get("name:en") or tags.get("int_name") or ""
    if en and latin(en):
        return en.strip()
    n = tags.get("name") or ""
    return n.strip() if n and latin(n) else ""


def kind_detail(tags):
    if "place" in tags:
        return "place", tags["place"]
    for t in POI_TAGS:
        if t in tags:
            v = tags[t]
            if t == "building" and v in ("yes", ""):
                return "poi", "building"
            return "poi", f"{t} {v}" if v else t
    if tags.get("highway") in STREET:
        return "street", tags["highway"]
    return None, None


class Collect(osmium.SimpleHandler):
    def __init__(self):
        super().__init__()
        self.rows = {}  # (name, kind, cell) -> (name, kind, detail, lat, lon)

    def add(self, tags, lat, lon):
        alt = arabic_name(tags)
        name = english_name(tags) or alt
        if name == alt:
            alt = ""
        if not name or len(name) < 2:
            return
        kind, det = kind_detail(tags)
        if kind is None:
            return
        detail = tags.get("addr:city") or tags.get("is_in") or ""
        if not (latin(detail) or arabic(detail)):
            detail = det if det and latin(det) else ""
        if kind == "street":
            cell = (round(lat, 2), round(lon, 2))  # one row per street name per ~1 km
            self.rows.setdefault((name.lower(), kind, cell), (name, kind, detail, lat, lon, alt))
        else:
            self.rows.setdefault((name.lower(), kind, round(lat, 5), round(lon, 5)),
                                 (name, kind, detail, lat, lon, alt))

    def node(self, n):
        if "name" in n.tags or "name:en" in n.tags or "name:ar" in n.tags:
            self.add(n.tags, n.location.lat, n.location.lon)

    def way(self, w):
        if not ("name" in w.tags or "name:en" in w.tags or "name:ar" in w.tags):
            return
        kind, _ = kind_detail(w.tags)
        if kind is None:
            return
        try:
            pts = [(nd.lat, nd.lon) for nd in w.nodes if nd.location.valid()]
        except osmium.InvalidLocationError:
            return
        if not pts:
            return
        lat = sum(p[0] for p in pts) / len(pts)
        lon = sum(p[1] for p in pts) / len(pts)
        self.add(w.tags, lat, lon)


def main():
    src, out = sys.argv[1], sys.argv[2]
    box = tuple(float(x) for x in sys.argv[3:7]) if len(sys.argv) >= 7 else None
    c = Collect()
    if box:
        orig = c.add
        def boxed(tags, lat, lon):
            if box[0] <= lat <= box[1] and box[2] <= lon <= box[3]:
                orig(tags, lat, lon)
        c.add = boxed
    c.apply_file(src, locations=True, idx="flex_mem")
    db = sqlite3.connect(out)
    db.execute("PRAGMA journal_mode=OFF")
    db.execute("PRAGMA synchronous=OFF")
    db.execute("CREATE TABLE poi(id INTEGER PRIMARY KEY, name TEXT NOT NULL, kind TEXT NOT NULL,"
               " detail TEXT NOT NULL DEFAULT '', lat REAL NOT NULL, lon REAL NOT NULL, alt TEXT NOT NULL DEFAULT '')")
    db.executemany("INSERT INTO poi(name, kind, detail, lat, lon, alt) VALUES (?,?,?,?,?,?)", c.rows.values())
    db.execute("CREATE VIRTUAL TABLE poi_fts USING fts5(name, alt, content='poi', content_rowid='id')")
    db.execute("INSERT INTO poi_fts(poi_fts) VALUES ('rebuild')")
    db.execute("CREATE INDEX poi_kind ON poi(kind)")
    db.execute("CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT)")
    import datetime, os
    db.executemany("INSERT INTO meta VALUES (?,?)", [
        ("format", "2"),
        ("source", os.path.basename(src)),
        ("built", datetime.date.today().isoformat()),
        ("rows", str(len(c.rows))),
    ])
    db.commit()
    db.execute("PRAGMA optimize")
    db.close()
    print(f"rows: {len(c.rows)} -> {out}")


if __name__ == "__main__":
    main()
