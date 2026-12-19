# Host 的 HKLBenchmark 预设

Java 21，独立的 JMH 子进程。每次操作完成下表中的一整批工作。没有游戏进程和 GL 上下文，结果不能直接换算为 FPS。

| 预设 | 每批工作 | 结果检查 |
| --- | --- | --- |
| `host-turn` | 半径 16 的开放空间，连续转动视角 120 次 | 用全量视锥判断复核可见区段和顺序 |
| `host-walk` | 在 HKS1 掩码上方生成天空，连续 24 帧遍历。默认强制全量，`updates` 每帧改变五个区段的连通性 | 每帧逐行校验可见顺序和入口位。原始输入不含坐标，路线由测试生成 |
| `host-flood` | 计算需要洪泛的非平凡区段的六面连通性 | 对照独立参考遍历 |
| `host-build` | 等距抽取最多 128 段，按立方体、空气边界、渐变天光与环境光遮蔽生成顶点 | 由邻接关系独立计算面数和连通性。`cube` 使用调色板标志、封闭面过滤和预计算的单位面角序，计时前与普通路径逐字比较 128 段的全部顶点和连通性。`compact` 还要求每个非空层都能无损压缩。`exchange` 用同一份普通顶点输入，在结果校验后归还借用的数组。`window` 每 32 段集中归还一次，模拟八个构建线程的最大在途数。预设仍然串行，未计并发争用和实际上传 |
| `host-pose` | 1,024 个部件反复使用 16 种方向，平移、颜色、光照独立 | 检查姿态、颜色和六个方向的光照字 |
| `host-motion` | 1,024 个部件的方向各异，含镜像和非均匀缩放 | 同上，用于检查快速改变姿态时的额外开销 |

## 在项目根目录运行

相邻的 `../HKLBenchmark` 工程提供 JMH。其他位置用 `-PhklBenchmarkDir=<dir>`。本轮使用修订 `d8f2f26053dcb95ff54665384c4327fd065a36cd`。发行包内的 API 可编译预设，跑 JMH 还需要完整的 HKLBenchmark 工程。

```powershell
.\gradlew.bat hostBenchmark "-PbenchmarkPreset=host-turn"
.\gradlew.bat hostBenchmark "-PbenchmarkPreset=host-motion"

$data = "../HKLBenchmark/reports/datasets/cold16.hks"
Get-FileHash -Algorithm SHA256 -LiteralPath $data
.\gradlew.bat hostBenchmark "-PbenchmarkPreset=host-flood" "-PbenchmarkInput=$data"
.\gradlew.bat hostBenchmark "-PbenchmarkPreset=host-walk" "-PbenchmarkInput=$data"
.\gradlew.bat hostBenchmark "-PbenchmarkPreset=host-walk" "-PbenchmarkInput=$data" "-PbenchmarkVariantA=updates"
.\gradlew.bat hostBenchmark "-PbenchmarkPreset=host-build" "-PbenchmarkInput=$data" "-PbenchmarkVariantB=cube"
.\gradlew.bat hostBenchmark "-PbenchmarkPreset=host-build" "-PbenchmarkInput=$data" "-PbenchmarkVariantB=compact"
.\gradlew.bat hostBenchmark "-PbenchmarkPreset=host-build" "-PbenchmarkInput=$data" "-PbenchmarkVariantB=exchange" "-PbenchmarkForks=20" "-PbenchmarkMillis=650"
```

本轮 `cold16.hks` 的 SHA-256 为 `7d199ba9dc8a0855f819cd830f82cdf55903e396150ea3ff026ef8e2cbc67fd1`。共 55,867 段，其中 36,128 段实际洪泛，校验值 `4223399720169911271`。构建样本 128 段，原格式 22,112,384 字节，校验值 `8918796501599581292`。文件只提供占用掩码。实际材质、邻块到达、模组和上传成本由[客户端测试](../live-benchmark/README.md)覆盖。

本轮 `cube` 对照使用两对短测，在上面的命令后追加 `"-PbenchmarkForks=2" "-PbenchmarkMillis=300"`。[两轮原始值](../../docs/measurements/reremake/build-cube-pairs.csv)的 B/A 为 0.528 和 0.565。[汇总](../../docs/measurements/reremake/build-cube-comparison.csv)为 `INSUFFICIENT_PAIRS`，只用于定位构建开销。

## 对比两个构建

```powershell
.\gradlew.bat :host-renderer:jar
$a = "run/baseline/host-renderer.jar"
$b = "host-renderer/build/libs/host-renderer-1.0-alpha.jar"
.\gradlew.bat hostBenchmark "-PbenchmarkPreset=host-turn" "-PbenchmarkA=$a" "-PbenchmarkB=$b" "-PbenchmarkForks=10" "-PbenchmarkMillis=500"
```

要检查批量归还，对两个实现使用相同的 `window` 输入。要检查边界修复，两个实现都需要支持 `BorderInput`。用 `border` 让每段先缺东侧邻列，再补入空气。每次操作最多处理 128 段，每 32 段归还一次首建用的数组。校验修复前后的顶点字节数和连通性。这组只测 CPU 构建和修复，真实邻列改变几何的情况由渲染器测试覆盖。

```powershell
.\gradlew.bat hostBenchmark "-PbenchmarkPreset=host-build" "-PbenchmarkInput=$data" "-PbenchmarkA=$a" "-PbenchmarkB=$b" "-PbenchmarkVariantA=window" "-PbenchmarkVariantB=window" "-PbenchmarkForks=12" "-PbenchmarkMillis=500"
.\gradlew.bat hostBenchmark "-PbenchmarkPreset=host-build" "-PbenchmarkInput=$data" "-PbenchmarkA=$a" "-PbenchmarkB=$b" "-PbenchmarkVariantA=border" "-PbenchmarkVariantB=border" "-PbenchmarkForks=8" "-PbenchmarkWarmup=5" "-PbenchmarkIterations=7"
```

`$a` 指向之前单独保存的 renderer JAR。先让 A 和 B 指向同一文件，检查噪声。两个构建都要实现该预设用到的 API。比较同一构建的不同实现时，省略 JAR 参数，指定 `-PbenchmarkVariantA=default` 和 `-PbenchmarkVariantB=compact`。

单组默认 2 个 fork，成对默认 6 对，配对数量须为偶数。默认每个进程预热 4 次、测量 6 次，每次 250 毫秒。可用 `benchmarkWarmup`、`benchmarkIterations` 和 `benchmarkMillis` 调整。结果放在 `build/reports/hkl/`。查看输入、JAR 哈希、AB/BA 顺序和区间。`B/A` 小于 1 表示 B 耗时较少。`INCONCLUSIVE` 不支持加速结论。
