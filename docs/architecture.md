# Minecraft 渲染边界

常规地形配置保留镜像。可选的直传路径让 Solid 和两种 Cutout 的原版 VAO 引用共享顶点池。逻辑网格修订和物理位置分别失效，区段重置只撤销绘制资格。旧 VAO 完成换绑、恢复私有存储或关闭后，原范围还须通过 GPU 完成点才能复用。跨块批次保持原始绘制顺序。

这里描述本仓库实际执行的路径。启动参数见 [README](../README.md)，独立世界视图验证见[客户端回归](../test/live-benchmark/README.md)。[历史报告](../REPORT.md)和[性能记录](performance.md)使用各自注明的版本。

## 范围

| 阶段 | 已落地 | 保留给游戏或外部 |
| --- | --- | --- |
| M0 | 固定 Core 版本、审计 API、HKLBenchmark composite build、独立游戏探针和旧 Host 对照 | 不将 CPU 微基准视作整帧收益 |
| M1 | 世界视图的阶段顺序、帧代次、目标借用和事件交接 | GameRenderer、世界管理、各类对象的具体绘制器和未知 GL |
| M2 | 区段重建调度、Solid VBO 生命周期、镜像、共享索引、直接绘制和区段六面连通性 | 烘焙任务执行、遮挡图遍历和不兼容 section |
| M3 | 直接绘制、MDI、可选 Core 视锥剔除、完整层复用和冷槽位回收 | 非标准布局和不能证明安全的绘制 |
| M4 | 三个不透明层、反向透明层、透明重排请求、Tripwire 调度、独立索引修订和局部后处理图 | 排序任务、非空 Tripwire 的 VBO、未知材质和未知 PostPass |
| M5 | 经采样后优化的模型叶子与共享角点、物品顶点视图、四种粒子批量写入、即时尾批排序、环境颜色和 sampler 查找，另有区块派发限流实验 | 通用实体动画、第三方 VFX、整套 GUI 和任意光影包未被接管 |

## 调度与失败边界

[HostMixinPlugin](../src/main/java/com/haikalat/host/integration/HostMixinPlugin.java) 在类转换前按启动选项分配所有权。没有 opt-in 时不应用渲染 Mixin。检测到替换 renderer 或无法确认加载列表时不安装这些钩子。检测到 ImmediatelyFast 时，停用 Host 的即时排序、整块物品输入和两种批量写入路径。

[WorldRendererGuard](../src/main/java/com/haikalat/host/integration/WorldRendererGuard.java) 在 Mixin 标准注入前后核对 `renderLevel`、`compileSections` 和 `renderSectionLayer` 的指令与异常处理表。重新生成常量池，忽略行号与栈帧。已核对的 21.1.215 和 21.1.267 指纹相同。世界模式不安装旧的 [LayerIteratorMixin](../src/main/java/com/haikalat/host/mixin/LayerIteratorMixin.java)，因此检查不通过时三个原方法都能保留。该检查覆盖当时可见的改写，不保证发现更晚的字节码变换。

[ClientRenderRuntime](../src/main/java/com/haikalat/host/integration/ClientRenderRuntime.java) 在 `renderLevel` 入口核对当前世界、渲染器、主目标租约和窗口尺寸。只有外层有效视图进入 [WorldRenderer](../src/main/java/com/haikalat/host/renderer/world/WorldRenderer.java)。重入视图走游戏入口，资源重载和目标换代使旧命令失效。已执行的世界前缀绝不重播。独立 PostPass 在世界视图之外仍可使用自己的局部图。

[WorldPass](../src/main/java/com/haikalat/host/renderer/world/WorldPass.java) 先调度光照、天空、可见性、区段重建、三个不透明层、实体、方块实体、破坏进度和覆盖物。前半段回调结束后读取实际透明合成链。普通目标先画不透明粒子，再画透明地形。独立目标先结束共享批次，再复制深度、绘制透明地形和绊线。两条路径都在各自的目标上完成粒子、云、天气、世界边界和调试绘制。`GameRenderer` 在视图返回后派发 `AFTER_LEVEL`。

### Core 调用与代价

| 接口 | 使用时机与成本 |
| --- | --- |
| `PassDependencyCompiler.compile` | 初始化时验证依赖并生成阶段顺序。图遍历、映射和排序只在初始化发生，每帧遍历已编译的数组。 |
| `HostPassPipeline.stage/publish` | 每个启用的间接绘制层发布一次绘制或剔除加绘制计划。复制、重名检查和回调创建移出热路径。 |
| `PresentationTarget.borrowed`、`HostPassPipeline.recordInto` | 随目标租约缓存 FBO 描述。每次向当前设备的同一 `CommandBuffer` 追加指令，不重新绑定目标或自行提交。空目标不录制，失败时协调器丢弃整个未提交区间。 |
| `CommandBuffer.multiDrawIndexedIndirect`、`GpuIndexedDrawCuller` | 同一物理块的连续段共享绘制调用。可选剔除需要计算派发、屏障和绑定恢复，默认关闭。直接绘制对照保留原版 uniform 路径。 |
| `HostGlState.captureIndirectDrawBindings` | 计算剔除时只保存受影响的绑定。普通 MDI 恢复 indirect、program 和原版末尾 VBO。完整 `capture()` 会查询多个纹理与缓冲槽位，逐层使用会重复这些查询。 |
| `BufferArena`、`ResourceRetirementQueue`、`GpuFence` | Core 分配合并物理范围并跟踪 GPU 完成。Host 决定区段引用、可驱逐性和旧 VAO 的寿命。 |
| `RenderGraph` | 已知后处理导入附件并在换代后重建依赖。需要即时观察 GL 的模组回调保持同步，避免逐个包装为 `custom()` 导致状态缓存失效。 |

[FrameCoordinator](../src/main/java/com/haikalat/host/runtime/FrameCoordinator.java) 的状态转换：

```text
INACTIVE → READY → RECORDING → RECORDED → SUBMITTING → READY
                    │                         │
                    └─ 放弃未提交录制 → READY   └─ 已可能产生副作用 → FAILED
READY 或 INACTIVE → GRAPH → 返回原状态
视图内图执行异常 → FAILED
视图结束 → INACTIVE
容器销毁 → CLOSED
```

- [RenderStageMixin](../src/main/java/com/haikalat/host/mixin/RenderStageMixin.java) 包装 NeoForge 实际派发 Stage 的入口。地形的 RenderType 重载会转到这里，`GameRenderer` 在视图外触发的 `AFTER_LEVEL` 也会经过这里。回调深度大于零时，嵌套视图和已知 PostPass 都走原路径。正常退出视图前提交最后一个有效区间，异常退出只丢弃未提交内容。
- 世界对象、资源重载、画质模式和目标存储分别失效。主目标的对象、存储代次、FBO、附件名称和有效尺寸须在录制与提交时仍然匹配。画质变更会阻断旧视图并重新评估下一视图的着色器，仍有效的世界网格可以继续驻留。
- Native 批次按层录制，Translated 批次保留原始顺序。录制失败且输入仍在时才能回拨当前迭代器。提交开始后不得从头重画；设备执行和恢复都失败时保留第一个异常。
- 在实际 NeoForge 阶段回调前提交必要前缀。每个区间只恢复自己触碰的绑定：包括 indirect、通用/索引 SSBO 及区间、当前 program、原版 ChunkOffset 和最后一个 VBO。设备缓存对外部前后失效；下一段重新验证目标和程序。不会强制清空共享 BufferSource，也不在交接处等待 GPU。
- 原版 `AFTER_PARTICLES` 事件和尾批仍可能在不同阶段、不同目标执行。探针从第三方事件向共享缓冲写入标记，并在实际消费点验证目标和次序。它也能在 Solid 阶段交权后用原版 VBO 连续提交两次不同变换和颜色的绘制。无法观察的原生代码直接修改 VBO、重复链接或切换上下文不在自动兼容承诺里。
- Game/render 线程完成上传、录制、GL 和事件。区块仍由原版 worker 基于原版发布的区域快照生成；不从新线程读取活跃世界，不新建 GL context。

## 从区段到一次提交

开启 `sectionVisibility` 时，[VisGraphMixin](../src/main/java/com/haikalat/host/mixin/VisGraphMixin.java) 仅接收原版 VisGraph 和标准 BitSet。空腔计算保留原版的 `empty` 计数阈值，在原任务线程内用 [SectionFlood](../src/main/java/com/haikalat/host/frontend/scene/SectionFlood.java) 按 X 轴连续空气段扩散。每行至多 8 段，线程各有 2,048 个整数的队列。只从边界进入，封闭空腔的访问位保持不变。每次返回新的 VisibilitySet。

原版的着色器实例和数字 GL 名称都可能在重新链接时保持不变。[ProgramGeneration](../src/main/java/com/haikalat/host/resource/ProgramGeneration.java) 由 Blaze3D 的 `ProgramManager` 在链接或释放前推进。首次链接后才接受构造时建立的位置映射。同一实例再链接时，地形、sampler 和后处理都停止沿用旧表，待新实例完成验证再接管。直接绕过 Blaze3D 的原生 GL 变更需要明确的适配边界。

1. `RenderSection` 只标记启用层的原版 VBO。`setOrigin → reset` 使缓存坐标、已发布网格关联和旧镜像失效。`VertexBuffer.upload` 入口先撤销旧修订，成功返回后才发布物理来源。`uploadIndexBuffer` 仅推进透明索引修订。`close` 撤销关联，Host 从不删除原版对象。
2. 仅接受原版 BLOCK 32 字节四边形、可证明的索引和范围。透明层验证每个无符号短索引，超范围、异常大或非标准输入回到原版。镜像采用一次 GPU 到 GPU 拷贝，仍保留原版 VBO 供外部使用。`TerrainArena` 合计每视图至多 128 个拷贝、8 MiB；超过预算的原版绘制留在原位置。
3. 原始 shader 的定义、源码、include、实际链接的阶段与布局都须匹配。MDI 使用独立程序，按当前已应用程序的 ModelView、Projection、雾、颜色和采样器值绑定。每层私有 VAO 在属性 4 读取 `vec3` 偏移，步长 12 字节，divisor 为 1。每条间接命令的 baseInstance 是其批内序号。普通 MDI 不再接触 SSBO，计算剔除仍按 Core 合同保存并恢复用到的槽位。原版 VAO 和 shader 不被改写。
4. 世界模式直接准备 RenderType、应用 shader、按索引读取可见列表，清理后派发对应事件。透明层正向安排最多 15 个重排请求，反向读取区段并保持区段内原始索引顺序。每批最多 4,096 个 draw，遇到不兼容项先提交前缀，再在原位执行它的 VBO。逐层模式只包装绘制用的 `listIterator(int)`，两种入口共享同一套批次编码和提交。
5. [VisibleLayers](../src/main/java/com/haikalat/host/renderer/terrain/VisibleLayers.java) 为有序多层共享最多 16,384 个原版可见项。每层开始时按真实方向重新读取区段身份和已发布网格。只有发生替换的项才重算图层占用，区段移动、顺序变化和相同占用的新网格也会更新受影响图层的版本。空项可以变成非空。异类输入、超限或从中间开始的迭代回到原顺序，批次填满或遇到外部绘制时只交还剩余部分。
   [ResidentRun](../src/main/java/com/haikalat/host/renderer/terrain/ResidentRun.java) 仅在完整层成功提交后发布。重放要同时匹配可见版本和该层的驻留代次，撤销范围或跨层复用会改变代次。普通 MDI 在相机位置未变时复用两个缓冲，仅位置变化时从区段整数原点减去双精度相机坐标再转 float，重写每项 12 字节的偏移。间接命令每项 20 字节。两条路径都同步当前 uniform。独立 Solid 模式使用自己的顺序和网格身份记录。
6. `solid-cull` 只处理 Solid。`ordered-cull` 对三个不透明层分别保存包围盒、间接缓冲和上一次成功提交的投影视图矩阵。透明层保持原排序。AABB 来自真实顶点，能容纳伸出区段的模型。位置改变时重新生成相机相对包围盒。仅投影视图变化时，用 Core `GpuIndexedDrawCuller` 重新计算每个槽位的 instanceCount，沿用原有布局和 Core 屏障。矩阵和完整输入都相同时直接绘制。深度语义不再适用时，对已剔除过的命令先执行 `recordShowAll`，避免沿用上一视角的零实例数。新命令的初值始终为 1。
7. `TerrainRanges` 仅管理 Minecraft 镜像的优先级和引用。Core `BufferArena` 分配、合并；分配失败后，直到确认归还才重试同等或更大的不可能请求。压力下每次最多检查 8,192 个槽位、撤销 512 个，不驱逐上次可见的完整重放。撤销逻辑引用不等于物理可复用。`ResourceRetirementQueue` 与 `GpuFence` 覆盖同一上下文的前序使用；平时非阻塞收集，世界退出时补最后一个完成点并等待。绝不凭帧号猜测 GPU 已完成。

Tripwire 应用 shader 后再次核对区段顺序和已发布网格。只有确定为空才跳过绘制。世界模式直接按正序绘制非空 VBO，逐层模式交还原版迭代器。两种模式都保留原来的目标和 NeoForge 事件。

可见集合每层使用一组 64 位字。单个扫描器只服务当前连续区间，正向按位序展开，透明层反向展开，既不缓存跨回调迭代器也不重排。若中途交还原版 VBO，下一段先核对上下文、程序、目标和变换反馈状态，再操作镜像。自定义迭代器直接留在原版。顶点池按世界固定，默认 96 或 160 MiB，可用 `terrainArenaMiB` 指定 64–512 MiB。申请失败时受影响的绘制按原顺序回退。

### 保序的背面筛选

`terrainFaces` 仅适用于 `ordered`。它在上传时读取 BLOCK 顶点的实际位置，只标记区段范围内、两三角形同向、边长不小于半格的轴对齐矩形。有效方向取决于当前相机所在区段。中间至少隔一个完整区段、裁剪变换和 GL 正反面状态都满足约束时，才能省略背面。相机跨区段或筛选条件改变会使旧命令失效。

保留的四边形沿用原始索引顺序。省略整段时仍保留对应的零计数命令和最终 VBO 绑定。顺序索引前缀与筛选索引使用 16 位元素，最多 65,536 个顶点。指标不满足、可省略的面过少或拷贝预算不足时保留顺序索引。透明层使用原版排序后的索引。索引缓冲从 16 MiB 增至 32 MiB 加 192 KiB 顺序前缀，所有动态范围沿用相同的完成证明。

### 提前启动不透明绘制

`earlyTerrainFlush` 在 Cutout 最后一段成功提交、没有待交还给原版的尾项时调用 `glFlush()`，每个视图最多一次。这样驱动可以在 CPU 准备实体时处理已经发出的命令。该调用不等待 GPU 完成，不充当回收证明，也不会结束共享 BufferSource 的延迟批次。只接管 Solid、Cutout 回退或整层为空时没有这个提示。具体驱动表现见[性能记录](performance.md)。

启用 `nvidiaSyncDebug` 后，地形设备初始化时仅在 NVIDIA 的非调试上下文中尝试开启 `GL_DEBUG_OUTPUT_SYNCHRONOUS`。该选项会影响这个上下文的调试消息投递时机，不替换回调，也不改变 `GL_DEBUG_OUTPUT`。原本已经开启的标志不归 Host 管理。若由 Host 开启，设备关闭或路径失败时只在原上下文清除该标志。

### 可选的异步派发策略

世界模式下，[WorldSectionUpdater](../src/main/java/com/haikalat/host/renderer/world/WorldSectionUpdater.java) 使用游戏 `setupRender` 刷新的有序可见列表。原版干净区段跳过坐标读取，有变化时才检查光照和同步优先级。`RenderRegionCache` 按需创建，生命周期限于当次更新。即使没有脏区段也执行已完成上传，然后按原序派发异步任务。列表容量可复用，退出更新时释放所有区段引用。

[SectionAdmission](../src/main/java/com/haikalat/host/frontend/scene/SectionAdmission.java) 不接触已排队的工作和上传。只在 `compileSections` 的同步更新和完整上传之后、原版遍历局部异步列表之前执行。根据队列压力缩减配额，至少推进一个锚点；热点持续出现时轮换锚点。原版每个 `RenderRegionCache` 会为一个非空区段准备 3×3 整列快照，因此在有限窗口内优先同列和相邻列，再按原列表相对顺序派发。玩家更改和未知 section 不受限；未选中项不调用 `setNotDirty`，也不持有跨帧 section 引用。`hasRenderedAllSections` 还要求没有被推迟的可见项。该选项改变新网格就绪时间，不作为默认优化。

## 局部图与借用

[PostPassRuntime](../src/main/java/com/haikalat/host/pipeline/post/PostPassRuntime.java) 按实际 PostPass 持有图。白名单包括 `blit`、`box_blur`、`entity_outline`、`entity_outline_box_blur` 和 `transparency`。只接纳匹配的资源、链接阶段、输入输出目标、aux 名称、供应者身份及链接程序。初次建立或附件换代时，还要校验真正使用的纹理单元、目标附件、尺寸和内部格式；防止读写同一纹理。

- `PostPass.process` 开始时先处理前序命令。原版负责清除、FBO、动态 uniform、采样器和全屏网格上传。图只在原版 `BufferUploader.draw` 的位置提交这一实例的已知绘制。
- 输出、所有输入的借用信息、编译封存后的图及呈现目标作为一个候选发布。失败时关闭未发布图，仅对本次失效的附件组合缓存拒绝。上传之前可以保留原调用，上传之后出错则终止这次提交，不能再次消费网格。
- 导入借用的 `PresentationTarget`，使用 `writeToExternalTarget().noClear().borrowsExternalStorage(...)`，避免另一种呈现路径改写原版已设置的混合、深度掩码、sRGB 或视口。外部颜色用 `readsColorAttachment`，已有深度通过 `importExternalDepth` 和 `samplesStorageImage` 声明采样，不捏造 Core 内部的深度生产者。
- 目标租约在调用纹理 getter 前排除未知目标子类。只接受原版 MainTarget 和 TextureTarget，核对 Java 身份、创建/销毁代次、FBO、纹理及视口尺寸。地形与后处理都核对 LWJGL dispatch 身份。先编译并封存候选图，再替换旧图；不承认已失效的借用目标。未知程序或附件由原调用执行。图与 Host 都不销毁外部纹理。

## 即时工作与验证

`ImmediateQuadOrder` 只参与原版私有 `endBatch` 丢弃 SortState 的调用，保留原始索引写入器。只认已验证布局、内建距离/正交排序和 2–16,384 个四边形。原版按整个数组写出索引，因此每个 BufferSource 只缓存最近八种精确长度的数组对，总计不超过 32,768 个四边形，共用一组中心向量。重入、未知消费者和可长期持有 SortState 的地形不借用这些数组。

即使批次长度相同，也会重算全部中心和距离。若旧序列的每个索引都在范围内，且按距离降序、原索引升序组成严格全序，就能证明每个索引恰好出现一次并保序。否则重新排序。小批次做稳定归并，256 个及以上做稳定字节基数排序，沿用 `Float.compare` 的 NaN、正负零和相等键语义。四个字节的直方图一次统计，跳过没有变化的字节。

- `ItemQuadInputs` 只将法线目的向量借给同一个原版 BufferBuilder、同一次物品绘制的两个输入数组。原版逐顶点颜色、烘焙光照和 NeoForge 法线处理不变。 `itemStream` 只接受原版 `BakedQuad`、小端 32 字节 BLOCK 和读取顶点颜色的平光调用。一次拷贝四个顶点到可重用存储，逐个传递 32 字节视图。保留透明度运算顺序，仍依次调用 NeoForge 的 `applyBakedLighting` 和 `applyBakedNormals`，零法线可沿用前一顶点的结果。
- `modelParts` 只向无子节点、不可变 Cube 列表、标准栈和消费者的叶子提供一次性 Pose。仍执行原有 push、局部动画变换、编译及 pop；复制姿态、法线矩阵和 `trustedNormals`。只有确认同一 Pose 被弹出才缓存。`visit`、自定义 Cube 或自定义消费者可能持有引用，必须走原分配路径。修改这些方法、从其内部保存临时 Pose 的其他 Mixin 不在适用范围。
- `cubeBatch` 的入口是原版 `Cube.compile`。在当前类的查找权限内只链接已知的 final 字段，不开放模块。缓存对象身份、角点引用和各自 UV。复用前验证面数组和每个顶点身份，实时读取坐标与法线。仅同一个向量对象可以共享位置变换。布局、拓扑、实例类别不符合时走原调用。
- `linkedSamplers` 只处理来自原版资源、链接位置与名称一一对应的 ShaderInstance。用预生成名称逐个调用 `getShaderTexture` 和 `setSampler`，其余默认 uniform 以及实际纹理更新仍由原版完成。该选项不适合重写默认 sampler 循环的其他模组。
- `particleBatch` 等待原版查完尺寸、UV 和光照。只在旋转四元数四个分量的原始位全部相同时复用已旋转的四角，随后对每个角分别缩放、平移。环境采样保持原版采样顺序。

两个批量写入路径要求渲染线程、原版 `BufferBuilder`、QUADS 模式和已完成的上一顶点。核实格式、属性偏移和本机字节序后，模型一次申请 4 至 24 个 NEW_ENTITY 顶点，粒子一次申请 4 个 PARTICLE 顶点。地址只在本次申请和写入之间有效，写入后更新最后一个顶点指针与计数。不会提前结束批次。修改这些写入方法或持有原版临时数据的第三方钩子不在优化合同内。检测到 ImmediatelyFast 时停用两个批量写入路径及 `itemStream`。

Core 依赖以 [Host 名单](../gradle/haikalat-api.allowlist) 及上游公开分类为界。`verifyHostArtifact` 检查生产字节码引用、服务提供者、许可和依赖泄漏。不依赖 Core internal，不把整个游戏帧塞进一个 Custom Pass，也不为现有区块强制建立 Renderer3D/PBR 场景。
