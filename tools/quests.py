"""Check the HTML roadmap against FTB Quests and package the Beta 1 corrections."""
import argparse
import json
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
    (_, route, _), _ = json.JSONDecoder().raw_decode(data)
    lang = json.loads((BOOK / 'lang/ru_ru.snbt').read_bytes())
    quests = {}
    for chapter in (BOOK / 'chapters').glob('*.snbt'):
        for quest in json.loads(chapter.read_bytes())['quests']:
            task = quest['tasks'][0]
            if task['type'] == 'item':
                quests[quest['id']] = (task['item']['id'], chapter.stem, quest.get('dependencies', []))
    if len(quests) != len(route) or {q[0] for q in quests.values()} != set(route):
        raise ValueError('Roadmap and FTB item sets differ')
    for key, (item, chapter, deps) in quests.items():
        _, source, hint, links = route[item]
        if source != chapter or hint not in lang[f'quest.{key}.quest_desc']:
            raise ValueError(f'Chapter or description mismatch for {item}')
        if links != [quests[d][0] for d in deps if d in quests]:
            raise ValueError(f'Prerequisite mismatch for {item}')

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
