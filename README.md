# HaikalatHost

Minecraft 1.21.1 · NeoForge 21.1.215 至 21.1.x · Java 21 · OpenGL 4.6 · Haikalat v0.29.2

这是客户端渲染模组。开启优化组合后，Host 接管 `LevelRenderer.renderLevel` 的世界绘制顺序、区段重建调度、烘焙前的方块筛选和地形提交，复用 HaikalatCore 的命令、几何存储和 GPU 同步。Host 会补查游戏遮挡图中新接通的路径，保留游戏的模型烘焙、对象绘制器和 NeoForge 事件。**默认关闭渲染钩子**。

[实现与边界](docs/architecture.md) · [客户端复现](test/live-benchmark/README.md) · [历史工作报告](REPORT.md) · [与旧 Host 的对照](docs/performance.md) · [历史验证](docs/verification.md)

## 安装与启动

1. 准备 Minecraft **1.21.1** 客户端、64 位 Java **21** 和支持 OpenGL **4.6** 的显卡驱动。选择 NeoForge **21.1.215 至 21.1.x**，本次实测版本为 **21.1.267**。
2. 使用独立的游戏实例，移除同一实例中旧版 HaikalatHost。将发行包 `mods/` 下唯一的 `haikalathost-1.0-alpha-mc1.21.1-neoforge.jar` 放进该实例的 `mods` 目录。自己构建时从 `build/libs/` 取同名文件。**只装这一份**，Core 已内嵌。无需安装 HKLBenchmark，别把 `vendor` 里的 JAR 放进 `mods`。
3. 在启动器的 **JVM 参数** 中追加下面一行。更改后重新启动 NeoForge 客户端，进入世界。

首次试用建议只开基础组合。

```text
-Dhaikalathost.optimized=true
```

这个组合开启 `worldRenderer=true`、`terrain=ordered`、`linkedSamplers=true`、`sceneColors=true`、`sectionVisibility=true` 和 `earlyTerrainFlush=true`。单项设置优先。GPU 剔除、区块限流、后处理、共享顶点直传及实体模型优化仍需单独启用。移除所有开关即可恢复默认行为。

世界模式已核对 NeoForge 21.1.215 和 21.1.267 的三个接管入口。发现未知方法体或其他模组注入时，Host 保留游戏的世界绘制流程。需要原来的逐层接管时，在优化组合后添加 `-Dhaikalathost.worldRenderer=false`。

### 确认是否生效

在 `logs/latest.log` 搜索 `Haikalat world renderer active`，这条日志在完成第一次世界绘制后出现。`world=true` 仅表示请求启用，`using compatibility renderer` 表示入口检查未通过。退出世界时查看 `Haikalat terrain totals` 中的 `native_draws`。加 `-Dhaikalathost.diagnostics=true` 可逐层检查 `path=core reason=recordInto` 或回退原因。加 `-Dhaikalathost.terrainStats=true` 可在控制台查看 `TERRAIN_STORAGE`。完成诊断后移除统计选项。

顶点池满时，Host 可以在当前批次中直接读取已验证的独立 VBO，保持绘制顺序。观察统计时，`borrowedDraws` 表示这种借用，`vanillaDraws` 表示交回原版的标准地形绘制。`submissions` 统计 Host 提交次数，实际 GL 绘制次数另看 `native_gl_draw_calls`。区段更新的统计见[架构说明](docs/architecture.md)。

若日志出现 `render hooks idle`，检查 JVM 参数。出现 `render hooks disabled` 时检查渲染器冲突，例如 Sodium、Embeddium 或 Iris。退出游戏并移除所有 `-Dhaikalathost.*` 参数可停用优化，移除模组 JAR 可卸载。

### 复现移动测试的组合

下方参数在本机 NVIDIA 上启用区段限流和背面筛选。同步调试投递会影响驱动行为，限流会改变网格就绪时间。复现[历史报告](REPORT.md)中的层级路径时，还需指定 `-Dhaikalathost.worldRenderer=false` 并核对测量版本。

```text
-Dhaikalathost.optimized=true -Dhaikalathost.terrainFaces=true -Dhaikalathost.sectionBudget=12 -Dhaikalathost.nvidiaSyncDebug=true
```

## 选择路径

`-Dhaikalathost.terrain=` 只选一个值：

| 值 | 执行范围 |
| --- | --- |
| `vanilla`（默认） | 不接管地形；无效值也走原版 |
| `solid-direct` | 原版 Solid 着色器，Host 共享 VAO、索引和有序直接绘制 |
| `solid` | Solid 多重间接绘制（MDI） |
| `solid-cull` | Solid MDI 加 Core GPU 视锥剔除，使用实际网格包围盒 |
| `opaque` | Solid、Cutout Mipped、Cutout 各自有序 MDI |
| `ordered` | 在 `opaque` 上增加反向遍历的 Translucent，保留原版透明排序与独立索引更新 |
| `ordered-cull` | 实验性。对 `ordered` 的三个不透明层分别做 GPU 视锥剔除，透明层保持原顺序 |

下表的选项都以 `-Dhaikalathost.` 开头。未指定启动参数时，所有渲染钩子均关闭。

| 选项 | 用途和限制 |
| --- | --- |
| `worldRenderer=true` | 单独使用时选择 `ordered` 地形并调度完整世界视图。显式指定 `terrain=vanilla` 会关闭世界接管。只设置 `terrain=ordered` 时保留逐层入口。 |
| `terrainFaces=true` | 仅用于 `ordered`。根据原版 BLOCK 顶点位置和当前 GL 状态筛掉可证明不可见的矩形背面，保持剩余索引顺序。 |
| `sectionVisibility=true` | 按连续空气区间计算六面连通性。世界模式下还会在烘焙前跳过原版空气和确定六面封闭的普通方块。设为 `false` 可关闭这两项。 |
| `terrainArenaMiB=256` | 常规配置下单个世界的顶点镜像上限，可选 64–512 的整数。默认单层 96 MiB、多层 160 MiB，非法值恢复对应默认值。索引缓冲另计。仅在有显存余量且 `capacityMisses` 持续增加时试调，并检查移动时的 P99。 |
| `earlyTerrainFlush=true` | 在 Cutout 最后一段提交后调用一次 `glFlush`，让驱动提前处理地形。只对多层路径生效，收益取决于驱动和场景。 |
| `sectionBudget=12` | 实验性。地形模式下每次限制普通异步重建派发，范围 1–128。减少加载尖峰，但新网格可能晚几帧出现。不会拆分已排队的上传。 |
| `nvidiaSyncDebug=true` | 单独选择。在 NVIDIA 的普通 GL 上下文中开启同步调试消息投递，可能改变驱动提交时机。影响当前上下文的调试回调，卸载地形时恢复。不会改驱动设置。 |
| `postGraph=true` | 可单独开启。按 PostPass 实例和附件翻译已知后处理，包括 Fabulous 透明合成。NeoForge 阶段回调内的 Pass 仍由调用方执行。 |
| `sceneColors=true` | 天空和雾颜色的保序立方采样，减少中间向量。 |
| `linkedSamplers=true` | 对原版资源复用 sampler 名称和链接位置。仍按序读取全部 12 个槽，apply 绑定当次纹理。 |
| `itemQuads=true` | 仅对确认的物品网格和消费者复用亮度、光照输入与法线向量。 |
| `itemStream=true` | 需要 `itemQuads=true`。一次准备四份物品顶点视图，保留逐顶点烘焙光照和法线处理。 |
| `modelParts=true` | 原版模型叶子部件复用临时姿态和顶点向量。不复用访客、自定义 Cube、子树或普通 pushPose 的姿态。 |
| `cubeBatch=true` | 需要 `modelParts=true`。在标准 Cube 与 NEW_ENTITY 缓冲区之间复用同一顶点的变换结果，按面保留法线和 UV。 |
| `particleQuads=true` | 仅对原版 Flame、Smoke、EndRod、Dust 粒子复用旋转临时量。 |
| `particleBatch=true` | 需要 `particleQuads=true`。只在四元数完全相同时复用四角旋转，一次申请四个标准粒子顶点。 |
| `immediateSort=true` | 对原版 BufferSource 尾批逐项验证上次的稳定顺序，失效时重新排序。独立于地形重排。检测到 ImmediatelyFast 时停用。 |
| `terrainStats=true` | 每秒输出地形上传、容量、退役、命中、编码、提交和交接数据，关闭世界时汇总。 |
| `diagnostics=true` | 记录后处理、sampler 和即时排序等路径的选择。 |

检测到 ImmediatelyFast 时停用 `itemStream`、`cubeBatch`、`particleBatch` 和 `immediateSort`。这些选项只用于保留原版顶点布局和写入合同的客户端。

常规地形路径保留原有 VBO，**额外**使用 96 MiB（单层）或 160 MiB（多层）顶点镜像，两个 `ordered` 模式另用 16 MiB 动态索引（`terrainFaces` 使用 32 MiB 加 192 KiB 顺序前缀），另有共享索引及小型命令缓冲。检测到 Sodium、Embeddium、Rubidium、Iris、Oculus 或 VulkanMod 时让出全部渲染钩子。未知 shader、附件、网格或没有足够镜像空间时允许原版执行。不会拦截任意第三方 raw GL。

### 可选的地形存储实验

下列选项沿用 `-Dhaikalathost.` 前缀，默认和 `optimized` 都不会启用。需要原始 VBO 名称的模组可能无法识别共享存储，建议只在独立测试实例启用。

- 同时设置 `experimental.virtualBuffers=true` 和 `experimental.directUpload=true` 可让受支持的 Solid 网格直接写入共享顶点池。多层模式再加 `experimental.virtualOpaque=true` 可覆盖两种 Cutout。透明层保留原版排序和私有存储。
- `experimental.unifiedArena=true` 开启按层预算。此时 `terrainArenaMiB` 为初始容量，`experimental.arenaMaxMiB` 默认为初始容量，显式提高后才按需增长。`experimental.arenaBlockMiB` 指定增长块大小，默认 64 MiB。`experimental.arenaAffinity=relocate` 允许为减少跨块绘制而搬迁已有范围。容量只统计顶点池。

## 构建与开发

### 从完整项目包构建

解压整个 ZIP 到较短的路径，进入含 `gradlew.bat` 的目录。设置 `JAVA_HOME` 指向 JDK 21。完整项目包的 `vendor/` 已包含 Core 薄 JAR、对应主源码、API 分类。如果打包时检测到 HKLBenchmark，还会附带客户端回归使用的 API JAR 和对应源码。首次构建仍需联网下载 Gradle、NeoForge 和 Maven 依赖。Windows PowerShell 可运行以下命令，Linux 和 macOS 将 `.\gradlew.bat` 换成 `./gradlew`。

```powershell
.\gradlew.bat build
.\gradlew.bat runClient "-Phaikalathost.optimized=true"
```

第一条命令生成并校验模组 JAR，默认构建不会启动客户端。第二条命令可选，用于启动开发客户端。要重新生成完整 ZIP，运行 `.\gradlew.bat portableProject`，结果保存在 `build/distributions/`。包内 `SHA256SUMS` 记录随附的各 JAR 的摘要。

如果需要独立重建随包的 Core，可从解压后的项目根目录执行下列命令。构建使用固定源码的修订号，两个构建脚本各自管理 Gradle 版本。重建结果位于 `vendor/Haikalat/build/libs/`，不会覆盖随包的薄 JAR。

```powershell
$oldSha = $env:GITHUB_SHA
try {
  $env:GITHUB_SHA = 'a86a5bce524dba2d5c9d5596f0bdacba0bc14933'
  .\vendor\Haikalat\gradlew.bat -p vendor\Haikalat jar
  if ($LASTEXITCODE) { throw 'Core build failed' }
} finally {
  $env:GITHUB_SHA = $oldSha
}
```

### 从 Git 源码构建

仅检出 Host 时，默认使用同级 `learnopengl`（Haikalat v0.29.2）目录。HKLBenchmark 仅用于真实客户端回归。下面的步骤在 Host 根目录执行，已有正确版本的 Core 源码时跳过克隆。

```powershell
git clone --branch v0.29.2 --depth 1 https://github.com/KLjiana/haikalat.git ..\learnopengl
$revision = git -C ..\learnopengl rev-parse HEAD
if ($revision -ne 'a86a5bce524dba2d5c9d5596f0bdacba0bc14933') { throw 'Unexpected Core revision' }
$oldSha = $env:GITHUB_SHA
try {
  $env:GITHUB_SHA = $revision
  ..\learnopengl\gradlew.bat -p ..\learnopengl jar
  if ($LASTEXITCODE) { throw 'Core build failed' }
} finally {
  $env:GITHUB_SHA = $oldSha
}
# Host 会校验 Core JAR 内生成的版本号和修订号。
.\gradlew.bat build
.\gradlew.bat runClient "-Phaikalathost.optimized=true"
```

ModDev 客户端用 `-Phaikalathost.*` 转交参数；不会写入发布包。可传 `-PhaikalatJar=<file>`、`-PhaikalatSourceDir=<dir>`、`-PhaikalatApiDir=<dir>` 和 `-PhklBenchmarkDir=<dir>` 指定其他路径。构建校验 Core 版本、修订、许可、回放服务、[API 名单](gradle/haikalat-api.allowlist)及产物隔离。游戏提供 fastutil 8.5.12、LWJGL 与 JOML。

## 整管线回归

[客户端回归指南](test/live-benchmark/README.md)说明如何在同一份存档上对比原版和 Host 的整帧画面、渲染事件、资源重载、切换世界和移动帧时。客户端回归按需单独运行。使用同级 `../HKLBenchmark` 源码或已附带其 API 的项目包时，运行 `.\gradlew.bat build benchmarkApi` 准备依赖。
