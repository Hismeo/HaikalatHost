# 一帧世界绘制如何执行

[整帧调度](client-frame.md)直接使用 `WorldRuntime.collect → draw`。[LevelRendererMixin](../host-neoforge/src/main/java/com/haikalat/host/mixin/level/LevelRendererMixin.java) 保留给原帧入口和外部世界调用。[WorldLayout](../host-renderer/src/main/java/com/haikalat/host/renderer/world/WorldLayout.java) 用 Core 的 `PassDependencyCompiler` 编译一次前段和两条后段。[WorldRenderer](../host-renderer/src/main/java/com/haikalat/host/renderer/world/WorldRenderer.java) 按这个顺序取数据、派发事件、记录命令。19 个阶段标识中，极佳画质跳过单独的不透明粒子阶段。

```mermaid
flowchart TD
    H[FrameLayout 世界阶段] --> R[WorldRuntime.collect → draw]
    A[外部调用 renderLevel] --> B{当前世界由 Host 接管}
    B -- 否 --> V[保持已有渲染器]
    B -- 是 --> R
    R --> P[输入准备与光照 PREPARE]
    P --> K[天空与雾 SKY]
    K --> C[可见区段 VISIBILITY]
    C --> D[构建与上传 BUILD]
    D --> T[SOLID → MIPPED → CUTOUT]
    T --> E[实体 ENTITIES]
    E --> BE[方块实体与描边 BLOCK_ENTITIES]
    BE --> O[裂纹 DAMAGE → 高亮与调试 OVERLAYS]
    O --> Q{重新查询独立透明目标}
    Q -- 无 --> SP[不透明粒子 SOLID_PARTICLES]
    SP --> T1[透明地形 TRANSLUCENT]
    T1 --> F1[结束共享批次 FLUSH]
    F1 --> W1[绊线 TRIPWIRE]
    W1 --> PA1[透明粒子 PARTICLES]
    Q -- 有 --> F2[结束共享批次 FLUSH]
    F2 --> T2[清透明目标并复制主深度 → TRANSLUCENT]
    T2 --> W2[天气目标 TRIPWIRE]
    W2 --> PA2[清粒子目标并复制主深度 → 全部 PARTICLES]
    PA1 --> CL[云 CLOUDS]
    PA2 --> CL
    CL --> W[雨雪 WEATHER → AFTER_WEATHER → 世界边界]
    W --> M{独立目标}
    M -- 是 --> CO[按深度合成各层并写回主颜色]
    M -- 否 --> DB[区段调试和尾批 DEBUG]
    CO --> DB
    DB --> G[返回调用方 · 整帧调度派发 AFTER_LEVEL]
```

## 实际事件位置

[WorldHooks](../host-neoforge/src/main/java/com/haikalat/host/minecraft/neoforge/stage/WorldHooks.java) 翻译十个阶段。下表使用 NeoForge 1.21.1 的字段名。其余事件保留各自的取消和返回语义。

| 位置 | 事件 | 普通目标 | 独立目标 |
| --- | --- | --- | --- |
| 天空或维度替代绘制之后 | AFTER_SKY | 主 | 主 |
| 实心层 | AFTER_SOLID_BLOCKS | 主 | 主 |
| 带 mipmap 的裁剪层 | AFTER_CUTOUT_MIPPED_BLOCKS_BLOCKS | 主 | 主 |
| 裁剪层 | AFTER_CUTOUT_BLOCKS | 主 | 主 |
| 实体指定批次结束后 | AFTER_ENTITIES | 主 | 主 |
| 方块实体、描边请求与必要合成后 | AFTER_BLOCK_ENTITIES | 主 | 主 |
| 透明地形 | AFTER_TRANSLUCENT_BLOCKS | 主 | 透明 |
| 绊线 | AFTER_TRIPWIRE_BLOCKS | 主 | 天气 |
| 最后一组粒子 | AFTER_PARTICLES | 主 | 粒子 |
| 雨雪之后、世界边界之前 | AFTER_WEATHER | 主 | 天气 |
| 外层完成世界绘制 | AFTER_LEVEL | 主 | 主 |

## 方块实体之后还有哪些绘制

固定材质各自保留队列。共用缓冲的材质只保留最后一批，切换到另一种共用材质时才结束上一批。例如，旗帜底布占用共用缓冲，图案进入固定队列。如果底布恰好排在最后，`AFTER_BLOCK_ENTITIES` 看不到这批底布，稍后它才和图案依次提交。

`ModelDraw` 在采样时保存姿态矩阵、法线基、颜色和光照。外部回调可以继续修改原对象，已经入队的部件不会跟着变化。未知对象需要自己绘制时结束共用批次。重载或中断时丢弃待提交的数据。

## 命令和交权

```mermaid
flowchart LR
    S[Host 收集当前阶段] --> C[按阶段和目标记录工作]
    C --> E{需要访问真实 GL}
    E -- 否 --> N[继续收集]
    E -- 是 --> G[Core RenderGraph 执行待处理区间]
    G --> P[HostPassPipeline.recordInto]
    P --> B[Core 命令缓冲执行一次]
    B --> X[外部绘制或事件]
    X --> R[检查附件和状态并读取后续输入]
    R --> N
    N --> S
```

- [WorldGraph](../host-renderer/src/main/java/com/haikalat/host/renderer/graph/WorldGraph.java) 的节点对应相邻且目标相同的阶段内工作。可见性、任务调度等纯 CPU 工作不产生空绘制。图计划按阶段、目标序列、尺寸和间接命令的访问方式复用。发布后只更新本次绑定和命令内容。需要更新间接表时，图在地形绘制前增加计算节点。复用上一次的结果时，图里只有读取间接命令的绘制节点。
- 未验证的观察者可以立即读像素，进入前必须让前序命令生效。普通配置会在阶段回调交接，默认没有假定任意回调为空。已提交的工作不再回放。
- Host 在 CPU 批次中按材质积累几何和模型绘制范围，可选用常驻模型和 GPU 顶点变换。外部对象真正开始绘制时可切断批次。模组向 `BufferSource` 写入的顶点留在原共享批次，按实际结束位置绘制。
- 主颜色、深度和各独立目标属于游戏。描边和透明合成由 [CompositePlan](../host-renderer/src/main/java/com/haikalat/host/renderer/composite/CompositePlan.java) 声明外部采样资源和临时颜色。深度复制通过命令缓冲中的 framebuffer blit 完成。
- 回调返回后重新检查主目标，后续阶段读取最新矩阵和纹理。仍有绑定旧目标的待执行工作时遇到失效会中止，防止重复事件或对已释放附件写入。
- [延迟提交和双缓冲](streaming.md)可独立开启，默认关闭。后台线程只烘焙已发布的区段快照。CPU 在显卡消费旧槽时可以向新槽写入当前视图的数据。
