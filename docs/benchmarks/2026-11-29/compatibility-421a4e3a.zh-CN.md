# 阶段候选 421a4e3a：兼容性复测

SHA-256：`421a4e3a30b5e791ddb8ee90ab7adab31114bb0d94f88c44bd5a7403a5be50ee`。生产客户端 Minecraft 1.21.1、NeoForge 21.1.267、Java 21，RTX 3050 Laptop GPU / OpenGL 4.6。每个单项只安装 Host、一个目标模组及其依赖、兼容性探针。单项通过后才启动含全部目标的组合实例。每个场景分别在精美和极佳画质下运行，正常保存并自动退出。

| 单项 | 通过场景 |
| --- | ---: |
| ImmediatelyFast | 6/6 |
| Entity Culling | 4/4 |
| Particle Rain | 6/6 |
| 3D Skin Layers | 4/4 |
| Not Enough Animations | 6/6 |
| Cobblemon | 4/4 |
| Eternal Starlight | 6/6 |
| Timeless and Classics Zero | 4/4 |
| Confluence | 10/10 |
| Oritech | 6/6 |
| **单项合计** | **56/56** |
| **合并组** | **58/58** |

11 次独立启动均以退出码 0 结束，探针没有记录到 GL 错误。合并组从启动到退出约 32 分钟。原始证据包含战斗观测、结构与仪式动作、截图、帧间隔及两种承接的逐阶段耗时。抽查了星光魔像竞技场、教徒仪式、Oritech 凋灵和混合重负载截图，没有看到此前的区块纹理叠成立方体；这不是对所有帧的逐像素比较。所测 Confluence 的教徒、分身、幻影龙在无 Host 对照也使用占位模型，**不算正式模型验证通过**。

## 合并场景承接开销

本轮保存 **218,116** 条世界/HUD 承接样本，丢弃 **0** 条。在正式采样窗口，原版 HUD 尾批的 `batch_resume_ns` 最大为 **9.096 ms**（精美 Destroyer 场景）；前一构建出现约 496 ms 样本的混合场景，本轮极佳 HUD 恢复的 P50 / P95 / 最大值为 **20.7 / 72.7 / 426.1 µs**。不过旧合并组的 `maxFps` 设置为 260，本轮为 60，负载不同。这只能说明本轮未复现该异常，不能证明优化消除了它。`total_ns` 最大值 **74.847 ms**，该样本也包含原回调和渲染工作，不是纯状态承接开销或 GPU 时间。

本机原始数据位于 `HaikalatHost/release-perf/qualification-421a4e3a/compatibility`。`qualification-matrix.json` 验证 JAR 和模组哈希、场景、当次截图及承接采样，`summary.csv`/`summary.json` 提供按场景的统计；每个 `runs/*-host` 保存原始帧与承接 CSV、动作日志、`result.json` 和退出记录。此结果不自动覆盖 `d2cfee2a` 或之后的任何构建。
