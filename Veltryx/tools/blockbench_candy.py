#!/usr/bin/env python3
"""Convert the candy cane's embedded Blockbench Java model into pack assets.

This deliberately supports a conservative subset of the Blockbench Java-block
format. Unsupported shapes or transforms fail with a useful error rather than
silently falling back to an older JSON export. Minecraft 26.3 supports both
single-axis and Euler cube rotations. The original .bbmodel remains the source
of truth; no network, Blockbench installation, or texture paths are needed.
"""
from __future__ import annotations

import base64
import copy
import json
import math
import re
from pathlib import Path

from import_christmas_hat import validate_png

DIRECTIONS = {"north", "south", "east", "west", "up", "down"}


def vector(value: object, length: int, label: str) -> list[float]:
    if not isinstance(value, list) or len(value) != length or any(
            isinstance(n, bool) or not isinstance(n, (int, float)) or not math.isfinite(n) for n in value):
        raise ValueError(f"{label} must contain {length} finite numbers")
    return list(value)


def candy_model_and_textures(blockbench_path: Path) -> tuple[dict, dict[str, bytes]]:
    source = json.loads(blockbench_path.read_text(encoding="utf-8"))
    if source.get("meta", {}).get("model_format") != "java_block":
        raise ValueError("Candy cane must use Blockbench's Java block/item model format")
    if source.get("parent") or source.get("unhandled_root_fields"):
        raise ValueError("Candy cane model parents and unhandled root fields need an explicit export")
    resolution = source.get("resolution", {})
    width, height = resolution.get("width"), resolution.get("height")
    if (isinstance(width, bool) or isinstance(height, bool)
            or not isinstance(width, (int, float)) or not isinstance(height, (int, float))
            or not math.isfinite(width) or not math.isfinite(height) or width <= 0 or height <= 0):
        raise ValueError("Candy cane needs a positive project UV resolution")

    texture_list = source.get("textures")
    if not isinstance(texture_list, list) or not texture_list:
        raise ValueError("Candy cane has no embedded textures")
    textures: dict[str, bytes] = {}
    ids: list[str] = []
    particle: str | None = None
    for texture in texture_list:
        key = str(texture.get("id", ""))
        if not re.fullmatch(r"[0-9]{1,4}", key) or key in textures:
            raise ValueError("Invalid or duplicate candy cane texture id")
        encoded = texture.get("source", "")
        prefix = "data:image/png;base64,"
        if not isinstance(encoded, str) or not encoded.startswith(prefix):
            raise ValueError(f"Candy cane texture {key} must be an embedded PNG")
        if texture.get("force_translucent"):
            raise ValueError("Force-translucent texture options need an explicit export")
        png = base64.b64decode(encoded[len(prefix):], validate=True)
        validate_png(png)
        textures[key] = png
        ids.append(key)
        if texture.get("particle"):
            particle = key  # Blockbench uses the last particle-marked texture.

    cubes = source.get("elements")
    groups = source.get("groups", [])
    if not isinstance(cubes, list) or not isinstance(groups, list):
        raise ValueError("Invalid Blockbench elements or groups")
    by_id = {}
    for cube in cubes:
        if not isinstance(cube, dict) or not isinstance(cube.get("uuid"), str) or cube["uuid"] in by_id:
            raise ValueError("Missing or duplicate Blockbench element UUID")
        by_id[cube["uuid"]] = cube
    groups_by_id = {}
    for group in groups:
        if not isinstance(group, dict) or not isinstance(group.get("uuid"), str) or group["uuid"] in groups_by_id:
            raise ValueError("Missing or duplicate Blockbench group UUID")
        groups_by_id[group["uuid"]] = group

    used: set[str] = set()
    seen: set[str] = set()
    result_elements: list[dict] = []

    def emit_cube(uuid: str) -> int | None:
        if uuid not in by_id or uuid in seen:
            raise ValueError("Candy cane outliner references a missing or duplicate element")
        seen.add(uuid)
        cube = by_id[uuid]
        if cube.get("export", True) is False:
            return None
        if cube.get("type", "cube") != "cube" or cube.get("box_uv", source.get("meta", {}).get("box_uv", False)):
            raise ValueError("Only per-face-UV cube elements are supported for the candy cane")
        if cube.get("stretch", [1, 1, 1]) != [1, 1, 1]:
            raise ValueError("Stretched candy cane cubes need an explicit export")
        start = vector(cube.get("from"), 3, "cube from")
        end = vector(cube.get("to"), 3, "cube to")
        inflate = cube.get("inflate", 0)
        if isinstance(inflate, bool) or not isinstance(inflate, (int, float)) or not math.isfinite(inflate):
            raise ValueError("Invalid cube inflation")
        start = [n - inflate for n in start]
        end = [n + inflate for n in end]
        if any(n < -16 or n > 32 for n in start + end) or any(a > b for a, b in zip(start, end)):
            raise ValueError("Candy cane cube exceeds Minecraft's [-16, 32] model bounds")
        element: dict = {"from": start, "to": end}
        rotation = vector(cube.get("rotation", [0, 0, 0]), 3, "cube rotation")
        origin = vector(cube.get("origin", [0, 0, 0]), 3, "cube origin")
        axes = [i for i, n in enumerate(rotation) if n != 0]
        if axes or any(origin) or cube.get("rescale"):
            if len(axes) > 1 or any(abs(n) > 45 for n in rotation):
                transform = {"x": rotation[0], "y": rotation[1], "z": rotation[2], "origin": origin}
            else:
                axis = axes[0] if axes else 1
                transform = {"angle": rotation[axis], "axis": "xyz"[axis], "origin": origin}
            if cube.get("rescale"):
                transform["rescale"] = True
            element["rotation"] = transform
        if cube.get("shade") is False:
            element["shade"] = False
        light = cube.get("light_emission", 0)
        if not isinstance(light, int) or isinstance(light, bool) or not 0 <= light <= 15:
            raise ValueError("Invalid cube light emission")
        if light:
            element["light_emission"] = light
        if cube.get("shade_direction_override"):
            raise ValueError("Cube shade-direction overrides need an explicit export")

        faces = cube.get("faces")
        if not isinstance(faces, dict) or set(faces) - DIRECTIONS:
            raise ValueError("Invalid cube faces")
        out_faces = {}
        for direction, face in faces.items():
            if not isinstance(face, dict):
                raise ValueError("Invalid face")
            if set(face) - {"uv", "texture", "enabled", "rotation", "cullface", "tint"}:
                raise ValueError("Unsupported candy cane face property")
            index = face.get("texture")
            if index is None:  # A disabled face has no model face at all.
                continue
            # Blockbench stores an index into its texture list, not the texture id.
            if isinstance(index, bool) or not isinstance(index, int) or not 0 <= index < len(ids):
                raise ValueError("A candy cane face references a missing texture")
            key = ids[index]
            used.add(key)
            output: dict = {}
            if face.get("enabled", True) is not False:
                uv = vector(face.get("uv"), 4, "face UV")
                output["uv"] = [uv[0] * 16 / width, uv[1] * 16 / height,
                                uv[2] * 16 / width, uv[3] * 16 / height]
            output["texture"] = f"#{key}"
            if face.get("rotation", 0):
                if face["rotation"] not in (90, 180, 270):
                    raise ValueError("Face UV rotation must be 0, 90, 180 or 270")
                output["rotation"] = face["rotation"]
            if face.get("cullface"):
                if face["cullface"] not in DIRECTIONS:
                    raise ValueError("Invalid cullface")
                output["cullface"] = face["cullface"]
            tint = face.get("tint", -1)
            if not isinstance(tint, int) or isinstance(tint, bool):
                raise ValueError("Invalid face tint")
            if tint >= 0:
                output["tintindex"] = tint
            out_faces[direction] = output
        if not out_faces:
            raise ValueError("Candy cane cube has no exported faces")
        element["faces"] = out_faces
        result_elements.append(element)
        return len(result_elements) - 1

    def emit_nodes(nodes: object) -> list:
        if not isinstance(nodes, list):
            raise ValueError("Invalid candy cane outliner")
        output = []
        for node in nodes:
            if isinstance(node, str):
                index = emit_cube(node)
                if index is not None:
                    output.append(index)
            elif isinstance(node, dict) and node.get("uuid") in groups_by_id:
                group = groups_by_id[node["uuid"]]
                if any(vector(group.get("rotation", [0, 0, 0]), 3, "group rotation")):
                    raise ValueError("Rotated candy cane groups need an explicit Blockbench export")
                children = emit_nodes(node.get("children", []))
                if group.get("export", True) is False:
                    if children:
                        raise ValueError("Non-exported groups with children need an explicit export")
                    continue
                output.append({"name": group.get("name", "group"),
                               "origin": vector(group.get("origin", [0, 0, 0]), 3, "group origin"),
                               "scope": group.get("scope", 0), "color": group.get("color", 0),
                               "children": children})
            else:
                raise ValueError("Unsupported candy cane outliner node")
        return output

    hierarchy = emit_nodes(source.get("outliner"))
    if seen != set(by_id) or not result_elements:
        raise ValueError("Candy cane has unreferenced elements or no exported cubes")
    if particle is None:
        particle = next(iter(sorted(used)))
    face_textures = set(used)
    used.add(particle)
    model: dict = {"format_version": source.get("java_block_version", "1.21.11"), "credit": "Made with Blockbench"}
    if source.get("ambientocclusion") is False:
        model["ambientocclusion"] = False
    model["textures"] = {key: f"veltryx:item/candy_cane/{key}" for key in ids if key in face_textures}
    model["textures"]["particle"] = f"veltryx:item/candy_cane/{particle}"
    model["elements"] = result_elements
    if source.get("front_gui_light"):
        model["gui_light"] = "front"
    display = source.get("display", {})
    if not isinstance(display, dict):
        raise ValueError("Invalid candy cane display transforms")
    for slot, transform in display.items():
        if not isinstance(transform, dict) or set(transform) - {"rotation", "translation", "scale"}:
            raise ValueError(f"Unsupported candy cane display transform in {slot}")
        for key, values in transform.items():
            vector(values, 3, f"{slot} {key}")
    if display:
        model["display"] = copy.deepcopy(display)
    if groups:
        model["groups"] = hierarchy
    return model, {key: textures[key] for key in ids if key in used}
