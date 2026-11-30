# Minecraft 1.21.1 渲染基准

在项目根目录执行。当前主机使用 Java 21 和支持 OpenGL 4.6 core 的显卡驱动。

### Create Aeronautics 载具兼容性

测试使用打包后的 Host 和两个独立的正式客户端。对照组只加载测试模组、Create Aeronautics 1.3.3、Create 6.0.10 和 Sable 2.0.6。实验组额外加载 Host。两组使用 Minecraft 1.21.1 和 NeoForge 21.1.267。Aeronautics 1.3.3 的模组元数据要求 NeoForge 至少为 21.1.247。

在 Windows 上，先用 Prism 准备好这个游戏版本、加载器和游戏资源，再从项目根目录运行。将 `$mods` 指向存有上述三个正式版 JAR 的目录。

```powershell
.\gradlew.bat build
$mods = 'C:\path\to\instance\.minecraft\mods'
$setup = @('--prism', "$env:APPDATA\PrismLauncher", '--mods', $mods, '--java-home', $env:JAVA_HOME,
           '--host-jar', 'build/libs/haikalathost-1.0-alpha-mc1.21.1-neoforge.jar')
python test/aeronautics/prepare.py @setup
.\test\aeronautics\run-clients.ps1 -JavaHome $env:JAVA_HOME
```

`prepare.py` 默认准备精美画质的对照组和 Host 组。运行 `python test/aeronautics/prepare.py @setup --graphics FABULOUS` 可准备极佳画质，再用 `.\test\aeronautics\run-clients.ps1 -JavaHome $env:JAVA_HOME -Cases 'control-fabulous','host-fabulous'` 执行。

每次启动会新建一个相同种子的创造世界。测试组装一架带安山螺旋桨、创造马达、浮空水晶和淡蓝色染色玻璃的 11 方块载具，固定相机，用 Sable 物理速度驱动横移。客户端检查载具的插值位置、两侧船翼像素的横移和两端的螺旋桨转速。每侧船翼都有同色的裸露方块和玻璃覆盖方块，按载具姿态投影取样，验证玻璃透出底色并产生染色。Host 组还检查世界投影和深度附件、HUD 正交投影，以及最终画面中两个独立的青色标记。`build/reports/aeronautics-compat` 的各组目录保存装配与移动截图、`result.json` 和游戏日志。

### 阶段交接回归

```powershell
$env:JAVA_HOME = 'C:\path\to\jdk-21'
.\gradlew.bat runStageCheck --offline
```

测试先用真实 OpenGL 程序模拟地形着色器替换、原地重新链接和合批输入缺失，确认 Host 刷新绑定并能回退及恢复合批。测试客户端在 `build/stage-check` 下创建并复用专用存档，依次运行精美和极佳画质，完成后自动退出。在真实的 `AFTER_PARTICLES` 事件中，测试模组将经 `PoseStack` 变换的红色半透明四边形写入共享缓冲，再切换消费批次的矩阵。Host 在该物体前后绘制蓝色特效，回读颜色和深度以检查混合顺序和遮挡。

区块上传检查执行真实上传任务，逐字节回读顶点和排序索引，覆盖初次配置、原地更新、仅重排索引、切回共享索引，以及其它 VAO 的 EBO 不受影响。离屏 `terrain-face-ranges` 另验证分配尚未确认、逻辑长度不同于 GL 容量、切片失效及未分配存储的回退。

同一份模型快照用于嵌套阴影 Pass 和主 FBO 上的正交 HUD，下一帧会检查旧句柄已失效。测试也会让原生 GL 回调和批次提交分别抛错，核对恢复后的视口、深度状态、矩阵栈顶和已应用的矩阵。`build/stage-check/logs/latest.log` 分别记录两种画质的 `Stage check passed`。

### 离屏地形基准

```powershell
$env:JAVA_HOME = 'C:\path\to\jdk-21'
.\gradlew.bat renderBenchmark --offline
```

仅跑地形场景，比较 512 个已烘焙区段的提交开销。

```powershell
.\gradlew.bat renderBenchmark --offline '--args=--scene=terrain --sections=512 --quads-per-side=4 --warmup=120 --frames=200 --rounds=4'
```

`--scene` 可选 `all`、`terrain`、`terrain-cutout`、`terrain-cutout-mipped`、`terrain-translucent`、`terrain-instances`、`terrain-face-ranges`、`clouds-visible`、`clouds-offscreen`、`instanced-batch`。默认跑全部场景。每个场景中，每条路径预热 120 帧，每轮采样 200 帧，共 4 轮，每轮轮换测试顺序。`--sections` 和 `--quads-per-side` 调整地形区段数和每区段单边的四边形数。`--animate-offsets=true` 每帧改变地形偏移，用于测量命令缓存持续失效时的开销。

基准通过 Minecraft 的 `BufferBuilder` 和 `VertexBuffer.upload` 在计时前烘焙并上传确定性网格。各条路径共享网格、棋盘格测试纹理和 640×360 离屏 framebuffer。原版直接执行 `Uniform.upload` 与 `VertexBuffer.bind/draw`，`host` 使用逐区段的共享 VAO 提交，`multi-draw` 使用生产代码的共享地形缓冲和间接绘制。云层场景比较原版与 Host 视锥剔除。单个独立 JVM 和隐藏的 OpenGL 上下文完成所有场景。

正式计时前，测试会逐像素比较 RGBA 与深度，并通过 OpenGL 统计已提交的三角形数量。地形测试还覆盖网格重建、偏移变化、自定义着色器与索引回退，以及间接缓冲绑定的恢复。半透明场景使用原版四边形排序，在同一个索引缓冲上重排并验证像素变化。它还覆盖 16 位和 32 位排序索引与共享顺序索引混用时的绘制顺序，以及单个区段回退时前后间接绘制的顺序。`clouds-offscreen` 要求原版提交网格且输出保持清屏状态，Host 提交零个三角形。

`build/reports/render-benchmark/rounds.csv` 记录最近一次运行的逐轮数据。

- `submit_ms_per_frame` 是烘焙网格绘制循环的墙钟时间，包含驱动排队或等待。
- `completed_ms_per_frame` 是计时批次经 `glFinish` 等待完成后的总时间除以帧数。

计时范围为固定网格的离屏绘制和共享清屏。着色器加载、网格生成、静态几何上传和像素回读均在采样前完成。

`instanced-batch` 使用相同的四边形、着色器和变换，对比逐次绑定并绘制、共用 VAO 逐条绘制、通过一个 Haikalat `CommandBuffer` 执行全部绘制，以及 `InstancedMeshBatch` 合并绘制。`--sections` 控制实例数。实例数据上传计入每轮采样，验证阶段检查 RGBA、深度、三角形数和实例批次的绘制次数。

`terrain-instances` 验证 32 个烘焙网格完全相同的区段通过 `InstancedMeshBatch` 一次绘制，并核对光照、RGBA、深度、三角形数和网格重建后的回退。

实机默认在 Minecraft 1.21.1 的原版 `solid`、`cutout_mipped`、`cutout` 和 `translucent` 图层使用批量绘制。同一不透明批次中的网格数据逐字节相同，且单个网格不超过 32 KiB 时，可合成一次实例绘制。用于比较网格的快照缓存上限为 8 MiB。`-Dhaikalathost.terrainInstances=false` 可停用实例分支。

混合网格使用间接多重绘制。半透明提交按原版区段顺序绘制，并沿用区段内已排序的索引。共享顶点缓存按需增长，默认上限为 256 MiB。可用 JVM 参数 `-Dhaikalathost.terrainVertexBudgetMiB=96` 恢复原上限，支持范围为 16–512 MiB。排序索引缓存上限为 24 MiB。单个区段无法驻留时，按原顺序提交前一段间接批次，用共享 VAO 绘制该区段，再提交后续批次。网格重建、区段重用和卸载会使旧副本失效，超出约两秒未参与批量提交的副本会释放其缓存空间。资源包覆盖地形着色器时，该图层默认走原版提交。`-Dhaikalathost.terrainMultiDraw=false` 可切回共享 VAO 路径。

`-Dhaikalathost.terrainFaceCulling=true` 开启可选的背面索引范围剔除。编译时记录不透明层中轴对齐、绕序一致的四边形范围，绘制时根据实际着色器矩阵确定相机位置。每个区段最多保留四段索引范围，按原索引顺序提交。`terrain-face-ranges` 验证原版和剔除后的三角形数、RGBA、深度、双面绘制，以及缓存分配、碎片和可见性回收。

区段编译完成后缓存非空图层位掩码。每帧从原版可见区段生成同序的图层列表，半透明层从列表末端遍历。`-Dhaikalathost.terrainLayerLists=false` 可切回原版可见列表。

`-Dhaikalathost.terrainStats=true` 在客户端日志中每秒输出 `TERRAIN_STATS`。依次记录提交批次、区段总数、回退区段、含回退的批次、全回退的批次、间接多重绘制调用次数、顶点容量回退、顶点碎片回退、索引容量回退、索引碎片回退、小批次回退区段、数据不匹配的回退区段、回收顶点副本、回收索引副本、实例化区段和跳过的四边形。回退原因按实际绘制区段计数，包含复用缓存提交计划的帧。

`TERRAIN_STORAGE` 记录顶点与索引的 `SizeQueries` / `KnownSizes`，以及跳过预绑定的 `directSectionUploads` 和保留的额外源缓冲字节数 `sourceRetainedSlack`。对同一个 JAR，可分别加 `-Dhaikalathost.terrainDirectUpload=false` 和 `-Dhaikalathost.terrainSourceReuse=false` 做消融；不把启用统计或额外计时探针的数据当作未插桩的 FPS 验收。


### 独立客户端帧时间与生命周期

`live-performance/` 用固定存档和窗口设置比较独立的原版渲染、多个 Host JAR 及可选的独立 Sodium，并采集逐帧、GPU 时间戳及系统显存样本。入口见 `live-performance/README.md`。

`runStageCheck` 默认执行精美/极佳的画面与承接断言；用 `JAVA_TOOL_OPTIONS` 给测试客户端加 `-Dhaikalathost.stageLifecycleCheck=true`，可继续验证窗口缩放、资源重载、双向维度切换、切换存档和正常退出。可另外加 `-Dhaikalathost.checkTerrainLayerLists=true`，检查过滤后的列表和原版顺序逐项一致（不要用于性能对比）。

在生命周期测试中也可加 `-Dhaikalathost.stageGeometryCheck=true` 检查真实存档承接：等待旧世界确实分配地形存储，在主菜单中检查旧 VAO、GPU 缓冲和 Native scratch 的释放，再确认新存档会重建所需存储。该选项需要启用默认地形合批，不参加性能计时。
