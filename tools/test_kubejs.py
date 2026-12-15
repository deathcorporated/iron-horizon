"""Offline checks for Iron Horizon's data pack and client resources."""

import json
from pathlib import Path
import re
import unittest


KJS = Path(__file__).resolve().parents[1] / "sborka" / "kubejs"
DATA = KJS / "data"
ASSETS = KJS / "assets" / "kubejs"


def read(path):
    return json.loads(path.read_text(encoding="utf-8"))


class KubeResourcesTest(unittest.TestCase):
    def test_localized_components(self):
        startup = (KJS / "startup_scripts/iron_horizon.js").read_text(encoding="utf-8")
        items = set(re.findall(r"event\.create\('([^']+)'\)", startup))
        self.assertTrue(items)
        required = {f"item.kubejs.{item}" for item in items}
        for item in items:
            self.assertTrue((ASSETS / f"textures/item/{item}.png").is_file(), item)
            recipe = read(DATA / f"iron_horizon/recipe/{item}.json")
            self.assertEqual(recipe["result"]["id"], f"kubejs:{item}")

        client = (KJS / "client_scripts/iron_horizon.js").read_text(encoding="utf-8")
        hints = re.findall(r"Text\.translate\('([^']+)'\)", client)
        self.assertTrue(hints)
        self.assertEqual(len(hints), client.count("event.add("))
        required.update(hints)
        for path in (DATA / "iron_horizon/advancement").glob("*.json"):
            display = read(path)["display"]
            required.update(display[key]["translate"] for key in ("title", "description"))
        for locale in ("en_us", "ru_ru"):
            strings = read(ASSETS / f"lang/{locale}.json")
            for key in required:
                self.assertTrue(strings.get(key, "").strip(), f"{locale}: {key}")

    def test_crafting_patterns(self):
        for path in DATA.glob("*/recipe/**/*.json"):
            recipe = read(path)
            if "pattern" not in recipe:
                continue
            with self.subTest(path=path):
                rows = recipe["pattern"]
                self.assertTrue(rows)
                self.assertEqual(len(set(map(len, rows))), 1)
                self.assertEqual(set("".join(rows)) - {" "}, set(recipe["key"]))
                if recipe["type"] in ("minecraft:crafting_shaped", "mekanism:mek_data"):
                    self.assertLessEqual(max(len(rows), len(rows[0])), 3)

    def test_factory_upgrades_keep_the_same_material_gate(self):
        recipes = DATA / "mekanism/recipe"
        gates = {
            "basic": "create:precision_mechanism",
            "advanced": "kubejs:servo_drive",
            "elite": "kubejs:control_unit",
            "ultimate": "gtceu:ev_robot_arm",
        }
        for tier, material in gates.items():
            installer = read(recipes / f"tier_installer/{tier}.json")
            factories = list((recipes / "factory" / tier).glob("*.json"))
            self.assertTrue(factories, tier)
            for path in factories:
                with self.subTest(path=path):
                    factory = read(path)
                    for recipe in (factory, installer):
                        ingredients = [recipe["key"][symbol] for row in recipe["pattern"]
                                       for symbol in row if symbol != " "]
                        self.assertEqual(ingredients.count({"item": material}), 1)


if __name__ == "__main__":
    unittest.main()
