# 延迟提交、双缓冲与 GPU 绘制

`renderLevel` 仍按游戏时间推进。CPU 可以在显卡执行前一帧命令时准备当前帧。每个事件仍能在自己的位置看到应该生效的画面，摄像机和第三方绘制没有人为推迟一帧。

## 谁在什么时候提交

```mermaid
flowchart TD
  A[当前视图与目标] --> B[Host 按 WorldPass 收集绘制数据]
  B --> C[追加几何或常驻模型引用]
  C --> D{到达事件或批次边界}
  D -- 录制未结束 --> B
  D -- 事件 --> E{回调行为可验证}
  E -- 否 --> F[先提交此前必须生效的命令]
  E -- 是 --> G[按原顺序同步派发]
  G -- 需要立即访问 GL --> F
  G -- 不需要真实 GL --> I[保留已录制范围]
  D -- 结束共享批次 --> H{延迟开关开启且原生批次确实为空}
  H -- 是 --> I
  H -- 否 --> F
  F --> J[执行对应外部操作一次]
  J --> K[重新检查目标和状态]
  I --> L{还有阶段}
  K --> L
  L -- 有 --> B
  L -- 无 --> M[提交剩余命令并结束视图]
  F -.提交.-> N[RenderGraph 执行有序区间]
  M -.提交.-> N
  N --> O[HostPassPipeline.recordInto]
  O --> P[命令缓冲与 GPU]
```

- `deferredWorld` 让 Host 结束共享批次时先封存几何、目标和雾参数。只有确认标准 `BufferSource` 及相关描边缓冲都为空时才跳过原生结束调用。模组加入的顶点保留在原生批次，直到它实际结束。
- [可选 ASM](asm-adapter.md) 只对已确认的调用点改变交权时机。无法验证的监听器、立即读回、实际外部绘制和合成仍可能拆分提交。各开关互相独立。
- 同一视图中，已提交区间不会重播。目标换代后只允许后续命令使用新绑定。退出和异常路径均须保护已经提交的范围。

## 两个动态缓冲槽

```mermaid
sequenceDiagram
  participant W as 区段构建线程
  participant C as 渲染线程
  participant A as 槽 A
  participant B as 槽 B
  participant G as GPU
  W-->>C: 已验证版本的网格
  C->>A: 写帧 N 的动态范围
  C->>G: 按区间提交 A 的绘制命令
  C->>G: 帧尾插入 A 的围栏
  par CPU 与 GPU 可重叠
    G->>G: 消费 A
  and
    C->>B: 收集和写入帧 N+1
    C->>G: 提交 B 的绘制命令及围栏
  end
  C->>G: 首次复用 A 前检查围栏
  G-->>C: A 可写
  C->>A: 写帧 N+2 的动态范围
```

[FrameSlots](../host-renderer/src/main/java/com/haikalat/host/renderer/resource/mesh/FrameSlots.java) 用 Core 的 `FrameRingLayout` 和 `SlotCompletionTracker<GpuFence>` 管理两槽，各 4 MiB。写入使用持久一致映射，同帧多次提交只向后分配，超量批次改用独立上传。复用前先无阻塞查询，必要时等待，绝不覆盖未完成范围。没有动态写入的帧无需等待该槽。

同时开启 `experimental.doubleBuffer` 和 `experimental.streamAhead` 时，两个物理槽各自可分段使用。碰到还没完成的范围，先检查其前后哪一段能容纳本次写入。写入须按 64 字节对齐且不能跨过未退役的范围。两个槽合计最多挂三个帧围栏，继续写之前必须先等最早一帧退役。这可能增加排队深度，默认关闭。

`slotShared` 统计借用空闲段的帧数，`slotPendingPeak` 是在途围栏数上限的实测值，`slotWaitNs` 只统计 CPU 等待槽的时间。围栏归零要对照 `slotIssued` 与 `slotComplete`。即使消除了槽等待，GPU 仍可能在驱动提交或交换缓冲时限制帧率。

这套机制只处理会变化的几何、顺序或实例数据。区段网格与刚性模型有独立生命周期。后台线程只烘焙冻结的区段数据，事件、游戏对象和 GL 留在渲染线程。围栏统计能核对复用安全与等待成本，实际重叠时长需要 GPU 时间线。

## 地形上传

`experimental.terrainStaging` 为固定层单独建立两个 4 MiB 映射槽。每轮合并相邻的页范围，直接写入映射区，再复制到常驻地形页。Core 的 `GlBuffer.copyTo` 只支持前缀，任意偏移范围由 Host 调用 `glCopyNamedBufferSubData`。槽忙或容量不足时改用常规上传。复制结束即插入围栏，地形页仍按最后一次绘制的围栏回收。水面重排只更新索引。

重排绘制表时按网格代次和索引宽度逐行复用，最多划分四个上传区间，优先保留最长的三段连续未变区域。表内小替换与可见顺序变化分别计入 `facePatchUpdates` 和 `faceRemapUpdates`。

## GPU 的工作

| 参数后缀 | CPU 负责 | GPU 负责 |
| --- | --- | --- |
| 基础地形 | 六面连通、视锥候选、层次序、页分组、间接绘制表 | 每组一次多条间接绘制 |
| `gpuCull` | 上传候选的保守包围盒，复用未变的裁剪结果 | Core 的计算剔除器按视锥修改实例计数 |
| `experimental.gpuFaces` | 维护区段代次、观察方向、投影与绕序有效性 | 对前三层的安全候选压缩索引，保持面次序与实例计数 |
| `experimental.gpuModels` | 选择模型、关节姿态、颜色和光照，缓存可复用几何 | 读取常驻几何和逐部件参数，变换顶点后按原顺序绘制 |
| `experimental.gpuParticles` | 剔除、插值、光照、方向与纹理坐标，每粒子 64 字节 | 用实例数据恢复四个顶点 |
| `experimental.gpuWeather` | 采集列高、生物群系、降水和亮度，每列 48 字节 | 用两条边和上下端点生成雨雪 |
| `experimental.compactTerrain` | 在构建线程检查每层，挑选节省空间的无损布局 | 顶点提取和计算剔除使用相同的坐标解码规则 |

`gpuFaces` 只去掉能确定背向的轴对齐面。近平面、异形几何、透明层和不支持的投影保留原路径。每组共用索引宽度，能安全使用 16 位时才走压缩输出。两种剔除都可单独运行。

```mermaid
flowchart LR
  A[本层的有序间接表] --> B{剔除输入或数据版本改变}
  B -- 是 --> C[计算节点更新索引和间接表]
  B -- 否 --> D[沿用驻留结果]
  C --> E[Core 插入间接命令屏障]
  E --> F[绘制节点读取间接表]
  D --> F
  F --> G[按层内原顺序执行多绘制命令]
```

计算节点使用 Core 的 `computeOnly().readWritesStorageBuffer`，消费节点声明 `readsIndirectBuffer`。图根据同名资源的写后读关系生成命令屏障。面过滤还会写索引，Host 保留索引和存储缓冲的同步。计算和相应绘制可以落在同一次图提交里。外部回调需要真实 GL 时才在回调入口切开这段工作。

`worldPlans` 统计编译的图计划数，`indirectPasses` 统计实际执行的间接绘制节点，`indirectUpdates` 统计对应的计算节点。一个节点内可能按存储页发出多次计算指令。

面筛选的工作组有 128 个调用。设备支持 `GL_KHR_shader_subgroup` 的计算、基础操作和投票，且子组宽度为 32 时，优先用 `subgroupBallot` 在子组内合并保留标记。按逻辑序号生成索引，保留面顺序。硬件条件不满足、变体编译失败或工作组未分成四个完整子组时使用共享内存实现。

32 宽子组还可在完整的面组中保存三个位平面，记录六种朝向和不可剔除状态。每 32 个面占 12 字节，网格被替换时失效。相机跨区段时可据此重算索引，不必重读每个顶点。

模型路径复用 Core `IndexedGeometryArena`。每个提交部件写 76 字节参数，相邻的相同形状可以共用一条 20 字节间接命令。几何不支持、超出预算或光照不适用时使用 Host 动态顶点。关节动画仍由 CPU 求值。玩家皮肤保留动态顶点，按四边形对角线中点到相机的距离从远到近稳定排序，只改索引。受伤与闪白强度参与合批判断，同一材质下的不同实体可以独立变化。

固定层默认每顶点 28 字节。压缩布局为 20 字节，保留完整 UV 和颜色。能精确表示的坐标使用半精度，其余坐标按相对偏移读同一层尾部的三份原始浮点值。尾部占分配空间，不计入绘制面数。布局无法省空间、光照不适用或坐标无效时整层保留原格式。需要按距离重排的透明层始终保留原布局。`packedExtraBytes` 包含尾部与对齐开销。

## 验证

```powershell
.\gradlew.bat check :host-renderer:verifyGpuRenderer
```

GPU 测试需要支持项目要求的 OpenGL 环境。它覆盖实际着色器、非零基址、稀疏更新、多次提交和异常恢复。实机还应对照[事件和读回](../test/live-benchmark/README.md)，并在可比较的显示状态下单独[测帧时和区段](performance.md)。
