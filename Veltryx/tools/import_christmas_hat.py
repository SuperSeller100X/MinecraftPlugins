#!/usr/bin/env python3
"""Import the user's Blockbench hat and embedded PNGs into the Veltryx pack.

Run from any directory after assets/christmas_hat.{json,bbmodel} are present:
    python3 Veltryx/tools/import_christmas_hat.py
The exported geometry and display transforms are retained; only texture
resource locations are rewritten into the Veltryx namespace.
"""
from __future__ import annotations

import base64
import json
import re
import struct
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
REPOSITORY = ROOT.parent


def validate_png(data: bytes) -> None:
    if not data.startswith(b"\x89PNG\r\n\x1a\n"):
        raise ValueError("Embedded texture is not a PNG")
    pos, header, end = 8, False, False
    while pos + 12 <= len(data):
        size = struct.unpack_from(">I", data, pos)[0]
        finish = pos + 12 + size
        if finish > len(data):
            raise ValueError("Truncated PNG chunk")
        kind = data[pos + 4:pos + 8]
        payload = data[pos + 8:pos + 8 + size]
        actual_crc = struct.unpack_from(">I", data, pos + 8 + size)[0]
        if zlib.crc32(kind + payload) & 0xffffffff != actual_crc:
            raise ValueError("PNG checksum mismatch")
        if not header:
            if kind != b"IHDR" or size != 13:
                raise ValueError("PNG is missing its IHDR")
            width, height = struct.unpack_from(">II", payload)
            if not (1 <= width <= 4096 and 1 <= height <= 4096):
                raise ValueError("Unexpected PNG dimensions")
            header = True
        pos = finish
        if kind == b"IEND":
            end = True
            break
    if not end or pos != len(data):
        raise ValueError("PNG is missing its end or has trailing bytes")


def imported_model_and_textures(model_path: Path, blockbench_path: Path) -> tuple[dict, dict[str, bytes]]:
    model = json.loads(model_path.read_text(encoding="utf-8"))
    source = json.loads(blockbench_path.read_text(encoding="utf-8"))
    textures: dict[str, bytes] = {}
    for texture in source["textures"]:
        texture_id = str(texture["id"])
        if not re.fullmatch(r"[0-9]{1,4}", texture_id) or texture_id in textures:
            raise ValueError("Invalid or duplicate Blockbench texture id")
        prefix = "data:image/png;base64,"
        encoded = texture.get("source", "")
        if not encoded.startswith(prefix):
            raise ValueError(f"Texture {texture_id} is not embedded as a PNG")
        png = base64.b64decode(encoded[len(prefix):], validate=True)
        validate_png(png)
        textures[texture_id] = png

    entries = model["textures"]
    numeric = {key: value for key, value in entries.items() if re.fullmatch(r"[0-9]{1,4}", key)}
    if not numeric or any(key not in textures for key in numeric):
        raise ValueError("Exported model references a missing embedded texture")
    for element in model["elements"]:
        for face in element.get("faces", {}).values():
            reference = face.get("texture", "")
            if not reference.startswith("#") or reference[1:] not in entries:
                raise ValueError(f"Unresolved face texture: {reference}")

    by_original_path: dict[str, str] = {}
    for key, value in numeric.items():
        if value in by_original_path:
            raise ValueError("Ambiguous exported texture path")
        by_original_path[value] = key
    rewritten: dict[str, str] = {}
    for key, value in entries.items():
        if key in numeric:
            texture_id = key
        elif value.startswith("#"):
            rewritten[key] = value
            continue
        else:
            texture_id = by_original_path.get(value)
            if texture_id is None:
                raise ValueError(f"Could not resolve texture {key}: {value}")
        rewritten[key] = f"veltryx:item/christmas_hat/{texture_id}"
    model["textures"] = rewritten
    return model, {key: textures[key] for key in numeric}


def main() -> None:
    model, textures = imported_model_and_textures(
        REPOSITORY / "assets/christmas_hat.json", REPOSITORY / "assets/christmas_hat.bbmodel")
    pack = ROOT / "resourcepack/assets/veltryx"
    model_path = pack / "models/item/christmas_hat.json"
    texture_dir = pack / "textures/item/christmas_hat"
    model_path.parent.mkdir(parents=True, exist_ok=True)
    texture_dir.mkdir(parents=True, exist_ok=True)
    model_path.write_text(json.dumps(model, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    for texture_id, png in textures.items():
        (texture_dir / f"{texture_id}.png").write_bytes(png)
    print(f"Imported hat geometry, display transforms and {len(textures)} embedded PNG textures.")


if __name__ == "__main__":
    main()
