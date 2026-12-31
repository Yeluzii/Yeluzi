#!/usr/bin/env python3
"""把一块或多块区域的 OSM 栅格瓦片打包成 MBTiles（SQLite），供离线导航 App 导入。

用法一（单区域，兼容旧写法）:
    python3 make_mbtiles.py 输出.mbtiles west south east north minzoom maxzoom

用法二（多区域，不同缩放范围）:
    python3 make_mbtiles.py 输出.mbtiles "west,south,east,north,minzoom,maxzoom" ["west,south,east,north,minzoom,maxzoom" ...]

例（南京）:
    python3 make_mbtiles.py 南京.mbtiles \
        "118.33,31.23,119.25,32.62,9,13" \
        "118.62,31.88,118.95,32.20,14,15" \
        "118.72,31.98,118.93,32.15,16,16" \
        "118.755,32.025,118.815,32.085,17,17"
"""
import math
import os
import sqlite3
import sys
import time
import urllib.request
from concurrent.futures import ThreadPoolExecutor

TILE_URL = "https://tile.openstreetmap.de/{z}/{x}/{y}.png"
UA = "YeLuZi/0.9 (personal offline map pack; non-commercial)"
WORKERS = 10


def deg2num(lat, lon, z):
    n = 2 ** z
    x = int((lon + 180.0) / 360.0 * n)
    lat_r = math.radians(lat)
    y = int((1.0 - math.asinh(math.tan(lat_r)) / math.pi) / 2.0 * n)
    return x, y


def fetch(z, x, y):
    url = TILE_URL.format(z=z, x=x, y=y)
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    for attempt in range(2):
        try:
            with urllib.request.urlopen(req, timeout=20) as r:
                if r.status == 200:
                    return z, x, y, r.read()
        except Exception:
            time.sleep(0.6)
    return z, x, y, None


def parse_regions(argv):
    """返回 [(west, south, east, north, minz, maxz), ...]"""
    if len(argv) == 7:
        west, south, east, north = map(float, argv[1:5])
        return [(west, south, east, north, int(argv[5]), int(argv[6]))]
    if len(argv) < 3:
        raise SystemExit(__doc__)
    out = []
    for spec in argv[2:]:
        parts = [p.strip() for p in spec.split(",")]
        if len(parts) != 6:
            raise SystemExit("区域格式应为 west,south,east,north,minzoom,maxzoom -> " + spec)
        west, south, east, north = map(float, parts[:4])
        out.append((west, south, east, north, int(parts[4]), int(parts[5])))
    return out


def main():
    regions = parse_regions(sys.argv)
    out = sys.argv[1]

    if os.path.exists(out):
        os.remove(out)
    db = sqlite3.connect(out)
    db.execute("CREATE TABLE metadata (name TEXT, value TEXT)")
    db.execute("CREATE TABLE tiles (zoom_level INTEGER, tile_column INTEGER, tile_row INTEGER, tile_data BLOB)")
    db.execute("CREATE UNIQUE INDEX tile_index ON tiles (zoom_level, tile_column, tile_row)")

    # 合并区域、去重
    tasks = []
    seen = set()
    for west, south, east, north, minz, maxz in regions:
        for z in range(minz, maxz + 1):
            x0, y0 = deg2num(north, west, z)
            x1, y1 = deg2num(south, east, z)
            for x in range(x0, x1 + 1):
                for y in range(y0, y1 + 1):
                    if (z, x, y) not in seen:
                        seen.add((z, x, y))
                        tasks.append((z, x, y))

    bounds = (
        min(r[0] for r in regions),
        min(r[1] for r in regions),
        max(r[2] for r in regions),
        max(r[3] for r in regions),
    )
    db.executemany(
        "INSERT INTO metadata VALUES (?, ?)",
        [
            ("name", "offline"),
            ("format", "png"),
            ("type", "baselayer"),
            ("version", "1.1"),
            ("description", "OSM raster tiles packed for OfflineNav (WGS84 / WebMercator)"),
            ("bounds", "{},{},{},{}".format(*bounds)),
            ("minzoom", str(min(r[4] for r in regions))),
            ("maxzoom", str(max(r[5] for r in regions))),
        ],
    )
    print(f"共 {len(tasks)} 张瓦片（已去重）", flush=True)

    done = 0
    ok = 0
    t0 = time.time()
    with ThreadPoolExecutor(max_workers=WORKERS) as pool:
        for z, x, y, data in pool.map(lambda t: fetch(*t), tasks):
            done += 1
            if data:
                ok += 1
                # MBTiles 用 TMS 的 y（自下而上），需要翻转
                row = (1 << z) - 1 - y
                db.execute(
                    "INSERT OR REPLACE INTO tiles VALUES (?,?,?,?)",
                    (z, x, row, sqlite3.Binary(data)),
                )
            if done % 200 == 0:
                db.commit()
                print(f"  {done}/{len(tasks)} ok={ok} {time.time()-t0:.0f}s", flush=True)
    db.commit()
    db.execute("CREATE INDEX IF NOT EXISTS idx_tiles ON tiles (zoom_level, tile_column, tile_row)")
    db.commit()
    db.close()
    print(f"完成: {ok}/{len(tasks)} 张，{os.path.getsize(out)/1048576:.1f} MB -> {out}", flush=True)


if __name__ == "__main__":
    main()
