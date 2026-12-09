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
import math
import re
import sqlite3
import struct
import sys
import unicodedata

import osmium

POI_TAGS = ("amenity", "shop", "tourism", "leisure", "office", "craft", "healthcare",
            "emergency", "aeroway", "railway", "historic", "public_transport", "building", "man_made")
PLACE_TAGS = ("place",)
STREET = {"motorway", "trunk", "primary", "secondary", "tertiary", "unclassified",
          "residential", "living_street", "service", "motorway_link", "trunk_link",
          "primary_link", "secondary_link", "tertiary_link"}


def norm_tokens(s: str) -> list:
    """
    Spelling-proof form of a name, so "Al Jeemi" finds "Al Jimi" and "Hilli" finds "Hili": no accents or
    Arabic marks, no "al"/"el"/"the"/"ال", Latin words cut to their consonants (first letter kept,
    kh/gh/dh/th/ph/ck/q made simple), doubled letters once. Same as OfflinePoi.normTokens in the app.
    """
    s = unicodedata.normalize("NFKD", s.lower())
    s = "".join(ch for ch in s if unicodedata.category(ch) != "Mn")
    s = s.replace("\u0629", "\u0647").replace("\u0649", "\u064a").replace("\u0640", "")
    out = []
    for t in re.findall(r"[^\W_]+", s):
        if t in ("al", "el", "the", "\u0627\u0644"):
            continue
        if t.startswith("\u0627\u0644") and len(t) > 3:
            t = t[2:]
        elif (t.startswith("al") or t.startswith("el")) and len(t) > 4 and t.isascii():
            t = t[2:]
        if t.isascii() and t.isalpha():
            if len(t) > 3 and t[-1] == "h" and t[-2] in "aeiou":
                t = t[:-1]  # Khalifah = Khalifa
            for a, b in (("kh", "k"), ("gh", "g"), ("dh", "d"), ("th", "t"), ("ph", "f"), ("ck", "k"), ("q", "k")):
                t = t.replace(a, b)
            t = t[0] + re.sub(r"[aeiouy]", "", t[1:])
        t = re.sub(r"(.)\1+", r"\1", t)
        if t:
            out.append(t)
    return out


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


LIMIT_ROADS = {"motorway", "trunk", "primary", "secondary", "tertiary", "unclassified", "residential",
               "motorway_link", "trunk_link", "primary_link", "secondary_link", "tertiary_link",
               "living_street", "road"}


def parse_limit(v):
    """'50', '30 mph', '50;30' -> (km/h, mph?); zones, 'none', 'walk' -> None. Same as RoadLimit.parseLimit."""
    if not v:
        return None
    first = v.replace("|", ";").split(";")[0].strip().lower()
    mph = first.endswith("mph")
    num = first.removesuffix("mph").removesuffix("km/h").removesuffix("kmh").strip()
    if not num.isdigit():
        return None
    n = int(num)
    if n <= 0 or n > 200:
        return None
    return (round(n * 1.609344) if mph else n), mph


def cell(lat, lon):
    """0.01 degree cells (about 1 km); the app looks up the cells around the car."""
    return (math.floor(lat * 100) + 9000) * 100000 + (math.floor(lon * 100) + 18000)


class Collect(osmium.SimpleHandler):
    def __init__(self):
        super().__init__()
        self.rows = {}  # (name, kind, cell) -> (name, kind, detail, lat, lon)
        self.limits = []  # (all, fwd, bwd, mph, oneway, name, points)
        self.lanes = []  # (oneway, forward lanes, backward lanes, points)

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
        self.limit(w)
        self.lane(w)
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


    def area(self, a):
        """Places drawn as multipolygon relations (big malls, campuses, parks); closed ways are done in way()."""
        if a.from_way():
            return
        t = a.tags
        if not ("name" in t or "name:en" in t or "name:ar" in t):
            return
        kind, _ = kind_detail(t)
        if kind is None or kind == "street":
            return
        pts = []
        try:
            for ring in a.outer_rings():
                pts = [(nd.lat, nd.lon) for nd in ring if nd.location.valid()]
                break
        except osmium.InvalidLocationError:
            return
        if not pts:
            return
        self.add(t, sum(p[0] for p in pts) / len(pts), sum(p[1] for p in pts) / len(pts))

    def limit(self, w):
        """Roads with a posted speed limit, for the speed limit sign without internet."""
        t = w.tags
        if t.get("highway") not in LIMIT_ROADS:
            return
        a = parse_limit(t.get("maxspeed"))
        f = parse_limit(t.get("maxspeed:forward"))
        b = parse_limit(t.get("maxspeed:backward"))
        if not (a or f or b):
            return
        try:
            pts = [(nd.lat, nd.lon) for nd in w.nodes if nd.location.valid()]
        except osmium.InvalidLocationError:
            return
        if len(pts) < 2:
            return
        mph = (a or f or b)[1]
        oneway = t.get("oneway") in ("yes", "true", "1") or t.get("highway") == "motorway" or t.get("junction") == "roundabout"
        name = english_name(t) or t.get("ref", "")
        self.limits.append((a[0] if a else None, f[0] if f else None, b[0] if b else None,
                            1 if mph else 0, 1 if oneway else 0, name, pts))


    def lane(self, w):
        """Roads with turn lanes (turn:lanes), for the lane arrows before a turn."""
        t = w.tags
        if t.get("highway") not in LIMIT_ROADS:
            return
        oneway = t.get("oneway") in ("yes", "true", "1") or t.get("highway") in ("motorway", "motorway_link") \
            or t.get("junction") == "roundabout"
        if t.get("oneway") == "-1":
            return
        fwd = t.get("turn:lanes:forward") or (t.get("turn:lanes") if oneway else None) or ""
        bwd = "" if oneway else (t.get("turn:lanes:backward") or "")
        if "|" not in fwd and "|" not in bwd:
            return  # one lane says nothing
        try:
            pts = [(nd.lat, nd.lon) for nd in w.nodes if nd.location.valid()]
        except osmium.InvalidLocationError:
            return
        if len(pts) < 2:
            return
        self.lanes.append((1 if oneway else 0, fwd, bwd, pts))


def write_ways(db, table, rows, box):
    """Rows whose last item is the points; the rest go into the table's other columns. Returns the count."""
    n = 0
    for row in rows:
        pts = row[-1]
        if box and not any(box[0] <= la <= box[1] and box[2] <= lo <= box[3] for la, lo in pts):
            continue
        n += 1
        blob = b"".join(struct.pack("<ii", round(la * 1e6), round(lo * 1e6)) for la, lo in pts)
        marks = ",".join("?" * (len(row) + 1))
        db.execute(f"INSERT INTO {table} VALUES ({marks})", (n, *row[:-1], blob))
        cells = set()
        for (la0, lo0), (la1, lo1) in zip(pts, pts[1:]):
            steps = max(1, int(max(abs(la1 - la0), abs(lo1 - lo0)) / 0.004))
            for k in range(steps + 1):
                t = k / steps
                cells.add(cell(la0 + (la1 - la0) * t, lo0 + (lo1 - lo0) * t))
        db.executemany(f"INSERT OR IGNORE INTO {table}_cell(c, id) VALUES (?,?)", [(c, n) for c in cells])
    return n


def write_lanes(db, lanes, box=None):
    db.execute("CREATE TABLE lane(id INTEGER PRIMARY KEY, ow INT NOT NULL, fwd TEXT NOT NULL, bwd TEXT NOT NULL, pts BLOB NOT NULL)")
    db.execute("CREATE TABLE lane_cell(c INTEGER NOT NULL, id INTEGER NOT NULL, PRIMARY KEY(c, id)) WITHOUT ROWID")
    return write_ways(db, "lane", lanes, box)


def write_limits(db, limits, box=None):
    db.execute("CREATE TABLE lim(id INTEGER PRIMARY KEY, a INT, f INT, b INT, mph INT NOT NULL, ow INT NOT NULL,"
               " name TEXT NOT NULL, pts BLOB NOT NULL)")
    db.execute("CREATE TABLE lim_cell(c INTEGER NOT NULL, id INTEGER NOT NULL, PRIMARY KEY(c, id)) WITHOUT ROWID")
    return write_ways(db, "lim", limits, box)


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
               " detail TEXT NOT NULL DEFAULT '', lat REAL NOT NULL, lon REAL NOT NULL, alt TEXT NOT NULL DEFAULT '',"
               " norm TEXT NOT NULL DEFAULT '')")
    db.executemany("INSERT INTO poi(name, kind, detail, lat, lon, alt, norm) VALUES (?,?,?,?,?,?,?)",
                   ((*r, " ".join(norm_tokens(r[0] + " " + r[5]))) for r in c.rows.values()))
    db.execute("CREATE VIRTUAL TABLE poi_fts USING fts5(name, alt, norm, content='poi', content_rowid='id')")
    db.execute("INSERT INTO poi_fts(poi_fts) VALUES ('rebuild')")
    db.execute("CREATE INDEX poi_kind ON poi(kind)")
    nlim = write_limits(db, c.limits, box)
    nlane = write_lanes(db, c.lanes, box)
    db.execute("CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT)")
    import datetime, os
    db.executemany("INSERT INTO meta VALUES (?,?)", [
        ("format", "2"),
        ("source", os.path.basename(src)),
        ("built", datetime.date.today().isoformat()),
        ("rows", str(len(c.rows))),
        ("limits", str(nlim)),
        ("norm", "1"),
        ("lanes", str(nlane)),
    ])
    db.commit()
    db.execute("PRAGMA optimize")
    db.close()
    print(f"rows: {len(c.rows)}, roads with speed limits: {nlim}, roads with turn lanes: {nlane} -> {out}")


if __name__ == "__main__":
    main()
