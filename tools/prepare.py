"""Refresh the bundled OSM snapshot; all coordinates use longitude, latitude."""
import json
import urllib.request
from pathlib import Path
import xml.etree.ElementTree as ET

assets = Path(__file__).resolve().parents[1] / "app/src/main/assets"
assets.mkdir(parents=True, exist_ok=True)
request = urllib.request.Request("https://api.openstreetmap.org/api/0.6/map?bbox=74.591,42.863,74.615,42.884", headers={"User-Agent":"ComfortPathUniversity/1.0"})
root = ET.fromstring(urllib.request.urlopen(request, timeout=60).read())
nodes = {n.get("id"): [float(n.get("lon")), float(n.get("lat"))] for n in root.findall("node")}
objects = []
addresses = []
for element in root:
    tags = {t.get("k"):t.get("v") for t in element.findall("tag")}
    pts = [nodes[n.get("ref")] for n in element.findall("nd") if n.get("ref") in nodes] if element.tag=="way" else [nodes[element.get("id")]] if element.tag=="node" else []
    if not pts:
        continue
    if tags.get("addr:street") and tags.get("addr:housenumber"):
        addresses.append([tags["addr:street"]+" "+tags["addr:housenumber"],*pts[0]])
    tree = tags.get("natural")=="tree"
    if not tree and not ("building" in tags and len(pts)>=4 and pts[0]==pts[-1]):
        continue
    def number(key):
        try: return float(tags.get(key,"").replace(" m",""))
        except ValueError: return 0
    h = number("height")
    objects.append(dict(points=pts,height=h or (8 if tree else 3*number("building:levels")),radius=(number("diameter_crown") or 6)/2 if tree else 0,estimated=not h or tree))
for name,data in [("objects",objects),("addresses",addresses)]:
    (assets/(name+".json")).write_text(json.dumps(data,ensure_ascii=False,separators=(",",":")),encoding="utf8")
print(len(objects),"objects;",len(addresses),"addresses")
