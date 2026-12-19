# reremake 实机回归与性能

对照版本、冻结输入和复测方式见[基线清单](../test/reference/README.md)、[实机回归](../test/live-benchmark/README.md)与 [HKLBenchmark](../test/hkl-benchmark/README.md)。旧版报告见 [remake](remake-performance.md)。

16 区块视距下的实测见 [Nsight、JFR 与区段首次提交](presentation.md)、[移动慢帧定位与修复前后对比](slow-frames.md)和 [reremake 与 Sodium 0.8.15 的往返实测](sodium.md)。

## 移动时的慢帧 · 2026-12-19

原始 411.70 ms 帧中，410.20 ms 在世界渲染。复现时 Nsight 和 JFR 同时捕获了天空提交前的 GL 状态查询等待。原进程没有录制这条调用栈。[逐帧证据和复测](measurements/reremake/frame-stalls/README.md)

保留同线程双缓冲，普通区段集中上传，玩家编辑优先。32 次独立启动，显卡核心 1935–1942 MHz，往返 1% Low 均值从 101.38 升到 105.87 FPS，双缓冲前为 103.46，同包复跑为 105.97。回程帧时 P99 从 6.86 降至 5.81 ms，1% Low 改善还在同包波动内。按相机跨列计时，去程相同新位置的首次提交 P95 从 128.92 降到 119.81 ms。

## 同线程 CPU 双缓冲 · 2026-12-18

[双缓冲、改动前与 Sodium 的同频对照](measurements/reremake/cpu-route/README.md)里，新版去程平均 217.4 FPS，旧版 222.2，Sodium 216.2。去程 1% Low 分别为 65.8、77.0 和 78.8。高频单轮、变频样本和区段诊断分开记录。

## 同线程整帧 · 2026-12-18

[整帧移动对照](client-frame.md#移动对照)使用同一份主包 `ae952653`，两组都由 Host 绘制世界，只切换 `fullFrame`。下方区段加载、旧版和 Sodium 记录使用各节注明的历史构建。

## 世界接管的移动加载 · 2026-12-18

**区块到齐后，Host 更快画出了完整的一步。** 去程这段等待的中位时间从 35.43 变为 24.50 毫秒。把等待区块本身也算进去，中途就绪时间从 104.82 变为 97.87 毫秒。标脏到首次提交的 P95 只缩短了约 3 毫秒，等待相邻列仍占了很长时间。

`travelPool` 用前一版 reremake `ca4c31df` 对照当时的主包 `7daeaf10`。两版都用 README 里的 `fast`，另开诊断、地形统计和 8 个构建线程。未安装 ASM，未开压缩、额外的区段视锥剔除、地形暂存、GPU 粒子和 GPU 天气。本轮没有与 Sodium 或 `remake` 重测。

同一存档、同一探针、FANCY、16 区块视距、1280×720、RTX 3050 Laptop、隐藏窗口。向东走 24 步后返回，每步 16 格，间隔 6 tick。每版分别在首位和末位各运行一次，表中取两轮中位数。每程有 23 个中途位置，150 毫秒达标步数按两轮合计。帧时只取移动区间，网格统计还含到站收尾。样本少而且开启了采集，限于观察变化方向。

| 指标 | 去程前版 | 去程当前 | 回程前版 | 回程当前 |
| --- | ---: | ---: | ---: | ---: |
| 中途 150 毫秒内就绪 | 44/46 | 45/46 | 46/46 | 46/46 |
| 中途就绪 P50，毫秒 | 104.82 | 97.87 | 57.81 | 58.36 |
| 等待相邻列 P95，毫秒 | 74.08 | 73.79 | 0 | 0 |
| 标脏至工作线程开工 P95，毫秒 | 75.03 | 74.61 | 8.12 | 9.32 |
| 采集快照 P95，毫秒 | 0.045 | 0.044 | 0.044 | 0.046 |
| 构建网格 P95，毫秒 | 1.689 | 1.267 | 1.264 | 1.018 |
| 成品等上传 P95，毫秒 | 6.795 | 5.705 | 7.776 | 6.206 |
| 批次上传 P95，毫秒 | 1.213 | 1.221 | 0.995 | 0.982 |
| 标脏至首次提交 P50，毫秒 | 16.69 | 13.35 | 9.10 | 8.49 |
| 标脏至首次提交 P95，毫秒 | 84.40 | 81.41 | 18.68 | 17.94 |
| 构建线程堆分配，MiB | 92.19 | 83.14 | 25.55 | 21.79 |
| FPS | 594.7 | 608.2 | 695.2 | 698.7 |
| 帧时 P95，毫秒 | 4.020 | 3.564 | 2.150 | 2.030 |

同一个区段可以先等邻列再排队。`queue` 已含上述等待，各列的分位数也不一定指向同一个区段。回程的等待相邻列为零，标脏至开工反而慢了 1.20 毫秒，回程首次提交 P95 两轮一好一坏。

- 间接表每进程全量重建从 2,548 次降至 286 次，传输从 52.58 降至 17.47 MiB。当前两次进程分别有 976 和 1,024 份网格在采集当帧发布。
- 往返期间渲染线程每帧堆分配从 74.43 降到 65.58 KiB。每帧仍有 10 次事件，因事件触发的提交从 6.20 变为 6.17 次，普通监听器仍是合并提交的限制。
- 每个进程动态槽累计等待从 7.26 增至 8.15 秒，含预热和停稳。两版均无超时或溢出。当前版地形顶点累计上传约多 2.7%。本组不能单独估计双缓冲的净收益。

[复测命令](../test/live-benchmark/README.md#复现本轮往返) · [输入](measurements/reremake/current/inputs.csv) · [帧与移动](measurements/reremake/current/frames.csv) · [区段阶段](measurements/reremake/current/phases.csv) · [构建线程](measurements/reremake/current/workers.csv) · [渲染线程](measurements/reremake/current/work.csv) · [地形存储](measurements/reremake/current/terrain.csv) · [世界计数](measurements/reremake/current/worlds.csv)

### 数组池与方块构建

调整池容量前，另一组 `travelQuick` 的前版和中间包 `1fbb08e7` 去程分别分配 88.32 和 115.40 MiB。队列已扩大到每线程最多六份，空闲数组原先只按四份保留。当前按容量挑选数组，扩容时也能借用更大的已归还缓冲。两组各自对照同一版 `ca4c31df`，没有在同一轮直接比较两个新包。[中间包参数](measurements/reremake/before-pool/inputs.csv) · [分配](measurements/reremake/before-pool/workers.csv) · [阶段](measurements/reremake/before-pool/phases.csv)

HKLBenchmark 从 HKS 抽取 128 个区段，普通路径与单位面路径输出的全部顶点和连通性相同。每批耗时 20.73 与 11.32 毫秒。两对 JVM 的结果为 `INSUFFICIENT_PAIRS`。测量使用中间构建，两个预设都不启用网格数组交接。[逐轮值](measurements/reremake/build-cube-pairs.csv) · [汇总](measurements/reremake/build-cube-comparison.csv)

## 试验记录

以下是开发过程中逐个改动的配对试验。不同系列使用不同阶段的产物，只在同系列内对照。每个系列各一轮正序和逆序，表中数值取两轮的中位数，达标步数按两轮合计。这些数据只能用于判断方向。

- 本机为 GeForce RTX 3050 Laptop GPU，Minecraft 1.21.1，NeoForge 21.1.267，Java 21。独立进程，隐藏窗口，显示状态 `off`，1280×720，FANCY，视距 16。每次至少预热 14 秒和 2,000 帧。
- [参数及产物哈希](measurements/reremake/pilot/inputs.csv) · [每轮帧时与移动](measurements/reremake/pilot/frames.csv) · [逐程阶段](measurements/reremake/pilot/phases.csv) · [地形存储](measurements/reremake/pilot/terrain.csv)。世界摘要由相对路径及内容哈希排序生成，探针摘要对 ZIP 内条目计算，排除打包时间戳。
- `host` 只启用世界接管与统计。`full` 加上延迟提交、双缓冲、GPU 面过滤、GPU 刚性模型及仅覆盖两个指定平台调试监听器的 ASM 服务。`driven20` 在 `full` 上增加固定层压缩。选项说明见[数据流](streaming.md)。

### 移动加载

`travel14` 向东走 24 步再回到起点，每步 16 格，间隔 6 tick，高度 190。每程的 23 个中途位置用于计算步进指标。按实际移动区间计算帧时，排除端点等待。额外采样会影响性能。

| 版本 | 去程 FPS | 去程 P95 / P99 毫秒 | 去程就绪中位 毫秒 | 150 毫秒内就绪 | 回程 FPS | 回程就绪中位 毫秒 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| remake `1625481` | 379.2 | 5.569 / 26.894 | 163.9 | 14/46 | 505.7 | 60.8 |
| reremake `host` | 449.1 | 6.252 / 9.166 | 117.8 | 43/46 | 531.7 | 58.9 |
| reremake `full` | 581.1 | 5.162 / 8.199 | 117.2 | 43/46 | 684.6 | 59.0 |

注意 `host` 的去程 P95 在这组数据中变差。就绪条件由探针独立判断，要求可见区段没有脏项和未编译项、队列已空、工作缓冲已归还。首次可见以包含网格的第一次成功提交计时，未测显示器实际出光时刻。

### 分项开关

| 系列 | 改动 | 观测 |
| --- | --- | --- |
| `facePair1` | 从 `host` 加 GPU 面过滤 | 固定机位 875.3 → 1020.3 FPS，转向 791.5 → 934.6。再加 GPU 视锥剔除降到 957.4 和 822.0 |
| `mixed5` | 在 ASM、延迟和双缓冲上增加刚性模型 | 混合场景 588.6 → 802.5 FPS，P99 3.180 → 2.438 毫秒 |
| `travel19` | `full` → `driven20` | 两轮累计顶点上传约 704 → 526 MiB，采样峰值顶点容量 406 → 330 MiB，写入约 5,558 → 7,638 次。去程 587.3 → 587.0 FPS |
| `packedPair2` | 同上，静止与转向 | 静止 1121.3 → 1155.2 FPS，转向 1009.0 → 1012.1，尚不足以判断普遍收益 |

`travel19` 的去程中，标脏到首次可见 P95 约 100–105 毫秒，其中等待邻区块 P95 约 88–95 毫秒。捕获、构建、合并上传和首次提交的计数单位不同，不能相加。回程已到达的数据更多，邻区块等待 P95 为零。

### 网格线程与数据复用

`travel33` 每版一次正序、一次逆序。下表按去程和回程分别取两轮中位数。分配量来自 8 个构建线程的 JVM 堆分配计数，包含被取消的作业和到站等待期间的工作。折算值用当程成功发布的网格数作分母。

| 版本 | 分配 MiB 去 / 回 | KiB 每网格 去 / 回 | 构建 P95 毫秒 去 / 回 | 首次可见 P95 毫秒 去 / 回 | FPS 去 / 回 |
| --- | ---: | ---: | ---: | ---: | ---: |
| `prefix` 分层固定池 | 621.4 / 96.8 | 202.4 / 124.1 | 1.845 / 1.266 | 84.57 / 15.91 | 623.1 / 701.4 |
| `prior` 共享空闲预算与容量回落 | 120.8 / 25.5 | 39.4 / 32.6 | 3.282 / 1.317 | 87.90 / 15.27 | 626.1 / 708.0 |
| `full` 再缓存静态组合模型 | 85.1 / 24.2 | 27.7 / 31.0 | 1.742 / 1.427 | 83.10 / 19.24 | 614.5 / 674.6 |

去程累计分配减少约 86%，回程减少约 75%。该组回程 FPS 和首次可见耗时变差，未证明加载提速。去程等待依赖 P95 仍约 76 毫秒。上一组 `travel32` 的两个版本分别对应此处的 `prefix` 和 `prior`，去程分配量从 578.0 降至 118.4 MiB，FPS 从 629.8 降至 611.1。各组按 [JAR 摘要](measurements/reremake/mesh/inputs.csv) 区分，另有[线程计数](measurements/reremake/mesh/workers.csv)、[帧时](measurements/reremake/mesh/frames.csv)及[阶段](measurements/reremake/mesh/phases.csv)。

## CPU 离线验证

HKLBenchmark 使用独立 Java 进程和正反顺序，以下百分比为配对时间比的中位数。耗时按整个样本计量，不能直接换算游戏 FPS。完整输入及命令参见[离线负载](../test/hkl-benchmark/README.md)。

| 负载 | 对数 | 变化 | 判定 |
| --- | ---: | ---: | --- |
| [转向时检查视锥边缘](measurements/reremake/turn-ab-comparison.csv) | 6 | −68.22% | 快于全量扫描。[相同实现对照](measurements/reremake/turn-aa-comparison.csv) 为 −2.68% |
| [连续区段更新复用遍历前段](measurements/reremake/walk-frontier-comparison.csv) | 8 | −12.61% | 快于完整遍历。95% 区间为原耗时的 81.9% 到 95.9% |
| [相同改动下强制全量遍历](measurements/reremake/walk-frontier-full-comparison.csv) | 6 | +16.15% | 差异未定。六对中五对变慢，单独跟踪全量退化 |
| [固定层压缩](measurements/reremake/compact-sparse-comparison.csv) | 8 | +8.57% | 差异未定。额外检查与编码可能增加 CPU 时间 |
| [稳定姿态缓存](measurements/reremake/pose-adaptive-comparison.csv) | 6 | −71.35% | 仅代表模型姿态负载 |
| [持续变换的姿态](measurements/reremake/motion-adaptive-comparison.csv) | 6 | −15.90% | 频繁失效时暂停查表 |
| [更新后的完整遍历](measurements/reremake/walk-corner-full-comparison.csv) | 10 | −21.54% | 改进视线判定后的同一负载。另取 `terrain-sparse` 和 `rays` 两个构建对照 |
| [相同构建下的增量遍历](measurements/reremake/walk-corner-updates-comparison.csv) | 10 | −25.33% | 仅含区段遍历，未计 GPU 时间 |
| [固定层网格数组交接](measurements/reremake/raw-exchange-comparison.csv) | 12 | −10.64% | 95% 区间为原耗时的 88.18% 到 102.08%，差异未定 |
| [按需借用地形数组](measurements/reremake/lazy-exchange-comparison.csv) | 20 | −8.32% | 相同普通顶点输入，构建后归还。95% 区间为原耗时的 87.96% 到 95.10% |
| [缩小遍历更新范围](measurements/reremake/walk-prefix-comparison.csv) | 12 | −0.18% | 与已经能复用前段的版本比较。更新负载差异未定 |
| [同一对构建的转向检查](measurements/reremake/turn-prefix-comparison.csv) | 10 | −10.36% | 120 次固定位置转向，95% 区间为原耗时的 88.07% 到 98.71%。这组不会触发移动重建 |
| [集中归还网格数组](measurements/reremake/build-window-comparison.csv) | 12 | −9.66% | 每 32 个网格归还一次。95% 区间为原耗时的 83.45% 到 100.03%，差异未定 |
