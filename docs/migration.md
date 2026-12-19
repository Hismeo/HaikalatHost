# 从 remake 迁到 reremake

以 `1625481` 为对照。下表按桌面方案的 22 组核对了 `src/main/java` 下的 97 个文件。旧版 `mixin` 包有 41 个 Java 文件。新版配置注册 7 个世界相关类、6 个可选[整帧](client-frame.md)相关类。一个类可以含多个注入点。

## 保留的 Mixin

| 类 | 当前职责 | 何时能移除 |
| --- | --- | --- |
| LevelRendererMixin | 入口、世界安装与释放、区段变更、查询和统计 | 平台能在原版区段分配前安装替代实现，并提供同等通知和查询 |
| ClientMetricsMixin | 指标注册时跳过对空区段调度器的引用，改采 Host 数值 | 指标接口接受外部数据源或能安全处理空调度器 |
| EntityAccessMixin | 名称显示、阴影半径和强度 | 实体渲染器公开这些属性或可由中立数据确定 |
| LivingAccessMixin | 读取晃动、翻转、漂浮和白色叠加参数 | 对应生物都能从实体状态直接得到这些值 |
| AgeablePartsMixin | 取得幼体头身分组和缩放参数 | 模型导入器可从公开模型元数据还原分组 |
| ParticleQueuesMixin | 借用本帧各材质的粒子队列 | 粒子引擎公开受控的队列遍历入口 |
| QuadAccessMixin | 读取单四边形粒子的尺寸、UV、颜色、位置和光照 | 游戏公开相同粒子属性或提供快照 |
| ClientFrameMixin | 整帧入口、游戏计时和客户端关闭通知 | 平台能从清屏前接管到换帧后并接收关闭事件 |
| GameAccessMixin、HandAccessMixin | 读取相机与手部数据，调用单手模型和屏幕特效 | 游戏公开对应数据和绘制入口 |
| HudAccessMixin、LayerAccessMixin | 读取已按注册顺序排列的 GUI 层 | NeoForge 公开有序层列表 |
| BlitGuardMixin | 加载时检查光照贴图、主目标输出、窗口和换帧方法，不注入绘制代码 | 平台提供对应方法的所有权检查 |

世界部分在 `LevelRenderer` 上使用一次 `@WrapMethod` 和 13 处 `@Inject` 声明，其中一处同时处理换世界与关闭。指标注册时注入一次。整帧部分在关闭时注入一次，由插件在通过指纹检查的 `runTick` 上增加一个条件分支。关闭整帧接管时跳过这六个类。

字段和方法可见性另有 58 条 [Access Transformer](../host-neoforge/src/main/resources/META-INF/accesstransformer.cfg)。配置仍依赖游戏字段名，升级时要与 Mixin 一起审计。可选 ASM 服务只改显式指定并通过证明的第三方调用点。

## 防止重复渲染

- `verifyBoundaries` 扫描编译结果。适配器不得持有原版可见区、遮挡图、区段编译器和地形 VBO。仅性能指标钩子保留调度器 getter 的方法描述符，只有 `ExtraGeometry` 在模组明确请求附加几何时可建立原版区域快照。
- `verifyRendererContracts` 校验注入清单和阶段入口。维度自定义绘制集中在 `WorldHooks`。实体、方块实体、附加层和粒子按对象交权，位置分别是 `EntityInput`、`BlockInput`、`EntityLayers` 和 `ParticleInput`。
- 实机探针分别核对安装、窗口变化、资源重载、再次进入世界后的所有权和阶段顺序。关闭优化及遇到入口冲突时，另行核对原版路径。性能测试在计时区间两端采样，复核世界事件数与实际帧数。

## 旧文件去向

| 组 | remake 源文件，省略 .java | reremake 的处理 |
| --- | --- | --- |
| 01 | HaikalatHost、ClientRenderRuntime、HostOptions、HostMixinPlugin、WorldRendererGuard | 拆为 `minecraft.HaikalatHost`、`bootstrap` 与 `minecraft.lifecycle.WorldRuntime`。启用、冲突判断和运行时寿命分开。 |
| 02 | WorldPass、WorldRenderer | `world.WorldLayout` 编译顺序，`world.WorldRenderer` 选阶段。`WorldCollector` 采集，`GeometryBuffer` 保存批次，GPU 命令进入 `graph.WorldGraph`。 |
| 03 | FrameCoordinator、HostFrameContext、NativeView、ExternalGateway | `runtime.FrameCoordinator` 守线程与代次。`ExternalGateway` 提交前序，异常退出不重播。 |
| 04 | BorrowedTarget、ProgramGeneration、TargetGeneration | `NativeTargets` 采集附件，`TargetSet` 借用。`Programs` 随资源代次重建，Host 从不释放游戏目标。 |
| 05 | SectionFlood、SectionVisibility、SectionCells、DirtySections、SectionAdmission、LightUpdates | `terrain.visibility` 维护连通性、视锥与远距离通路。`BuildScheduler` 按区段版本处理标脏、重试、作废。 |
| 06 | WorldSectionUpdater、WorldTerrain、SectionAccess | `SectionStore` 是惟一的区段表。`SectionCapture` 采集快照，编译查询不再索引游戏 RenderSection。 |
| 07 | NativeTerrainRenderer、TerrainGeometry、TerrainLayer、TerrainMode、TerrainShader、TerrainVertexArrays | `TerrainDraw`、`TerrainBatch` 和自有着色器发出五层命令，撤掉原版 VAO 重绑和地形 shader 调用。 |
| 08 | BlockRuns、FaceView、LayerRows、QuadFaces、ResidentRun、SolidDrawBatch、SolidFrustumCulling、VisibleLayers | `VisibleSections` 保存每层位集与版本。`TerrainBatch` 缓存有序绘制记录，GPU 剔除按需开启。 |
| 09 | ArenaLayout、LayerBudget、TerrainArena、TerrainRanges | `TerrainArena` 分页，`PageStream` 合并上传，Core 分配、围栏和退役管理资源。 |
| 10 | CubeGeometry、CubeTarget、LeafTransform、ItemQuadInputs、ItemVertexViews、BillboardCorners | `minecraft.model` 提取模型数据。`ModelDraw`、`Items` 和 `BillboardCorners` 消费独立几何。 |
| 11 | ImmediateQuadOrder、QuadPermutation | `QuadPermutation` 和 `TranslucentOrder` 更新水面索引。外部即时批次仍遵从调用方的结束顺序。 |
| 12 | KnownPostPrograms、PostPassRuntime、PostPassAccess | `CompositePlan` 合成描边和独立透明目标。通用 PostChain 保留游戏实现，资源包自定义世界合成程序尚无通用翻译。 |
| 13 | BiomeColorSampler、BlockVertexBinding、LinkedShaderStages、TerrainBufferAccess | `BiomeColors`、`SectionCapture`、`ViewState` 和 `NativeTargets` 适配输入。Host 使用自有网格和程序。 |
| 14 | LevelRendererMixin、WorldRendererAccess | 保留单一 `LevelRendererMixin`。原宽接口拆成 `HostLevel` 等窄接口，接管时不再逐阶段调用 LevelRenderer。 |
| 15 | RenderStageMixin、RenderTargetMixin | 撤下。`WorldHooks` 原位派发阶段事件，借用和回调返回时重新读目标。 |
| 16 | LayerIteratorMixin、RenderSectionMixin、VertexBufferMixin、VirtualVertexBufferMixin | 撤下。五层来自同一份 `SectionMesh`，透明索引按相机更新，不拦截游戏 VBO 的上传、绘制或关闭。 |
| 17 | ViewAreaMixin、SectionDispatcherAccess、RebuildTaskAccess、SectionAdmissionMixin、OcclusionGraphMixin、VisibilityNodeMixin | 撤下。Host 自己维护网格工单、可见区段和就绪信息。`ClientMetricsMixin` 接上原有性能采样口。 |
| 18 | VisGraphMixin、SectionCompilerMixin、WeightedModelAccess、SimpleModelAccess | 撤下。`SectionBuilder` 负责筛面、光照、流体和六面连通，适配器只读取模型与附加几何。 |
| 19 | ItemRendererMixin、ItemBufferMixin、ItemNormalMixin、ModelPartMixin、ModelPoseStackMixin、ModelPoseAccessor、ModelCubeMixin、CubeBatchMixin、CubeBufferMixin | 撤下。`Models` 提取部件和骨骼，`Items` 导入烘焙面，Host 创建顶点。自定义物品通过单个对象或层回交。 |
| 20 | ParticleQuadMixin、ParticleBatchMixin、ParticleBufferMixin | 撤下。两个只读访问 Mixin 提供队列和四边形数据。`Particles` 负责剔除、插值及批次。 |
| 21 | BufferUploaderInvoker、VertexBufferIndexInvoker、PostChainMixin、PostPassMixin、ImmediateBatchMixin、ImmediateMeshMixin、LinkedProgramMixin、ProgramManagerMixin、ShaderInstanceMixin | 撤下。共享批次在 `SharedBuffers` 结束。Host 不再拦截通用 BufferUploader、游戏 PostPass 或程序链接。 |
| 22 | LevelSkyColorMixin、FogColorMixin | 撤下。`Environment`、`BiomeColors` 采样环境，`FogModel`、`SkyRenderer` 和 `CloudRenderer` 完成标准天空。 |

## 验证

- `verifyBoundaries` 检查编译路径、字节码依赖和包循环。`verifyRendererContracts` 对照 Mixin 配置、源码及两个发布包。
- [实机探针](../test/live-benchmark/README.md)在启动、窗口变化、资源重载、第二个世界四处检查所有权。接管时原版 ViewArea 和 SectionRenderDispatcher 不得存在，五个地形事件都要在 Host 调用栈里。
- 兼容模式在入口选择。检测到冲突或关闭优化时，四处都必须使用原版，且没有 Host 世界渲染器。
