# 真实客户端整管线回归

仓库只保留贯穿真实客户端的回归检查。临时探针和单点实验用完即删。日常构建不会自动启动游戏。

## 准备

Windows x64、Python 3.9+、JDK 21（`JAVA_HOME`）、已能离线运行 Minecraft 1.21.1 / NeoForge 21.1.267 的 Prism 环境。使用关闭游戏后的 Overworld 存档副本。世界应有可见地形、水面和 Cutout 方块，出生点上方留有空间；不要在存档内指定输出目录。

```powershell
.\gradlew.bat build benchmarkApi
$world = 'D:\bench\world-copy'
$hostJar = 'build/libs/haikalathost-1.0-alpha-mc1.21.1-neoforge.jar'
$run = 'test/live-benchmark/run.py'
$compare = 'test/live-benchmark/compare_semantics.py'
```

命令从 Host 根目录运行。每次选一个不存在的输出目录。`--world` 传入同一份存档，所有变体各自运行在独立副本中。`--compact` 会在客户端退出后清除本轮私有存档，保留清单和比较所需数据。首次预生成世界时请使用默认模式。

默认使用 `%APPDATA%\PrismLauncher` 和项目包 `vendor/HKLBenchmark/` 或同级 `../HKLBenchmark/build/libs/` 中的 API JAR。可用 `--prism` 和 `--hkl-api` 指定其他路径。探针与 Host 分开编译，使用 HKLBenchmark 的 `FrameSeries` 对齐帧数据，不进入模组 JAR。

### 用固定种子准备输入

没有现成存档时，以下命令会创建独立的 1.21.1 创造模式存档，种子为 `20261216`。第一次由原版沿东西路线生成区域，保留生成结果。只取三个区域目录，玩家起点、视角和规则沿用初始 `level.dat`。每台机器只需准备一次，做对照时始终使用同一份冻结输入。

```powershell
python -B test/live-benchmark/create_fixture.py run/seed
if ($LASTEXITCODE) { throw 'Seed creation failed' }
python -B $run --world run/seed --out run/pre --variant vanilla --hidden --allow-unfocused --no-vram `
  --graphics FANCY --distance 16 --traverse --travel-steps 24 --travel-legs 2 --travel-interval-ticks 6 `
  --travel-step-blocks 16 --travel-altitude 190 --yaw -90 --warmup 10 --warmup-frames 650 --seconds 7
if ($LASTEXITCODE) { throw 'World generation failed' }
if (Test-Path -LiteralPath run/frozen) { throw 'Choose a new world directory' }
Copy-Item -LiteralPath run/seed -Destination run/frozen -Recurse -ErrorAction Stop
foreach ($part in 'region','entities','poi') {
  Copy-Item -LiteralPath "run/pre/01-vanilla/saves/Fixture/$part" -Destination "run/frozen/$part" -Recurse -ErrorAction Stop
}
$world = 'run/frozen'
```

## 生命周期与像素

同一次回归分别启动原版和 Host。四个检查点覆盖初次渲染、调整窗口、重载资源和进入第二个世界。对比器逐字节核对颜色和深度附件，并检查事件顺序、地形路径、资源退役和原版交接。下面的组合同时覆盖虚拟顶点存储、着色器重链接和后处理。

```powershell
python -B $run --world $world --out run/check --compact --hidden --variant vanilla --variant "host=$hostJar" `
  --graphics FABULOUS --distance 8 --width 960 --height 540 --timeout 320 `
  --verify-semantics --resort --shared-vbo --camera-step --tripwire --relink --post-boundary --rejected-close `
  --host-property optimized=true --host-property worldRenderer=true --host-property terrainFaces=true `
  --host-property postGraph=true --host-property linkedSamplers=true --host-property diagnostics=true `
  --host-property sectionBudget=12 --host-property terrainStats=true --host-property terrainArenaMiB=160 `
  --host-property experimental.virtualBuffers=true --host-property experimental.directUpload=true `
  --host-property experimental.unifiedArena=true --host-property experimental.virtualOpaque=true `
  --host-property experimental.arenaMaxMiB=480 --host-property experimental.arenaBlockMiB=320 `
  --host-property experimental.arenaAffinity=relocate
if ($LASTEXITCODE) { throw 'Client regression failed' }
python -B $compare run/check/01-vanilla run/check/01-host --require-reference --exact-all --world-renderer `
  --resort --shared-vbo --camera-step --tripwire --empty-tripwire --relink --post-boundary --virtual-storage `
  --post-translated transparency --post-translated blit --sampler-linked minecraft:rendertype_solid `
  --section-budget 12 --drained --resident --early-flush --terrain-mode mdi --ordered-faces `
  --terrain-layer solid --terrain-layer cutout_mipped --terrain-layer cutout --terrain-layer translucent
```

## 帧时与堆栈

帧时单独测量，避免读回附件影响结果。下面的路线包括移动、等待区块加载和视野稳定后的停留。保留默认的每阶段至少 30 秒、2,000 帧预热。两轮只适合核对趋势，正式比较应增加重复次数并检查顺序、显示状态和波动。

```powershell
python -B $run --world $world --out run/travel --compact --hidden --allow-unfocused --require-gl46 `
  --variant vanilla --variant "host=$hostJar" --host-property optimized=true --repeats 2 --timeout 400 `
  --graphics FANCY --distance 16 --traverse --travel-steps 24 --travel-legs 2 --travel-interval-ticks 6 `
  --travel-step-blocks 16 --travel-altitude 190 --yaw -90 --seconds 7
if ($LASTEXITCODE) { throw 'Client measurement failed' }
python -B test/live-benchmark/compare_frames.py run/travel vanilla host
```

隐藏窗口的结果只代表对应的运行条件。静态和转向可使用默认场景，混合实体、粒子和 HUD 可使用 `--mixed`，高密度地形可使用 `--dense`。`--jfr` 仅用于单独诊断，带采样的结果不参与帧时比较。其他参数见 `python -B $run --help`。
