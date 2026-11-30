"""Prepare reproducible one-mod production clients using the installed NeoForge runtime."""
import argparse
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
from urllib.parse import urlsplit
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[2]
DEFAULT_OUT = ROOT / 'build/reports/compatibility-20261129'
DEPS = {'cobblemon':['kotlinforforge'], 'confluence':['curios','geckolib'],
        'oritech':['architectury','athena','geckolib']}
ORDER = ['immediatelyfast','entityculling','particlerain','skinlayers3d','notenoughanimations',
         'cobblemon','eternal_starlight','tacz','confluence','oritech']

def argfile(path, args):
    path.write_text(''.join('"'+str(a).replace('\\','/')+'"\n' for a in args),encoding='utf8')

def runtime(prism, out, runtime_cache=None):
    version='21.1.267'
    libs=prism/'libraries'
    with ZipFile(libs/f'net/neoforged/neoforge/{version}/neoforge-{version}-installer.jar') as z:
        loader=json.loads(z.read('version.json'))
    paths={}
    def add(e):
        if 'rules' in e and not any(r.get('os',{}).get('name')=='windows' and r['action']=='allow' for r in e['rules']): return
        a=e['downloads']['artifact']
        p=libs/(a.get('path') or urlsplit(a['url']).path.lstrip('/'))
        group,artifact,ver,*classifier=e['name'].split(':')
        if not p.exists(): p=libs/group.replace('.','/')/artifact/ver/f'{artifact}-{ver}.jar'
        if not p.is_file() and runtime_cache is not None:
            p=runtime_cache/Path(urlsplit(a['url']).path).name
        if not p.is_file() or hashlib.sha1(p.read_bytes()).hexdigest()!=a['sha1']: raise RuntimeError(f'Invalid runtime {p}')
        paths[(group,artifact,*classifier)]=p
    for component,ver in [('net.minecraft','1.21.1'),('org.lwjgl3','3.3.3')]:
        meta=json.loads((prism/'meta'/component/(ver+'.json')).read_text(encoding='utf8'))
        if component=='net.minecraft': index=meta['assetIndex']['id']
        for entry in meta['libraries']: add(entry)
    for e in loader['libraries']: add(e)
    legacy=out/'classpath.txt'
    legacy.write_text('\n'.join(str(p) for p in paths.values()),encoding='utf8')
    jvm=[v.replace('${library_directory}',libs.as_posix()).replace('${classpath_separator}',os.pathsep)
          .replace('${version_name}','neoforge-'+version) for v in loader['arguments']['jvm']]
    return list(paths.values()),loader,jvm,index,legacy

def main():
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--case',required=True,choices=['baseline',*ORDER,'combined'])
    ap.add_argument('--control',action='store_true')
    ap.add_argument('--out',type=Path,default=DEFAULT_OUT)
    ap.add_argument('--inputs',type=Path,help='Read candidates and individual results from this report root')
    ap.add_argument('--artifact-dir',type=Path,help='Read frozen third-party JARs here instead of <inputs>/artifacts')
    ap.add_argument('--host-jar',type=Path,help='Freeze an explicit Host build for paired or release testing')
    ap.add_argument('--prism',type=Path,default=Path(os.environ['APPDATA'])/'PrismLauncher')
    ap.add_argument('--runtime-cache',type=Path,help='Use SHA-1 verified files here for missing Prism libraries')
    java_home = os.getenv('JAVA_HOME')
    ap.add_argument('--java-home', type=Path, default=java_home, required=not java_home, help='Java 21 home (defaults to JAVA_HOME)')
    args=ap.parse_args()
    out=args.out.resolve(); out.mkdir(parents=True,exist_ok=True)
    inputs=args.inputs.resolve() if args.inputs else out
    jars=args.artifact_dir.resolve() if args.artifact_dir else inputs/'artifacts'
    output_artifacts=out/'artifacts'
    output_artifacts.mkdir(exist_ok=True)
    host_src=args.host_jar.resolve(strict=True) if args.host_jar else ROOT/'build/libs/haikalathost-1.0-alpha-mc1.21.1-neoforge.jar'
    host=output_artifacts/host_src.name
    if not host.is_file() or hashlib.sha256(host.read_bytes()).digest()!=hashlib.sha256(host_src.read_bytes()).digest():
        shutil.copyfile(host_src,host)
    paths,loader,jvm,index,legacy=runtime(args.prism,out,args.runtime_cache.resolve(strict=True) if args.runtime_cache else None)
    sources=Path(__file__).parent
    source_hashes={p.name:hashlib.sha256(p.read_bytes()).hexdigest() for p in sorted(sources.glob('*.java'))}
    plans=json.loads((sources/'scenarios.json').read_text(encoding='utf8'))
    if args.case=='combined':
        problems=[]
        candidates=json.loads((inputs/'candidates.json').read_text(encoding='utf8'))['mods']
        host_hash=hashlib.sha256(host.read_bytes()).hexdigest()
        for name in ORDER:
            previous=inputs/'runs'/(name+'-host')
            try:
                result=json.loads((previous/'result.json').read_text(encoding='utf8'))
                run=json.loads((previous/'run.json').read_text(encoding='utf8'))
                manifest_path=previous/'manifest.json'
                manifest=json.loads(manifest_path.read_text(encoding='utf8'))
                if result['status']!='PASS' or run['result_status']!='PASS' or not run['fresh_result'] or run.get('exit_code') not in (None,0):
                    raise ValueError('individual test has not passed')
                recorded_manifest=run.get('manifest_sha256')
                if recorded_manifest:
                    if recorded_manifest!=hashlib.sha256(manifest_path.read_bytes()).hexdigest():
                        raise ValueError('run does not match prepared manifest')
                elif manifest_path.stat().st_mtime_ns>(previous/'result.json').stat().st_mtime_ns:
                    raise ValueError('manifest was prepared after the tested result')
                scenario_path=previous/'scenario.json'
                if hashlib.sha256(scenario_path.read_bytes()).hexdigest()!=manifest['scenario_sha256']:
                    raise ValueError('tested scenario file changed')
                if json.loads(scenario_path.read_text(encoding='utf8'))!=plans[name]:
                    raise ValueError('individual scenario needs the current content coverage')
                for artifact in manifest['artifacts']:
                    loaded=previous/'mods'/artifact['file']
                    if hashlib.sha256(loaded.read_bytes()).hexdigest()!=artifact['sha256']:
                        raise ValueError('tested artifact changed '+artifact['file'])
                expected={candidates[name]['file']:candidates[name]['sha256'],host.name:host_hash}
                actual={a['file']:a['sha256'] for a in manifest['artifacts']}
                if any(actual.get(k)!=v for k,v in expected.items()):
                    raise ValueError('Host or mod artifact changed since individual test')
            except (OSError,KeyError,ValueError) as error: problems.append(name+': '+str(error))
        if problems: raise RuntimeError('Combined prerequisites incomplete\n'+'\n'.join(problems))
    classes=out/'classes'; classes.mkdir(exist_ok=True)
    modcp=[host,*[p for p in jars.glob('*.jar') if p.name not in (host.name,'compatprobe.jar')]]
    embedded=out/'compile-libraries'; embedded.mkdir(exist_ok=True)
    for owner in modcp:
        with ZipFile(owner) as z:
            for name in z.namelist():
                if name.startswith('META-INF/jarjar/') and name.endswith('.jar'):
                    dest=embedded/Path(name).name
                    if not dest.exists(): dest.write_bytes(z.read(name))
    cp=os.pathsep.join(str(p) for p in [ROOT/'build/moddev/artifacts/neoforge-21.1.215.jar',*modcp,*embedded.glob('*.jar'),*paths])
    javac=out/'javac-args.txt'
    sources=Path(__file__).parent
    argfile(javac,['-proc:none','--release','21','-encoding','UTF-8','-cp',cp,'-d',classes,*sources.glob('*.java')])
    subprocess.run([str(args.java_home/'bin/javac.exe'),'@'+str(javac)],check=True)
    probe=out/'compatprobe.jar'
    with ZipFile(probe,'w') as z:
        z.writestr('META-INF/neoforge.mods.toml','modLoader="javafml"\nloaderVersion="[4,)"\nlicense="All Rights Reserved"\n[[mods]]\nmodId="compatprobe"\nversion="1"\ndisplayName="Host compatibility probe"\n[[mixins]]\nconfig="compatprobe.mixins.json"\n')
        z.writestr('compatprobe.mixins.json',json.dumps({'required':True,'package':'com.haikalat.check.compat.mixin','compatibilityLevel':'JAVA_21',
           'client':['ProbeSkinMixin','ProbeRenderMixin','ProbeParticlesMixin','ProbeDestroyerMixin'],'injectors':{'defaultRequire':1}}))
        for p in classes.rglob('*.class'): z.write(p,p.relative_to(classes).as_posix())
    candidates=json.loads((inputs/'candidates.json').read_text(encoding='utf8'))['mods']
    selected=[] if args.case=='baseline' else ORDER if args.case=='combined' else [args.case]
    selected=list(dict.fromkeys([*selected,*(d for k in selected for d in DEPS.get(k,[]))]))
    case=out/'runs'/(args.case+('-control' if args.control else '-host'))
    case.mkdir(parents=True,exist_ok=True)
    if (case/'result.json').exists():
        stamp=datetime.fromtimestamp((case/'result.json').stat().st_mtime,timezone.utc).strftime('%Y%m%dT%H%M%S')
        archive=case/'attempts'/stamp
        if not archive.exists():
            archive.mkdir(parents=True)
            for old in case.iterdir():
                if old.is_file() and old.suffix in ('.json','.csv','.png','.log','.txt'): shutil.copyfile(old,archive/old.name)
    moddir=case/'mods'; moddir.mkdir(exist_ok=True)
    artifacts=[jars/candidates[k]['file'] for k in selected]+[probe]+([] if args.control else [host])
    expected={p.name for p in artifacts}
    extras={p.name for p in moddir.glob('*.jar')}-expected
    if extras: raise RuntimeError(f'Unexpected mods {extras}')
    for p in artifacts: shutil.copyfile(p,moddir/p.name)
    plan=plans.get(args.case)
    if args.case=='combined':
        import copy
        combined=[]
        for name in ORDER:
            for original in plans[name]['scenes']:
                scene=copy.deepcopy(original)
                scene['id']=name+'-'+scene['id']
                combined.append(scene)
        combined.extend(copy.deepcopy(plans['combined']['scenes']))
        reset_commands=[
            'fill -36 200 -24 40 235 44 minecraft:air',
            'fill -32 198 -24 32 199 40 minecraft:smooth_stone',
            'fill -13 200 4 -7 203 4 minecraft:magenta_concrete',
            'fill 7 200 4 13 203 4 minecraft:lime_concrete',
            'fill -5 200 6 -2 203 6 minecraft:light_blue_stained_glass',
            'fill 2 200 6 5 203 6 minecraft:light_blue_stained_glass',
            'weather clear', 'time set day', 'gamerule doMobLoot true',
            'fillbiome -32 192 -32 32 224 32 minecraft:dark_forest']
        for scene in combined:
            scene['actions']=[{'at':1,'op':'reset_overworld'}]+[
                {'at':1,'command':command} for command in reset_commands]+scene.get('actions',[])
        plan={'scenes':combined}
    if plan is None: raise RuntimeError(f'No researched plan for {args.case}')
    (case/'scenario.json').write_text(json.dumps(plan,ensure_ascii=False,indent=2),encoding='utf8')
    argfile(case/'java-args.txt',['-Xms1g','-Xmx5g','-Dfile.encoding=UTF-8',*jvm,
       '-DlegacyClassPath.file='+legacy.as_posix(),'-Dcompatprobe.case='+args.case,
       '-Dcompatprobe.host='+str(not args.control).lower(),'-Dhaikalathost.profileHandoff=true',
       '-Dcompatprobe.timeoutSeconds='+str(7200 if args.case=='combined' else 1200),
       '-cp',os.pathsep.join(str(p) for p in paths),'cpw.mods.bootstraplauncher.BootstrapLauncher',
       '--username','Dev','--accessToken','0','--userType','legacy','--versionType','release',
       '--version','neoforge-21.1.267','--gameDir',case,'--assetsDir',args.prism/'assets',
       '--assetIndex',index,'--width','960','--height','540',*loader['arguments']['game']])
    options=case/'options.txt'
    if not options.exists(): options.write_text('version:3955\nonboardAccessibility:false\npauseOnLostFocus:false\nrenderDistance:5\nsimulationDistance:5\nmaxFps:60\nenableVsync:false\nguiScale:2\nrenderClouds:"false"\ntutorialStep:none\n',encoding='utf8')
    manifest={'case':args.case,'host':not args.control,'minecraft':'1.21.1','neoforge':'21.1.267','java_home':str(args.java_home),
              'artifacts':[{'file':p.name,'sha256':hashlib.sha256(p.read_bytes()).hexdigest()} for p in artifacts],
              'scenario_sha256':hashlib.sha256((case/'scenario.json').read_bytes()).hexdigest(), 'probe_sources':source_hashes,
              'input_report':str(inputs)}
    (case/'manifest.json').write_text(json.dumps(manifest,indent=2),encoding='utf8')
    print(case)

if __name__=='__main__': main()
