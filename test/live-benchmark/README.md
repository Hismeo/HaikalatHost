# 生产客户端回归与帧测量

`--shared-vbo` 同时核对四层的全部 ViewArea 顶点分配。独立的 `--geometry-inventory` 只用于有错误检查的多段移动诊断，写入 `geometry-storage.csv` 和逐路点的不透明 VAO 顺序 `vertex-runs.bin`。三个不透明层全部直传时，可用 `host-block-runs` 分析连续段划分成本，用 `host-terrain-plan` 比较场景更新和命令录制。查询成本会扰动帧时，`compare_frames.py` 会拒绝此类输入。

**纯 Java 热点先用 [HKLBenchmark 的无头 runner](../../README.md#性能排查)**。这里只做需要 Minecraft、NeoForge 回调或真实 OpenGL 的验证。`--hidden` 是隐藏的真实客户端，不是无头 JMH；它不代表有焦点的前台游戏表现。探针独立编译，只带 HKLBenchmark 的 API，使用 `FrameSeries` 对齐异步查询，不进入发布包。

## 准备

Windows x64、Python 3.9+、JDK 21（`JAVA_HOME`）、已能离线运行 Minecraft 1.21.1 / NeoForge 21.1.267 的 Prism 环境。使用关闭游戏后的 Overworld 存档副本。世界应有可见地形、水面和 Cutout 方块，出生点上方留有空间；不要在存档内指定输出目录。

```powershell
.\gradlew.bat build benchmarkApi
$world = 'D:\bench\world-copy'
$hostJar = 'build/libs/haikalathost-1.0-alpha-mc1.21.1-neoforge.jar'
$run = 'test/live-benchmark/run.py'
$compare = 'test/live-benchmark/compare_semantics.py'
```

- 默认使用 `%APPDATA%\PrismLauncher`。`--prism`、`--java-home`、`--neo-version`、`--compile-mc`、`--hkl-api` 可显式指定。用 21.1.215 编译，在指定的生产运行时启动。`runtime.py` 验证已安装库的 SHA-1 和 fastutil 8.5.12；`--runtime-cache` 仅从本地补充缺失库。 完整项目包优先读取 `vendor/HKLBenchmark/build/libs` 下的 API JAR。
- 每次选**不存在**的输出目录。脚本冻结存档、模组、配置、资源包和探针，`manifest.json` 记录命令、哈希、变体和状态。每个进程使用自己的游戏目录，逐个运行。`--variant vanilla` 完全不安装 Host；`--variant "name=$hostJar"` 可以用不同名字重复安装同一版本到不同目录。`--host-property` 只用于有 Host 的变体，`--variant-property` 覆盖单个变体。
- 命令均从 Host 根目录运行。以下是不同目的的例子，不是每次修改都要跑完的套件。

### 用固定种子准备输入

没有现成存档时，以下命令会创建独立的 1.21.1 创造模式存档，种子为 `20261216`。第一次由原版沿东西路线生成区域，保留生成结果。只取三个区域目录，玩家起点、视角和规则沿用初始 `level.dat`。每台机器只需准备一次，做对照时始终使用同一份冻结输入。预生成时也可以顺便录制地形与可见性。

```powershell
python -B test/live-benchmark/create_fixture.py run/seed
if ($LASTEXITCODE) { throw 'Seed creation failed' }
python -B $run --world run/seed --out run/pre --variant vanilla --hidden --allow-unfocused --no-vram `
  --graphics FANCY --distance 16 --traverse --travel-steps 24 --travel-legs 2 --travel-interval-ticks 6 `
  --travel-step-blocks 16 --travel-altitude 190 --yaw -90 --warmup 10 --warmup-frames 650 --seconds 7 `
  --capture-layers --capture-visibility
if ($LASTEXITCODE) { throw 'World generation failed' }
if (Test-Path -LiteralPath run/frozen) { throw 'Choose a new world directory' }
Copy-Item -LiteralPath run/seed -Destination run/frozen -Recurse -ErrorAction Stop
foreach ($part in 'region','entities','poi') {
  Copy-Item -LiteralPath "run/pre/01-vanilla/saves/Fixture/$part" -Destination "run/frozen/$part" -Recurse -ErrorAction Stop
}
$world = 'run/frozen'
```

在后续运行中添加 `--compact` 可减少磁盘占用。该模式逐份校验各进程的私有存档，省去额外的 `world-input` 副本，退出后清理本次私有存档。仅在本次输出内为已冻结的 JAR 创建硬链接，失败时改用复制。常规计时省略预览图，正确性读回使用无损 gzip，比较器按原始字节数逐像素核对。保留清单、日志、录制和测量结果。首次预生成需要取回区域文件，请保留上面命令的默认模式。

## 生命周期与像素

启用 `--shared-vbo` 时还会生成 `solid-storage.csv`，记录可见 Solid 的私有存储、共享范围和外部绘制选中的 VBO。用 `--rejected-close` 可在每个检查点验证原版拒绝错误线程关闭后仍能绘制。与开启实验的 Host 对照时，比较器增加 `--virtual-storage`，同时指定 `--shared-vbo --exact-all --require-reference`。启用 `--terrain-timing --traverse` 时，`result.properties` 中的 `section.*` 提供跨工作线程的区段阶段统计。

```powershell
$scene = @('--world', $world, '--compact', '--graphics', 'FABULOUS', '--distance', '8',
           '--width', '960', '--height', '540', '--hidden', '--verify-semantics', '--resort',
           '--host-property', 'postGraph=true', '--host-property', 'linkedSamplers=true',
           '--host-property', 'terrainStats=true', '--host-property', 'diagnostics=true')
python $run @scene --out run/check-fabulous --shared-vbo --camera-step --tripwire `
  --variant vanilla --variant "ordered=$hostJar" --variant "cull=$hostJar" `
  --host-property optimized=true --variant-property ordered:sectionBudget=12 `
  --variant-property cull:terrain=ordered-cull
python $compare run/check-fabulous/01-vanilla run/check-fabulous/01-ordered `
  --require-reference --exact-all --resort --shared-vbo --terrain-mode mdi --resident --section-budget 12 `
  --camera-step --early-flush --empty-tripwire `
  --terrain-layer solid --terrain-layer cutout_mipped --terrain-layer cutout --terrain-layer translucent `
  --sampler-linked minecraft:rendertype_solid --post-translated transparency --post-translated blit
python $compare run/check-fabulous/01-vanilla run/check-fabulous/01-cull `
  --require-reference --exact-all --resort --shared-vbo --terrain-mode mdi-cull --drained --fewer-solid-vertices `
  --resident --early-flush --empty-tripwire `
  --sampler-linked minecraft:rendertype_solid --post-translated transparency --post-translated blit
```

1. 初始、resize、资源重载和第二个世界各检查一次。`--resort` 在第一个检查点后移动相机，双方都要观察到原有可见透明 VBO 的索引更新。`--camera-step [BLOCKS]` 在每个读回帧把相机沿 X 轴交替偏移，默认 0.1875 格，范围为大于 0 且不超过 32。比较器的 `--camera-step` 还要求候选实际走过只更新偏移的路径。跨区段用 `--camera-step 16.1875`，这时允许重建索引，比较器只用 `--resident`。`--early-flush` 检查提示次数非零且不超过 Cutout 提交次数。`--fewer-solid-vertices` 适用于原版可见集合比实际视锥更宽的存档。
2. 仅在正确性场景固定光照和贴图动画，两个临时世界都从首次加入事件起排除 `Mob`，避免后载入的生物改变中间深度和合成结果。控制台用 `terrain reference excluded mobs` 记录数量。独立的混合场景仍渲染真实实体。预填真实网格后恢复原版遮挡剔除。等待图更新成功、视锥更新完成和可见网格稳定后读回。这个场景不测 FPS。`semantics.ok` 只说明**进程内**检查通过，不代表画面一致。
3. `--require-reference` 校验独立、无 Host 的参考进程和匹配的安装内容、环境、存档与探针。检查相机、Solid 区段集合、各区段索引数和可用的 GPU 提交顶点数。报告区段顺序差异。`--exact-all` 对四个层各自的颜色/深度和合成颜色做四轮全图逐字节对照；不会容忍像素差异。输入不一致时先查 `*-solid-inputs.txt` 与 `*-solid-indices.csv`，不能拿候选自己的图当参考。
4. `semantics.csv` 核对事件顺序、尺寸和 FBO。独立探针写入 indirect / SSBO 哨兵并核对恢复，检查 GL 错误，以及 `AFTER_PARTICLES` 写入的共享尾批是否仍在 `AFTER_WEATHER` 后、`AFTER_LEVEL` 前提交到主目标。
5. `--tripwire` 要求 Fabulous、`--resort` 和起始视野内没有绊线的存档。只在第一份私有副本中放置绊线，记录透明层与绊线层两个连续事件之间 GPU 实际收到的顶点数。四个检查点应依次为空、非空、同样非空、空。比较器的 `--empty-tripwire` 还要求执行过空层快速路径。
6. `--shared-vbo` 要求原版 Solid shader。外部回调先核对最后一个 section 留下的实际 `ChunkOffset`，再绑定同一逻辑 VBO 的原始 VAO、顶点与索引进行两次绘制。每次修改同一对矩阵和颜色，检查链接后的三个 uniform 和实际提交顶点数。`GL_RASTERIZER_DISCARD` 仅用于这两个额外 draw，不改原画面。证据见 `shared-geometry.csv`。
7. 单独给 `ordered` 变体设置 `--variant-property ordered:terrainFaces=true` 并在比较器加入 `--ordered-faces`。该检查要求非计算的 MDI、每个世界都有筛选记录、原版和候选的 Solid 输入相同、实际提交顶点减少。保留 `--require-reference --exact-all` 检查所有附件。

### 程序重链接和阶段交接

以下命令接上面的 `$scene`。两个进程都会在首次读回后，用原来的两个着色器阶段在同一 GL 编号上重新链接 Solid。探针要求原版的 uniform 位置保持一致。第二个检查点应回到原版顶点数，重载后和第二个世界重新出现可见面筛选。建议使用上面的固定种子，确保视野内有可裁掉的面和水面。

```powershell
python -B $run @scene --out run/check-stage --variant vanilla --variant "host=$hostJar" `
  --shared-vbo --camera-step --tripwire --relink --post-boundary --host-property optimized=true `
  --host-property terrainFaces=true --host-property sectionBudget=12 --host-property terrainArenaMiB=256
python -B $compare run/check-stage/01-vanilla run/check-stage/01-host `
  --require-reference --exact-all --resort --shared-vbo --tripwire --empty-tripwire --relink --post-boundary `
  --resident --drained --camera-step --ordered-faces --section-budget 12 --early-flush `
  --terrain-layer solid --terrain-layer cutout_mipped --terrain-layer cutout --terrain-layer translucent `
  --sampler-linked minecraft:rendertype_solid --post-translated transparency --post-translated blit
```

`--post-boundary` 在 `AFTER_LEVEL` 事件和独立调用中分别运行原版六步模糊链，使用单独的 32×32 纹理。比较器要求事件中六个 Pass 的翻译次数都是 0，独立调用中各为 1，同时验证四张输出有实际渐变且逐字节相同。此检查需要 `postGraph=true` 和 `diagnostics=true`。正确性检查不启用 `--no-error-context`。

### 资源包与 ImmediatelyFast

生成会改变像素的 Cutout 与 transparency 覆盖包。双方必须启用同一份包和同一份模组；不要直接对照没有覆盖包的原版。

```powershell
$client = 'D:\bench\1.21.1-client.jar'
$fast = 'D:\bench\ImmediatelyFast-NeoForge-1.6.15+1.21.1.jar'
$pack = 'run/fixtures/cutout-transparency.zip'
python test/live-benchmark/make_post_fixture.py $client $pack --cutout
python $run @scene --out run/check-fallback --variant fast=vanilla --variant "combined=$hostJar" `
  --variant-addon "fast:immediatelyfast=$fast" --variant-addon "combined:immediatelyfast=$fast" `
  --variant-pack "fast=$pack" --variant-pack "combined=$pack" `
  --host-property terrain=ordered --host-property sectionBudget=12 --host-property immediateSort=true
python $compare run/check-fallback/01-fast run/check-fallback/01-combined `
  --require-reference --exact-all --resort --terrain-mode mdi --resident --section-budget 12 `
  --terrain-layer solid --terrain-layer cutout_mipped --terrain-layer translucent --terrain-external cutout `
  --sampler-linked minecraft:rendertype_solid --sampler-external minecraft:rendertype_cutout `
  --post-external transparency --post-translated blit
```

Sodium 属于让权测试：以 `--sodium <jar>` 安装独立参考，在候选用 `--variant-addon "host:sodium=<jar>"`，不传 `--resort`。校验 `--renderer-owner sodium --terrain-mode external`。Sodium 不提供原版透明层的探针入口，只逐个指定可比较的 `--exact` 项，不能要求九附件齐全。

## 帧时与堆栈

复现[历史包与原版对照](../../docs/verification.md#最终包与原版对照)。A 不安装 Host，B 只开地形与后处理选项。每个 JVM 先静止再转一周。使用同一份已准备的存档，更换存档只能复现实验流程，不能直接比较数值。

```powershell
python $run --out run/vanilla-ordered-abba --world $world `
  --variant vanilla --variant "ordered=$hostJar" `
  --host-property terrain=ordered --host-property postGraph=true `
  --graphics FANCY --distance 16 --width 1280 --height 720 `
  --warmup 30 --warmup-frames 2000 --seconds 16 --repeats 2 `
  --hidden --allow-unfocused --no-vram --focus-retries 0 --timeout 240
```

测前台时移除 `--hidden --allow-unfocused` 并保持游戏窗口焦点，不要混合两种窗口模式。`--phase fixed` 静止，`--phase turn` 在测量期转一周；省略时依次运行两者，分别预热。默认每阶段就绪后至少 **30 秒且 2,000 帧**，实际预热、编译器活动、帧数和就绪状态见 `warmup.csv`。第二轮按反序启动独立进程。

`summary.csv` 给出 swap 间隔、LevelRenderer 的 P50/P95/P99、渲染线程 CPU、分配、GPU 跨度和采样覆盖率。每八帧记录一次异步 GPU timestamp，按帧号匹配。它是两个 GPU 时间戳之间的跨度，包括队列空洞，不等于 GPU 忙碌时间。`gpu-system.csv` 是整卡显存，不是 Host 占用。

### 成对比较与噪声

把旧 Host 和本次修改前的 JAR 路径分别存入 `$legacyJar`、`$baseJar`。下例用同一次运行里的两份相同基线估计抖动。每轮使用新的 JVM，偶数轮反序启动。去掉 `--phase turn` 可同时测静止和旋转。

```powershell
$out = 'run/paired-host'
$props = @()
foreach ($label in 'base','copy') {
  foreach ($key in 'terrain=ordered','linkedSamplers=true','sceneColors=true') {
    $props += @('--variant-property', "${label}:$key")
  }
}
python $run --out $out --world $world --repeats 10 --matched-orders 3 --phase turn `
  --variant "legacy=$legacyJar" --variant "base=$baseJar" --variant "new=$hostJar" --variant "copy=$baseJar" `
  @props --variant-property new:optimized=true --graphics FANCY --distance 16 --width 1280 --height 720 `
  --warmup 30 --warmup-frames 2000 --seconds 16 --hidden --allow-unfocused --no-vram --focus-retries 0 --timeout 260
python test/live-benchmark/compare_frames.py $out legacy new --noise base copy --breakdown
python test/live-benchmark/compare_frames.py $out base new --noise base copy
python -m unittest discover -s test/live-benchmark -p 'test_*.py'
```

`compare_frames.py` 用每个进程的原始 `frames.csv` 重算 FPS、P50、P95、P99，校验环境、场景、预热和采样。每个指标取本轮 B/A 的对数，用中位数汇总再还原为百分比。各指标的波动带取同版本 A/A 对数比绝对值的第 75 百分位。AB、BA 各至少三轮，且两个方向的中位变化都超过波动带才报告一致的增益或回退。P95 或 P99 持续回退会输出 STOP。该规则用于工程筛选，不能当作显著性检验。没有 A/A、样本不足或预热过短时只给探索结果。带 JFR 或分层计时的运行单独分析。

Windows 下探针被动订阅控制台的显示状态，不会亮屏或更改电源计划。每个客户端把时间戳和状态写入 `manifest.json`。比较器按预热开始到测量结束的完整时间段分组，剔除中途切换和组内状态不一致的轮次。缺失状态（含其他平台）保留为 `unknown`，只给探索结果。比较当前桌面与隐藏窗口时也要分开记录。

用 `--matched-orders 3` 可以提前结束完全配对的实验。`--repeats` 是轮数上限。只有整轮所有客户端及阶段的显示状态恒定且相同才累计，选取最先凑够正反顺序各三轮的状态和每个方向最早的三轮。计数过程不读取 FPS。达到上限仍未凑齐时只给探索结果。

`--breakdown` 同步列出所比较帧的渲染线程墙钟、LevelRenderer 墙钟以及 GPU 时间戳跨度的 P50、P95、P99（ms）。`gpu_count` 和 `gpu_pct` 分别是有效样本数和成功率，分母只包含已请求的异步查询。区间可能重叠，不能相加。移动路线只看行进中的帧。

分层统计的 P50/P95/P99 只计算有该操作的帧。看 `terrain-layers.csv` 时，用 `cpu_coverage` 确认触发率，再看 `cpu_mean_per_frame_ms` 给出的全帧摊销成本。GPU 的 coverage 是实际可用的异步样本占已申请样本的比例。

### 独立对照 Sodium

将适用于同一 Minecraft / NeoForge 版本的正式版路径放入 `$sodiumJar`。使用不同的目录和 JVM，每个进程只加载一个渲染器。隐藏窗口直接请求 4.6。`--require-gl46` 在预热后、正式区间开始前检查实际主次版本、Core Profile 和 LWJGL 4.6 能力，记录显卡、驱动、上下文标志、同步调试状态。对 Sodium 还检查活动渲染器的可见区段数，并记录其版本、实际性能设置和调试信息。见每个客户端的 `result.properties`。

```powershell
$opponents = @('--world', $world, '--sodium', $sodiumJar, '--require-gl46',
  '--variant', "legacy=$legacyJar", '--variant', "fast=$hostJar", '--variant-property', 'fast:optimized=true',
  '--graphics', 'FANCY', '--distance', '16', '--width', '1280', '--height', '720',
  '--warmup', '30', '--warmup-frames', '2000', '--seconds', '16', '--repeats', '2',
  '--hidden', '--allow-unfocused', '--no-vram', '--focus-retries', '0', '--timeout', '280')
python $run @opponents --out run/compare-turn --phase turn
python $run @opponents --out run/compare-route --variant-property fast:sectionBudget=12 `
  --traverse --travel-steps 24 --travel-legs 2 --travel-step-blocks 16 --travel-interval-ticks 6 --travel-altitude 190 --yaw -90
foreach ($out in 'run/compare-turn','run/compare-route') {
  python test/live-benchmark/compare_frames.py $out legacy fast
  python test/live-benchmark/compare_frames.py $out sodium fast
}
```

只传 `--sodium` 会在变体列表末尾追加独立的 `sodium`。调参时可显式列出 `--variant stock=sodium --variant ahead6=sodium --variant-config "ahead6=$optionsJson"`，此时不再追加。使用 `--require-gl46` 时，探针把配置文件中的渲染字段与进程内已加载的值逐项比较，未生效则拒绝该样本。保留相同画质、透明排序和驱动兼容措施，修改过的配置只放入本次实验的副本。

比较已验证的 OpenGL 4.6 No Error 模式时，在上面的 `$opponents` 数组中追加 `'--no-error-context'`。这会对所有进程在创建隐藏窗口前请求 No Error，在预热结束后检查驱动实际授予的标志。Sodium 的配置文件即使写着启用，也不能替代运行时验证。此选项会关闭 GL 错误报告，只可用于隐藏窗口性能测试，禁止与 `--verify-semantics` 合用。正确性测试保留原有的错误检测。

复现 NVIDIA 上的 Host 实验时追加 `--variant-property fast:nvidiaSyncDebug=true`。只有 Host 自己设置过的同步调试投递标志会在地形退出时恢复。另一个测试专用选项 `--sync-debug fast` 在测试客户端初始化时直接开启该标志，可用于评估尚未实现开关的旧包。两者都可以用 `--require-gl46` 检查标志是否实际生效。对照组 Sodium 保留自身的驱动适配措施。

例如，用上一轮独立 Sodium 客户端生成的 JSON 只改编译线程数，并重新核对运行时设置。以下命令适用于 PowerShell 7。

```powershell
$settings = Get-Content run/compare-route/01-sodium/config/sodium-options.json -Raw | ConvertFrom-Json
$settings.performance.chunk_builder_threads = 8
$settings | ConvertTo-Json -Depth 8 | Set-Content run/workers8.json -Encoding utf8NoBOM
python $run --world $world --sodium $sodiumJar --variant stock=sodium --variant workers8=sodium `
  --variant-config workers8=run/workers8.json --out run/sodium-workers --hidden --allow-unfocused `
  --require-gl46 --no-error-context --repeats 2 --graphics FANCY --distance 16 --width 1280 --height 720 `
  --warmup 30 --warmup-frames 2000 --traverse --travel-steps 24 --travel-legs 2 `
  --travel-step-blocks 16 --travel-interval-ticks 6 --travel-altitude 190 --yaw -90 --no-vram --timeout 280
```

移动路线按去程和回程分开。比较器依据每个端点的到达时间从逐帧数据重新切分，仅统计行进中的 FPS、P50、P95 和 P99。`ready_s` 从该段开始到完整视距开始稳定，含行进耗时。`stream_s` 仅计抵达后仍需等待的时间，可以为零。两者均排除额外的 3 秒稳定性确认。不同渲染器在原地等候的时长会不同，全程平均 FPS 不用于排名。

### 诊断驱动等待

`--terrain-timing` 同时生成 `frame-stages.csv`。固定、转动和单程移动按阶段汇总，多程 `--traverse` 与 `route-segments.csv` 按相同的端点和区间分段。探针核对帧编号，用同一帧的交换间隔减去客户端任务、游戏刻、清屏、渲染事件、上屏拷贝和显示所用的墙钟时间，将剩余量列为 `other`。超过 60 Hz 帧预算时，每帧只给耗时最长的一项计数。交换缓冲 `swap_buffers` 包含在 `display` 内，区块接收及卸载也可能嵌在任务中。详细数据在 `terrain-timing.csv`，空值代表未调用，0 代表已调用但时钟读数未变化。对比移动流畅度时一起查看 `route-legs.csv` 的 `stable_elapsed_ns - arrived_elapsed_ns`，避免把延后补齐区段误判成总耗时减少。

`--terrain-timing` 还会记录天空第一次绑定 VAO、实体、云、着色器 apply、VBO 绑定与上传。配合 `--mixed` 可看粒子绘制（`particles`）、整段 HUD（`hud`）、GameRenderer 直接调用的 GUI 提交（`gui_flush`）以及渲染线程上的 MeshData 透明四边形排序（`quad_sort`）。同帧重复调用按总耗时记录。窗口有嵌套，例如实体绘制中可能发生排序，不能相加。下面的小程序从一轮生产客户端的 classpath 取 LWJGL，单独创建隐藏 4.6 core 窗口。每轮都做真实 swap。比较查询、绑定和相同 600 µs CPU 工作的相对位置，观察等待是否随首个同步调用移动。

```powershell
$cp = (Get-Content "$out/classpath.txt" | Where-Object { $_ -match 'org\\lwjgl\\lwjgl(-glfw|-opengl)?(-natives-windows)?\\' }) -join ';'
java -cp $cp test/live-benchmark/DriverOverlapProbe.java
java -cp $cp test/live-benchmark/UniformTransferProbe.java
```

第二个探针在两个独立 GL 程序之间传递与地形相同类型的 9 个 uniform。逐次检查改变的浮点量，并在每轮检查全部值，比较读写交替和集中读取两种方式。

### 采集原版输入供 HKLBenchmark 回放

采集只用无 Host、无附加模组的独立原版进程。记录过程有额外开销，不能参加帧率排名。以下命令从仓库根目录执行，`$world`、`$run` 沿用上文设置。

```powershell
$capture = @('--world', $world, '--variant', 'vanilla', '--hidden', '--allow-unfocused',
             '--width', '1280', '--height', '720', '--warmup', '10', '--warmup-frames', '650', '--seconds', '6')
python $run @capture --out run/quad-trace --mixed --graphics FABULOUS --distance 8 --capture-quads
python $run @capture --out run/frustum-trace --phase turn --graphics FANCY --distance 16 --capture-frustum
python $run @capture --out run/layer-trace --traverse --travel-legs 2 --travel-steps 24 --yaw -90 `
  --travel-interval-ticks 6 --travel-step-blocks 16 --travel-altitude 190 --graphics FANCY --distance 16 --capture-layers --capture-visibility --compact
python $run @capture --out run/face-trace --traverse --travel-legs 2 --travel-steps 12 --yaw -90 `
  --travel-interval-ticks 6 --travel-step-blocks 16 --travel-altitude 190 --graphics FANCY --distance 16 --capture-faces
.\gradlew.bat benchmark --args="--preset host-face-replay --input run/face-trace/01-vanilla/faces.bin --ab scalar,packed --forks 6 --warmup 5 --iterations 4 --time-ms 250"
.\gradlew.bat benchmark --args="--preset host-layer-replay --input run/layer-trace/01-vanilla/layers.bin --ab strict,recheck --forks 6 --warmup 5 --iterations 4 --time-ms 250"
.\gradlew.bat benchmark --args="--preset host-layer-replay --input run/layer-trace/01-vanilla/layers.bin --ab recheck,masks --forks 6 --warmup 5 --iterations 4 --time-ms 250"
.\gradlew.bat benchmark --args="--preset host-layer-replay --input run/layer-trace/01-vanilla/layers.bin --ab masks,project --forks 6 --warmup 5 --iterations 4 --time-ms 285"
.\gradlew.bat benchmark --args="--preset host-layer-replay --input run/layer-trace/01-vanilla/layers.bin --ab bits-scan,words-scan --forks 6 --warmup 5 --iterations 4 --time-ms 260"
.\gradlew.bat benchmark --args="--preset host-section-visibility --input run/layer-trace/01-vanilla/visibility.bin --ab cells,spans --forks 6 --warmup 5 --iterations 4 --time-ms 260"
.\gradlew.bat benchmark --args="--preset host-quad-replay --input run/quad-trace/01-vanilla/quad-order.bin --ab radix,reuse --forks 6 --warmup 5 --iterations 4 --time-ms 250"
.\gradlew.bat benchmark --args="--preset host-frustum --input run/frustum-trace/01-vanilla/frustum.bin --ab stock,packed --forks 6 --warmup 5 --iterations 4 --time-ms 250"
```

- `layers.bin` 最多保存 512 帧、16 MiB 的可见区段顺序、网格发布变化和五种图层的占用位。按原顺序回放三个不透明层和逆序透明层，用独立的原始占用位检查每帧的绘制顺序摘要和绊线状态。`strict` 遇到任何网格身份变更便重新遍历，`recheck` 允许重新验证原本跳过的空项，`masks` 还缓存绊线占用。`project` 逐层检查同一份可见列表，按变化行更新各层的占用位和版本。回放只计 CPU 选择，不模拟上传、范围退役或 GL。 `bits-scan,words-scan` 单独比较完整四层的有序遍历，排除网格发布、版本重用和构建位图的时间。
- `--capture-visibility` 写入 `visibility.bin`，录制 32 至 2,048 个需要实际扩散的原版区段。每个样本包含不透明位图、空格数、六个面之间的 36 个有向连通结果和求解后 4,096 个访问位。`cells` 与 `spans` 都先对照原版结果，再计时。采集时会在区段工作线程复制数据，请把录制与跑分分开。
- `quad-order.bin` 包含同一 BufferSource 连续匹配的 64 批等长距离键和实际原版索引。采集端检查每个四边形的两个三角形，回放端逐项核对次序。键可能保持不变，另用 `host-quad-order` 的移动与乱序输入覆盖变化情况。将回放参数改成 `--ab shorts,packed` 或 `--ab packed,copy` 可单测 16 位索引逐项写入、成对写入与缓存复制，三种实现都会核对展开后的所有索引。仅供无头实验使用。
- `frustum.bin` 包含 32 个视角的实际相机偏移、矩阵、遍历顺序与每个区段的原版可见性。先用相同版本的 JOML 验证所有录制结果。计时期间在首个图上轮流使用 32 个视角，包含完整顺序验证，比较不同实现返回的每一个区段。这里只测图稳定时的重筛成本。

- `faces.bin` 从原版移动过程截取最多 24 MiB 的顺序索引 BLOCK 网格。回放先独立判定每个四边形方向，再逐项核对八种观察方向下保留的三角形。`reclassify,packed` 还能估算重复读取顶点的成本。

以下分配记录只在单独的 Host 诊断进程启用。它需要包含 Core 的构建产物，不能与纯原版采集参数合用。

```powershell
python $run --world $world --out run/range-trace --variant "ranges=$hostJar" --host-property optimized=true `
  --host-property sectionBudget=12 --host-property terrainFaces=true --traverse --travel-legs 2 --travel-steps 24 `
  --travel-interval-ticks 6 --travel-step-blocks 16 --travel-altitude 190 --yaw -90 --graphics FANCY --distance 16 `
  --hidden --allow-unfocused --no-vram --capture-ranges
.\gradlew.bat benchmark --args="--preset host-range-replay --input run/range-trace/01-ranges/ranges.bin --ab exact,align64 --forks 6 --warmup 3 --iterations 4 --time-ms 275"
```

`ranges.bin` 从首次分配开始记录申请、失败以及实际完成后的物理归还。回放先在原容量核对每次偏移和失败。计时只回放成功的申请和对应归还，两组均给出原容量的 1.5 倍，防止某组靠少做工作获胜。该实验只测分配开销，实际容量、驱逐和帧时要另跑客户端。

### 移动、密集与混合场景

- `--phase motion` 只移动实际相机。X 轴正弦位移幅度 0.375 格，周期 2 秒，覆盖正负极值才通过。与 `--traverse` 的区块流送测试分开。
- `--phase fixed --dense --pitch 58 --distance 8` 在本次客户端的独立存档中放置 80 × 80 × 16 的棋盘格。51,200 个不相邻实心位置覆盖石头、树叶、玻璃和染色玻璃，客户端校验整个区域后预热。输入世界保持原样。
- 各地形模式的成组运行命令及结果见[性能记录](../../docs/performance.md)。诊断运行与正式帧测量分开。

```powershell
$diag = @('--world', $world, '--variant', "ordered=$hostJar", '--host-property', 'terrain=ordered',
          '--host-property', 'linkedSamplers=true', '--host-property', 'sceneColors=true',
          '--host-property', 'itemQuads=true', '--host-property', 'modelParts=true',
          '--host-property', 'particleQuads=true', '--host-property', 'immediateSort=true',
          '--hidden', '--allow-unfocused', '--no-vram', '--jfr')
python $run @diag --out run/check-route --distance 16 --yaw -90 --traverse --travel-steps 24 `
  --travel-legs 2 --travel-step-blocks 16 --travel-interval-ticks 6 --travel-altitude 190 `
  --terrain-timing --host-property terrainStats=true --host-property sectionBudget=12
python $run @diag --out run/check-mixed --graphics FABULOUS --distance 8 --mixed --seconds 18 `
  --host-property postGraph=true --host-property diagnostics=true
java test/live-benchmark/ProfileReport.java run/check-route/01-ordered run/check-mixed/01-ordered
java test/live-benchmark/ProfileReport.java --segments run/check-route/01-ordered
```

- `--traverse` 等客户端渲染上一个位置后再推进，按路线完成而不是 `--seconds` 结束。两腿分别移动 384 格；`route-segments.csv` 分开记录移动、等待区块加载、端点稳定三段，避免用静止高帧率掩盖加载卡顿。`route-legs.csv` 记录就绪检查和实际加载/卸载。存档是否已有相关区域会影响结果。 每个位置首次渲染时的时间、已加载区块、渲染区段及是否就绪写入 `route-steps.csv`。比较时检查每步与两段抵达时间是否一致。不同渲染器定义的“已渲染区段”可能不同，只在同一实现内用它排查通过少画区段获得的帧率。
- `--terrain-timing` 对齐每帧五层的 CPU 墙钟和采样 GPU 跨度，另计 setup、视锥、编译、上传、实体、基础模型、渲染层、物品、粒子、HUD 和即时排序。`terrain-layers.csv` 中的子项有嵌套，不能直接相加。`terrainStats=true` 产生每秒 `terrain-storage.csv`、端点占用和测量窗口内的增量 `terrain-boundaries.csv`。区分选择、录制、设备回放、状态交接及原版回调。`projectionNs` 和 `tripwireNs` 分别统计普通图层的可见顺序更新和空绊线核验，`allocationNs`、`mirrorNs`、`compactNs`、`faceUploadNs` 统计分配、镜像拷贝、背面索引压缩与上传。`mirrorRequests`、`faceRequests` 统计操作数。退出检查最终完成点和限流延期数。
- `--mixed` 放置 64 个带装备的盔甲架，持续产生粒子并绘制 HUD。预热前用独立原版调用路径比较物品、模型、粒子属性和 SHORT/INT 排序索引；另检查访客和自定义 Cube 保存的姿态，以及两轮 12 个 sampler 输入。模型还覆盖镜像、缺面、不同透明度、扩容及下一批普通顶点。开启 `diagnostics=true` 时按照当前开关和 ImmediatelyFast 状态校验模型、物品和粒子快速路径的实际调用。结果在 `result.properties` 的 `mixed.*` 中。独立 Sodium 0.8.15 会在 visitor 返回后复用姿态对象。探针在 `mixed.independent_poses` 记录差异，原版和 Host 仍要求保留独立对象。所有实现均要通过顶点、索引及采样器输入检查。
- `ProfileReport.java` 也接受 HKLBenchmark 生成的 `profile.jfr` 文件，按 `benchmark.Measurement` 事件和真实 workload 栈过滤。传游戏目录时以 `result.properties` 界定预热与测量，按渲染线程 ID 归因，列出最慢 1% 帧中的采样栈、分配、JIT 与 GC 重叠。对超过 50 ms 的帧，最多列出最慢十帧及对应工作线程栈的分类。时间锚点约 1 ms；并发编译的时长之和不是暂停时间，采样权重不是精确分配量，重叠不证明因果。
