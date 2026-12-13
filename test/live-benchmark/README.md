# 生产客户端回归与帧测量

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

- 默认使用 `%APPDATA%\PrismLauncher`。`--prism`、`--java-home`、`--neo-version`、`--compile-mc`、`--hkl-api` 可显式指定。用 21.1.215 编译，在指定的生产运行时启动。`runtime.py` 验证已安装库的 SHA-1 和 fastutil 8.5.12；`--runtime-cache` 仅从本地补充缺失库。
- 每次选**不存在**的输出目录。脚本冻结存档、模组、配置、资源包和探针，`manifest.json` 记录命令、哈希、变体和状态。每个进程使用自己的游戏目录，逐个运行。`--variant vanilla` 完全不安装 Host；`--variant "name=$hostJar"` 可以用不同名字重复安装同一版本到不同目录。`--host-property` 只用于有 Host 的变体，`--variant-property` 覆盖单个变体。
- 命令均从 Host 根目录运行。以下是不同目的的例子，不是每次修改都要跑完的套件。

## 生命周期与像素

```powershell
$scene = @('--world', $world, '--graphics', 'FABULOUS', '--distance', '8',
           '--width', '960', '--height', '540', '--hidden', '--verify-semantics', '--resort',
           '--host-property', 'postGraph=true', '--host-property', 'linkedSamplers=true',
           '--host-property', 'terrainStats=true', '--host-property', 'diagnostics=true')
python $run @scene --out run/check-fabulous --shared-vbo `
  --variant vanilla --variant "ordered=$hostJar" --variant "cull=$hostJar" `
  --variant-property ordered:terrain=ordered --variant-property ordered:sectionBudget=12 `
  --variant-property cull:terrain=solid-cull
python $compare run/check-fabulous/01-vanilla run/check-fabulous/01-ordered `
  --require-reference --exact-all --resort --shared-vbo --terrain-mode mdi --resident --section-budget 12 `
  --terrain-layer solid --terrain-layer cutout_mipped --terrain-layer cutout --terrain-layer translucent `
  --sampler-linked minecraft:rendertype_solid --post-translated transparency --post-translated blit
python $compare run/check-fabulous/01-vanilla run/check-fabulous/01-cull `
  --require-reference --exact-all --resort --shared-vbo --terrain-mode mdi-cull --drained --fewer-solid-vertices `
  --sampler-linked minecraft:rendertype_solid --post-translated transparency --post-translated blit
```

1. 初始、resize、资源重载和第二个世界各检查一次。`--resort` 在第一个检查点后移动相机，双方都要观察到原有可见透明 VBO 的索引更新。`--fewer-solid-vertices` 适用于原版可见集合比实际视锥更宽的存档。
2. 仅在正确性场景固定光照和贴图动画，预填真实网格后恢复原版遮挡剔除。等待图更新成功、视锥更新完成和可见网格稳定后读回。这个场景不测 FPS。`semantics.ok` 只说明**进程内**检查通过，不代表画面一致。
3. `--require-reference` 校验独立、无 Host 的参考进程和匹配的安装内容、环境、存档与探针。检查相机、Solid 区段集合、各区段索引数和可用的 GPU 提交顶点数。报告区段顺序差异。`--exact-all` 对四个层各自的颜色/深度和合成颜色做四轮全图逐字节对照；不会容忍像素差异。输入不一致时先查 `*-solid-inputs.txt` 与 `*-solid-indices.csv`，不能拿候选自己的图当参考。
4. `semantics.csv` 核对事件顺序、尺寸和 FBO。独立探针写入 indirect / SSBO 哨兵并核对恢复，检查 GL 错误，以及 `AFTER_PARTICLES` 写入的共享尾批是否仍在 `AFTER_WEATHER` 后、`AFTER_LEVEL` 前提交到主目标。
5. `--shared-vbo` 要求原版 Solid shader。外部回调先核对最后一个 section 留下的实际 `ChunkOffset`，再绑定同一逻辑 VBO 的原始 VAO、顶点与索引进行两次绘制。每次修改同一对矩阵和颜色，检查链接后的三个 uniform 和实际提交顶点数。`GL_RASTERIZER_DISCARD` 仅用于这两个额外 draw，不改原画面。证据见 `shared-geometry.csv`。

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

复现[最终包与原版对照](../../docs/verification.md#最终包与原版对照)。A 不安装 Host，B 只开 README 中的两个选项；每个 JVM 先静止再转一周。使用同一份已准备的存档；更换存档只能复现实验流程，不能直接比较数值。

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

### 移动与混合场景（诊断，不与无采集结果混算）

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
```

- `--traverse` 等客户端渲染上一个位置后再推进，按路线完成而不是 `--seconds` 结束。两腿分别移动 384 格；`route-segments.csv` 分开记录移动、等待区块加载、端点稳定三段，避免用静止高帧率掩盖加载卡顿。`route-legs.csv` 记录就绪检查和实际加载/卸载。存档是否已有相关区域会影响结果。
- `--terrain-timing` 对齐每帧五层的 CPU 墙钟和采样 GPU 跨度，另计 setup、视锥、编译和上传。`terrain-layers.csv` 中的子项有嵌套，不能直接相加。`terrainStats=true` 产生每秒 `terrain-storage.csv`、端点占用和测量窗口内的增量 `terrain-boundaries.csv`。区分选择、录制、设备回放、状态交接及原版回调；退出检查最终完成点和限流延期数。
- `--mixed` 放置 64 个带装备的盔甲架，持续产生粒子并绘制 HUD。预热前用独立原版调用路径比较物品、模型、粒子属性和 SHORT/INT 排序索引；另检查访客和自定义 Cube 保存的姿态，以及两轮 12 个 sampler 输入。结果在 `result.properties` 的 `mixed.*` 中。
- `ProfileReport.java` 也接受 HKLBenchmark 生成的 `profile.jfr` 文件，按 `benchmark.Measurement` 事件和真实 workload 栈过滤。传游戏目录时以 `result.properties` 界定预热与测量，按渲染线程 ID 归因，列出最慢 1% 帧中的采样栈、分配、JIT 与 GC 重叠。对超过 50 ms 的帧，最多列出最慢十帧及对应工作线程栈的分类。时间锚点约 1 ms；并发编译的时长之和不是暂停时间，采样权重不是精确分配量，重叠不证明因果。
