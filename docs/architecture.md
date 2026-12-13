# Minecraft 渲染边界

这里描述本仓库实际执行的路径。启动参数见 [README](../README.md)，测量环境和结果见[验证记录](verification.md)。

## 范围

| 阶段 | 已落地 | 保留给游戏或外部 |
| --- | --- | --- |
| M0 | 固定 Core 版本、审计 API、HKLBenchmark composite build、独立游戏探针和旧 Host 对照 | 不将 CPU 微基准视作整帧收益 |
| M1 | 单上下文、每个 LevelRenderer 一个运行时、帧代次、目标借用和事件交接 | 启动、世界管理、原版渲染循环及未知 GL |
| M2 | Solid VBO 生命周期、镜像、共享索引和直接绘制 | 烘焙、可见性、原有 VBO 和不兼容 section |
| M3 | 直接绘制、MDI、可选 Core 视锥剔除、完整层复用和冷槽位回收 | 非标准布局和不能证明安全的绘制 |
| M4 | 三个不透明层、反向透明层、独立索引修订、按 PostPass 实例建立的局部图 | 透明排序决策、Tripwire、未知材质和未知 PostPass |
| M5 | 经采样后优化的模型叶子、物品顶点输入、四种粒子、即时尾批排序、环境颜色和 sampler 查找；区块派发限流实验 | 通用实体动画、第三方 VFX、整套 GUI 和任意光影包未被接管 |

## 调度与失败边界

[HostMixinPlugin](../src/main/java/com/haikalat/host/integration/HostMixinPlugin.java) 在类转换前按启动选项分配所有权。没有 opt-in 时不应用渲染 Mixin。检测到替换 renderer 或无法确认加载列表时不安装这些钩子。ImmediatelyFast 的即时批处理与 Host 的即时排序互斥，其余路径可独立验证。

[ClientRenderRuntime](../src/main/java/com/haikalat/host/integration/ClientRenderRuntime.java) 在 `renderLevel` 入口取得世界身份、窗口尺寸、主目标租约、相机、视图和投影矩阵副本；矩阵不跨重入视图共享。帧开始是建立上下文，不是接管整帧。视图内只有显式授权的区间可执行 Host 命令；重入、资源重载或世界身份变更会阻止旧视图继续接管。PostPass 也可能在世界视图之外执行，使用自己的即时局部图，不持有未提交的地形命令。

[FrameCoordinator](../src/main/java/com/haikalat/host/runtime/FrameCoordinator.java) 的状态转换：

```text
INACTIVE → READY → RECORDING → RECORDED → SUBMITTING → READY
                    │                         │
                    └─ 放弃未提交录制 → READY   └─ 已可能产生副作用 → FAILED
原版视图结束 → INACTIVE；容器销毁 → CLOSED
```

- Native 批次按层录制，Translated 批次保留原始顺序。录制失败且输入仍在时才能回拨当前迭代器。提交开始后不得从头重画；设备执行和恢复都失败时保留第一个异常。
- 在实际 NeoForge 阶段回调前提交必要前缀。每个区间只恢复自己触碰的绑定：包括 indirect、通用/索引 SSBO 及区间、当前 program、原版 ChunkOffset 和最后一个 VBO。设备缓存对外部前后失效；下一段重新验证目标和程序。不会强制清空共享 BufferSource，也不在交接处等待 GPU。
- 原版 `AFTER_PARTICLES` 事件和尾批仍可能在不同阶段、不同目标执行。探针从第三方事件向共享缓冲写入标记，并在实际消费点验证目标和次序。它也能在 Solid 阶段交权后用原版 VBO 连续提交两次不同变换和颜色的绘制。无法观察的原生代码直接修改 VBO、重复链接或切换上下文不在自动兼容承诺里。
- Game/render 线程完成上传、录制、GL 和事件。区块仍由原版 worker 基于原版发布的区域快照生成；不从新线程读取活跃世界，不新建 GL context。

## 从区段到一次提交

1. `RenderSection` 只标记启用层的原版 VBO。`setOrigin → reset` 使缓存坐标、已发布网格关联和旧镜像失效。`VertexBuffer.upload` 入口先撤销旧修订，成功返回后才发布物理来源。`uploadIndexBuffer` 仅推进透明索引修订。`close` 撤销关联，Host 从不删除原版对象。
2. 仅接受原版 BLOCK 32 字节四边形、可证明的索引和范围。透明层验证每个无符号短索引，超范围、异常大或非标准输入回到原版。镜像采用一次 GPU 到 GPU 拷贝，仍保留原版 VBO 供外部使用。`TerrainArena` 合计每视图至多 128 个拷贝、8 MiB；超过预算的原版绘制留在原位置。
3. 原始 shader 的定义、源码、include、实际链接的阶段与布局都须匹配。MDI 使用独立程序，只替换四边形所属区段的 `ChunkOffset` 数据入口。按当前已应用程序的 ModelView、Projection、雾、颜色和采样器值绑定；不改写游戏的 shader 对象，也不为每个 draw 扫描整个 GL。
4. `renderSectionLayer` 只包装实际绘制用的 `listIterator(int)`；不碰前面安排透明重排的 `iterator()`。按原方向读连续 section，最多 4,096 个 draw/批，遇到不兼容项先提交前缀，再把该项交还原版。透明层按反向顺序读取，保持每个 section 的原始索引顺序。未提交前的回拨使用逐项逆向迭代，不依赖 fastutil 8.5.12 的 `back(n)`。
5. [ResidentRun](../src/main/java/com/haikalat/host/renderer/terrain/ResidentRun.java) 只有在**完整层**成功提交后才发布。相机、层 backing 代次、包含空项的 section 顺序和每个已发布 compiled 对象都要相同；不依赖哈希。即使命中，仍刷新当次 uniform。撤销范围或更换共享范围的使用层会使相关证明失效；其他层的透明重排不单独使 Solid 命令失效。
6. `solid-cull` 按真实顶点提取 AABB，容纳伸出区段的模型。以实际相机相对偏移、投影和模型视图喂给 Core `GpuIndexedDrawCuller`，由 Core 录制计算和屏障。保留间接命令槽位，因计算会写 instanceCount，不重放已修改的命令。无效 bounds、非标准深度语义或不可用的剔除器退回普通 MDI。
7. `TerrainRanges` 仅管理 Minecraft 镜像的优先级和引用。Core `BufferArena` 分配、合并；分配失败后，直到确认归还才重试同等或更大的不可能请求。压力下每次最多检查 8,192 个槽位、撤销 512 个，不驱逐上次可见的完整重放。撤销逻辑引用不等于物理可复用。`ResourceRetirementQueue` 与 `GpuFence` 覆盖同一上下文的前序使用；平时非阻塞收集，世界退出时补最后一个完成点并等待。绝不凭帧号猜测 GPU 已完成。

### 可选的异步派发策略

[SectionAdmission](../src/main/java/com/haikalat/host/frontend/scene/SectionAdmission.java) 不接触已排队的工作和上传。只在 `compileSections` 的同步更新和完整上传之后、原版遍历局部异步列表之前执行。根据队列压力缩减配额，至少推进一个锚点；热点持续出现时轮换锚点。原版每个 `RenderRegionCache` 会为一个非空区段准备 3×3 整列快照，因此在有限窗口内优先同列和相邻列，再按原列表相对顺序派发。玩家更改和未知 section 不受限；未选中项不调用 `setNotDirty`，也不持有跨帧 section 引用。`hasRenderedAllSections` 还要求没有被推迟的可见项。该选项改变新网格就绪时间，不作为默认优化。

## 局部图与借用

[PostPassRuntime](../src/main/java/com/haikalat/host/pipeline/post/PostPassRuntime.java) 按实际 PostPass 持有图。白名单包括 `blit`、`box_blur`、`entity_outline`、`entity_outline_box_blur` 和 `transparency`。只接纳匹配的资源、链接阶段、输入输出目标、aux 名称、供应者身份及链接程序。初次建立或附件换代时，还要校验真正使用的纹理单元、目标附件、尺寸和内部格式；防止读写同一纹理。

- 原版负责清除、FBO、动态 uniform、采样器和全屏网格上传。图只在原版 `BufferUploader.draw` 的位置提交这一实例的已知绘制。
- 导入借用的 `PresentationTarget`，使用 `writeToExternalTarget().noClear().borrowsExternalStorage(...)`，避免另一种呈现路径改写原版已设置的混合、深度掩码、sRGB 或视口。外部颜色用 `readsColorAttachment`，已有深度通过 `importExternalDepth` 和 `samplesStorageImage` 声明采样，不捏造 Core 内部的深度生产者。
- 目标租约在调用纹理 getter 前排除未知目标子类。只接受原版 MainTarget 和 TextureTarget，核对 Java 身份、创建/销毁代次、FBO、纹理及视口尺寸。地形与后处理都核对 LWJGL dispatch 身份。先编译并封存候选图，再替换旧图；不承认已失效的借用目标。未知程序或附件由原调用执行。图与 Host 都不销毁外部纹理。

## 即时工作与验证

`ImmediateQuadOrder` 只参与原版私有 `endBatch` 丢弃 SortState 的调用，保留原始索引写入器。只认已验证布局、内建距离/正交排序和 2–16,384 个四边形。小批次做稳定归并，256 个及以上做稳定字节基数排序，处理相等键、NaN 与正负零。原版按整个数组写出索引，因此每个 BufferSource 只缓存最近八种精确长度的数组对，总计不超过 32,768 个四边形，共用一组中心向量。重入、未知消费者和可长期持有 SortState 的地形不借用这些数组。

- `ItemQuadInputs` 只将法线目的向量借给同一个原版 BufferBuilder、同一次物品绘制的两个输入数组。原版逐顶点颜色、烘焙光照和 NeoForge 法线处理不变。
- `modelParts` 只向无子节点、不可变 Cube 列表、标准栈和消费者的叶子提供一次性 Pose。仍执行原有 push、局部动画变换、编译及 pop；复制姿态、法线矩阵和 `trustedNormals`。只有确认同一 Pose 被弹出才缓存。`visit`、自定义 Cube 或自定义消费者可能持有引用，必须走原分配路径。修改这些方法、从其内部保存临时 Pose 的其他 Mixin 不在适用范围。
- `linkedSamplers` 只处理来自原版资源、链接位置与名称一一对应的 ShaderInstance。用预生成名称逐个调用 `getShaderTexture` 和 `setSampler`，其余默认 uniform 以及实际纹理更新仍由原版完成。该选项不适合重写默认 sampler 循环的其他模组。
- 粒子和环境色只优化已核实的临时输入，不更换事件、动画或材质实现。

Core 依赖以 [Host 名单](../gradle/haikalat-api.allowlist) 及上游公开分类为界。`verifyHostArtifact` 检查生产字节码引用、服务提供者、许可和依赖泄漏。不依赖 Core internal，不把整个游戏帧塞进一个 Custom Pass，也不为现有区块强制建立 Renderer3D/PBR 场景。
