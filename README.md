# HaikalatHost · reremake

Minecraft 1.21.1 客户端 · Java 21 · NeoForge 21.1.x · OpenGL 4.6 · Haikalat Core 0.29.2

Host 在客户端渲染线程调度清屏、世界、双手、后处理、界面到换帧。独立的 `host-renderer` 定义顺序和绘制策略。`host-neoforge` 分开收集游戏数据、执行外部绘制与派发事件。Core 提供渲染图、命令、分配器与 GPU 同步。

接管后自动使用两页 CPU 帧数据。当帧采集、当帧绘制，模组回调仍同步执行。默认在 GPU 上过滤确定背向的地形面，并合并无需立即对外可见的世界绘制。刚性模型默认启用 GPU 实例化，复用已上传的几何，每帧只提交部件姿态、颜色、光照和绘制参数。无法确定朝向的面保持原样，未知监听器执行前先提交待绘内容。`experimental.doubleBuffer` 单独控制 GPU 上传槽。

## 启动

1. 建议先用独立实例。编译版本为 NeoForge 21.1.215，实机使用 21.1.267。其他版本要通过入口指纹检查才能接管。
2. 从 `build/libs/` 或发行包的 `mods/` 取 `haikalathost-1.0-alpha-mc1.21.1-neoforge.jar`，放到客户端 `mods/`。移除同实例的旧版 Host。主包已含 renderer 和 Core。请勿把 `vendor/`、测试夹具或单独的 renderer JAR 放进游戏。
3. 在启动器的 JVM 参数中加入 `-Dhaikalathost.optimized=true`，重启后进入世界。日志中的 `HaikalatHost owns the client frame` 表示整帧接管，`HaikalatHost owns renderLevel` 表示世界接管。去掉参数并重启即可恢复原版渲染入口。

默认关闭接管。与 Sodium 同装时，Host 让 Sodium 继续绘制。关键入口被改写或缺少所需 GL 能力时也会跳过接管。当前只支持单个活动世界视图，递归视图会被跳过。

GeckoLib 4.9.4 的世界渲染首尾回调已适配。Host 会保留实体计数和世界渲染状态，只有两个回调与其余方法的指纹检查都通过时才接管。已用 Fantasy Armor 1.3.1 的普通与发光盔甲验证。

| 可选 JVM 参数 | 作用 |
| --- | --- |
| `-Dhaikalathost.fullFrame=false` | 保留原版整帧调度，单独使用 Host 世界渲染 |
| `-Dhaikalathost.diagnostics=true` | 在世界释放时输出阶段与区段统计 |
| `-Dhaikalathost.coverage=true` | 分类型统计 Host 与外部对象绘制次数 |
| `-Dhaikalathost.terrainStats=true` | 采集地形存储、提交、交权和围栏计数 |
| `-Dhaikalathost.workers=8` | 设定构建线程数，支持 1 至 32。默认按可用处理器数自动选择 |
| `-Dhaikalathost.traceFrames=5` | 记录少量帧的提交点与动态槽使用，可设 0 到 32 |
| `-Dhaikalathost.gpuCull=true` | GPU 视锥剔除候选区段 |
| `-Dhaikalathost.experimental.deferredWorld=false` | 关闭世界绘制的延迟提交，恢复逐批提交 |
| `-Dhaikalathost.platformStageGuards=false` | 关闭对两个 NeoForge 内建调试监听器的识别，恢复保守的阶段交权 |
| `-Dhaikalathost.nvidiaSyncDebug=false` | 关闭 Windows NVIDIA 的提交适配。默认在接管世界的非调试上下文中启用同步调试消息，保持原有回调和输出开关，退出时恢复 |
| `-Dhaikalathost.experimental.doubleBuffer=true` | 动态几何与实例使用两个独立的映射槽 |
| `-Dhaikalathost.experimental.streamAhead=true` | 双缓冲启用时允许复用未写入的空闲范围，最多有三帧围栏在途 |
| `-Dhaikalathost.experimental.gpuFaces=false` | 关闭默认的背面过滤，减少索引显存占用。过滤仅作用于 Solid、Cutout Mipped 和 Cutout |
| `-Dhaikalathost.experimental.gpuModels=false` | 关闭默认的刚性模型 GPU 实例化，恢复 CPU 顶点变换 |
| `-Dhaikalathost.experimental.terrainStaging=true` | 固定地形层用两块映射区上传，繁忙时从临时缓冲复制。默认跟随双缓冲，可显式设为 `false` 关闭 |
| `-Dhaikalathost.experimental.gpuParticles=true` | 标准粒子逐实例上传，在 GPU 展开四个顶点 |
| `-Dhaikalathost.experimental.gpuWeather=true` | 雨雪按列上传，GPU 生成四边形 |
| `-Dhaikalathost.experimental.compactTerrain=true` | 尝试压缩固定层顶点，保留原始位置精度 |

GPU 视锥剔除、动态上传双缓冲和顶点压缩仍需显式开启。可选 ASM 服务独立放在 `build/optional/`，需要显式安装并指定目标类。只用主包即可运行 Host。

## 构建与开发

```powershell
.\gradlew.bat check
.\gradlew.bat "-PrendererOnly" build
.\gradlew.bat build benchmarkApi portableProject
```

有 OpenGL 4.6 环境时可额外运行 `.\gradlew.bat :host-renderer:verifyGpuRenderer`，在隐藏窗口中核对真实 GPU 输出。

独立构建只解析 `host-renderer` 和通用依赖。常规 `check` 还检查游戏边界、Core 调用、可选服务与主包内容。最后一条命令需要 HKLBenchmark API，生成实机探针依赖及完整项目包。

### 从完整项目包构建

解压整个 ZIP 到较短的路径，进入含 `gradlew.bat` 的目录。设置 `JAVA_HOME` 指向 JDK 21。完整项目包的 `vendor/` 已包含 Core 薄 JAR、对应主源码、API 分类。如果打包时检测到 HKLBenchmark，还会附带客户端回归使用的 API JAR 和对应源码。首次构建仍需联网下载 Gradle、NeoForge 和 Maven 依赖。Windows PowerShell 可运行以下命令，Linux 和 macOS 将 `.\gradlew.bat` 换成 `./gradlew`。

```powershell
.\gradlew.bat build
.\gradlew.bat runClient "-Phaikalathost.optimized=true"
```

第一条命令生成并校验模组 JAR，默认构建不会启动客户端。第二条命令可选，用于启动开发客户端。要重新生成完整 ZIP，运行 `.\gradlew.bat portableProject`，结果保存在 `build/distributions/`。包内 `SHA256SUMS` 记录随附的各 JAR 的摘要，`SOURCE-FILES` 列出源码和构建文件。

Git 仓库只打包已跟踪且符合打包规则的路径，内容取自当前工作区。无 Git 的解压项目沿用包内 `SOURCE-FILES`。请保留这份清单。打包会排除清单外的文档。如果清单漏掉构建脚本、生产源码或资源，打包会列出问题文件并停止。请将需要交付的文件纳入版本管理，把本地临时文件移出生产目录。

如果需要独立重建随包的 Core，可从解压后的项目根目录执行下列命令。构建使用固定源码的修订号，两个构建脚本各自管理 Gradle 版本。重建结果位于 `vendor/Haikalat/build/libs/`，不会覆盖随包的薄 JAR。

```powershell
$oldSha = $env:GITHUB_SHA
try {
  $env:GITHUB_SHA = '13d3d1234723f8fd01d692fdefdd01a07a57e65f'
  .\vendor\Haikalat\gradlew.bat -p vendor\Haikalat jar
  if ($LASTEXITCODE) { throw 'Core build failed' }
} finally {
  $env:GITHUB_SHA = $oldSha
}
```

### 从 Git 源码构建

仅检出 Host 时，默认使用同级 `learnopengl` 目录。请先备好 [Core 锁定修订](gradle/haikalat.gradle) 的源码，或使用随包的 Core。原始 `v0.29.2` 标签缺少 `RenderGraph.withoutGpuTiming`。Host 的世界和合成图使用该入口，把 GPU 计时留给外层整帧查询。HKLBenchmark 用于离线微基准和实机探针，正常构建无需安装。下面的步骤在 Host 根目录执行。

```powershell
$revision = git -C ..\learnopengl rev-parse HEAD
if ($revision -ne '13d3d1234723f8fd01d692fdefdd01a07a57e65f') { throw 'Unexpected Core revision' }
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

ModDev 客户端用 `-Phaikalathost.*` 转交参数，不会写入发布包。可传 `-PhaikalatJar=<file>`、`-PhaikalatSourceDir=<dir>`、`-PhaikalatApiDir=<dir>` 和 `-PhklBenchmarkDir=<dir>` 指定其他路径。构建校验 Core 版本、修订、许可、回放服务、[API 名单](gradle/haikalat-api.allowlist)及产物隔离。游戏提供 fastutil 8.5.12、LWJGL 与 JOML。

## 回归

- [HKLBenchmark 预设](test/hkl-benchmark/java) 覆盖视角旋转、行走、连续区段更新、六面连通、区段构建、补边及模型姿态。
- [客户端测试脚本](test/live-benchmark/run.py) 用独立游戏进程核对事件、颜色、深度、区段就绪和帧时。

实机测试默认将渲染距离和模拟距离都设为 32 区块。复测旧数据时用 `--distance 16` 等参数匹配原始设置，不同视距的结果分开比较。

普通实机跑分默认保留 `manifest.json` 和 `summary.csv`。看到 `SNAPSHOT_READY` 后可继续编辑下一版，结果对应清单中的 JAR 哈希。每个工作区同时只运行一组实机测试。离线比较或导出需要 `--keep-evidence`，画面验收、JFR 和交互窗口自动保留原始记录。仅预生成世界时使用 `--prepare-world`。

一次性实验用 [temporary_work()](test/live-benchmark/workspace.py) 包住运行和比对步骤，结果另存。用 `python -B test/live-benchmark/workspace.py --check` 检查异常退出后的残留。追加 `--match <报告目录> <变体名> <JAR>` 可核对新报告中的成功样本和最终包。HKL 双包对照保留哈希与统计，退出时删除该次运行的两个临时包。
