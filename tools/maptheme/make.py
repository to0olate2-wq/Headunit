#!/usr/bin/env python3
"""
Writes the offline map styles that look like Google Maps (day and night) for mapsforge:
app/src/main/assets/maptheme/google-day.xml and google-night.xml.

Same rules for both; only the colours differ. Run after changing a colour:
    python3 tools/maptheme/make.py
Stroke widths are mapsforge units (they grow x1.5 per zoom level above 12).
Colours: Google's own map style values where known (night = Google's "night" style).
"""
from pathlib import Path

DAY = dict(
    land="#E8EAED", sea="#9CC0F9", water="#9CC0F9", park="#C6E8C9", forest="#BCDDBE", grass="#D4EED3",
    sand="#EDE3CB", industrial="#E1E4E8", hospital="#F9E3E3", school="#F3EDE0", airport="#E8EAED",
    runway="#D3D6DB", building="#D9DCE1", building_edge="#C6CAD0",
    road="#FFFFFF", road_edge="#C3C7CD", minor_edge="#CBCFD5", path="#B9BEC5",
    arterial="#FFFFFF", arterial_edge="#B3B8C0",
    highway="#FCD772", highway_edge="#D9A520", link="#FDE29A", rail="#B5BAC1",
    tunnel="#DADDE2",
    road_text="#3C4043", road_halo="#FFFFFF", highway_text="#6B5100", highway_halo="#FDE293",
    city="#202124", town="#3C4043", suburb="#70757A", halo="#FFFFFF", water_text="#3F6FB5",
    poi_text="#5F6368",
)
NIGHT = dict(
    land="#1E2633", sea="#142236", water="#142236", park="#263C3F", forest="#25393B", grass="#283B3E",
    sand="#2C3442", industrial="#273242", hospital="#3A2E3A", school="#2F3340", airport="#2A3545",
    runway="#38414E", building="#283242", building_edge="#33405A",
    road="#4A5568", road_edge="#141A24", minor_edge="#18202B", path="#55607A",
    arterial="#59667E", arterial_edge="#141A24",
    highway="#8C7C5C", highway_edge="#141A24", link="#7A6C50", rail="#3F4A5C",
    tunnel="#2E3746",
    road_text="#C6CCD6", road_halo="#141A24", highway_text="#F3D19C", highway_halo="#1F2835",
    city="#D6DAE0", town="#B8BFC9", suburb="#8E97A4", halo="#1F2835", water_text="#515C6D",
    poi_text="#9CA5B3",
)

# road class -> (zoom-min, casing width, core width, kind)
ROADS = [
    ("service|living_street", 15, 1.1, 0.85, "minor"),
    ("unclassified|residential|road", 13, 1.55, 1.25, "minor"),
    ("tertiary_link|secondary_link|primary_link", 12, 1.7, 1.35, "arterial"),
    ("tertiary", 11, 1.85, 1.5, "arterial"),
    ("secondary", 10, 2.05, 1.7, "arterial"),
    ("primary", 9, 2.3, 1.9, "arterial"),
    ("trunk_link|motorway_link", 11, 1.75, 1.4, "link"),
    ("trunk", 7, 2.55, 2.1, "highway"),
    ("motorway", 6, 2.8, 2.3, "highway"),
]


# key, values, icon, zoom-min, label colour (day), priority (higher wins when labels collide)
POI_ICONS = [
    ("amenity", "hospital", "hospital", 14, "#C5221F", 12),
    ("amenity", "fuel", "fuel", 15, "#1967D2", 11),
    ("shop", "mall|department_store", "shop", 15, "#1967D2", 10),
    ("tourism", "hotel", "hotel", 16, "#C2185B", 8),
    ("amenity", "place_of_worship", "mosque", 16, "#5F6B7F", 7),
    ("shop", "supermarket", "shop", 16, "#1967D2", 7),
    ("amenity", "clinic|pharmacy", "pharmacy", 17, "#C5221F", 6),
    ("amenity", "parking", "parking", 17, "#3C5FC2", 4),
    ("amenity", "restaurant|fast_food|food_court", "food", 17, "#C26401", 5),
    ("amenity", "cafe", "cafe", 17, "#C26401", 5),
]
# lighter label colours on the dark map
NIGHT_POI = {"hospital": "#F28B82", "fuel": "#8AB4F8", "shop": "#8AB4F8", "hotel": "#F48FB1", "mosque": "#AEB8C8",
             "pharmacy": "#F28B82", "parking": "#8AB4F8", "food": "#FCAD70", "cafe": "#FCAD70"}


def theme(c: dict) -> str:
    out = []
    w = out.append
    w('<?xml version="1.0" encoding="UTF-8"?>')
    w('<!-- Made by tools/maptheme/make.py: edit that file, not this one. -->')
    w(f'<rendertheme xmlns="http://mapsforge.org/renderTheme" version="5" map-background="{c["land"]}" '
      f'map-background-outside="{c["land"]}">')

    # sea and land (coastal cities need these)
    w(f'<rule e="way" k="natural" v="issea|sea"><area fill="{c["sea"]}"/></rule>')
    w(f'<rule e="way" k="natural" v="nosea"><area fill="{c["land"]}" stroke="{c["land"]}" stroke-width="1.0"/></rule>')
    w(f'<rule e="way" k="natural" v="land"><area fill="{c["land"]}"/></rule>')

    # land use
    w(f'<rule e="way" k="natural" v="sand|beach|desert|dune|scrub|bare_rock|heath" zoom-min="10"><area fill="{c["sand"]}"/></rule>')
    w(f'<rule e="way" k="landuse" v="commercial|industrial|retail|railway|construction|brownfield" zoom-min="13"><area fill="{c["industrial"]}"/></rule>')
    w(f'<rule e="way" k="amenity" v="hospital|clinic" zoom-min="13"><area fill="{c["hospital"]}"/></rule>')
    w(f'<rule e="way" k="amenity" v="school|college|university" zoom-min="13"><area fill="{c["school"]}"/></rule>')
    w(f'<rule e="way" k="aeroway" v="aerodrome" zoom-min="10"><area fill="{c["airport"]}"/></rule>')
    w(f'<rule e="way" k="natural|landuse" v="forest|wood|orchard" zoom-min="10"><area fill="{c["forest"]}"/></rule>')
    w(f'<rule e="way" k="landuse|natural" v="grass|meadow|grassland|village_green|recreation_ground|farmland" zoom-min="12"><area fill="{c["grass"]}"/></rule>')
    w(f'<rule e="way" k="leisure|landuse" v="park|garden|golf_course|pitch|playground|nature_reserve|cemetery" zoom-min="11"><area fill="{c["park"]}"/></rule>')

    # water
    w(f'<rule e="way" k="natural|landuse|waterway" v="water|reservoir|basin|riverbank|dock|bay|lagoon"><area fill="{c["water"]}"/></rule>')
    w(f'<rule e="way" k="leisure" v="swimming_pool|marina" zoom-min="15"><area fill="{c["water"]}"/></rule>')
    w(f'<rule e="way" k="waterway" v="river|canal" zoom-min="11"><line stroke="{c["water"]}" stroke-width="1.6"/></rule>')
    w(f'<rule e="way" k="waterway" v="stream|drain|ditch" zoom-min="14"><line stroke="{c["water"]}" stroke-width="0.6"/></rule>')

    # airports
    w(f'<rule e="way" k="aeroway" v="runway" zoom-min="11"><line stroke="{c["runway"]}" stroke-linecap="butt" stroke-width="3.5"/></rule>')
    w(f'<rule e="way" k="aeroway" v="taxiway" zoom-min="13"><line stroke="{c["runway"]}" stroke-linecap="butt" stroke-width="1.0"/></rule>')

    # buildings (flat, like Google's 2D map)
    w(f'<rule e="way" k="building" v="*" zoom-min="15"><area fill="{c["building"]}" stroke="{c["building_edge"]}" stroke-width="0.25"/></rule>')

    # paths
    w('<rule e="way" k="area" v="~|no|false">')
    w(f'<rule e="way" k="highway" v="footway|path|pedestrian|steps|cycleway|track|bridleway" zoom-min="17">'
      f'<line stroke="{c["path"]}" stroke-dasharray="4,4" stroke-linecap="butt" stroke-width="0.2"/></rule>')

    # railways
    w(f'<rule e="way" k="railway" v="rail|light_rail|subway|monorail" zoom-min="11"><rule e="way" k="tunnel" v="~|no|false">'
      f'<line stroke="{c["rail"]}" stroke-width="0.6"/></rule></rule>')

    def edge(kind):
        return {"minor": c["minor_edge"], "arterial": c["arterial_edge"], "link": c["highway_edge"],
                "highway": c["highway_edge"]}[kind]

    def core(kind):
        return {"minor": c["road"], "arterial": c["arterial"], "link": c["link"], "highway": c["highway"]}[kind]

    # tunnels: one soft line, under everything else
    w('<rule e="way" k="tunnel" v="yes|true|1|building_passage">')
    for v, zmin, cw, kw, kind in ROADS:
        w(f'<rule e="way" k="highway" v="{v}" zoom-min="{zmin}"><line stroke="{c["tunnel"]}" stroke-width="{kw}"/></rule>')
    w('</rule>')

    w('<rule e="way" k="tunnel" v="~|no|false">')
    # all casings first, then all cores, so crossings join cleanly (like Google)
    for v, zmin, cw, kw, kind in ROADS:
        w(f'<rule e="way" k="highway" v="{v}" zoom-min="{zmin}"><line stroke="{edge(kind)}" stroke-width="{cw}"/></rule>')
    for v, zmin, cw, kw, kind in ROADS:
        w(f'<rule e="way" k="highway" v="{v}" zoom-min="{zmin}"><line stroke="{core(kind)}" stroke-width="{kw}"/></rule>')
    w('</rule>')
    w('</rule>')  # area

    # road names along the road
    w('<rule e="way" k="area" v="~|no|false">')
    w(f'<rule e="way" k="highway" v="residential|unclassified|road|living_street|service" zoom-min="16">'
      f'<pathText k="name" font-size="13" font-style="bold" fill="{c["road_text"]}" stroke="{c["road_halo"]}" stroke-width="4" priority="-6"/></rule>')
    w(f'<rule e="way" k="highway" v="tertiary|secondary|primary|tertiary_link|secondary_link|primary_link" zoom-min="14">'
      f'<pathText k="name" font-size="15" font-style="bold" fill="{c["road_text"]}" stroke="{c["road_halo"]}" stroke-width="4" priority="-4"/></rule>')
    w(f'<rule e="way" k="highway" v="trunk|motorway" zoom-min="13">'
      f'<pathText k="name" font-size="15" font-style="bold" fill="{c["highway_text"]}" stroke="{c["highway_halo"]}" stroke-width="4" priority="-2"/></rule>')
    w(f'<rule e="way" k="highway" v="trunk|motorway" zoom-min="10" zoom-max="12">'
      f'<pathText k="ref" font-size="12" font-style="bold" fill="{c["highway_text"]}" stroke="{c["highway_halo"]}" stroke-width="3" priority="-3"/></rule>')
    w('</rule>')

    # water and big-place names
    w(f'<rule e="node" k="natural|place" v="bay|sea|ocean|island" zoom-min="11">'
      f'<caption k="name" font-size="13" font-style="italic" fill="{c["water_text"]}" stroke="{c["halo"]}" stroke-width="2" priority="5"/></rule>')
    w(f'<rule e="node" k="place" v="neighbourhood|quarter" zoom-min="15">'
      f'<caption k="name" font-size="12" fill="{c["suburb"]}" stroke="{c["halo"]}" stroke-width="3" priority="8"/></rule>')
    w(f'<rule e="node" k="place" v="suburb" zoom-min="13">'
      f'<caption k="name" font-size="14" fill="{c["suburb"]}" stroke="{c["halo"]}" stroke-width="3" priority="15"/></rule>')
    w(f'<rule e="node" k="place" v="village|hamlet" zoom-min="12">'
      f'<caption k="name" font-size="14" fill="{c["town"]}" stroke="{c["halo"]}" stroke-width="3" priority="18"/></rule>')
    w(f'<rule e="node" k="place" v="town" zoom-min="9">'
      f'<caption k="name" font-size="16" fill="{c["town"]}" stroke="{c["halo"]}" stroke-width="3" priority="30"/></rule>')
    w(f'<rule e="node" k="place" v="city" zoom-min="6">'
      f'<caption k="name" font-size="19" font-style="bold" fill="{c["city"]}" stroke="{c["halo"]}" stroke-width="3" priority="40"/></rule>')

    # places with Google-style icons (tools/maptheme/icons.py) and their names beside them, in the icon's colour
    for key, vals, icon, zmin, colour, prio in POI_ICONS:
        col = colour if c is DAY else NIGHT_POI.get(icon, colour)
        w(f'<rule e="any" k="{key}" v="{vals}" zoom-min="{zmin}">'
          f'<symbol id="i-{icon}-{zmin}" src="icons/{icon}.png" symbol-width="18" symbol-height="18" priority="{prio}"/>'
          f'<caption k="name" symbol-id="i-{icon}-{zmin}" position="right" font-size="12" font-style="bold" fill="{col}" '
          f'stroke="{c["halo"]}" stroke-width="3" priority="{prio - 1}"/></rule>')
    # other landmarks: name only, small and grey
    w(f'<rule e="any" k="leisure|tourism|aeroway" v="park|stadium|attraction|museum|aerodrome" zoom-min="17">'
      f'<caption k="name" font-size="12" fill="{c["poi_text"]}" stroke="{c["halo"]}" stroke-width="3" priority="2"/></rule>')

    w('</rendertheme>')
    return "\n".join(out) + "\n"


if __name__ == "__main__":
    root = Path(__file__).resolve().parents[2]
    dst = root / "app/src/main/assets/maptheme"
    dst.mkdir(parents=True, exist_ok=True)
    (dst / "google-day.xml").write_text(theme(DAY), encoding="utf-8")
    (dst / "google-night.xml").write_text(theme(NIGHT), encoding="utf-8")
    print("wrote", dst / "google-day.xml", "and google-night.xml")
