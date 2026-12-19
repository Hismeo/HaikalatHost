# CPU 双缓冲与 Sodium 实机对照

2026-12-18 · 同线程整帧 · HKLBenchmark

**去程 1% Low 仍是短板。** 同频两轮中，新版去程平均 FPS 比旧版低 2.2%，比 Sodium 高 0.6%。去程 1% Low 比旧版低 14.6%，比 Sodium 低 16.5%。没有做同一构建的噪声对照，结果仅用于排查回归。

## 同频往返

`steady` 共 19,220 个移动帧。首轮旧版 → Sodium → 新版，次轮倒序。两轮都开着显示器，移动期间 GPU 核心和显存频率采样分别为 780 和 6000 MHz。每程独立计算，再取两轮算术平均。帧时单位为 ms。

| 配置 | 去程 FPS | 回程 FPS | 去程 1% Low | 回程 1% Low | 去程 P95 | 回程 P95 | 去程 P99 | 回程 P99 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 旧版 | 222.2 | 235.5 | 77.0 | 93.7 | 7.16 | 5.92 | 9.30 | 8.89 |
| CPU 双缓冲 | 217.4 | 236.6 | 65.8 | 96.6 | 7.50 | 5.86 | 10.04 | 8.84 |
| Sodium | 216.2 | 236.1 | 78.8 | 102.7 | 6.79 | 5.90 | 9.10 | 7.71 |

新版去程每轮最慢的 16 帧平均耗时 15.19 ms。其中世界渲染 12.79 ms，换帧 1.24 ms，其他阶段 1.16 ms。这组新版的最长移动帧为 31.50 ms。世界渲染计时包含等待，不能当成 CPU 计算时间。

两轮中，新旧版去程最慢 1% 的帧平均相差 2.20 ms，其中世界渲染区间相差 1.94 ms。含端点停留，旧版每帧因事件交权 6.20 次，新版 6.19 次。采集和绘制拆分后，回调仍然会让 Host 中途提交。

主测使用 Host 自带计数器，去程排队 P95 从 77.42 ms 变为 77.25 ms，构建从 1.12 变为 1.21 ms，成品等上传从 7.31 变为 8.91 ms，批次上传从 0.56 变为 0.59 ms，首次提交从 84.49 变为 85.51 ms。两轮的成品等上传 P95 都上升了。

## 高频单轮

`route/01` 移动期间 GPU 核心采样在 1935–1950 MHz，显存 6000 MHz。依次跑新版、旧版、Sodium，共 17,755 个移动帧。仅一轮，保留全部慢帧。

| 配置 | 去程 FPS | 回程 FPS | 去程 1% Low | 回程 1% Low | 去程 P95 ms | 回程 P95 ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 旧版 | 419.3 | 460.4 | 94.1 | 111.0 | 4.74 | 3.14 |
| CPU 双缓冲 | 344.2 | 463.3 | 31.3 | 119.0 | 6.31 | 3.11 |
| Sodium | 367.7 | 463.4 | 74.4 | 161.0 | 4.73 | 3.25 |

新版去程有 3 帧超过 50 ms。第 1621 帧耗时 163.65 ms，其中换帧占 160.53 ms。第 1529 帧耗时 111.82 ms，其中世界渲染占 111.23 ms。Sodium 第 346 帧耗时 129.14 ms，其中换帧占 128.83 ms。三帧都未找到重叠的 GC 暂停。换帧耗时只说明调用返回得晚，无法据此区分驱动、桌面合成和线程调度。

`route/02` 倒序时，Sodium 和旧版仍在 1935–1950 MHz，新版降至 780 MHz。新版去程 GPU 时间中位数从 1.27 ms 变到 2.93 ms。这一轮单列在原始记录中。

## 区段加载

`sections/02` 另开可见区段检查，先跑新版，再跑旧版。两者 GPU 均为 780 MHz。下表单位为 ms。

| 指标 | 去程旧版 | 去程新版 | 回程旧版 | 回程新版 |
| --- | ---: | ---: | ---: | ---: |
| 中途就绪 P50 | 112.79 | 114.19 | 59.61 | 60.54 |
| 标脏至工作线程开工 P95 | 73.33 | 76.76 | 17.65 | 18.91 |
| 其中等待相邻区块 P95 | 72.26 | 76.23 | 0 | 0 |
| 网格构建 P95 | 1.26 | 1.12 | 0.97 | 0.98 |
| 成品等上传 P95 | 8.22 | 7.25 | 11.35 | 6.86 |
| 批次上传 P95 | 0.54 | 0.57 | 0.60 | 0.65 |
| 标脏到首次提交 P95 | 80.02 | 83.24 | 27.05 | 26.76 |

每程 23 个中途点，两版均在 150 ms 内全部就绪。就绪从到达该位置的首帧算起，要求区块到齐，待建和待上传队列为空，工作线程空闲，可见区段无脏项或未编译项。采样间隔中位数约 12 ms，无法分辨约 1 ms 的差距。

首次提交从 Host 记录标脏开始，到含该网格的首次成功提交为止。新版通常在下一次采集时处理通知，计时未含通知在 CPU 页中等待的时间。区段计数包含到站收尾，各列分位数不可相加。

`sections/01` 新版采样期间发生降频，单独保留。第 743 帧共 411.70 ms，世界渲染占 410.20 ms，缺少该帧 GPU 采样。第 2696 帧共 211.64 ms，世界渲染占 210.80 ms，GPU 时间戳跨度为 2.58 ms。两帧均无重叠的 GC 暂停。没有同步调用栈，无法定位到具体函数。

## 复测与数据

- Minecraft 1.21.1，NeoForge 21.1.267，Java 21，RTX 3050 Laptop GPU。隐藏窗口，1280×720，FANCY，视距和模拟距离均为 16，关闭垂直同步和帧率限制。每个进程用冻结存档的独立副本，预热至少 30 秒和 2,000 帧。
- 旧版为 `0c29f06`，主包 `ba34469a`。新版 `5939538e` 同时包含 CPU 双缓冲、采集拆分和换帧改造，不含并行开发的区段调度改动。两版均启用整帧接管、世界延迟提交、GPU 双槽、面筛选和 GPU 模型，8 个构建线程。Sodium 0.8.15 单装，10 个构建线程。两版 Host 的 GL 同步调试均关，Sodium 默认开。
- 使用 `test/live-benchmark/run.py` 的 HKLBenchmark 客户端探针。向东 24 步再返回，每 6 tick 走 16 格，高度 190，每程加载和卸载各 840 列，终点均有 1,021 列。FPS 和 1% Low 只取移动帧。1% Low 用最慢 1% 帧的平均帧时换算成 FPS，帧数向上取整。GPU 时间戳每 8 帧取一次。用起始墙钟和帧间隔估算与 GC 的重合，所有进程的结束时刻误差均小于 1.3 ms。GPU、GC 和 CPU 计时可重叠。
- GPU 频率每秒采一次。按整个轮次的移动区间分组，保留每一帧。低频组所有样点均为 780 MHz。高频组要求 1800–2100 MHz 且极差不超过 90 MHz。两组显存都要求 6000 MHz。未配齐的轮次标记为 `unmatched`。分组规则在首轮发现降频后、补跑开始前确定。
- [输入和包哈希](inputs.csv) · [运行顺序](cycles.csv) · [实测频率](clocks.csv) · [逐程帧时](frames.csv) · [最长帧及所有 ≥20 ms 的移动帧](spikes.csv) · [渲染线程和回调](work.csv) · [区段阶段](phases.csv) · [每个中途点](waypoints.csv)

### 补测命令

在工程根目录运行。把 `$world`、`$previous`、`$cpu`、`$sodium` 设为同一份冻结存档、旧版、新版和 Sodium 的路径。分别使用独立输出目录。

```powershell
$common = @('--world',$world,'--compact','--hidden','--no-vram','--allow-unfocused','--require-gl46',
  '--host-property','optimized=true','--host-property','experimental.deferredWorld=true',
  '--host-property','experimental.doubleBuffer=true','--host-property','experimental.gpuFaces=true',
  '--host-property','experimental.gpuModels=true','--graphics','FANCY','--width','1280','--height','720',
  '--distance','16','--traverse','--travel-steps','24','--travel-legs','2','--travel-interval-ticks','6',
  '--travel-step-blocks','16','--travel-altitude','190','--yaw','-90','--warmup','30',
  '--warmup-frames','2000','--seconds','10','--timeout','360','--repeats','2','--matched-orders','1')
python -B test/live-benchmark/run.py @common --out run/steady --sodium $sodium `
  --variant "previous=$previous" --variant sodium=sodium --variant "cpu=$cpu"
if ($LASTEXITCODE) { throw 'Frame measurement failed' }
python -B test/live-benchmark/run.py @common --out run/sections --section-timing `
  --variant "previous=$previous" --variant "cpu=$cpu"
if ($LASTEXITCODE) { throw 'Section measurement failed' }
python -B test/live-benchmark/export_results.py run/steady run/sections --require-owners --out run/frame-results
```

另用 `nvidia-smi --query-gpu=timestamp,pstate,clocks.current.graphics,clocks.current.memory,utilization.gpu,temperature.gpu,power.draw --format=csv,nounits -l 1` 在整个采样期间记录频率。对照各进程的 `traverse.start_epoch_ms`、`route-legs.csv` 和帧间隔分离移动与停留。启动器的 `--matched-orders` 只校验显示器状态和运行顺序，频率需另行核对。
