#!/usr/bin/env python3
"""Validate and reproducibly build the combined Veltryx model pack.

    python3 Veltryx/tools/import_christmas_hat.py  # only after source edits
    python3 Veltryx/tools/import_candy_cane.py     # only after source edits
    python3 Veltryx/tools/import_tridents.py       # only after source edits
    python3 Veltryx/tools/test_resourcepack.py
    python3 Veltryx/tools/build_resourcepack.py
    python3 Veltryx/tools/build_resourcepack.py --check
"""
from __future__ import annotations

import argparse
import hashlib
import io
import json
from pathlib import Path
import zipfile

from import_christmas_hat import imported_model_and_textures, validate_png

ROOT = Path(__file__).resolve().parents[1]
REPOSITORY = ROOT.parent
PACK = ROOT / "resourcepack"
OUTPUT = ROOT / "resourcepack.zip"


def load_json(path: Path) -> dict:
    return json.loads(path.read_text(encoding="utf-8"))


def validate() -> None:
    # The combined pack must not alter the existing totem or its range metadata.
    with zipfile.ZipFile(REPOSITORY / "ShardTools/resourcepack.zip") as original:
        for name in original.namelist():
            if name.endswith("/") or name == "README.md":
                continue
            path = PACK / name
            if not path.is_file() or path.read_bytes() != original.read(name):
                raise ValueError(f"Existing ShardTools resource changed: {name}")
    if (PACK / "assets/minecraft/items/totem_of_undying.json").exists():
        raise ValueError("The combined pack must not override ordinary vanilla totems")

    for model_id in ("christmas_hat", "candy_cane", "shard_trident", "theo_trident"):
        definition = load_json(PACK / f"assets/veltryx/items/{model_id}.json")
        if definition != {"model": {"type": "minecraft:model", "model": f"veltryx:item/{model_id}"}}:
            raise ValueError(f"The {model_id} item-model definition has changed unexpectedly")
        expected, textures = imported_model_and_textures(
            REPOSITORY / f"assets/{model_id}.json", REPOSITORY / f"assets/{model_id}.bbmodel", model_id)
        actual = load_json(PACK / f"assets/veltryx/models/item/{model_id}.json")
        if actual != expected:
            raise ValueError(f"Packed {model_id} geometry, transforms or textures differ from their source")
        texture_dir = PACK / f"assets/veltryx/textures/item/{model_id}"
        if {p.name for p in texture_dir.glob("*.png")} != {f"{key}.png" for key in textures}:
            raise ValueError(f"Packed {model_id} textures differ from the embedded source textures")
        for key, expected_png in textures.items():
            actual_png = (texture_dir / f"{key}.png").read_bytes()
            validate_png(actual_png)
            if actual_png != expected_png:
                raise ValueError(f"Packed {model_id} texture {key} differs from its embedded source")
        print(f"Validated {model_id} model and {len(textures)} embedded PNGs.")
    print("Validated original Void Totem resources.")


def archive() -> bytes:
    out = io.BytesIO()
    with zipfile.ZipFile(out, "w") as zipped:
        for file in sorted(PACK.rglob("*")):
            if file.is_symlink():
                raise ValueError(f"Unexpected symlink in resource pack: {file}")
            if not file.is_file():
                continue
            info = zipfile.ZipInfo(file.relative_to(PACK).as_posix(), (2026, 1, 1, 0, 0, 0))
            info.create_system = 3
            info.external_attr = 0o100644 << 16
            zipped.writestr(info, file.read_bytes(), compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)
    return out.getvalue()


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="check the tracked ZIP without changing it")
    args = parser.parse_args()
    validate()
    data = archive()
    if args.check:
        if not OUTPUT.is_file() or OUTPUT.read_bytes() != data:
            raise SystemExit("The combined ZIP is stale; run python3 Veltryx/tools/build_resourcepack.py")
        print("Combined ZIP matches its source files.")
    else:
        OUTPUT.write_bytes(data)
        print(f"Wrote {OUTPUT.relative_to(REPOSITORY)}.")
    print(f"SHA-1: {hashlib.sha1(data).hexdigest()}")


if __name__ == "__main__":
    main()
