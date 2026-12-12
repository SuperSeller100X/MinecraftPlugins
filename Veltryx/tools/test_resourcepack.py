#!/usr/bin/env python3
"""Regression tests for importing a Blockbench project into the pack."""
import base64
import copy
import json
import struct
import tempfile
import unittest
import zlib
from pathlib import Path

from blockbench_candy import candy_model_and_textures
from import_christmas_hat import imported_model_and_textures

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / "assets/candy_cane.bbmodel"


def png(red: int) -> str:
    def chunk(kind, data):
        return (struct.pack(">I", len(data)) + kind + data
                + struct.pack(">I", zlib.crc32(kind + data) & 0xffffffff))
    data = (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", 1, 1, 8, 6, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(bytes([0, red, 0, 0, 255]))) + chunk(b"IEND", b""))
    return "data:image/png;base64," + base64.b64encode(data).decode("ascii")


def fixture() -> dict:
    return {
        "meta": {"model_format": "java_block", "box_uv": False},
        "java_block_version": "1.21.11", "resolution": {"width": 16, "height": 16},
        "textures": [{"id": "0", "particle": True, "source": png(1)},
                     {"id": "3", "source": png(2)}, {"id": "4", "source": png(3)}],
        # Element order deliberately differs from outliner order.
        "elements": [
            {"uuid": "upper", "type": "cube", "from": [0, 12, 0], "to": [2, 16, 2],
             "origin": [0, 12, 0], "rotation": [-90, 0, 0], "box_uv": False,
             "faces": {"north": {"uv": [0, 0, 2, 4], "texture": 2}}},
            {"uuid": "base", "type": "cube", "from": [0, -4, 0], "to": [2, 12, 2],
             "origin": [0, -4, 0], "box_uv": False,
             "faces": {"north": {"uv": [0, 0, 2, 16], "texture": 1}}}],
        "groups": [{"uuid": "empty-group", "name": "group", "origin": [0, 0, 0],
                    "rotation": [0, 0, 0], "scope": 0, "color": 0, "export": True}],
        "outliner": ["base", "upper", {"uuid": "empty-group", "children": []}],
        "display": {"gui": {"rotation": [15, 54, -24], "scale": [0.64, 0.64, 0.64]}},
    }


class CandyBlockbenchTest(unittest.TestCase):
    def setUp(self):
        self.project = fixture()
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.path = Path(self.temp.name) / "model.bbmodel"

    def convert(self, project=None):
        self.path.write_text(json.dumps(project if project is not None else self.project), encoding="utf-8")
        return candy_model_and_textures(self.path)

    def test_cube_geometry_order_rotation_display_and_particle(self):
        model, textures = self.convert()
        self.assertEqual(model["elements"][0]["from"], [0, -4, 0])
        self.assertEqual(model["elements"][0]["faces"]["north"]["texture"], "#3")
        self.assertEqual(model["elements"][1]["rotation"], {"x": -90, "y": 0, "z": 0, "origin": [0, 12, 0]})
        self.assertEqual(model["display"], self.project["display"])
        self.assertEqual(model["groups"][:2], [0, 1])
        self.assertEqual(set(textures), {"0", "3", "4"})
        self.assertEqual(model["textures"]["particle"], "veltryx:item/candy_cane/0")

    def test_current_user_project_imports_directly(self):
        model, textures = candy_model_and_textures(SOURCE)
        source = json.loads(SOURCE.read_text(encoding="utf-8"))
        self.assertGreater(len(model["elements"]), 0)
        self.assertEqual(model.get("display", {}), source.get("display", {}))
        self.assertGreater(len(textures), 0)

    def test_project_edits_are_exported_without_a_matching_json_file(self):
        updated = copy.deepcopy(self.project)
        updated["elements"][-1]["from"][0] = 1.25
        updated["elements"][-1]["faces"]["north"]["uv"] = [1, 2, 3, 4]
        updated["elements"][-1]["rotation"] = [12, 25, 0]
        updated["display"]["gui"]["scale"] = [0.5, 0.5, 0.5]
        updated["textures"][1]["source"], updated["textures"][2]["source"] = (
            updated["textures"][2]["source"], updated["textures"][1]["source"])
        model, textures = self.convert(updated)
        self.assertEqual(model["elements"][0]["from"][0], 1.25)
        self.assertEqual(model["elements"][0]["faces"]["north"]["uv"], [1, 2, 3, 4])
        self.assertEqual(model["elements"][0]["rotation"]["x"], 12)
        self.assertEqual(model["elements"][0]["rotation"]["y"], 25)
        self.assertEqual(model["display"]["gui"]["scale"], [0.5, 0.5, 0.5])
        baseline_textures = self.convert()[1]
        self.assertEqual(textures["3"], baseline_textures["4"])
        self.assertEqual(textures["4"], baseline_textures["3"])
        self.path.write_text(json.dumps(updated), encoding="utf-8")
        again, _ = imported_model_and_textures(Path(self.temp.name) / "missing.json", self.path, "candy_cane")
        self.assertEqual(again, model)

    def test_texture_indices_not_ids_and_non_16_uv_resolution(self):
        updated = copy.deepcopy(self.project)
        updated["textures"][1]["id"] = "19"
        updated["resolution"] = {"width": 32, "height": 32}
        model, textures = self.convert(updated)
        face = model["elements"][0]["faces"]["north"]
        self.assertEqual(face["texture"], "#19")
        self.assertEqual(face["uv"], [0, 0, 1, 8])
        self.assertIn("19", textures)
        self.assertNotIn("3", textures)

    def test_unsupported_or_invalid_input_is_not_silently_ignored(self):
        cases = []
        box_uv = copy.deepcopy(self.project); box_uv["elements"][0]["box_uv"] = True; cases.append(box_uv)
        mesh = copy.deepcopy(self.project); mesh["elements"][0]["type"] = "mesh"; cases.append(mesh)
        out_of_bounds = copy.deepcopy(self.project); out_of_bounds["elements"][0]["to"][1] = 33; cases.append(out_of_bounds)
        missing_texture = copy.deepcopy(self.project); missing_texture["elements"][0]["faces"]["north"]["texture"] = 99; cases.append(missing_texture)
        bad_png = copy.deepcopy(self.project); bad_png["textures"][0]["source"] = "data:image/png;base64,AA=="; cases.append(bad_png)
        rotated_group = copy.deepcopy(self.project); rotated_group["groups"][0]["rotation"] = [0, 5, 0]; cases.append(rotated_group)
        duplicate = copy.deepcopy(self.project); duplicate["textures"][1]["id"] = duplicate["textures"][0]["id"]; cases.append(duplicate)
        unknown_display = copy.deepcopy(self.project); unknown_display["display"]["gui"]["pivot"] = [0, 0, 0]; cases.append(unknown_display)
        for index, case in enumerate(cases):
            with self.subTest(case=index), self.assertRaises(ValueError):
                self.convert(case)


class TridentImportTest(unittest.TestCase):
    def model(self, name):
        return imported_model_and_textures(ROOT / f"assets/{name}.json", ROOT / f"assets/{name}.bbmodel", name)

    def test_distinct_embedded_textures_and_original_geometry(self):
        shard, shard_textures = self.model("shard_trident")
        theo, theo_textures = self.model("theo_trident")
        self.assertEqual(set(shard_textures), set("012345"))
        self.assertEqual(set(theo_textures), set("012345"))
        self.assertTrue(any(shard_textures[key] != theo_textures[key] for key in shard_textures))
        for model, name in ((shard, "shard_trident"), (theo, "theo_trident")):
            export = json.loads((ROOT / f"assets/{name}.json").read_text(encoding="utf-8"))
            self.assertEqual(model["elements"], export["elements"])
            self.assertEqual(len(model["elements"]), 6)
            self.assertIn("gui", model["display"])
            self.assertIn("firstperson_righthand", model["display"])
            self.assertEqual(model["textures"]["5"], f"veltryx:item/{name}/5")
            for element in model["elements"]:
                for face in element["faces"].values():
                    self.assertIn(face["texture"][1:], model["textures"])

    def test_explicit_exported_display_is_not_overwritten(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "model.json"
            export = json.loads((ROOT / "assets/shard_trident.json").read_text(encoding="utf-8"))
            export["display"] = {"gui": {"scale": [0.3, 0.3, 0.3]}}
            path.write_text(json.dumps(export), encoding="utf-8")
            model, _ = imported_model_and_textures(path, ROOT / "assets/shard_trident.bbmodel", "shard_trident")
            self.assertEqual(model["display"], export["display"])

    def test_trident_textures_must_be_embedded(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "model.bbmodel"
            source = json.loads((ROOT / "assets/theo_trident.bbmodel").read_text(encoding="utf-8"))
            source["textures"][0]["source"] = ""
            path.write_text(json.dumps(source), encoding="utf-8")
            with self.assertRaises(ValueError):
                imported_model_and_textures(ROOT / "assets/theo_trident.json", path, "theo_trident")


if __name__ == "__main__":
    unittest.main(verbosity=2)
