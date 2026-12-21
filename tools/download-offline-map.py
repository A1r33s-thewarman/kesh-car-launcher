#!/usr/bin/env python3
"""Download a raster map area and create an osmdroid SQLite archive.

Example (Google normal map raster tiles):
  python3 tools/download-offline-map.py \
    --bbox=-9.30,38.65,-9.05,38.82 \
    --name="Lisbon" --zmin=5 --zmax=16 \
    --url="https://mt1.google.com/vt/lyrs=m&x={x}&y={y}&z={z}" \
    -o lisbon.sqlite

The output is compatible with osmdroid SQLite archives and contains:
  lisbon.sqlite       raster tiles
  lisbon.metadata.json geographic metadata

This script does not add the archive to an Android device. Copy both files
to USB and import them in a future launcher importer.

Google tile endpoints are not a supported third-party download API. Use
only where permitted by the tile provider's terms.
"""

import argparse
import concurrent.futures
import json
import math
import sqlite3
import sys
import threading
import time
from pathlib import Path
from urllib.error import HTTPError, URLError
from urllib.parse import urlparse
from urllib.request import Request, urlopen

USER_AGENT = "KeshCar/1.0 (+https://github.com/Kesh-2k/kesh-car-launcher)"
MAX_TILES = 40_000
AVG_TILE_BYTES = 15 * 1024


def java_hash(text):
    """Match Java String.hashCode() used by Home.UrlTiles."""
    h = 0
    for ch in text:
        h = (31 * h + ord(ch)) & 0xFFFFFFFF
    if h >= 0x80000000:
        h -= 0x100000000
    return h


def provider_name(url_template):
    value = java_hash(url_template) & 0xFFFFFFFF
    return "url-" + format(value, "x").lower()


def parse_bbox(value):
    parts = [float(v.strip()) for v in value.split(",")]
    if len(parts) != 4:
        raise argparse.ArgumentTypeError("bbox must be W,S,E,N")
    west, south, east, north = parts
    if not -180 <= west <= 180 or not -180 <= east <= 180:
        raise argparse.ArgumentTypeError("longitude must be between -180 and 180")
    if not -85.0511 <= south <= 85.0511 or not -85.0511 <= north <= 85.0511:
        raise argparse.ArgumentTypeError("latitude must be between -85.0511 and 85.0511")
    if west >= east or south >= north:
        raise argparse.ArgumentTypeError("bbox must have west < east and south < north")
    return west, south, east, north


def tile_xyz(lat, lon, z):
    n = 1 << z
    x = int(math.floor((lon + 180.0) / 360.0 * n))
    lat = max(-85.05112878, min(85.05112878, lat))
    lat_r = math.radians(lat)
    y = int(math.floor((1.0 - math.asinh(math.tan(lat_r)) / math.pi) / 2.0 * n))
    return max(0, min(n - 1, x)), max(0, min(n - 1, y))


def osmdroid_key(z, x, y):
    # MapTileIndex: zoom in bits 58-61, x in 29-57, y in 0-28.
    value = (z << 58) | (x << 29) | y
    if value >= 0x8000000000000000:
        value -= 0x10000000000000000
    return value


def tile_jobs(west, south, east, north, zmin, zmax):
    for z in range(zmin, zmax + 1):
        x0, y0 = tile_xyz(north, west, z)
        x1, y1 = tile_xyz(south, east, z)
        for x in range(x0, x1 + 1):
            for y in range(y0, y1 + 1):
                yield z, x, y


def download_tile(url_template, z, x, y, timeout, retries):
    url = (url_template
           .replace("{z}", str(z))
           .replace("{x}", str(x))
           .replace("{y}", str(y))
           .replace("{s}", "a"))
    last_error = None
    for attempt in range(retries + 1):
        try:
            req = Request(url, headers={"User-Agent": USER_AGENT})
            with urlopen(req, timeout=timeout) as response:
                data = response.read()
                content_type = response.headers.get("Content-Type", "")
                if not data:
                    raise RuntimeError("empty tile")
                if b"text/html" in content_type.lower().encode() or data[:5] == b"<!DOC":
                    raise RuntimeError("server returned a non-raster response")
                return data
        except (HTTPError, URLError, TimeoutError, RuntimeError) as exc:
            last_error = exc
            if attempt < retries:
                time.sleep(0.5 * (attempt + 1))
    raise last_error


def main():
    ap = argparse.ArgumentParser(description="Create an osmdroid-compatible offline raster map archive.")
    ap.add_argument("--bbox", required=True, type=parse_bbox, help="W,S,E,N in degrees")
    ap.add_argument("--name", default="Offline map", help="display name")
    ap.add_argument("--zmin", type=int, default=5, help="minimum zoom, default 5")
    ap.add_argument("--zmax", type=int, default=16, help="maximum zoom, default 16")
    ap.add_argument("--url", default="https://mt1.google.com/vt/lyrs=m&x={x}&y={y}&z={z}",
                    help="raster URL template")
    ap.add_argument("-o", "--output", default="offline-map.sqlite", help="SQLite output file")
    ap.add_argument("--workers", type=int, default=8, help="parallel downloads")
    ap.add_argument("--timeout", type=int, default=20, help="HTTP timeout in seconds")
    ap.add_argument("--retries", type=int, default=3, help="retries per tile")
    ap.add_argument("--metadata", action="store_true", help="also write a .metadata.json sidecar")
    args = ap.parse_args()

    if not 0 <= args.zmin <= args.zmax <= 19:
        ap.error("zoom levels must satisfy 0 <= zmin <= zmax <= 19")
    if args.workers < 1:
        ap.error("workers must be at least 1")
    for placeholder in ("{z}", "{x}", "{y}"):
        if placeholder not in args.url:
            ap.error("URL must contain {z}, {x}, and {y}")

    west, south, east, north = args.bbox
    jobs = list(tile_jobs(west, south, east, north, args.zmin, args.zmax))
    if len(jobs) > MAX_TILES:
        ap.error(f"area has {len(jobs):,} tiles; the hard limit is {MAX_TILES:,}")

    print(f"Area: {args.name}")
    print(f"Bounds: W={west}, S={south}, E={east}, N={north}")
    print(f"Zoom: {args.zmin}-{args.zmax}")
    print(f"Tiles: {len(jobs):,} (estimated {len(jobs) * AVG_TILE_BYTES // 1048576:.1f} MB)")

    output = Path(args.output).expanduser().resolve()
    output.parent.mkdir(parents=True, exist_ok=True)

    provider = provider_name(args.url)
    con = sqlite3.connect(str(output))
    con.execute("PRAGMA journal_mode=WAL")
    con.execute("PRAGMA synchronous=NORMAL")
    con.execute("CREATE TABLE IF NOT EXISTS tiles (key INTEGER PRIMARY KEY, provider TEXT, tile BLOB)")
    con.execute("CREATE INDEX IF NOT EXISTS provider_index ON tiles(provider)")

    write_lock = threading.Lock()
    downloaded = 0
    failed = 0

    def worker(job):
        z, x, y = job
        try:
            data = download_tile(args.url, z, x, y, args.timeout, args.retries)
            return z, x, y, data, None
        except Exception as exc:
            return z, x, y, None, exc

    print("Downloading...", flush=True)
    try:
        with concurrent.futures.ThreadPoolExecutor(max_workers=args.workers) as executor:
            futures = {executor.submit(worker, job): job for job in jobs}
            batch = []
            for future in concurrent.futures.as_completed(futures):
                z, x, y, data, error = future.result()
                if error is not None:
                    failed += 1
                    if failed <= 10:
                        print(f"Failed z={z} x={x} y={y}: {error}", file=sys.stderr)
                elif data is not None:
                    batch.append((osmdroid_key(z, x, y), provider, sqlite3.Binary(data)))
                    downloaded += 1

                if len(batch) >= 250:
                    with write_lock:
                        con.executemany("INSERT OR REPLACE INTO tiles(key, provider, tile) VALUES (?, ?, ?)", batch)
                        con.commit()
                    batch.clear()

                done = downloaded + failed
                if done % 500 == 0 or done == len(jobs):
                    print(f"Progress: {done:,}/{len(jobs):,} ({downloaded:,} downloaded, {failed:,} failed)", flush=True)

            if batch:
                con.executemany("INSERT OR REPLACE INTO tiles(key, provider, tile) VALUES (?, ?, ?)", batch)
                con.commit()
    finally:
        con.close()

    if failed:
        print(f"Warning: {failed:,} tiles failed and are not included.", file=sys.stderr)

    metadata = {
        "id": output.stem,
        "name": args.name,
        "source": provider,
        "tileUrl": args.url,
        "north": north,
        "south": south,
        "east": east,
        "west": west,
        "maxZoom": args.zmax,
        "tiles": downloaded,
        "archive": output.name,
        "format": "osmdroid-sqlite-v1"
    }

    metadata_path = output.with_suffix(output.suffix + ".metadata.json")
    if args.metadata:
        metadata_path.write_text(json.dumps(metadata, indent=2), encoding="utf-8")

    print(f"Archive: {output}")
    if args.metadata:
        print(f"Metadata: {metadata_path}")
    print(f"Completed: {downloaded:,} tiles, {failed:,} failures")


if __name__ == "__main__":
    main()
