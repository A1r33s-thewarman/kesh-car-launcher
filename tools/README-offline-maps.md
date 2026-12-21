# Downloading offline raster maps on a PC

Use `download-offline-map.py` to prepare an osmdroid SQLite archive on a PC and copy it to the Android unit by USB.

## Requirements

- Python 3
- Network access to the selected raster tile server

## Example

```sh
python3 tools/download-offline-map.py \
  --bbox=-9.30,38.65,-9.05,38.82 \
  --name="Lisbon" \
  --zmin=5 \
  --zmax=16 \
  --url="https://mt1.google.com/vt/lyrs=m&x={x}&y={y}&z={z}" \
  --metadata \
  -o lisbon.sqlite
```

The bbox is `W,S,E,N`:

- West longitude
- South latitude
- East longitude
- North latitude

Outputs:

```text
lisbon.sqlite
lisbon.sqlite.metadata.json
```

The tile server must be allowed to provide raster tiles for third-party/offline use. Google endpoints are not a supported third-party download API and may violate provider terms or stop working. Use only when you have permission.

## Options

- `--zmin`: lowest downloaded zoom level
- `--zmax`: highest downloaded zoom level
- `--workers`: concurrent HTTP requests
- `--timeout`: per-request timeout
- `--retries`: retries for failed tiles
- `--metadata`: write the sidecar JSON metadata file

The script rejects areas above 40,000 tiles. A typical town at zoom 5–16 may fit, but the exact size depends on its bounds.

## Importing later

Copy the SQLite and metadata files to a USB drive. A future launcher importer should:

1. Copy the SQLite file into `getFilesDir()/osm/`.
2. Read the JSON metadata.
3. Register the archive in the app's `offline_maps` preference.
4. Configure osmdroid to use the matching tile URL template.
