"""Make a fresh 1.21.1 singleplayer benchmark input without copying a user's save."""
import argparse
import gzip
import struct
from pathlib import Path


def string(value):
    data = value.encode("ascii")
    return struct.pack(">H", len(data)) + data


def compound(**fields):
    return b"".join(bytes([kind]) + string(name) + data for name, (kind, data) in fields.items()) + b"\0"


def level_data():
    # Only the NBT types needed for this fixed input. Minecraft supplies missing defaults
    # and generates the actual chunks in each client's private working directory.
    def number(n):
        return 3, struct.pack(">i", n)

    def text(value):
        return 8, string(value)

    def group(**fields):
        return 10, compound(**fields)

    def dimension(name, preset):
        return group(type=text("minecraft:" + name), generator=group(
            type=text("minecraft:noise"), settings=text("minecraft:" + preset),
            biome_source=group(type=text("minecraft:the_end")) if preset == "end" else
            group(type=text("minecraft:multi_noise"), preset=text("minecraft:" + preset))))

    on, off = (1, b"\x01"), (1, b"\0")
    dimensions = group(**{"minecraft:overworld": dimension("overworld", "overworld"),
                          "minecraft:the_nether": dimension("the_nether", "nether"),
                          "minecraft:the_end": dimension("the_end", "end")})
    data = group(
        LevelName=text("HKL Fixture"), DataVersion=number(3955), version=number(19133),
        Version=group(Id=number(3955), Name=text("1.21.1"), Series=text("main"), Snapshot=off),
        WorldGenSettings=group(seed=(4, struct.pack(">q", 20261216)), generate_features=on,
                               bonus_chest=off, dimensions=dimensions),
        initialized=on, GameType=number(1), allowCommands=on, Difficulty=off,
        DragonFight=group(NeedsStateScanning=on, DragonKilled=off, PreviouslyKilled=off),
        SpawnX=number(0), SpawnY=number(96), SpawnZ=number(0), DayTime=(4, struct.pack(">q", 6000)),
        GameRules=group(doMobSpawning=text("false"), doDaylightCycle=text("false"),
                        doWeatherCycle=text("false"), randomTickSpeed=text("0")),
        Player=group(playerGameType=number(1), Dimension=text("minecraft:overworld"),
                     Pos=(9, struct.pack(">Biddd", 6, 3, 0.5, 96.0, 0.5)),
                     Rotation=(9, struct.pack(">Biff", 5, 2, 80.85, 38.25)),
                     abilities=group(flying=on, mayfly=on, invulnerable=on, instabuild=on, mayBuild=on,
                                     flySpeed=(5, struct.pack(">f", .05)), walkSpeed=(5, struct.pack(">f", .1)))))
    return gzip.compress(b"\x0a\0\0" + compound(Data=data), mtime=0)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path, help="New input directory outside the result path")
    args = parser.parse_args()
    args.folder.mkdir(parents=True, exist_ok=False)
    (args.folder / "level.dat").write_bytes(level_data())
