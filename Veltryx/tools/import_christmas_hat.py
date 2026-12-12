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


def imported_model_and_textures(model_path: Path, blockbench_path: Path,
                                model_id: str = "christmas_hat") -> tuple[dict, dict[str, bytes]]:
    if not re.fullmatch(r"[a-z0-9_]{1,32}", model_id):
        raise ValueError("Invalid model id")
    if model_id == "candy_cane":
        # The project itself is authoritative: a newly saved .bbmodel must not
        # silently reuse stale geometry or display transforms from the old JSON.
        from blockbench_candy import candy_model_and_textures
        return candy_model_and_textures(blockbench_path)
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

    by_original_path: dict[str, list[str]] = {}
    for key, value in numeric.items():
        by_original_path.setdefault(value, []).append(key)
    rewritten: dict[str, str] = {}
    for key, value in entries.items():
        if key in numeric:
            # Numeric face references identify the corresponding embedded PNG,
            # even if Blockbench reused one export path for multiple textures.
            texture_id = key
        elif value.startswith("#"):
            rewritten[key] = value
            continue
        else:
            matches = by_original_path.get(value, [])
            if not matches or (len(matches) > 1 and key != "particle"):
                raise ValueError(f"Could not unambiguously resolve texture {key}: {value}")
            # If several textures share the particle path, use the first one;
            # face textures still retain their exact numeric identities.
            texture_id = matches[0]
        rewritten[key] = f"veltryx:item/{model_id}/{texture_id}"
    model["textures"] = rewritten
    if model_id in ("shard_trident", "theo_trident") and "display" not in model:
        # These projects have no Blockbench display poses. Their geometry is
        # 30 units tall and the prongs spread along Z, so provide conservative
        # generic item poses; an explicitly exported display takes precedence.
        model["display"] = {
            "gui": {"rotation": [20, 90, -20], "translation": [0, -3, 0], "scale": [0.48, 0.48, 0.48]},
            "ground": {"translation": [0, 2, 0], "scale": [0.25, 0.25, 0.25]},
            "fixed": {"rotation": [0, 90, 0], "translation": [0, -3, 0], "scale": [0.5, 0.5, 0.5]},
            "thirdperson_righthand": {"rotation": [0, 90, 0], "translation": [0, 1, 0], "scale": [0.55, 0.55, 0.55]},
            "thirdperson_lefthand": {"rotation": [0, 90, 0], "translation": [0, 1, 0], "scale": [0.55, 0.55, 0.55]},
            "firstperson_righthand": {"rotation": [0, 90, 0], "translation": [0, 0, 0], "scale": [0.55, 0.55, 0.55]},
            "firstperson_lefthand": {"rotation": [0, 90, 0], "translation": [0, 0, 0], "scale": [0.55, 0.55, 0.55]},
        }
    return model, {key: textures[key] for key in numeric}


def import_model(model_id: str) -> None:
    model, textures = imported_model_and_textures(
        REPOSITORY / f"assets/{model_id}.json", REPOSITORY / f"assets/{model_id}.bbmodel", model_id)
    pack = ROOT / "resourcepack/assets/veltryx"
    model_path = pack / f"models/item/{model_id}.json"
    texture_dir = pack / f"textures/item/{model_id}"
    model_path.parent.mkdir(parents=True, exist_ok=True)
    texture_dir.mkdir(parents=True, exist_ok=True)
    model_path.write_text(json.dumps(model, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    for old in texture_dir.glob("*.png"):
        if old.name not in {f"{texture_id}.png" for texture_id in textures}:
            old.unlink()
    for texture_id, png in textures.items():
        (texture_dir / f"{texture_id}.png").write_bytes(png)
    print(f"Imported {model_id} geometry, display transforms and {len(textures)} embedded PNG textures.")


def main() -> None:
    import_model("christmas_hat")


if __name__ == "__main__":
    main()
