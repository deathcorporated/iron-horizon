#!/usr/bin/env python3
"""Fast, offline checks for the curated stage graph and packaged resource."""
import copy
import unittest

from generate import (OUTPUT, PACK, SPEC, check_recipe, frontier, main_quests,
                      pack_path, package_index, read_json, serialized,
                      transitive_ancestors)


class IndexTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.spec = read_json(SPEC)
        cls.index, cls.totals = package_index(PACK, cls.spec)
        cls.stages = {stage["id"]: stage for stage in cls.index["stages"]}

    def test_graph_frontier_recovers_missing_intermediate_and_elides_repeat(self):
        graph = {"a": (), "b": ("a",), "c": ("b",), "d": ("a", "c")}
        ancestors = transitive_ancestors(graph)
        self.assertEqual(frontier("d", {"a", "b", "d"}, ancestors), {"b"})
        self.assertEqual(frontier("d", {"a", "d"}, ancestors), {"a"})

    def test_unresolved_and_cycle_are_rejected(self):
        with self.assertRaisesRegex(ValueError, "Missing prerequisite"):
            transitive_ancestors({"x": ("missing",)})
        with self.assertRaisesRegex(ValueError, "cycle"):
            transitive_ancestors({"x": ("y",), "y": ("x",)})

    def test_packaged_resource_is_deterministic(self):
        self.assertEqual(serialized(self.index), pack_path(PACK, OUTPUT).read_bytes())
        self.assertEqual(package_index(PACK, self.spec)[0], self.index)

    def test_routes_stay_topological_and_do_not_confuse_optional_branches(self):
        priority = {key: value["priority"] for key, value in self.stages.items()}
        for sid, stage in self.stages.items():
            for dep in stage["requires"]:
                self.assertLess(priority[dep], priority[sid])
        routes = {route["id"]: route["stages"] for route in self.index["routes"]}
        self.assertIn("servo_drive", routes["factory"])
        self.assertIn("first_rocket", routes["space"])
        self.assertEqual(routes["mainline"][-1], "infinity_ingot")
        self.assertNotIn("propeller_bearing", self.stages["first_rocket"]["requires"])
        self.assertFalse({"first_rocket", "field_regulator", "reactor_nitro", "me_controller"}
                         .intersection(routes["mainline"]))

    def test_allowlisted_items_and_raw_prerequisites_are_exact(self):
        quests, _, graph = main_quests(PACK)
        for stage in self.stages.values():
            qid = stage["questId"]
            self.assertEqual(stage["questRequires"], list(graph[qid]))
            task, = quests[qid]["tasks"]
            self.assertEqual(task["type"], "item")
            self.assertEqual(task["item"], {"id": stage["item"], "count": 1})

    def test_recipe_drift_and_untrusted_paths_are_rejected(self):
        servo = next(stage for stage in self.spec["stages"] if stage["id"] == "servo_drive")
        override = copy.deepcopy(servo["recipes"][0])
        override["inputs"]["gtceu:lv_electric_motor"] += 1
        with self.assertRaisesRegex(ValueError, "quantity drifted"):
            check_recipe(PACK, override)
        with self.assertRaisesRegex(ValueError, "pack-relative"):
            pack_path(PACK, "../../example.txt")


if __name__ == "__main__":
    unittest.main()
