"""Prepare an isolated Minecraft 1.21.1 / NeoForge 21.1.267 production client from local JARs."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
from urllib.parse import urlsplit
from zipfile import ZipFile


def argfile(path, args):
    path.write_text("".join('"' + str(arg).replace("\\", "/") + '"\n' for arg in args), encoding="utf-8")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--prism", type=Path, required=True)
    parser.add_argument("--mods", type=Path, required=True)
    parser.add_argument("--java-home", type=Path, required=True)
    parser.add_argument("--host-jar", type=Path, required=True)
    parser.add_argument("--out", type=Path)
    parser.add_argument("--graphics", choices=["FANCY", "FABULOUS"], default="FANCY")
    args = parser.parse_args()
    root = Path(__file__).absolute().parents[2]
    out = args.out.absolute() if args.out else root / "build/reports/aeronautics-compat"
    out.mkdir(parents=True, exist_ok=True)
    version = "21.1.267"
    libs = args.prism.absolute() / "libraries"
    with ZipFile(libs / f"net/neoforged/neoforge/{version}/neoforge-{version}-installer.jar") as jar:
        loader = json.loads(jar.read("version.json"))
    paths = {}

    def add_library(entry):
        if "rules" in entry and not any(rule.get("os", {}).get("name") == "windows" and rule["action"] == "allow"
                                        for rule in entry["rules"]):
            return
        artifact = entry["downloads"]["artifact"]
        relative_path = artifact.get("path") or urlsplit(artifact["url"]).path.lstrip("/")
        path = libs / relative_path
        if not path.exists():
            group, artifact_id, libversion, *_ = entry["name"].split(":")
            path = libs / group.replace(".", "/") / artifact_id / libversion / f"{artifact_id}-{libversion}.jar"
        if not path.is_file() or hashlib.sha1(path.read_bytes()).hexdigest() != artifact["sha1"]:
            raise RuntimeError(f"Missing or mismatched runtime library {entry['name']} at {path}")
        group, artifact_id, _, *classifier = entry["name"].split(":")
        paths[(group, artifact_id, *classifier)] = path

    for component, ver in [("net.minecraft", "1.21.1"), ("org.lwjgl3", "3.3.3")]:
        manifest = json.loads((args.prism / "meta" / component / (ver + ".json")).read_text())
        if component == "net.minecraft":
            asset_index = manifest["assetIndex"]["id"]
        for entry in manifest["libraries"]:
            add_library(entry)
    for entry in loader["libraries"]:
        add_library(entry)
    runtime = list(paths.values())
    cp = os.pathsep.join(str(p.absolute()) for p in runtime)
    legacy = out / "classpath.txt"
    legacy.write_text("\n".join(str(p.absolute()) for p in runtime), encoding="utf-8")
    names = ["create-aeronautics-bundled-1.21.1-1.3.3.jar", "create-1.21.1-6.0.10.jar",
             "sable-neoforge-1.21.1-2.0.6.jar"]
    mods = [args.mods / name for name in names]
    embedded = []
    for owner, name in [(mods[1], "ponder-neoforge"), (mods[2], "sable-companion")]:
        with ZipFile(owner) as jar:
            entry = next(n for n in jar.namelist() if n.endswith(".jar") and name in n)
            dep = out / Path(entry).name
            dep.write_bytes(jar.read(entry))
            embedded.append(dep)
    classes = out / "classes"
    classes.mkdir(exist_ok=True)
    host = args.host_jar.absolute()
    sources = Path(__file__).absolute().parent
    compile_args = out / "javac-args.txt"
    compile_cp = [root / "build/moddev/artifacts/neoforge-21.1.215.jar", host, *mods, *embedded, *runtime]
    argfile(compile_args, ["-proc:none", "--release", "21", "-encoding", "UTF-8", "-cp",
                          os.pathsep.join(str(p.absolute()) for p in compile_cp), "-d", classes, *sources.glob("*.java")])
    subprocess.run([str(args.java_home / "bin/javac"), "@" + str(compile_args)], check=True)
    probe = out / "aeroprobe.jar"
    with ZipFile(probe, "w") as jar:
        jar.writestr("META-INF/neoforge.mods.toml", 'modLoader="javafml"\nloaderVersion="[4,)"\nlicense="All Rights Reserved"\n'
                     '[[mods]]\nmodId="aeroprobe"\nversion="1"\ndisplayName="Aeronautics compatibility probe"\n')
        for entry in classes.rglob("*.class"):
            jar.write(entry, entry.relative_to(classes).as_posix())
    suffix = "" if args.graphics == "FANCY" else "-fabulous"
    for installed in (False, True):
        case = out / (("host" if installed else "control") + suffix)
        moddir = case / "mods"
        moddir.mkdir(exist_ok=True, parents=True)
        selected = [*mods, probe] + ([host] if installed else [])
        if {p.name for p in moddir.glob("*.jar")} - {p.name for p in selected}:
            raise RuntimeError(f"Unexpected mods in {moddir}")
        for p in selected:
            shutil.copyfile(p, moddir / p.name)
        jvm = [v.replace("${library_directory}", libs.as_posix()).replace("${classpath_separator}", os.pathsep)
               .replace("${version_name}", "neoforge-" + version) for v in loader["arguments"]["jvm"]]
        argfile(case / "java-args.txt", ["-Xms768m", "-Xmx3500m", "-Dfile.encoding=UTF-8", *jvm,
                "-DlegacyClassPath.file=" + legacy.as_posix(), "-Daeroprobe.host=" + str(installed).lower(),
                "-Daeroprobe.graphics=" + args.graphics,
                "-cp", cp, "cpw.mods.bootstraplauncher.BootstrapLauncher",
                "--username", "Dev", "--accessToken", "0", "--userType", "legacy", "--versionType", "release",
                "--version", "neoforge-" + version, "--gameDir", case, "--assetsDir", args.prism / "assets",
                "--assetIndex", asset_index, "--width", "960", "--height", "540", *loader["arguments"]["game"]])
        (case / "options.txt").write_text("version:3955\nonboardAccessibility:false\npauseOnLostFocus:false\n"
                "renderDistance:5\nsimulationDistance:5\nmaxFps:60\nenableVsync:false\nguiScale:2\n"
                "renderClouds:\"false\"\ntutorialStep:none\n", encoding="utf-8")
        print(case)


if __name__ == "__main__":
    main()
