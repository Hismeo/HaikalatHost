# 141 毫秒慢帧与区段首次提交

## 原帧还能确认什么

上轮 `paced/01-fast` 回程第 5708 帧在第 34 步之后约 6.17 毫秒开始，整帧 159.84 毫秒。世界渲染 17.85 毫秒，其他游戏绘制 0.55 毫秒，游戏渲染事件外 141.44 毫秒。该帧没有栈、GPU 时间戳或交换计时，无法事后唯一归因。现有证据最支持交换缓冲时阻塞。

| 同路线取证 | 整帧 ms | 证据 |
| --- | ---: | --- |
| [上轮 detail 第 929 帧](slow-frames.md) | 147.83 | 19 个原生栈样本落在 `glfwSwapBuffers` |
| 旧包 priority / 01-old 第 2376 帧 | 127.84 | 事件外 125.88，其中交换 125.84。世界渲染 1.74，GPU 时间戳跨度 126.43，无重叠 JVM 暂停 |
| 新包 trace 第 4306 帧 | 101.36 | 探针测得交换 96.44，Nsight 的 `SwapBuffers` 为 96.42。8 个 JFR 样本在 `GLFW.glfwSwapBuffers`，无重叠 JVM 暂停 |

## Nsight Systems 与 JFR

[同一帧的调用与 GPU 分组](measurements/reremake/presentation/nsight.csv)来自单独一次诊断。用阶段起始墙钟和第 4306 帧交换对齐，连续匹配 8,064 次交换，用对应返回时间之差的中位数校准时钟。GPU 时间戳与 CPU 时间可重叠。表中 GPU 覆盖只统计 Nsight 记录到的本进程 OpenGL 工作。

- 第 4306 帧交换开始后约 0.70 毫秒，最后一组可见 OpenGL 工作已结束。交换期间累计覆盖 0.68 毫秒。当前权限下 Nsight 禁用了 WDDM 采集，剩余约 96 毫秒无法细分到桌面合成、驱动或调度。这个现象在新版仍能复现。
- 第 4689、5907 帧在 `Minecraft.runTick → glClear` 停留 89.39、69.99 毫秒。第 885 帧在 `GraphicsState.restore → glBindFramebuffer` 停留 108.54 毫秒。三个调用期间本进程的 GPU 工作覆盖都小于 0.04 毫秒。
- 去程第 12 步对应第 1259 帧，整帧 111.69 毫秒，交换 0.16 毫秒。JFR 的 `jdk.FileRead` 记录到渲染线程读取客户端 `extra.jar` 的 30 字节 ZIP 条目头耗时 103.22 毫秒，占整帧 92.4%。[EntityInput.beginLiving](../host-neoforge/src/main/java/com/haikalat/host/minecraft/entity/EntityInput.java#L392) 请求的贴图尚未注册，`TextureManager.getTexture → SimpleTexture.load` 同步读取资源。该帧跨越两个 GL 调用的 GPU 计时组也有 104.48 毫秒，不能据此推断清屏占用 GPU 104 毫秒。
- 同一 JAR 和存档用临时探针复跑，记录到[第 12 步首帧唯一注册的贴图](measurements/reremake/presentation/texture-replay.csv)为 `cow.png`，同样来自 `EntityInput.beginLiving`。复跑注册用时 0.38 毫秒，整帧 8.00 毫秒。原始 JFR 未记录 ZIP 内部路径，贴图名来自复跑推断。首次加载偶发阻塞的底层原因未定。原事件和复跑记录位于本机 `build/reports/presentation/step12/`。
- 第 1671 帧的交换跨度为 20.50 毫秒，重叠 20.32 毫秒的 G1 安全点。个别长交换需要逐帧排查 JVM 暂停。

## 用本机 Nsight Systems 2026.6.1 复核

同一个 `76807096` 客户端和同一探针各跑两趟往返。两次都开 JFR、区段观测和 Windows 线程采样，第一轮另开 OpenGL API 和 GPU 工作跟踪。下表来自[逐段数据](measurements/reremake/presentation/windows.csv)，时间单位为毫秒。每种配置只启动一次，不能据此估算稳定的分析开销。

| 采样 | 总帧数 | 移动帧时 P99 | 移动最长交换 | 到站停留最长交换 | 全程最长帧 |
| --- | ---: | ---: | ---: | ---: | ---: |
| win26，开启 Nsight | 15,147 | 8.96 | 26.78 | 151.09 | 315.36 |
| control26，关闭 Nsight | 18,774 | 7.03 | 3.40 | 1.71 | 24.49 |

**移动和停留要分开看。** 开启 Nsight 时，三次超过 50 毫秒的交换都发生在第四程到站后的停留期。第 14956 帧在 `glClear` 内用时 162.31 毫秒，渲染线程在其中约 158.53 毫秒的采样窗口累计消耗 156.25 毫秒 CPU 时间。随后 `SwapBuffers` 用时 151.08 毫秒，本进程的 OpenGL 工作仅覆盖 0.28 毫秒，14 个 JFR 原生样本落在交换调用，没有重叠的 JVM 安全点。该段采样中渲染线程只累计约 413 万个周期，清屏阶段约 4.18 亿个周期。两次调用的等待特征不同。

移动时第 13551 帧的 `glClear` 耗时 233.10 毫秒，其中约 227.84 毫秒采样窗口内有 171.88 毫秒内核态 CPU 时间。关闭 Nsight 后最长帧重叠了 18.42 毫秒的 G1 安全点。上次未开启 Nsight 的旧包也出现过 125.84 毫秒的交换等待，现有样本无法把原帧归因于分析工具。

[慢帧记录](measurements/reremake/presentation/windows-spikes.csv)按渲染线程 ID 和连续交换序列对齐，15,147 次交换的返回时间残差绝对值 P99 为 2.26 微秒。每约 3.3 毫秒从进程外读取线程周期和 CPU 时间，后者计数粒度约 15.6 毫秒。缺页数是整个 JVM 的增量，包含软缺页，无法据此认定发生磁盘换页。安全点总时间含等待线程到达的时间。空白表示未采集。

本机 `build/reports/presentation/windows/` 保存两份 JFR、`gl.nsys-rep` 和 `timings.zip`。当前账户没有 WDDM 跟踪所需的管理员或 Performance Log Users 权限，GPU 性能计数器也返回权限不足。尚不能区分驱动、系统调度与桌面合成的贡献。

## 区段派发

[调度器](../host-renderer/src/main/java/com/haikalat/host/renderer/terrain/schedule/BuildScheduler.java)按最近每次上传的时间和字节数估算下一批容量。8 线程下，已排空时每帧可派发 16 到 32 个任务，上传积压时回到 16。帧首、帧内两次上传仍共用 1 毫秒预算。邻列到齐后，若至少 4 个区段还没有网格，优先处理最多 3 个，再服务一次常规队列。玩家编辑仍优先。

[同场输入](measurements/reremake/presentation/inputs.csv)与[逐程原始指标](measurements/reremake/presentation/legs.csv)中，正式对照为 `priority`，旧包 `e6c9089d` 和新包 `76807096` 按旧、新、新、旧启动。每次启动走两趟往返，每程 24 步，每 6 tick 移动 16 格。视距 16，1280×720，FANCY，隐藏窗口。每程加载和卸载各 840 列。各方向分别取 4 个单程指标的均值，保留慢帧。首次提交从标脏算到成功提交网格，含邻列等待。各列 P95 不能相加。

| 指标 | 旧去程 | 新去程 | 旧回程 | 新回程 |
| --- | ---: | ---: | ---: | ---: |
| 首次提交 P95（ms） | 92.53 | 82.98 | 29.90 | 23.09 |
| 排队 P95（ms） | 86.66 | 75.70 | 22.97 | 15.84 |
| 首次可调度到采集 P95（ms，收到邻列通知的样本） | 17.03 | 13.01 | — | — |
| 构建 P95（ms） | 1.17 | 1.18 | 0.99 | 0.97 |
| 上传批次 P95（ms） | 0.48 | 0.54 | 0.47 | 0.60 |
| 采集到提交 P95（ms） | 8.67 | 10.26 | 11.99 | 15.61 |
| 移动 FPS | 411.74 | 423.63 | 457.12 | 454.59 |
| 移动 1% Low（FPS） | 102.14 | 101.01 | 116.92 | 119.38 |

**边界**　首次去程两次分别从 116.99 降至 81.17、从 94.12 升至 101.39 毫秒，重复去程均值从 79.51 降至 74.68。排队减少，采集后等待增加。样本不足以证明首次经过稳定恢复到[历史 80.55 毫秒](slow-frames.md)，或 1% Low 稳定提升。

新版两次首次到站的稳定起点均约 1.10 秒，旧版均值 0.13 秒。新版两次在到站后约 0.85 秒的检查点均已达到 1,021 列、944 个区段且队列为空。[探针](../test/live-benchmark/TraversalFixture.java)在候选状态建立后每秒复查，区段数变化或短暂更新会重置起点。独立诊断第 24 步在 122.05 毫秒首次达到 944 个区段且队列为空，之后仍有零星重建。原两轮未逐帧采集队列，无法确认哪一次更新触发重置。

## 复核

- [慢帧](measurements/reremake/presentation/spikes.csv)含每程事件外最长帧、事件外至少 8 毫秒或整帧至少 25 毫秒的移动帧。`dominant` 只对事件外六段排序。`pause_ms` 为重叠的超过 1 毫秒的安全点完整时长，墙钟存在毫秒级误差。
- `compare` 是只调整派发上限的中间实验，旧包第 1206 帧曾在世界渲染中停留 4.45 秒，未查明根因。整组保留，未与最终代码的对照合并。`present` 为旧包 JFR 诊断，`trace` 为新版联合采样，两者均不参与性能均值。
- [探针字段](../test/live-benchmark/README.md)和[调用计数](measurements/reremake/presentation/work.csv)可核对分段与整帧。诊断另开 `--jfr --section-timing`，用 Nsight Systems 2025.5.2 启动该客户端，参数为 `profile --trace=opengl,opengl-annotations --opengl-gpu-workload=true --sample=none --cpuctxsw=none --delay=34`。按 [NVIDIA 的 OpenGL 跟踪说明](https://docs.nvidia.com/nsight-systems/UserGuide/index.html#opengl-trace)，工作组可以覆盖多次 GL 调用。
- 本机 `build/reports/presentation/` 保存 `gl.nsys-rep`、`profile.jfr`、`frames.zip` 和实机核对日志。新旧包每帧均收到十次阶段回调。原版与新版在四个检查点的 36 份画面及深度读回均无差异。
