"""Build compact Bishkek-wide offline assets (objects.bin, graph.bin, addresses.tsv) from OSM PBF."""
import argparse
import collections
import math
import re
import struct
import tempfile
import urllib.request
from pathlib import Path

import osmium

# Active routing/search coverage: full Bishkek (~16.3 km x 13.9 km)
COVERAGE_MIN_LON = 74.500
COVERAGE_MAX_LON = 74.700
COVERAGE_MIN_LAT = 42.805
COVERAGE_MAX_LAT = 42.930

# ~500m outer buffer so boundary buildings & edge streets never clip abruptly
BBOX_MIN_LON = 74.495
BBOX_MAX_LON = 74.705
BBOX_MIN_LAT = 42.800
BBOX_MAX_LAT = 42.935

ORIGIN_LON = 74.6
ORIGIN_LAT = 42.87
METERS_PER_LON = 81600.0
METERS_PER_LAT = 111100.0

MAX_CONTRACTED_EDGE_M = 90.0

PEDESTRIAN_SPEED = {
    "footway": 1.38,
    "path": 1.38,
    "pedestrian": 1.38,
    "living_street": 1.38,
    "residential": 1.36,
    "cycleway": 1.35,
    "unclassified": 1.34,
    "service": 1.32,
    "tertiary": 1.30,
    "tertiary_link": 1.30,
    "secondary": 1.24,
    "secondary_link": 1.24,
    "track": 1.25,
    "primary": 1.15,
    "primary_link": 1.15,
    "trunk": 1.05,
    "trunk_link": 1.05,
    "steps": 0.92,
}

POI_KEYS = {
    "amenity": {
        "university", "college", "hospital", "clinic", "marketplace", "theatre",
        "cinema", "library", "bus_station", "arts_centre", "community_centre",
        "place_of_worship", "townhall",
    },
    "leisure": {"park", "stadium", "garden", "sports_centre"},
    "tourism": {"attraction", "museum", "gallery", "viewpoint", "monument"},
    "shop": {"mall", "department_store", "supermarket"},
    "place": {"square", "suburb", "neighbourhood", "quarter"},
    "railway": {"station"},
}

NUM_RE = re.compile(r"[-+]?\d+(?:[.,]\d+)?")


def parse_number(value: str | None) -> float:
    if not value:
        return 0.0
    m = NUM_RE.search(value)
    if not m:
        return 0.0
    try:
        v = float(m.group(0).replace(",", "."))
        return v if v > 0.0 and math.isfinite(v) else 0.0
    except ValueError:
        return 0.0


def in_bbox(lon: float, lat: float) -> bool:
    return BBOX_MIN_LON <= lon <= BBOX_MAX_LON and BBOX_MIN_LAT <= lat <= BBOX_MAX_LAT


def in_coverage(lon: float, lat: float) -> bool:
    return COVERAGE_MIN_LON <= lon <= COVERAGE_MAX_LON and COVERAGE_MIN_LAT <= lat <= COVERAGE_MAX_LAT


def dist_m(lon1: float, lat1: float, lon2: float, lat2: float) -> float:
    return math.hypot((lon1 - lon2) * METERS_PER_LON, (lat1 - lat2) * METERS_PER_LAT)


def clean_label(text: str) -> str:
    return " ".join(text.replace("\t", " ").replace("\r", " ").replace("\n", " ").split())


class BishkekCollector(osmium.SimpleHandler):
    def __init__(self) -> None:
        super().__init__()
        self.nodes: dict[int, tuple[float, float]] = {}
        self.objects: list[tuple[list[tuple[float, float]], float, float, bool]] = []
        self.addresses: dict[str, tuple[str, float, float]] = {}
        self.raw_ways: list[tuple[list[int], float]] = []

    def _add_address(self, label: str, lon: float, lat: float) -> None:
        if not in_coverage(lon, lat):
            return
        cleaned = clean_label(label)
        if not cleaned or len(cleaned) < 2:
            return
        key = cleaned.lower()
        if key not in self.addresses:
            self.addresses[key] = (cleaned, lon, lat)

    def _maybe_poi(self, tags: osmium.osm.TagList, lon: float, lat: float) -> None:
        name = tags.get("name:ru") or tags.get("name")
        if not name:
            return
        for k, allowed in POI_KEYS.items():
            v = tags.get(k)
            if v in allowed:
                self._add_address(name, lon, lat)
                return

    def node(self, n: osmium.osm.Node) -> None:
        if not n.location.valid():
            return
        lon = n.location.lon
        lat = n.location.lat
        # Keep slightly wider margin for ways crossing the outer buffer
        if not (BBOX_MIN_LON - 0.01 <= lon <= BBOX_MAX_LON + 0.01 and BBOX_MIN_LAT - 0.01 <= lat <= BBOX_MAX_LAT + 0.01):
            return
        self.nodes[n.id] = (lon, lat)
        if not n.tags:
            return
        if in_bbox(lon, lat):
            street = n.tags.get("addr:street")
            housenumber = n.tags.get("addr:housenumber")
            if street and housenumber:
                self._add_address(f"{street} {housenumber}", lon, lat)
            self._maybe_poi(n.tags, lon, lat)
            if n.tags.get("natural") == "tree":
                h = parse_number(n.tags.get("height"))
                crown = parse_number(n.tags.get("diameter_crown"))
                self.objects.append(([(lon, lat)], h or 8.0, (crown or 6.0) / 2.0, True))

    def way(self, w: osmium.osm.Way) -> None:
        if not w.tags or len(w.nodes) < 2:
            return
        refs = [nd.ref for nd in w.nodes]
        pts = []
        any_inside = False
        for ref in refs:
            pt = self.nodes.get(ref)
            if pt is None:
                pts = []
                break
            pts.append(pt)
            if not any_inside and in_bbox(pt[0], pt[1]):
                any_inside = True
        if not pts or not any_inside:
            return

        # Addresses & POIs on ways
        street = w.tags.get("addr:street")
        housenumber = w.tags.get("addr:housenumber")
        cx = sum(p[0] for p in pts) / len(pts)
        cy = sum(p[1] for p in pts) / len(pts)
        if street and housenumber:
            self._add_address(f"{street} {housenumber}", cx, cy)
        self._maybe_poi(w.tags, cx, cy)

        # Buildings for shade engine
        bldg = w.tags.get("building")
        if bldg and bldg != "no" and len(pts) >= 4 and refs[0] == refs[-1]:
            # Deduplicate consecutive identical points while preserving closure
            dedup = [pts[0]]
            for p in pts[1:]:
                if p != dedup[-1]:
                    dedup.append(p)
            if len(dedup) >= 4 and dedup[0] == dedup[-1]:
                h = parse_number(w.tags.get("height"))
                levels = parse_number(w.tags.get("building:levels"))
                height = h if h > 0.0 else (3.0 * levels if levels > 0.0 else 0.0)
                estimated = h <= 0.0
                self.objects.append((dedup, height, 0.0, estimated))

        # Pedestrian road graph
        hw = w.tags.get("highway")
        speed = PEDESTRIAN_SPEED.get(hw) if hw else None
        if speed is not None:
            if w.tags.get("area") == "yes" or w.tags.get("indoor") == "yes":
                return
            foot = w.tags.get("foot")
            if foot in ("no", "private"):
                return
            access = w.tags.get("access")
            if access in ("private", "no") and foot not in ("yes", "designated", "permissive"):
                return
            self.raw_ways.append((refs, speed))


def build_graph(nodes: dict[int, tuple[float, float]], raw_ways: list[tuple[list[int], float]]):
    # Build undirected adjacency of elementary segments (filtering out zero-length/duplicate segments)
    adj: dict[int, list[tuple[int, float, float, list[tuple[float, float]]]]] = collections.defaultdict(list)
    seen_pairs: set[tuple[int, int]] = set()
    for refs, speed in raw_ways:
        for i in range(len(refs) - 1):
            u, v = refs[i], refs[i + 1]
            if u == v:
                continue
            key = (u, v) if u < v else (v, u)
            if key in seen_pairs:
                continue
            pu = nodes.get(u)
            pv = nodes.get(v)
            if pu is None or pv is None:
                continue
            if not (in_bbox(pu[0], pu[1]) or in_bbox(pv[0], pv[1])):
                continue
            d = dist_m(pu[0], pu[1], pv[0], pv[1])
            if d < 0.2:
                continue
            seen_pairs.add(key)
            adj[u].append((v, d, speed, []))
            adj[v].append((u, d, speed, []))

    if not adj:
        raise RuntimeError("No pedestrian edges extracted from OSM data")

    # Keep only the largest connected component so every snapped node pair is reachable
    visited: set[int] = set()
    best_comp: set[int] = set()
    for start in adj:
        if start in visited:
            continue
        comp: set[int] = set()
        q = collections.deque([start])
        visited.add(start)
        comp.add(start)
        while q:
            cur = q.popleft()
            for nb, _, _, _ in adj[cur]:
                if nb not in visited:
                    visited.add(nb)
                    comp.add(nb)
                    q.append(nb)
        if len(comp) > len(best_comp):
            best_comp = comp

    adj = {u: [e for e in edges if e[0] in best_comp] for u, edges in adj.items() if u in best_comp}

    # Contract degree-2 pass-through nodes up to MAX_CONTRACTED_EDGE_M
    # Keep nodes with degree != 2, or where contracting would exceed max length or mix speeds
    removed: set[int] = set()
    for u in list(adj.keys()):
        if u in removed:
            continue
        edges = adj[u]
        if len(edges) != 2:
            continue
        (a, len_a, spd_a, geom_a), (b, len_b, spd_b, geom_b) = edges
        if a == b or a in removed or b in removed:
            continue
        if abs(spd_a - spd_b) > 1e-4:
            continue
        total_len = len_a + len_b
        if total_len > MAX_CONTRACTED_EDGE_M:
            continue
        # Avoid creating parallel edges between a and b (keep simple graph)
        if any(nb == b for nb, _, _, _ in adj[a]):
            continue
        # Intermediate geometry from a -> b is reversed(geom_a) + [nodes[u]] + geom_b
        # Note: geom_a was stored for u -> a, so a -> u is reversed(geom_a)
        pt_u = nodes[u]
        geom_ab = list(reversed(geom_a)) + [pt_u] + list(geom_b)
        geom_ba = list(reversed(geom_ab))

        adj[a] = [e for e in adj[a] if e[0] != u]
        adj[b] = [e for e in adj[b] if e[0] != u]
        adj[a].append((b, total_len, spd_a, geom_ab))
        adj[b].append((a, total_len, spd_a, geom_ba))
        del adj[u]
        removed.add(u)

    # Re-index nodes densely [0..nodeCount-1]
    node_ids = sorted(adj.keys())
    id_to_idx = {nid: i for i, nid in enumerate(node_ids)}
    node_lon = [nodes[nid][0] for nid in node_ids]
    node_lat = [nodes[nid][1] for nid in node_ids]

    edge_offsets = [0]
    edge_to: list[int] = []
    edge_len: list[float] = []
    edge_sec: list[float] = []
    edge_geom_start = [0]
    geom_lon: list[float] = []
    geom_lat: list[float] = []

    for nid in node_ids:
        for nb, length, speed, mid_pts in adj[nid]:
            edge_to.append(id_to_idx[nb])
            edge_len.append(length)
            edge_sec.append(length / speed)
            for glon, glat in mid_pts:
                geom_lon.append(glon)
                geom_lat.append(glat)
            edge_geom_start.append(len(geom_lon))
        edge_offsets.append(len(edge_to))

    return (
        node_lon,
        node_lat,
        edge_offsets,
        edge_to,
        edge_len,
        edge_sec,
        edge_geom_start,
        geom_lon,
        geom_lat,
    )


def write_objects_bin(path: Path, objects: list[tuple[list[tuple[float, float]], float, float, bool]]) -> None:
    count = len(objects)
    vert_offsets = [0]
    vx: list[float] = []
    vy: list[float] = []
    heights: list[float] = []
    radii: list[float] = []
    flags = bytearray(count)

    for i, (pts, h, r, est) in enumerate(objects):
        for lon, lat in pts:
            vx.append((lon - ORIGIN_LON) * METERS_PER_LON)
            vy.append((lat - ORIGIN_LAT) * METERS_PER_LAT)
        vert_offsets.append(len(vx))
        heights.append(h)
        radii.append(r)
        flags[i] = 1 if est else 0

    total_verts = len(vx)
    with path.open("wb") as f:
        f.write(b"CPO1")
        f.write(struct.pack("<ii", count, total_verts))
        f.write(struct.pack(f"<{count + 1}i", *vert_offsets))
        f.write(struct.pack(f"<{total_verts}f", *vx))
        f.write(struct.pack(f"<{total_verts}f", *vy))
        f.write(struct.pack(f"<{count}f", *heights))
        f.write(struct.pack(f"<{count}f", *radii))
        f.write(flags)


def write_graph_bin(path: Path, graph_tuple) -> None:
    (
        node_lon,
        node_lat,
        edge_offsets,
        edge_to,
        edge_len,
        edge_sec,
        edge_geom_start,
        geom_lon,
        geom_lat,
    ) = graph_tuple
    n = len(node_lon)
    e = len(edge_to)
    g = len(geom_lon)
    with path.open("wb") as f:
        f.write(b"CPG1")
        f.write(struct.pack("<iii", n, e, g))
        f.write(struct.pack(f"<{n}f", *node_lon))
        f.write(struct.pack(f"<{n}f", *node_lat))
        f.write(struct.pack(f"<{n + 1}i", *edge_offsets))
        f.write(struct.pack(f"<{e}i", *edge_to))
        f.write(struct.pack(f"<{e}f", *edge_len))
        f.write(struct.pack(f"<{e}f", *edge_sec))
        f.write(struct.pack(f"<{e + 1}i", *edge_geom_start))
        f.write(struct.pack(f"<{g}f", *geom_lon))
        f.write(struct.pack(f"<{g}f", *geom_lat))


def write_addresses_tsv(path: Path, addresses: dict[str, tuple[str, float, float]]) -> None:
    rows = sorted(addresses.values(), key=lambda x: x[0].lower())
    with path.open("w", encoding="utf-8", newline="\n") as f:
        for label, lon, lat in rows:
            f.write(f"{label}\t{lon:.6f}\t{lat:.6f}\n")


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--pbf", type=Path, default=None, help="Path to kyrgyzstan-latest.osm.pbf")
    args = parser.parse_args()

    assets = Path(__file__).resolve().parents[1] / "app/src/main/assets"
    assets.mkdir(parents=True, exist_ok=True)

    tmp_file = None
    pbf_path = args.pbf
    if pbf_path is None:
        tmp_file = tempfile.NamedTemporaryFile(suffix=".osm.pbf", delete=False)
        tmp_file.close()
        pbf_path = Path(tmp_file.name)
        print("Downloading kyrgyzstan-latest.osm.pbf from Geofabrik...")
        req = urllib.request.Request(
            "https://download.geofabrik.de/asia/kyrgyzstan-latest.osm.pbf",
            headers={"User-Agent": "ComfortPath/1.4"},
        )
        with urllib.request.urlopen(req, timeout=180) as r, pbf_path.open("wb") as out:
            while chunk := r.read(1024 * 1024):
                out.write(chunk)

    try:
        print(f"Parsing {pbf_path}...")
        collector = BishkekCollector()
        collector.apply_file(str(pbf_path), locations=False)
        print(
            f"Collected {len(collector.objects)} shade objects, "
            f"{len(collector.addresses)} addresses/POIs, "
            f"{len(collector.raw_ways)} pedestrian ways"
        )

        graph = build_graph(collector.nodes, collector.raw_ways)
        print(
            f"Graph LCC: {len(graph[0])} nodes, {len(graph[3])} directed edges, "
            f"{len(graph[7])} intermediate geom points"
        )

        obj_path = assets / "objects.bin"
        grp_path = assets / "graph.bin"
        adr_path = assets / "addresses.tsv"

        write_objects_bin(obj_path, collector.objects)
        write_graph_bin(grp_path, graph)
        write_addresses_tsv(adr_path, collector.addresses)

        print(
            f"Wrote objects.bin ({obj_path.stat().st_size:,} B), "
            f"graph.bin ({grp_path.stat().st_size:,} B), "
            f"addresses.tsv ({adr_path.stat().st_size:,} B)"
        )
    finally:
        if tmp_file is not None:
            pbf_path.unlink(missing_ok=True)


if __name__ == "__main__":
    main()
