# 存储候选 d2cfee2a：兼容性验收

安装包 SHA-256：`d2cfee2ae9ad04a39115c9437387dcbb2ab25b9445abc81418464e82641c7344`。独立生产客户端 Minecraft 1.21.1、NeoForge 21.1.267、Java 21，RTX 3050 Laptop GPU / OpenGL 4.6。精美和极佳各跑一次；兼容性实例为 960×540、5 区块、60 FPS 设置，此数据不是无插桩的 FPS A/B。

| 范围 | 实际通过 |
| --- | ---: |
| ImmediatelyFast / Entity Culling / Particle Rain / 3D Skin Layers / Not Enough Animations | 6 / 4 / 6 / 4 / 6 |
| Cobblemon / Eternal Starlight / Timeless and Classics Zero / Confluence / Oritech | 4 / 6 / 4 / 10 / 6 |
| 10 项单测合计 | **56/56** |
| 全量模组合并 | **58/58** |

单项每次只加载一个目标及其依赖，另加 Host 和探针。累计 11 个验收启动全部正常退出，未记录 GL 错误；组合从启动到退出约 32 分钟。角色模型、竞技场、战斗、仪式、装置交互及截图的详细证据在各场景文件中。

合并首轮保留为失败：服务器成功生成凋灵，截图有血条，但从附魔机固定镜头没有取得足够的实际模型提交。只改测试镜头朝向，使镜头跟踪仍由 AI 控制的凋灵；玩家站位、仪式、战斗、护甲阶段和实际模型提交断言均保留，Host JAR 未改。Oritech 单项重测通过，再重跑全量，精美 / 极佳分别记录 **2,134 / 2,087** 次凋灵提交，两种画质均观察到 **501** 个目标战斗 tick 和护甲阶段。

所测 Confluence 版本的教徒、分身和幻影龙在无 Host 单项对照也使用占位模型；不能据此声明正式模型通过。此外，固定第三方组合的无 Host 独立对照只跑启动和 Oritech 凋灵场景，两种画质正常退出；启动同样记录 Simple Bedrock Model 对 `confluence:rainbow_expiration_ball.particle` 的解析错误（`Unknown variable: speed`）。该特效未通过验证；无 Host 对照不计入 58 个场景。

## 承接原始数据

合并最终轮保存 **217,454** 条世界/HUD 承接样本，丢弃 **0** 条。计量使用 CPU 墙钟，包括实际旧回调和提交。正式采样窗口中，最慢 `total_ns` 为 **110.372 ms**（精美 Destroyer 的 HUD），最慢 `batch_resume_ns` 为 **16.335 ms**（极佳 Destroyer 的世界阶段）。这两项不是纯 JNI 开销或 GPU 时间。

在含 Boss、反应堆、宝可梦、枪械和雨的混合场景，极佳 HUD `batch_resume_ns` 的 P50 / P95 / P99 为 **20.8 / 67.0 / 126.2 µs**，最大 **4.037 ms**。旧构建的约 496 ms 样本出自在不同限帧设置下的组合回归；本轮未复现，但不能证明已消除。

原始证据检查点：`run/release-evidence/candidate-storage-d2cfee2a/compatibility-r02`。`qualification-matrix.json` 核验冻结 JAR、输入和退出状态；`summary.csv` / `summary.json` 为分场景统计，`runs/*-host` 包含截图、动作、逐帧和承接 CSV。未通过的合并首轮完整保留在旁边的 `compatibility` 目录。
