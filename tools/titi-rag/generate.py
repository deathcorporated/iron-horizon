#!/usr/bin/env python3
"""Rebuild or verify Chepukha's read-only, bundled quest index. Stdlib only."""
from __future__ import annotations

import argparse
from collections import Counter
import json
from pathlib import Path, PurePosixPath
import re
import sys
import tomllib

TOOL = Path(__file__).resolve().parent
PACK = TOOL.parents[1] / "sborka"
SPEC = TOOL / "stages.json"
QUESTS = "common/config/ftbquests/quests"
DATA = "titi-helper/src/main/resources/data/ironhorizon_titi"
OUTPUT = DATA + "/titi_rag.json"
GUIDE = DATA + "/titi_guide.json"
STAGE_ID = re.compile(r"[a-z0-9][a-z0-9_-]{0,47}")
QUEST_ID = re.compile(r"[0-9A-F]{16}")
ITEM_ID = re.compile(r"[a-z0-9_]+:[a-z0-9_./-]+")
RECIPE_PATH = re.compile(r"[a-z0-9_]+/recipe/[a-z0-9_./-]+\.json")
MAX_BYTES = 64 * 1024
MAX_STAGES = 32


def require(condition, message):
    if not condition:
        raise ValueError(message)


def strict_pairs(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result, f"Duplicate JSON key: {key}")
        result[key] = value
    return result


def read_json(path):
    return json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=strict_pairs)


def pack_path(root, relative):
    pure = PurePosixPath(relative)
    require(not pure.is_absolute() and ".." not in pure.parts and str(pure) == relative,
            f"Invalid pack-relative path: {relative}")
    path = root.joinpath(*pure.parts)
    require(path.resolve() == path, f"Unexpected symlink in pack file: {relative}")
    return path


def dependencies_of(quest):
    # Fail on future alternate dependency semantics instead of claiming AND.
    overrides = [key for key in quest
                 if ("dependenc" in key.lower() or "required" in key.lower())
                 and key != "dependencies"]
    require(not overrides, f"Unreviewed dependency settings: {overrides}")
    deps = quest.get("dependencies", [])
    require(isinstance(deps, list) and all(QUEST_ID.fullmatch(dep) for dep in deps)
            and len(deps) == len(set(deps)), f"Invalid dependency list: {deps!r}")
    return tuple(deps)


def main_quests(pack):
    base = pack_path(pack, QUESTS)
    data = read_json(pack_path(pack, QUESTS + "/data.snbt"))
    require(data.get("progression_mode") == "flexible", "Review changed FTB progression mode")
    require(not dependencies_of(data), "Unexpected global FTB dependencies")
    files = sorted(path for path in (base / "chapters").glob("0[0-9]_*.snbt"))
    require(files, "Missing main progression chapters")
    quests, paths, graph = {}, {}, {}
    for file in files:
        relative = file.relative_to(pack).as_posix()
        chapter = read_json(pack_path(pack, relative))
        require(not dependencies_of(chapter), f"Unexpected chapter-wide dependencies: {relative}")
        for quest in chapter["quests"]:
            qid = quest["id"]
            require(QUEST_ID.fullmatch(qid) and qid not in quests, f"Invalid/duplicate quest: {qid}")
            quests[qid], paths[qid] = quest, relative
            graph[qid] = dependencies_of(quest)
    return quests, paths, graph


def transitive_ancestors(graph):
    result, active = {}, set()

    def visit(qid):
        require(qid in graph, f"Missing prerequisite quest: {qid}")
        require(qid not in active, f"Quest dependency cycle at: {qid}")
        if qid not in result:
            active.add(qid)
            found = set(graph[qid])
            for dep in graph[qid]:
                found.update(visit(dep))
            active.remove(qid)
            result[qid] = found
        return result[qid]

    for qid in graph:
        visit(qid)
    return result


def frontier(qid, anchors, ancestors):
    selected = ancestors[qid].intersection(anchors)
    # Keep only closest selected ancestors, not a second copy of their parents.
    return selected.difference(
        dep for through in selected for dep in ancestors[through])


def ingredient(ingredient_data):
    matches = [ingredient_data[key] if key == "item" else "#" + ingredient_data[key]
               for key in ("item", "tag") if key in ingredient_data]
    require(len(matches) == 1, f"Unreviewed recipe ingredient: {ingredient_data}")
    return matches[0]


def recipe_ingredients(recipe):
    if "key" in recipe and "pattern" in recipe:
        key = recipe["key"]
        return Counter(ingredient(key[ch]) for line in recipe["pattern"] for ch in line if ch != " ")
    if recipe.get("type") == "draconicevolution:fusion_crafting":
        counts = Counter(ingredient(row["ingredient"]) for row in recipe["ingredients"])
        counts[ingredient(recipe["catalyst"])] += 1
        return counts
    raise ValueError(f"Unreviewed recipe type: {recipe.get('type')}")


def check_recipe(pack, spec):
    require(RECIPE_PATH.fullmatch(spec["path"]), f"Invalid recipe path: {spec['path']}")
    relative = "kubejs/data/" + spec["path"]
    recipe = read_json(pack_path(pack, relative))
    out = recipe["result"]
    require(out["id"] == spec["item"] and out.get("count", 1) == spec["count"],
            f"Recipe output drifted: {relative}")
    counts = recipe_ingredients(recipe)
    for name, count in spec["inputs"].items():
        require(counts[name] == count, f"Recipe quantity drifted: {relative}, {name}")
    return relative + "#result"


def plain(value, limit):
    return (isinstance(value, str) and 1 <= len(value) <= limit and value == value.strip()
            and re.search(r"[А-Яа-яЁё]", value)
            and all(c.isprintable() and c != "§" for c in value) and not value.startswith("/"))


def package_index(pack, spec):
    pack = pack.resolve()
    quests, paths, graph = main_quests(pack)
    ancestors = transitive_ancestors(graph)
    lang = read_json(pack_path(pack, QUESTS + "/lang/ru_ru.snbt"))
    guide = {entry["id"]: entry for entry in read_json(pack_path(pack, GUIDE))}
    manifest = tomllib.loads(pack_path(pack, "pack.toml").read_text(encoding="utf-8"))
    installed = {mod["name"] for mod in manifest["mods"]}
    for key, mod in spec["mods"].items():
        require(STAGE_ID.fullmatch(key) and mod in installed, f"Missing declared mod: {key}/{mod}")

    curated = spec["stages"]
    by_id, picked = {s["id"]: s for s in curated}, {s["questId"]: s["id"] for s in curated}
    require(0 < len(curated) <= MAX_STAGES and len(curated) == len(by_id) == len(picked),
            "Empty, overlong or duplicate curated stages")
    require(set(picked) <= quests.keys(), "Curated quest not in the main FTB graph")
    for sid, row in by_id.items():
        require(STAGE_ID.fullmatch(sid) and STAGE_ID.fullmatch(row["branch"])
                and row["topicId"] in guide, f"Invalid id/branch/topic for {sid}")

    reduced = {sid: {picked[q] for q in frontier(row["questId"], picked.keys(), ancestors)}
               for sid, row in by_id.items()}
    ranked, complete = [], set()
    # Python preserves manifest insertion order; take first eligible each time.
    while len(ranked) < len(curated):
        ready = next((sid for sid in by_id if sid not in complete and reduced[sid] <= complete), None)
        require(ready is not None, "Curated stage dependency cycle")
        ranked.append(ready)
        complete.add(ready)
    order = {sid: i for i, sid in enumerate(ranked)}

    stages = []
    for sid in ranked:
        row = by_id[sid]
        qid = row["questId"]
        topic = guide[row["topicId"]]
        items = [task["item"] for task in quests[qid]["tasks"] if task["type"] == "item"]
        require(len(quests[qid]["tasks"]) == len(items) == 1
                and ITEM_ID.fullmatch(items[0]["id"]) and items[0]["count"] == 1,
                f"Expected a single, one-unit inventory milestone: {qid}")
        item = items[0]["id"]
        mods = row["mods"]
        require(isinstance(mods, list) and len(mods) == len(set(mods))
                and set(mods) <= spec["mods"].keys() and item.split(":")[0] in mods,
                f"Unreviewed mod labels for {sid}")
        title = lang[f"quest.{qid}.title"]
        hints = row.get("hints", topic["hints"])
        require(plain(title, 60) and 1 <= len(hints) <= 3
                and all(plain(hint, 144) for hint in hints), f"Overlong or non-plain text: {sid}")
        sources = [paths[qid] + f"#quest.{qid}",
                   QUESTS + f"/lang/ru_ru.snbt#quest.{qid}.quest_desc",
                   "pack.toml#mods"]
        if "hints" not in row:
            require(topic.get("questId") == qid, f"Mismatched fallback guide source: {sid}")
            sources.append(GUIDE + "#" + row["topicId"])
        sources.extend(check_recipe(pack, recipe) for recipe in row.get("recipes", []))
        require(len(sources) == len(set(sources)) <= 8
                and all(len(source) <= 240 and not re.search(r"\s", source) for source in sources),
                f"Unreviewed provenance for {sid}")
        stages.append({
            "id": sid,
            "topicId": row["topicId"],
            "title": title,
            "questId": qid,
            "item": item,
            "requires": sorted(reduced[sid], key=order.__getitem__),
            "questRequires": list(graph[qid]),
            "branch": row["branch"],
            "priority": order[sid],
            "mods": mods,
            "hints": hints,
            "sources": sources,
        })

    routes, route_ids = [], set()
    for route in spec["routes"]:
        sid, title = route["id"], route["title"]
        require(STAGE_ID.fullmatch(sid) and sid not in route_ids and plain(title, 60),
                f"Invalid route id/title: {sid}")
        route_ids.add(sid)
        require(sum(mode in route for mode in ("stages", "branch", "target")) == 1,
                f"Use one route selector: {sid}")
        if "stages" in route:
            nodes = route["stages"]
        elif "branch" in route:
            nodes = [s for s in ranked if by_id[s]["branch"] == route["branch"]]
        else:
            qid = by_id[route["target"]]["questId"]
            nodes = [picked[q] for q in ancestors[qid].union({qid}) if q in picked]
        require(nodes and len(nodes) == len(set(nodes)) and set(nodes) <= by_id.keys(),
                f"Empty, duplicate or unrecognized route stage: {sid}")
        routes.append({"id": sid, "title": title, "stages": sorted(nodes, key=order.__getitem__)})

    return {"schema": 1, "stages": stages, "routes": routes}, {
        "quests": len(quests),
        "mods": len(manifest["mods"]),
        "minecraft": manifest["minecraft"],
        "neoforge": manifest["neoforge"],
    }


def serialized(index):
    content = (json.dumps(index, ensure_ascii=False, indent=2) + "\n").encode("utf-8")
    require(len(content) <= MAX_BYTES, f"RAG resource too large: {len(content)} bytes")
    return content


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--check", action="store_true", help="Verify generated bytes (default)")
    mode.add_argument("--write", action="store_true", help="Regenerate just the bundled JSON")
    args = parser.parse_args()
    try:
        index, totals = package_index(PACK, read_json(SPEC))
        content = serialized(index)
        output = pack_path(PACK, OUTPUT)
        if args.write:
            output.write_bytes(content)
        else:
            require(output.read_bytes() == content, "RAG index drifted; regenerate with --write")
        print(f"PASS: {len(index['stages'])} stages, {len(index['routes'])} routes, "
              f"{len(content):,} bytes; {totals['quests']} quest and {totals['mods']} manifest entries read "
              f"({totals['minecraft']} / NeoForge {totals['neoforge']}).")
    except (OSError, ValueError, KeyError, TypeError) as error:
        print(f"RAG index: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
