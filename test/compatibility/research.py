"""Freeze the requested local candidates and collect primary-source research."""
import argparse
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import re
import shutil
import urllib.request
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[2]
REPORT = ROOT / 'build/reports/compatibility-20261129'
CANDIDATES = {
    'immediatelyfast': 'ImmediatelyFast-', 'entityculling': 'entityculling-',
    'particlerain': 'particlerain-', 'skinlayers3d': 'skinlayers3d-',
    'notenoughanimations': 'notenoughanimations-', 'cobblemon': 'Cobblemon-',
    'eternal_starlight': 'eternalstarlight-', 'tacz': 'tacz-neoforge-',
    'confluence': 'ConfluenceOtherworld-', 'oritech': 'oritech-',
    'kotlinforforge': 'kotlinforforge-', 'curios': 'curios-', 'geckolib': 'geckolib-',
    'architectury': 'architectury-', 'athena': 'athena-'
}
SLUGS = ['immediatelyfast', 'entityculling', 'particle-rain', '3dskinlayers',
         'not-enough-animations', 'cobblemon', 'eternal-starlight', 'timeless-and-classics-zero',
         'confluence', 'oritech']
REPOS = ['RaphiMC/ImmediatelyFast', 'tr7zw/EntityCulling', 'PigCart/particle-rain',
         'tr7zw/3d-Skin-Layers', 'tr7zw/NotEnoughAnimations', 'Eternal-Starlight/Eternal-Starlight',
         'LeoLezury/Eternal-Starlight', 'LeoMinecraftModding/eternal-starlight', 'LeoMinecraftModding/eternal-starlight-wiki', 'MCModderAnchor/TACZ', 'MUKSC/TACZ-1.21.1',
         'Magic-team-jvav/Confluence', 'Rearth/Oritech']

def fetch(pair):
    name, url = pair
    path = REPORT / 'research' / name
    if path.exists(): return {'url': url, 'file': str(path.relative_to(REPORT)), 'cached': True}
    try:
        req = urllib.request.Request(url, headers={'User-Agent':'HaikalatHost-compatibility-research/1.0', 'Accept':'application/vnd.github.raw+json'})
        with urllib.request.urlopen(req, timeout=35) as r: data = r.read()
        path.write_bytes(data)
        return {'url': url, 'file': str(path.relative_to(REPORT)), 'sha256': hashlib.sha256(data).hexdigest()}
    except Exception as e:
        return {'url': url, 'error': str(e)}

def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--mods-dir', type=Path, required=True, help='Read mod JARs from this Minecraft instance directory')
    ap.add_argument('--online', action='store_true')
    args = ap.parse_args()
    mods = args.mods_dir.resolve()
    if not mods.is_dir():
        ap.error(f'--mods-dir is not a directory: {mods}')
    available = list(mods.iterdir())
    (REPORT / 'artifacts').mkdir(parents=True, exist_ok=True)
    (REPORT / 'research').mkdir(exist_ok=True)
    entries = {}
    for key, prefix in CANDIDATES.items():
        fs = [p for p in available if p.name.startswith(prefix) and (p.name.endswith('.jar') or p.name.endswith('.jar.disabled'))]
        if len(fs) != 1: raise RuntimeError((key, fs))
        source = fs[0]
        dest = REPORT / 'artifacts' / source.name.removesuffix('.disabled')
        if not dest.exists(): shutil.copyfile(source, dest)
        with ZipFile(dest) as z:
            names = z.namelist()
            metadata_file = next((n for n in ('META-INF/neoforge.mods.toml', 'META-INF/mods.toml') if n in names), None)
            metadata = z.read(metadata_file).decode('utf8') if metadata_file else '# Library container with embedded metadata'
            (REPORT / 'research' / (key + '.toml')).write_text(metadata, encoding='utf8')
            for lang in ('en_us', 'zh_cn'):
                candidates = [n for n in names if n.startswith('assets/') and n.endswith('/lang/' + lang + '.json')]
                language = {}
                for n in candidates:
                    try: language.update(json.loads(z.read(n)))
                    except (ValueError, UnicodeError): pass
                (REPORT / 'research' / (key + '-' + lang + '.json')).write_text(json.dumps(language, ensure_ascii=False, indent=2), encoding='utf8')
            (REPORT / 'research' / (key + '-files.txt')).write_text('\n'.join(names), encoding='utf8')
            entries[key] = {'file':dest.name, 'sha256':hashlib.sha256(dest.read_bytes()).hexdigest(),
                            'source':str(source), 'bytes':dest.stat().st_size,
                            'dependencies':re.findall(r'\[\[dependencies[^\n]+\]\]([\s\S]*?)(?=\n\[|\Z)',metadata)}
    (REPORT / 'candidates.json').write_text(json.dumps({'created_utc':datetime.now(timezone.utc).isoformat(), 'mods':entries}, indent=2), encoding='utf8')
    if args.online:
        requests = [(slug+'-project.json','https://api.modrinth.com/v2/project/'+slug) for slug in SLUGS]
        requests += [(repo.replace('/','-')+'-README.md','https://api.github.com/repos/'+repo+'/readme') for repo in REPOS]
        requests += [('eternal-starlight-wiki.html','https://leominecraftmodding.github.io/eternal-starlight-wiki/'),
                     ('eternal-source-tree.json','https://api.github.com/repos/LeoMinecraftModding/eternal-starlight/git/trees/1.21?recursive=1'),
                     ('confluence-source-tree.json','https://api.github.com/repos/Magic-team-jvav/Confluence/git/trees/1.21.1?recursive=1'),
                     ('cobblemon-wiki.html','https://wiki.cobblemon.com/index.php/Commands'),
                     ('eternal-starlight-curseforge.html','https://www.curseforge.com/minecraft/mc-mods/eternal-starlight'),
                     ('confluence-curseforge.html','https://www.curseforge.com/minecraft/mc-mods/confluence'),
                     ('tacz-curseforge.html','https://www.curseforge.com/minecraft/mc-mods/timeless-and-classics-zero'),
                     ('oritech-curseforge.html','https://www.curseforge.com/minecraft/mc-mods/oritech'),
                     ('cobblemon-curseforge.html','https://www.curseforge.com/minecraft/mc-mods/cobblemon')]
        requests += [(key+'-tree.json','https://api.github.com/repos/'+repo+'/git/trees/HEAD?recursive=1') for key,repo in [('eternal','LeoMinecraftModding/eternal-starlight'),('oritech','Rearth/Oritech'),('confluence','Magic-team-jvav/Confluence'),('tacz','MUKSC/TACZ-1.21.1')]]
        with ThreadPoolExecutor(max_workers=5) as pool: results = list(pool.map(fetch, requests))
        code_requests = []
        targets = ('SpawnerBlockEntity.java','ReactorControllerBlockEntity.java','ReactorControllerEntity.java','AcceleratorControllerBlockEntity.java','AcceleratorControllerEntity.java','AcceleratorRingBlock.java','BossConjuringBlock.java','IGunOperator.java','TangledSkullBlock.java','ParticleAcceleratorBlockEntity.java','GunItemBuilder.java','LocalPlayerShoot.java','BossSummoningItem.java','SoulcererUtils.java','LocalPlayerAim.java','LocalPlayerReload.java','LocalPlayerDataHolder.java')
        for key,repo in [('eternal','LeoMinecraftModding/eternal-starlight'),('oritech','Rearth/Oritech'),('confluence','Magic-team-jvav/Confluence'),('tacz','MUKSC/TACZ-1.21.1')]:
            tree = REPORT / 'research' / (key+'-tree.json')
            if not tree.exists(): continue
            for entry in json.loads(tree.read_text(encoding="utf8")).get('tree',[]):
                path = entry['path']
                if any(path.endswith(t) for t in targets):
                    code_requests.append((key+'-source-'+path.split('/')[-1], 'https://raw.githubusercontent.com/'+repo+'/HEAD/'+path))
        with ThreadPoolExecutor(max_workers=5) as pool: results += list(pool.map(fetch, code_requests))
        (REPORT/'research'/'sources.json').write_text(json.dumps(results,indent=2),encoding='utf8')
        for r in results: print(('ERROR '+r['error'] if 'error' in r else 'OK')+' '+r['url'])
    else:
        print(json.dumps({k:v['file'] for k,v in entries.items()},indent=2))

if __name__ == '__main__': main()
