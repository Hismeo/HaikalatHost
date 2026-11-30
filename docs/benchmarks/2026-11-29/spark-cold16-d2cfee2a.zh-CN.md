# 第一季 Spark 复测：16 区块移动的慢帧调用栈

**结论：两代 Host 的慢帧反复落在两条共同路径：原版上传区段前的 VAO 绑定、Host 往共享区复制前的源缓冲大小查询。** 另有一些帧与 G1 暂停重叠。没有证据把全部慢帧归给同一个 GL 调用、兼容承接或 GPU 副本；采样无法区分驱动内计算、同步等待和调度。

## 实机设置与结果

- Spark **1.10.124 (NeoForge 1.21.1)**，SHA-512 `f86ce34f2759c69df82578c397ff55b666c84626229a98f598458b960c21b38c95d6bfef4772af7f963c4f4868e5e2d9aef6b99c1d51bab55bf45e0e6e6b5ed4`，与 11 月 23 日归档的第一季 Spark 完全一致。没有替换 Spark 或 Host 安装包，也没有修改原实例。关闭 Spark 的后台全程采样，用 `sparkc` 启动 Java sampler（3 ms），对 Render thread、集成 Server thread 和已存在的区块/IO 工作线程采样；只用 `--save-to-file`，未上传 profile。
- 旧 Host `79c1c1cb` 与最终 Host `d2cfee2a`，各开两个隔离客户端，第二轮反序。Minecraft 1.21.1 / NeoForge 21.1.267 / Java 21 / RTX 3050 Laptop；仅加 Spark 和测试探针，不装 Sodium 或十模组合并内容。从同一份冻结存档复制，1280×720 精美、禁 VSync/实际限帧；16 区块，64 步／1,024 格；四次均完成区块加载与卸载，采样检查点均前台，结果保存后正常退出。
- 额外探针只给 Spark 已取得的目标线程快照加时间戳，不再发起一次线程栈抓取。只保留前一次窗口交换后至少 20 ms 的快照；用 `System.nanoTime()` 的请求/返回时间夹在同一帧边界内才关联，丢弃数为 0。完整 `.sparkprofile` 从移动开始前 0.29–0.95 s 到结束后 0.09–0.15 s；下表命中数仅用对齐的帧内快照。调用栈可同帧命中多项，不可相加当成耗时。

| 轮次 | Host | >50 ms 帧 | 有渲染线程栈 | 上传绑 VAO | Host 查源缓冲大小 | 与 GC 暂停重叠 | P99 / 最长帧（ms，带 Spark） |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 1，旧 → 新 | 旧 | 17 | 17 | 16 | 13 | 3 | 16.77 / 122.79 |
| 1，旧 → 新 | 新 | 14 | 14 | 12 | 12 | 4 | 15.96 / 187.40 |
| 2，新 → 旧 | 旧 | 6 | 6 | 4 | 4 | 2 | 15.07 / 137.09 |
| 2，新 → 旧 | 新 | 28 | 25 | 18 | 17 | 7 | 18.92 / 126.11 |
| 两轮合计 | 旧 | **23** | **23** | **20** | **17** | **5** | — |
| 两轮合计 | 新 | **42** | **39** | **30** | **29** | **11** | — |

> 这是定位调用栈，不是性能验收。在 Java sampler 下存在明显测量扰动，第二轮新版有一帧和约 6.6 ms 的 `ThreadDump` 安全点重叠。不要拿上表与[无 Spark 的移动对照](cold16-d2cfee2a.zh-CN.md)混比或据此量化回归。离线解码用 Spark JAR 自带的 protobuf；一份聚合文件的根权重和子根和相差单个 3 ms 样本，逐帧命中统计独立于聚合权重。

## 堆栈与下一步

1. **原版上传队列的 VAO 绑定。** 两代都是最常见的慢帧命中：
   `LevelRenderer.compileSections → SectionRenderDispatcher.uploadAllPendingUploads → lambda$uploadSectionLayer$5 → VertexBuffer.bind → GlStateManager._glBindVertexArray → GL30C.glBindVertexArray (Native Method)`。
   同一上传队列也见到 `VertexBuffer.upload → nglBufferData`，旧/新分别命中 7/14 帧，不能把整个上传峰值都写成 `glBufferData`。
2. **Host 的 arena 源缓冲验证。** `TerrainDrawBatch.replay → TerrainMultiDraw.replay → TerrainBufferArena.copy → glGetNamedBufferParameteri(GL_BUFFER_SIZE) → nglGetNamedBufferParameteriv (Native Method)`。这是缓存未命中时的**源 VBO 大小验证**，不是 `glCopyNamedBufferSubData` 本身，也不是 `tryGrow` 检查新分配结果的那条路径。这次没有栈证据表明实际 GL 副本是主要慢段。第一轮新版第 3,760 帧 **187.40 ms**，渲染事件段 **185.72 ms**；30 条渲染栈里 18 条在上传绑 VAO、5 条在源大小查询，无对应 GC 暂停；剩下的区间不能按栈数换算时间。
3. **工作线程与 GC。** 慢帧期间 `Worker-Main-*` 反复踩到 `RebuildTask.doTask → SectionCompiler.compile → ModelBlockRenderer.tesselateWithAO`，也有 `NoiseBasedChunkGenerator.doFill` 区块生成；这是并发工作，不表示 Render thread 阻塞在等待这些线程。一帧旧版 `G1 Pause Remark` 约 **47.91 ms**，落在 **63.25 ms** 帧内，说明有不同类型的长帧。此次没有重载第三方 HUD，不能从这里排除模组合并场景里的承接瓶颈。

**建议**：先在无 Spark 的重复路线上低开销记录每帧的上传任务数，以及 `VertexBuffer.bind`、`glBufferData`、`GL_BUFFER_SIZE` 与实际 GL 副本的分段墙钟，再结合 GC 日志复验。若确认查询可以减，先试只对来源和上传世代可验证的缓冲复用已验证的大小；未知来源及新存储的驱动分配检查保留。不要删状态恢复或安全回退来换吞吐。

证据根目录 `run/release-evidence/season1-spark-cold16-20261129`：`slow-frame-summary.csv` 是上表，两个有效轮次为 `paired-r02` 和 `paired-reverse`。各轮的 `01-before`、`01-after` 均有 `threads.sparkprofile`、`spark-stacks.tsv`（完整聚合调用树）、`spark-samples.tsv`（带时间戳快照）、`long-frame-stacks.tsv`、`long-frames.csv`、`frames.csv`、`gc-safepoints.log` 和场景/启动证据。`tools` 内保存隔离探针、启动及离线解析代码；早期两个仅准备的目录未启动客户端，不计入结果。

[后续无 Spark 的逐帧实测](sky-layer-wall-d2cfee2a.zh-CN.md)区分了天空的绑定、上传的绑定、源缓冲大小查询和实际复制，并验证了上传分批的局部收益及整帧限制。
