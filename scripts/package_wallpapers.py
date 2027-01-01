#!/usr/bin/env python3
"""
Packages and validates all default `.wwp` wallpaper packages under `wallpapers/defaults/<id>/`.

Checks:
- `manifest.json`, `index.html`, and `preview.png` exist at the package root.
- `schemaVersion == 1`, `type == "web"`, and `id` matches the folder name.
- Zero external `http://` or `https://` URLs exist in `index.html`.
- Writes flat `.wwp` archives (no outer wrapper directory) to `wallpapers/dist/<id>.wwp`.
"""

import json
import os
import re
import sys
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DEFAULTS_DIR = os.path.join(ROOT, "wallpapers", "defaults")
DIST_DIR = os.path.join(ROOT, "wallpapers", "dist")
EXTERNAL_URL_RE = re.compile(r"https?://", re.IGNORECASE)


def validate_and_package(pkg_dir: str, pkg_id: str) -> str:
    manifest_path = os.path.join(pkg_dir, "manifest.json")
    if not os.path.isfile(manifest_path):
        raise ValueError(f"{pkg_id}: missing manifest.json")

    with open(manifest_path, "r", encoding="utf-8") as f:
        manifest = json.load(f)

    if manifest.get("schemaVersion") != 1:
        raise ValueError(f"{pkg_id}: schemaVersion must be 1, got {manifest.get('schemaVersion')}")
    if manifest.get("id") != pkg_id:
        raise ValueError(f"{pkg_id}: manifest id '{manifest.get('id')}' does not match folder '{pkg_id}'")
    if manifest.get("type") != "web":
        raise ValueError(f"{pkg_id}: unsupported type '{manifest.get('type')}'")

    entry = manifest.get("entry", "index.html")
    preview = manifest.get("preview", "preview.png")
    entry_path = os.path.join(pkg_dir, entry)
    preview_path = os.path.join(pkg_dir, preview)

    if not os.path.isfile(entry_path):
        raise ValueError(f"{pkg_id}: missing entry '{entry}'")
    if not os.path.isfile(preview_path):
        raise ValueError(f"{pkg_id}: missing preview '{preview}'")

    with open(entry_path, "r", encoding="utf-8") as f:
        html = f.read()
    match = EXTERNAL_URL_RE.search(html)
    if match:
        raise ValueError(f"{pkg_id}: external URL '{match.group(0)}' found in {entry}")

    os.makedirs(DIST_DIR, exist_ok=True)
    out_wwp = os.path.join(DIST_DIR, f"{pkg_id}.wwp")
    with zipfile.ZipFile(out_wwp, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        for fname in sorted(os.listdir(pkg_dir)):
            fpath = os.path.join(pkg_dir, fname)
            if os.path.isfile(fpath):
                zf.write(fpath, arcname=fname)

    # Verify flat archive structure
    with zipfile.ZipFile(out_wwp, "r") as zf:
        names = zf.namelist()
        if "manifest.json" not in names or entry not in names or preview not in names:
            raise ValueError(f"{pkg_id}: archive missing required root files: {names}")

    return out_wwp


def main() -> int:
    if not os.path.isdir(DEFAULTS_DIR):
        print(f"Missing defaults directory: {DEFAULTS_DIR}", file=sys.stderr)
        return 1

    pkg_ids = sorted(
        d for d in os.listdir(DEFAULTS_DIR)
        if os.path.isdir(os.path.join(DEFAULTS_DIR, d))
    )
    if not pkg_ids:
        print("No default wallpaper packages found.", file=sys.stderr)
        return 1

    for pkg_id in pkg_ids:
        out_path = validate_and_package(os.path.join(DEFAULTS_DIR, pkg_id), pkg_id)
        print(f"OK  {pkg_id} -> {os.path.relpath(out_path, ROOT)}")

    return 0


if __name__ == "__main__":
    sys.exit(main())
