"""Check the HTML roadmap against FTB Quests and package the Beta 1 corrections."""
import argparse
import json
from collections import defaultdict
from itertools import takewhile
from pathlib import Path
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED

ROOT = Path(__file__).resolve().parents[1]
COMMON = ROOT / 'sborka/common'
BOOK = COMMON / 'config/ftbquests/quests'
DOCS = ROOT / 'docs'
PATCH = DOCS / 'Iron-Horizon-Beta1-Quests.zip'
SOURCES = [BOOK / name for name in (
    'chapters/04_auto.snbt', 'chapters/08_end.snbt', 'lang/ru_ru.snbt'
)]


def verify():
    html = (DOCS / 'roadmap.html').read_text(encoding='utf-8')
    data = html.split('const [chapters,route,items]=', 1)[1]
    (chapters, route, _), _ = json.JSONDecoder().raw_decode(data)
    lang = json.loads((BOOK / 'lang/ru_ru.snbt').read_bytes())
    ids = set()
    def register(obj):
        key = obj['id']
        if key in ids:
            raise ValueError(f'Duplicate FTB ID: {key}')
        ids.add(key)
        return key

    groups = {register(g) for g in json.loads((BOOK / 'chapter_groups.snbt').read_bytes())['chapter_groups']}
    quests, labels = {}, {}
    next_steps = defaultdict(list)
    targets = set()
    for chapter in sorted((BOOK / 'chapters').glob('*.snbt')):
        book = json.loads(chapter.read_bytes())
        chapter_id = register(book)
        if book.get('group') and book['group'] not in groups:
            raise ValueError(f'Unknown chapter group in {chapter.name}')
        for link in book.get('quest_links', []):
            register(link)
            targets.add(link['linked_quest'])
        for quest in book['quests']:
            key = register(quest)
            for obj in quest['tasks'] + quest.get('rewards', []):
                register(obj)
            title = lang[f'quest.{key}.title']
            labels[key] = f'{chapter.stem.split("_")[0]} · {title}'
            deps = quest.get('dependencies', [])
            targets.update(deps)
            task = quest['tasks'][0]
            if task['type'] == 'item':
                if chapters[chapter.stem] != lang[f'chapter.{chapter_id}.title']:
                    raise ValueError(f'Chapter title mismatch in {chapter.name}')
                quests[key] = (task['item']['id'], chapter.stem, deps)
                for dep in deps:
                    next_steps[dep].append(key)
    if missing := targets - labels.keys():
        raise ValueError(f'Unknown quest references: {sorted(missing)}')
    if len(quests) != len(route) or {q[0] for q in quests.values()} != set(route):
        raise ValueError('Roadmap and FTB item sets differ')
    for key, (item, chapter, deps) in quests.items():
        title, source, hint, links = route[item]
        desc = lang[f'quest.{key}.quest_desc']
        if source != chapter or title != lang[f'quest.{key}.title'] or hint not in desc:
            raise ValueError(f'Chapter, title or description mismatch for {item}')
        if any(d not in quests for d in deps) or links != [quests[d][0] for d in deps]:
            raise ValueError(f'Prerequisite mismatch for {item}')
        # These in-game lists are written separately from the graph and the HTML.
        for heading, related in (('&6Предыдущие этапы', deps), ('&6Куда дальше', next_steps[key])):
            lines = desc[desc.index(heading) + 1:] if heading in desc else []
            shown = sorted(takewhile(lambda line: not line.startswith('&'), lines))
            expected = sorted(labels[d] for d in related)
            if shown != expected:
                raise ValueError(f'{item}: {heading}: expected {expected}, found {shown}')

    checked = set()
    def visit(item, parents):
        if item in parents:
            raise ValueError(f'Circular prerequisite at {item}')
        if item not in checked:
            for dep in route[item][3]:
                visit(dep, parents | {item})
            checked.add(item)

    for item in route:
        visit(item, set())
    print(len(checked), 'milestones,', sum(len(r[3]) for r in route.values()), 'links')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--package-beta1', action='store_true')
    args = parser.parse_args()
    verify()
    files = {path.relative_to(COMMON).as_posix(): path.read_bytes() for path in SOURCES}
    if args.package_beta1:
        with ZipFile(PATCH, 'w') as archive:
            for name, data in files.items():
                archive.writestr(ZipInfo(name), data, compress_type=ZIP_DEFLATED)
    with ZipFile(PATCH) as archive:
        if len(archive.namelist()) != len(files) or {n: archive.read(n) for n in archive.namelist()} != files:
            raise ValueError('Beta 1 quest patch differs from the book')
