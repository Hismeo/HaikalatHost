# reremake 与 Sodium 的往返实测

2026-12-18，提交 `0b4837a`，Minecraft 1.21.1，NeoForge 21.1.267，Java 21，RTX 3050 Laptop，OpenGL 4.6。显示器亮屏，游戏使用隐藏窗口。1280×720，FANCY，视距和模拟距离均为 16，不限帧，关闭垂直同步。关屏期间的历史数据未参与本次比较。

- `host` 只开启 `optimized`。`fast` 使用同一份主包，另开延迟提交、双缓冲、GPU 面过滤和 GPU 模型。这两组都没有安装 ASM 或 Sodium。
- `sodium` 只装 Sodium 0.8.15 和同一探针。两边均由渲染器自行选择工作线程，Host 实际为 8 个，Sodium 为 10 个。两边 GL No Error 都未启用，Sodium 的同步调试标志开启，Host 关闭。
- 每次用相同冻结存档的独立副本，预热至少 14 秒且不少于 2,000 帧。第一轮 `fast → host → sodium`，第二轮反向。每程 24 步，每步 16 格，间隔 6 tick。每个终点均载入 1,021 个区块，每程新增和卸载各 840 个。不同渲染器的可见区段计数口径不同。

## 移动期间

每个进程分别统计去程和回程，表中取两轮的算术平均值。只取移动帧，排除到站等待和三秒停稳检查。1% Low 将最慢 1% 帧的平均帧时换算为 FPS。每组仅两轮，保留所有慢帧。

| 配置 | 去程 FPS | 回程 FPS | 去程 P95 毫秒 | 回程 P95 毫秒 | 去程 1% Low | 回程 1% Low |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Host 基础 | 243.7 | 353.8 | 11.446 | 4.522 | 57.4 | 92.0 |
| Host 优化 | 321.5 | 404.6 | 8.686 | 4.078 | 60.8 | 68.4 |
| Sodium | 397.4 | 442.6 | 4.204 | 3.549 | 113.1 | 132.3 |

两轮共 30,460 个移动帧，GPU 抽样 3,809 次。按表中两轮平均 FPS 计算，Host 优化组去程比 Sodium 低 **19.1%**，回程低 **8.6%**。`compare_frames.py` 的 `paired` 列按每对结果的比值取几何平均，两者统计方式不同。

| 轮次 | Host 基础 去 / 回 FPS | Host 优化 去 / 回 FPS | Sodium 去 / 回 FPS |
| --- | ---: | ---: | ---: |
| 首轮 | 347.2 / 369.7 | 409.0 / 437.8 | 393.4 / 431.8 |
| 倒序 | 140.1 / 337.8 | 234.0 / 371.5 | 401.4 / 453.4 |

首轮 Host 优化组两程的平均 FPS 略高于 Sodium，倒序时均落后。两轮中，Sodium 每程的 1% Low 都更高。首轮 Host 优化组回程的最长帧为 103.01 毫秒，其中渲染调用占 2.00 毫秒。倒序时，Host 优化组去程的 GPU 采样 P95 从 3.64 增至 8.05 毫秒。这两处都值得继续查，当前数据无法确定原因。

## 单独复核

看到两轮的平均 FPS 排名互换后，又按 `fast → sodium` 跑了一次。沿用相同世界、探针和 JAR，去掉基础组和 `--matched-orders 1`，改用 `--repeats 1`，存到独立目录。[这次数据](measurements/reremake/sodium/recheck.csv)单列，避免增加首轮顺序的权重。

| 配置 | 去程 FPS | 回程 FPS | 去程 1% Low | 回程 1% Low | 去程最长帧（毫秒） |
| --- | ---: | ---: | ---: | ---: | ---: |
| Host 优化 | 400.3 | 452.7 | 56.7 | 118.5 | 173.1 |
| Sodium | 392.5 | 452.2 | 117.0 | 149.8 | 25.1 |

复核时平均 FPS 接近，Host 优化组的 1% Low 仍然偏低。去程第 1034 帧耗时 173.10 毫秒，其中 `renderLevel` 占 172.54 毫秒。该帧没有 GPU 采样，无法区分 CPU 工作和 GPU 等待。

## 时间花在哪

| 配置 | 去程 renderLevel P50 | 回程 renderLevel P50 | 去程 GPU P50 | 回程 GPU P50 | 去程渲染外平均 | 回程渲染外平均 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Host 基础 | 2.987 | 2.045 | 2.532 | 1.669 | 0.807 | 0.385 |
| Host 优化 | 1.840 | 1.652 | 1.329 | 1.266 | 0.527 | 0.408 |
| Sodium | 0.348 | 0.250 | 1.033 | 1.028 | 1.796 | 1.773 |

单位为毫秒。渲染外时间用帧间隔减去整次渲染调用测得。`renderLevel` 耗时包含等待，GPU 采样和 CPU 计时可以重叠。比较整帧时不能直接相加，也不能将 `renderLevel` 差值当作可节省的 CPU 时间。

到站后，Host 优化组去程的稳定窗口平均从 119 毫秒开始，Sodium 从 1,088 毫秒开始。回程分别为 81 和 66 毫秒。探针按秒确认就绪状态和计数连续三秒稳定，再回溯窗口起点。两边的就绪判断和区段计数不同，这项数据不能用来推算区块首次可见速度。

## 复测

按[客户端准备](../test/live-benchmark/README.md#准备)设置 `$world`、`$run` 和 `$hostJar`。Sodium 使用[基线清单](../test/reference/README.md)中的独立 JAR。客户端探针调用 HKLBenchmark 的 `FrameSeries` 记录帧号、时间与 GPU 查询状态。测帧期间未打开 JFR 或区段扫描，Sodium 不走 Host 和原版的网格队列。

```powershell
$sodium = 'build/world/sodium-neoforge-0.8.15.jar'
$out = 'run/sodiumRoute-0b4837a'
python -B $run --world $world --out $out --compact --hidden --no-vram --allow-unfocused --require-gl46 `
  --sodium $sodium --variant "fast=$hostJar" --variant "host=$hostJar" --variant sodium=sodium `
  --host-property optimized=true --variant-property fast:experimental.deferredWorld=true `
  --variant-property fast:experimental.doubleBuffer=true --variant-property fast:experimental.gpuFaces=true `
  --variant-property fast:experimental.gpuModels=true --repeats 2 --matched-orders 1 `
  --graphics FANCY --width 1280 --height 720 --distance 16 --traverse --travel-steps 24 --travel-legs 2 `
  --travel-interval-ticks 6 --travel-step-blocks 16 --travel-altitude 190 --yaw -90 `
  --warmup 14 --warmup-frames 2000 --seconds 10 --timeout 360
if ($LASTEXITCODE) { throw 'Client measurement failed' }
python -B test/live-benchmark/export_results.py $out --out run/sodium-export --require-owners
python -B test/live-benchmark/compare_frames.py $out sodium fast --breakdown
python -B test/live-benchmark/compare_frames.py $out sodium host --breakdown
```

[运行顺序和输入哈希](measurements/reremake/sodium/inputs.csv) · [分程帧时](measurements/reremake/sodium/frames.csv) · [移动帧和端点明细](measurements/reremake/sodium/travel.csv) · [包含端点的线程与回调计数](measurements/reremake/sodium/work.csv)
