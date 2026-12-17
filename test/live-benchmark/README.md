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
  --section-budget 12 --section-scans --drained --resident --early-flush --terrain-mode mdi --ordered-faces `
  --terrain-layer solid --terrain-layer cutout_mipped --terrain-layer cutout --terrain-layer translucent
```

### 顶点池压力回归

用 8 MiB 的固定上限让四个地形层都需要借用原版 VBO。这组仍使用前一节的无 Host 参考进程。测试检查两个世界的实际借用次数、命令复用、空区段处理、每次提交内的绘制段、上传参数复用、层尾清理，以及所有颜色和深度读回。用其他存档时要确保四层都有足够的几何数据。

```powershell
python -B $run --world $world --out run/tight --compact --hidden --variant "host=$hostJar" `
  --graphics FABULOUS --distance 8 --width 960 --height 540 --timeout 320 `
  --verify-semantics --resort --shared-vbo --camera-step --tripwire --relink --post-boundary --rejected-close `
  --host-property optimized=true --host-property diagnostics=true --host-property terrainStats=true `
  --host-property experimental.unifiedArena=true --host-property terrainArenaMiB=8
if ($LASTEXITCODE) { throw 'Small-arena client failed' }
python -B $compare run/check/01-vanilla run/tight/01-host --require-reference --exact-all --world-renderer `
  --resort --shared-vbo --borrowed-vbo --section-updates --tripwire --empty-tripwire --drained --terrain-mode mdi
```

## 区块加载

在下方移动命令中加入 `--section-timing`，并设置 `--travel-legs 2` 或更大值。比较新旧 Host 时用两个不同的 JAR，分别传入 `--variant "old=$oldJar"` 和 `--variant "new=$hostJar"`，两边都启用 `--host-property optimized=true --host-property terrainStats=true`。

- `section-trace.csv` 在每步到达时记录首帧，此后移动期间至少间隔 10 毫秒，端点至少间隔 4 毫秒，末帧必采。记录可见的非空区段坐标集合变化、同坐标网格替换、未编译和脏区段数、待编译和待上传队列以及可用构建缓冲数。
- `section-timing.csv` 按单程汇总。移动列给出抵达后 0、100、150、200 毫秒各时点第一份可用样本的中位数和有效步数。每段的最后一步单独按端点处理。未到采样时刻就进入下一步时不补值。
- `idle_by_150ms` 和 `idle_by_200ms` 统计各单程中在期限内首次空闲的步数，分母用全部 `moving_steps`。区块数须达到该单程的端点值，可用构建缓冲数须恢复到整次运行观测到的最大值。`moving_idle_p50_ms` 和 `after_load_idle_p50_ms` 只计实际观测到空闲的步数（`observed_idle`），分别从抵达和最后一次区块装卸变化起算。
- `final_set_by_200ms` 还要求在这一步最后一次增减可见网格之后，能在 200 毫秒内再次观测到上述空闲条件。只比较本步的观测窗口，同坐标网格替换不算集合变化。
- 端点的 `last_chunk_ms` 是最后一次观察到区块数或装卸计数变化的时刻。`first_empty_ms` 是此后第一次报告队列为空的时刻。`first_idle_ms` 还要求工作缓冲全数归还、可见区段没有脏标记或未编译项。没有观测到则留空。`last_set_ms` 记录非空区段集合的最后变化，`last_mesh_ms` 还包含同位置网格替换。停下后发生的世界更新也可能改变后两者。

`compare_frames.py` 会根据原始记录重算各单程的分母和达标步数。`ready_pct` 只看每步首帧的队列报告。`idle<=200` 对应首次空闲，`set<=200` 还检查可见集合。各项计数按同一显示条件下的成对运行合计，端点 `last_set_ms` 取中位数。

对已知包含迟到遮挡路径的路线，运行 `python -B test/live-benchmark/compare_frames.py run/travel old new --require-revisits`。此选项要求新版在每次运行中都实际重访过节点。没有遮挡或没有新入口的存档不必使用此项。

这些观测不影响路线放行条件，但会占用 CPU。只在相同探针和显示状态下比较。画面验证的 `--section-scans` 会检查两个世界的遮挡修正是否启用，以及空气、封闭方块、越界光照和重复通知是否被过滤。故意关闭筛选、替换编译器或没有相应地形的存档可仅用 `--section-updates`。核实遮挡路径修正时，查看移动测试退出世界时的 `Haikalat visibility checks`。只有 `active=true` 且 `revisited` 大于零，才说明这条路线确实触发了局部重访。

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
