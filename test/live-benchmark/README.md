# 真实客户端整管线回归

日常构建不会启动游戏。下列命令针对 reremake，旧版参数留给历史基线。离线负载与重放说明见 [HKLBenchmark](../hkl-benchmark/README.md)。

## 准备

Windows x64、Python 3.9+、JDK 21（`JAVA_HOME`）、已能离线运行 Minecraft 1.21.1 / NeoForge 21.1.267 的 Prism 环境。使用关闭游戏后的 Overworld 存档副本。世界应有可见地形、水面和 Cutout 方块，出生点上方留有空间。不要在存档内指定输出目录。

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

每个变体独立启动。原版和 Host 共同经历首次渲染、调整窗口、重载资源、进入第二个世界。`--exact-all` 对照全部阶段的原始颜色和深度数据，`--world-renderer` 检查 10 个内部阶段的所有权、五层地形和外层 `AFTER_LEVEL`。对比时保留两边的 `manifest.json`、探针、日志和读回文件。

```powershell
$common = @('--world',$world,'--compact','--hidden','--no-vram','--distance','8',
  '--width','960','--height','540','--timeout','320','--verify-semantics',
  '--host-property','optimized=true','--host-property','diagnostics=true',
  '--host-property','terrainStats=true')
$exact = @('--require-reference','--world-renderer','--exact-all','--drained')
$gpu = @('--variant',"gpu=$hostJar",
  '--variant-property','gpu:experimental.deferredWorld=true',
  '--variant-property','gpu:experimental.doubleBuffer=true',
  '--variant-property','gpu:experimental.gpuFaces=true',
  '--variant-property','gpu:experimental.gpuModels=true')
$gpuChecks = @('--fewer-solid-vertices','--double-buffer','--gpu-faces')
python -B $run @common --out run/check --variant vanilla --variant "direct=$hostJar" @gpu `
  --graphics FABULOUS --resort --tripwire --camera-step --post-boundary --verify-frame
if ($LASTEXITCODE) { throw 'Client regression failed' }
python -B $compare run/check/01-vanilla run/check/01-direct @exact --resort --tripwire --post-boundary --client-frame host
if ($LASTEXITCODE) { throw 'Direct regression failed' }
python -B $compare run/check/01-vanilla run/check/01-gpu @exact @gpuChecks --resort --tripwire --post-boundary --client-frame host
if ($LASTEXITCODE) { throw 'GPU regression failed' }
```

- `--verify-frame` 在世界检查点后开启整帧探针，核对渲染线程、回调顺序和换帧前的 RGB。使用默认存档场景，固定观察点和非零暗角亮度。测试中的取消、改绑目标、切换界面和后处理只影响私有副本。
- `--client-frame host` 要求加载页和游戏中的调用栈包含 Host 整帧调度，13 组事件与最终画面和独立参考一致。包括在主手事件中更换双手物品、蓄力弩和全景模式。
- 含 `ClientWindow` 的整帧构建通过 Host 换帧点计时。加 `--native-window-probe` 可刻意改写原生入口，验证换帧让权。整帧仍归 Host，继续用 `--client-frame host`。无附加模组时，含 `LightmapSampler` 的整帧构建还必须实际上传过一张 CPU 光照贴图。
- 加 `--variant-property direct:fullFrame=false` 并用 `--client-frame native` 检查单独接管世界。另起一组使用 `--competing-frame` 或 `--wrapped-frame`，分别检查普通注入和晚生效的 MixinExtras 方法包装能否触发让权。探针同时核对外部钩子的执行次数。后者从 NeoForge 构建提取内嵌的 MixinExtras 供编译使用。
- `--drained` 要求换世界和关闭时均有地形围栏完成记录。`--double-buffer` 还检查两个动态槽确实有过写入且围栏全部收回。
- `--fewer-solid-vertices` 要求 Solid 向 GPU 提交的顶点数确实减少。`--gpu-faces` 同时检查过滤与复用计数。带计算节点计数的版本还需满足计算节点数不超过间接绘制节点数，每帧间接地形绘制节点不超过五个。`--gpu-models` 检查有实际模型的场景中几何上传、实例、绘制组和字节数。
- `--resort` 要求移动导致水面索引更新。`--tripwire` 比较空层和非空层。`--post-boundary` 同时核对事件内和事件外的后处理。`--camera-step` 在启动器里驱动视点变化。对比器旧的同名选项只适用于 remake。
- 在 GPU 变体后追加 `--variant-property gpu:experimental.compactTerrain=true`，对比时加 `--packed`，核对压缩面数、尾部字节及上传量。保留相同渲染开关单独测压缩的收益。

### 对象、区段修改和环境

```powershell
python -B $run @common --out run/poses --variant vanilla --variant "direct=$hostJar" @gpu `
  --graphics FANCY --scene poses --host-property coverage=true
if ($LASTEXITCODE) { throw 'Pose scene failed' }
python -B $compare run/poses/01-vanilla run/poses/01-direct @exact --object-rgb 0
if ($LASTEXITCODE) { throw 'Direct pose regression failed' }
python -B $compare run/poses/01-vanilla run/poses/01-gpu @exact @gpuChecks --object-rgb 0 --gpu-models

python -B $run @common --out run/actors --variant vanilla --variant "direct=$hostJar" @gpu `
  --graphics FABULOUS --scene actors --host-property coverage=true --post-boundary
python -B $compare run/actors/01-vanilla run/actors/01-direct @exact --object-rgb 0 --actors --post-boundary
python -B $compare run/actors/01-vanilla run/actors/01-gpu @exact @gpuChecks --object-rgb 0 --gpu-models --actors --post-boundary

python -B $run @common --out run/creatures --variant vanilla --variant "direct=$hostJar" @gpu `
  --graphics FABULOUS --scene creatures --host-property coverage=true --post-boundary
python -B $compare run/creatures/01-vanilla run/creatures/01-direct @exact --object-rgb 0 --creatures --post-boundary
python -B $compare run/creatures/01-vanilla run/creatures/01-gpu @exact @gpuChecks --object-rgb 0 --gpu-models --creatures --post-boundary

python -B $run @common --out run/vehicles --variant vanilla --variant "direct=$hostJar" @gpu `
  --graphics FANCY --scene vehicles --host-property coverage=true
python -B $compare run/vehicles/01-vanilla run/vehicles/01-direct @exact --object-rgb 0 --vehicles
python -B $compare run/vehicles/01-vanilla run/vehicles/01-gpu @exact @gpuChecks --object-rgb 0 --vehicles
if ($LASTEXITCODE) { throw 'GPU pose regression failed' }

python -B $run @common --out run/edits --variant vanilla --variant "direct=$hostJar" `
  --graphics FANCY --scene edits --post-boundary
if ($LASTEXITCODE) { throw 'Edit scene failed' }
python -B $compare run/edits/01-vanilla run/edits/01-direct @exact --post-boundary --edits partial
```

| `--scene` | 额外验证 |
| --- | --- |
| `actors` | `--actors` 比较五个角色在四次 Post 事件中的关节数据，并检查模型接管次数。包含潜行、持弓和幼年姿态，鞘翅角度也进入姿态摘要，最后一帧只有其中一具同皮肤骷髅受伤 |
| `creatures` | `--creatures` 核对苦力怕、蜘蛛、洞穴蜘蛛、村民及流浪商人的骨骼摘要与动画归属。检查膨胀、闪白、受伤、幼年、职业和帽子图层 |
| `figures` | `--gallery figures --object-rgb 0` 核对 11 个实体、8 类骨骼、5 个图层的处理归属和烈焰人 12 根火棒的位置 |
| `displays` | `--gallery displays --object-rgb 0` 检查讲台、附魔台、旗帜、头颅、潮涌核心、营火和饰纹陶罐的归属与可见时机 |
| `vehicles` | `--vehicles` 检查普通船、运输船、竹筏、运输竹筏和矿车。水池上使用固定的粒子输入，逐阶段检查水面深度遮罩和颜色 |
| `objects`、`poses` | 方块实体事件后追加颜色与深度读回。`--object-rgb 0` 要求完全一致。用于定位的 `--object-rgb 1` 允许后段 RGB 差 1 级，不能和 `--exact-all` 共用 |
| `edits` | 每个检查点真实修改可见方块四次。`--edits updates` 要求每次都有更新，`--edits partial` 还禁止重建完整表 |
| `particles` | 固定样本检查特殊粒子动画与深度 |
| `night`、`sunset`、`storm`、`border` | 检查天空、天气、世界边界，单独记录中间附件和最终合成结果 |

### 新增对象与上传路径

使用上面的 `$common`、`$exact`、`$gpu`、`$gpuChecks`。每次只需要重跑受影响的场景。对照进程可以复用，比较器会核对两个目录里的实际探针、世界、游戏设置和附加模组。

```powershell
$streams = $gpu + @(
  '--variant-property','gpu:experimental.terrainStaging=true',
  '--variant-property','gpu:experimental.gpuParticles=true',
  '--variant-property','gpu:experimental.gpuWeather=true')
foreach ($scene in 'figures','displays','particles','storm') {
    $out = "run/check-$scene"
    $sceneArgs = @('--scene',$scene,'--graphics','FANCY')
    $checks = @('--terrain-staging')
    if ($scene -eq 'storm') {
        $sceneArgs += @('--yaw','25','--pitch','8')
        $checks += '--gpu-weather'
    } elseif ($scene -eq 'particles') {
        $sceneArgs += @('--host-property','coverage=true','--post-boundary')
        $checks += @('--gpu-particles','--post-boundary')
    } else {
        $sceneArgs += @('--host-property','coverage=true')
        $checks += @('--gallery',$scene,'--object-rgb','0','--gpu-models')
    }
    python -B $run @common --variant vanilla @streams @sceneArgs --out $out
    if ($LASTEXITCODE) { throw "Client failed in $scene" }
    python -B $compare "$out/01-vanilla" "$out/01-gpu" @exact @gpuChecks @checks
    if ($LASTEXITCODE) { throw "Comparison failed in $scene" }
}
```

`--terrain-staging` 检查非零复制、槽容量和围栏回收。粒子和天气要求实例数、命令数及传输字节相符。截图和事件顺序仍按原标准比较。

### 回调与让权

```powershell
$asm = 'build/optional/haikalathost-asm-1.0-alpha.jar'
$monitors = 'net.neoforged.neoforge.client.BlockEntityRenderBoundsDebugRenderer,net.neoforged.neoforge.client.ParticleBoundsDebugRenderer'
python -B $run @common --out run/quiet --variant vanilla --variant "direct=$hostJar" @gpu `
  --variant-library "gpu=$asm" --variant-property gpu:asm=true --variant-property "gpu:asm.classes=$monitors" `
  --graphics FANCY --switch-graphics --post-boundary --quiet-frame
if ($LASTEXITCODE) { throw 'Graphics switch regression failed' }
python -B $compare run/quiet/01-vanilla run/quiet/01-direct @exact --post-boundary --quiet-frame direct
if ($LASTEXITCODE) { throw 'Direct boundaries changed' }
python -B $compare run/quiet/01-vanilla run/quiet/01-gpu @exact @gpuChecks --post-boundary --quiet-frame merged
```

`--quiet-frame` 在每处检查点临时移除逐阶段读回监听器，单独运行完整的一帧，再恢复监听器检查事件顺序。合并模式仅在上述两个平台监听器通过验证、没有其他未知监听器时预期零交权。对比普通帧要让双方安装相同模组。夹具和转换开关见 [ASM Adapter](../../docs/asm-adapter.md)。

兼容测试使用独立目录和默认世界，可加入 `--competing-hook`，或关闭优化。比较时只传 `--require-reference --exact-all --stock-world`，核对四处均由原版绘制，Host 未分配自己的世界渲染器。

### 和 Sodium 同时安装

基准进程只装 Sodium，第二个进程装同一份 Sodium 和启用接管的 Host。`--renderer-owner sodium` 要求 Host 在入口确认让权，四次检查点都没有 Host 阶段，同一进程内也不能有接管或提交统计。Sodium 有独立的透明层调度，探针对它不读取原版透明层中间目标。下面逐项要求剩余七份附件完全相同，另查完整事件顺序。

```powershell
$sodium = 'build/world/sodium-neoforge-0.8.15.jar'
python -B $run @common --out run/owner --graphics FANCY --sodium $sodium --variant sodium=sodium `
  --variant "host=$hostJar" --variant-addon "host:sodium=$sodium"
if ($LASTEXITCODE) { throw 'Sodium compatibility launch failed' }
python -B $compare run/owner/01-sodium run/owner/01-host --require-reference --renderer-owner sodium `
  --exact solid-color --exact solid-depth --exact cutout-mipped-color --exact cutout-mipped-depth `
  --exact cutout-color --exact cutout-depth --exact composited
```

## 区块加载

下方移动命令加入 `--section-timing` 后，对每个单程独立采样。对照两个 Host 版本时用 `--variant "old=$oldJar" --variant "new=$hostJar"`，同时指定 `--host-property optimized=true --host-property terrainStats=true --host-property diagnostics=true`。

- `section-trace.csv` 在每步到达时记录首帧，此后移动期间至少间隔 10 毫秒，端点至少间隔 4 毫秒，末帧必采。记录可见的非空区段坐标集合变化、同坐标网格替换、未编译和脏区段数、待编译和待上传队列以及可用构建缓冲数。
- `section-timing.csv` 按单程汇总。移动列给出抵达后 0、100、150、200 毫秒各时点第一份可用样本的中位数和有效步数。每段的最后一步单独按端点处理。未到采样时刻就进入下一步时不补值。
- `idle_by_150ms` 和 `idle_by_200ms` 统计各单程中在期限内首次空闲的步数，分母用全部 `moving_steps`。区块数须达到该单程的端点值，可用构建缓冲数须恢复到整次运行观测到的最大值。`moving_idle_p50_ms` 和 `after_load_idle_p50_ms` 只计实际观测到空闲的步数（`observed_idle`），分别从抵达和最后一次区块装卸变化起算。
- `final_set_by_200ms` 还要求在这一步最后一次增减可见网格之后，能在 200 毫秒内再次观测到上述空闲条件。只比较本步的观测窗口，同坐标网格替换不算集合变化。
- 端点的 `last_chunk_ms` 是最后一次观察到区块数或装卸计数变化的时刻。`first_empty_ms` 是此后第一次报告队列为空的时刻。`first_idle_ms` 还要求工作缓冲全数归还、可见区段没有脏标记或未编译项。没有观测到则留空。`last_set_ms` 记录非空区段集合的最后变化，`last_mesh_ms` 还包含同位置网格替换。停下后发生的世界更新也可能改变后两者。

`compare_frames.py` 会根据原始记录重算各单程的分母和达标步数。`ready_pct` 只看每步首帧的队列报告。`idle<=200` 对应首次空闲，`set<=200` 还检查可见集合。各项计数按同一显示条件下的成对运行合计，端点 `last_set_ms` 取中位数。

`--breakdown` 和导出的 `frames.csv` 按单程移动区间计算 `low1_fps`。取耗时最长的 1% 帧，数量向上取整，用 1000 除以这些帧的平均毫秒数。`tail_lvl_ms` 和 `tail_out_ms` 分别是同一批慢帧里 `renderLevel` 和整次游戏渲染之外的平均时间，中间还隔着其他绘制。`worst_lvl_ms` 和 `worst_out_ms` 取最长整帧 `worst_ms` 对应的两段耗时。原始 `summary.csv` 的 `one_percent_low_fps` 包含端点停留。

每个客户端的原始 `frames.csv` 把游戏渲染外的时间分成六段，按纳秒记录。六项加 `render_wall_ns` 必须等于 `interval_ns`。`level_wall_ns` 已包含在游戏渲染里。GPU 时间戳独立计时，可能与 CPU 的交换等待重叠。

整帧探针同时记录 `before_level_ns + level_wall_ns + after_level_ns = render_wall_ns`。世界区间从着色器时间与光照设置开始，包含采集和提交，到 `AFTER_LEVEL` 前结束。新入口计时直接注入 Host，旧入口仍测世界调用的两端。驱动等待可能跨区间移动，比较时同时看整帧分位数。导出表的 `frame_owner` 和 `owner` 分别标识整帧调度和世界绘制。

| 字段 | 计时范围 |
| --- | --- |
| `before_render_ns` | 上次换帧采样到 RenderFrameEvent.Pre，包含探针收尾、任务和 tick |
| `after_render_ns` | RenderFrameEvent.Post 到 flipFrame，包含向窗口复制画面 |
| `first_poll_ns` | flipFrame 入口到 replayQueue 前，包含第一次事件轮询 |
| `replay_ns` | 回放队列、清理绘制状态到交换缓冲前 |
| `swap_ns` | glfwSwapBuffers 调用前到返回后 |
| `after_swap_ns` | 交换返回到本次采样，包含第二次事件轮询 |

`--breakdown` 的 `worst_*_ms` 取同一帧。查渲染外耗时最高的一帧时，按原始记录的 `interval_ns - render_wall_ns` 排序。旧版缺少六段时保留总耗时，分段留空。性能运行的 `pauses.log` 记录 GC 和安全点，按 `result.properties` 的阶段 `start_epoch_ms` 加累计帧时对齐，墙钟只精确到毫秒。加 `--jfr` 可另采 Java 和原生方法栈。

- `section-phases.csv` 仅在新版 Host 提供逐程样本时生成。`queue` 从标脏到实际开工，包含 `admission`、`dependencies`、`capture` 和 `executor`。依赖等待按上次检查的原因分为光照和邻区块。新记录还按时间分为 `blockedThrough`（第一次到最后一次检查失败）和 `retryWindow`（最后一次失败到快照开始）。后者包含数据仍未到达的时间，只是最终就绪后等待重试的上限。两种拆分分别加总到 `dependencies`，不能把四项相加。`build` 是工作线程生成网格，`publishWait` 是完成后等渲染线程接收，`uploadBatch` 按合并批次统计。`firstVisible` 是标脏到首个包含该网格的成功提交帧，`afterCaptureStart` 以快照开始为起点。分位数不能直接相加。`retained` 小于 `count` 时分位数只代表保留的样本。
- `lastNeighborCheck` 只统计最后一次失败由缺列引起的区段，`notificationLag` 进一步要求实际收到所缺各列的通知。从最后一次通知到下次进入 Host 的时间记为 `awaitHostFrame`，进入后到调度器首次运行记为 `beforeScheduler`，从首次可调度到开始快照记为 `schedulerWait`。三项用相同样本，累计时间相加应等于 `notificationLag`。收齐通知后仍要重新检查列和光照，无法据此断言邻列之前都可用。
- 每个性能阶段在计时前后各采集一次 Host 的回调、交权和图提交计数。导出时 `--require-owners` 核对实际接管证据。当前 Host 同时需要启动日志和阶段增量，`work.csv` 中每个测量帧应有十个阶段回调。旧版按世界启动日志识别，Sodium 要有正数可见区段。
- `--section-timing` 还在出发和每程终点读取 JVM 对 `Host-mesh-*` 构建线程的分配与 CPU 计数。`export_results.py` 在 `workers.csv` 输出同一批线程的单程增量，包含终点停稳期间的任务。缺少计数器或线程池改变时留空。这里统计堆分配量，不能推算驻留内存。
- `terrain-storage.csv` 与 `terrain-leg-storage.csv` 按时间和单程记录地形容量、有效字节、上传、提交与交权。`reported_ready` 仅是渲染器的报告值，仍要独立核对可见区段、在途任务和装卸计数。

### 查一次移动中的慢帧

对同一次 `--traverse` 启动的输出使用[离线工具](diagnostics/frame.py)。它不启动游戏。把目录换成包含 `frames.csv`、`result.properties` 和 `route-steps.csv` 的那一组。

```powershell
python -B test/live-benchmark/diagnostics/frame.py run/route/01-host
python -B test/live-benchmark/diagnostics/frame.py run/route/01-host --frame 743
```

默认选最长帧，帧号从 0 开始。单帧要有完整的世界内外和换帧分项。若有 `section-trace.csv`，工具会列出该帧两侧最近的区段快照。

- 有 `profile.jfr` 时用 JDK 21 读取渲染线程的执行样本、原生栈和 GC 暂停。样本数不能直接换算为耗时。
- 有 `gl.sqlite` 或指定 `--sqlite 文件` 时读取 Nsight Systems 的 OpenGL 导出。按同线程换帧序列对齐。若起点与进程时间相差超过 20 毫秒，或换帧偏差的 P99 或所选帧偏差超过 250 微秒，工具会停止归因。分析器开销、GPU 工作和安全点可能互相重叠。
- 只使用同一进程的录制。缺少录制时仅能确认逐帧分项。诊断轮和计分轮分开运行。

### 复现本轮往返

用准备阶段的 `$world`、`$run` 和 `$hostJar`。把 `$oldJar` 指向要对照的前一版。报告中的 `prior` 是 `ca4c31df…`，[指纹见基线](../reference/README.md)。每组统计 23 个中途位置和一个终点，不能把全程 FPS 当作移动时 FPS。

```powershell
$oldJar = 'D:\bench\prior.jar'
python -B $run --world $world --out run/travelPool --compact --hidden --no-vram --allow-unfocused --require-gl46 `
  --variant "prior=$oldJar" --variant "latest=$hostJar" --repeats 2 --matched-orders 1 `
  --host-property optimized=true --host-property diagnostics=true --host-property terrainStats=true --host-property workers=8 `
  --host-property experimental.deferredWorld=true --host-property experimental.doubleBuffer=true `
  --host-property experimental.gpuFaces=true --host-property experimental.gpuModels=true --section-timing `
  --graphics FANCY --width 1280 --height 720 --distance 16 --traverse --travel-steps 24 --travel-legs 2 `
  --travel-interval-ticks 6 --travel-step-blocks 16 --travel-altitude 190 --yaw -90 `
  --warmup 14 --warmup-frames 2000 --seconds 10 --timeout 360
if ($LASTEXITCODE) { throw 'Travel measurement failed' }
python -B test/live-benchmark/export_results.py run/travelPool --out run/travel-report --require-owners
```

## 帧时与堆栈

帧时单独运行，去掉 `--verify-semantics`、`--section-timing` 和 `--jfr`。固定机位和转向使用默认场景，混合场景用 `--mixed`，往返移动用下例。显示状态、路线、输入哈希或探针版本不同的样本分开报告。

```powershell
python -B $run --world $world --out run/travel --compact --hidden --no-vram --allow-unfocused --require-gl46 `
  --variant vanilla --variant "direct=$hostJar" --host-property optimized=true --repeats 6 --matched-orders 1 `
  --graphics FANCY --width 1280 --height 720 --distance 16 --traverse --travel-steps 24 --travel-legs 2 `
  --travel-interval-ticks 6 --travel-step-blocks 16 --travel-altitude 190 --yaw -90 `
  --warmup 14 --warmup-frames 2000 --seconds 10 --timeout 400
if ($LASTEXITCODE) { throw 'Client measurement failed' }
python -B test/live-benchmark/compare_frames.py run/travel vanilla direct
python -B -m unittest discover -s test/live-benchmark -p "test_*.py"
```

`--matched-orders 1` 在相同显示条件下收齐一次正序及一次逆序后提前结束，`--repeats` 是上限。两轮用于发现趋势，正式比较应增加重复次数，检查波动并保留原始数据。隐藏窗口的结果只代表对应的运行条件。其他参数见 `python -B $run --help`。

### 隔离整帧调度的成本

两个进程使用同一主包和同一组世界选项，只切换 `fullFrame`。保留 `frame.owner`、世界阶段计数、区段分段计时和每帧 GPU 时间。查阅正反两轮的原始结果时，先核对两边的图形负载和硬件频率。

```powershell
python -B $run --world $world --out run/client-frame --compact --hidden --no-vram --allow-unfocused --require-gl46 `
  --variant "base=$hostJar" --variant "full=$hostJar" --variant-property base:fullFrame=false `
  --host-property optimized=true --host-property experimental.deferredWorld=true `
  --host-property experimental.doubleBuffer=true --host-property experimental.gpuFaces=true `
  --host-property experimental.gpuModels=true --graphics FANCY --width 1280 --height 720 --distance 16 `
  --traverse --travel-steps 24 --travel-legs 2 --travel-interval-ticks 6 --travel-step-blocks 16 `
  --travel-altitude 190 --yaw -90 --warmup 30 --warmup-frames 2000 --seconds 10 --timeout 360 `
  --section-timing --repeats 2 --matched-orders 1
if ($LASTEXITCODE) { throw 'Frame measurement failed' }
python -B test/live-benchmark/compare_frames.py run/client-frame base full --breakdown
python -B test/live-benchmark/export_results.py run/client-frame --out run/client-frame-report --require-owners
```

### 保存配对证据

开启 `diagnostics` 时，导出器还会写入 `worlds.csv`，每次世界释放对应一行。表中有同帧发布量、光照通知、上传槽回收、间接表变化和粒子实例数。旧版缺失的计数字段留空。该表包含预热和收尾，区间统计请读 `phases.csv` 和 `work.csv`。

```powershell
python -B test/live-benchmark/export_results.py run/travel --out run/paired-report
```

命令接受一个或多个输出目录，只保存同一显示状态下配齐正逆顺序的样本。新目录中的 `inputs.csv` 记录变体、顺序与文件摘要，`frames.csv` 按场景或单程保存 FPS、帧时与就绪计数。有可用数据时，另存 `phases.csv` 和 `terrain.csv`。后者给出单次进程内各字段的采样最大值，累计计数包含预热。原始清单和安装包仍需保留以便重新核对。

### 同包对照与正式比较

同一个 JVM 内的连续帧共享地形、编译缓存和负载，统计时每个客户端进程只贡献一个场景样本。下面用相同二进制和参数启动两份 `host`，其中一份命名为 `twin`。`fast` 只增加四项实验开关。每轮把三者都跑一次，下一轮倒序。

```powershell
python -B $run --world $world --out run/balanced --compact --hidden --no-vram --allow-unfocused --require-gl46 `
  --variant "host=$hostJar" --variant "fast=$hostJar" --variant "twin=$hostJar" --host-property optimized=true `
  --variant-property fast:experimental.deferredWorld=true --variant-property fast:experimental.doubleBuffer=true `
  --variant-property fast:experimental.gpuFaces=true --variant-property fast:experimental.gpuModels=true `
  --graphics FANCY --width 1280 --height 720 --distance 16 --warmup 30 --warmup-frames 2000 --seconds 10 `
  --repeats 8 --matched-orders 3 --timeout 360
if ($LASTEXITCODE) { throw 'Client measurement failed' }
python -B test/live-benchmark/compare_frames.py run/balanced host fast --noise host twin --breakdown
python -B test/live-benchmark/export_results.py run/balanced --out run/balanced-report --require-owners --noise host twin
```

`--require-owners` 会检查实际接管日志和帧内计数。`work.csv` 记录整个计时阶段的帧数、渲染线程 CPU 纳秒和堆分配字节。往返计时包含端点停留，不能用单程移动帧数作分母。新版 Host 还记录事件、交权和提交次数，并要求 Host 计数与逐帧记录一致。`pairs.csv` 保存配对变化、正逆两组的中位数、同包波动和判定。波动取同包配对对数比绝对值的第 75 百分位。只有两种顺序各至少三轮、两组中位变化同向且都超出波动，才给出提升或退步结论。图形状态与预热也必须符合 `compare_frames.py` 的条件。这个判据不提供统计置信区间。
