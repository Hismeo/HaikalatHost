# HaikalatHost

Minecraft 1.21.1 · NeoForge 21.1.215 至 21.1.x · Java 21 · OpenGL 4.6 · Haikalat v0.29.2

客户端渲染模组。保留原版区块烘焙、可见性、透明重排和 NeoForge 事件，在已验证的区间内用 Haikalat 提交地形和后处理。**默认不开启任何渲染钩子**。只把 `build/libs` 里的 Host 模组 JAR 放进客户端 `mods`，不需要另装 Core 或基准工具。

[实现与边界](docs/architecture.md) · [性能和正确性记录](docs/verification.md) · [客户端复现](test/live-benchmark/README.md)

## 选择路径

在启动器的 JVM 参数里添加所需开关，重启后生效。建议先单独测试地形，再逐项开启其他功能。例如：

```text
-Dhaikalathost.terrain=ordered -Dhaikalathost.postGraph=true
```

`-Dhaikalathost.terrain=` 只选一个值：

| 值 | 执行范围 |
| --- | --- |
| `vanilla`（默认） | 不接管地形；无效值也走原版 |
| `solid-direct` | 原版 Solid 着色器，Host 共享 VAO、索引和有序直接绘制 |
| `solid` | Solid 多重间接绘制（MDI） |
| `solid-cull` | Solid MDI 加 Core GPU 视锥剔除，使用实际网格包围盒 |
| `opaque` | Solid、Cutout Mipped、Cutout 各自有序 MDI |
| `ordered` | 在 `opaque` 上增加反向遍历的 Translucent，保留原版透明排序与独立索引更新 |

其余选项也以 `-Dhaikalathost.` 开头，均默认关闭：

| 选项 | 用途和限制 |
| --- | --- |
| `sectionBudget=12` | 实验性。地形模式下每次限制普通异步重建派发，范围 1–128。减少加载尖峰，但新网格可能晚几帧出现。不会拆分已排队的上传。 |
| `postGraph=true` | 按真实 PostPass 实例和附件翻译白名单后处理，包括 Fabulous 透明合成。 |
| `sceneColors=true` | 天空和雾颜色的保序立方采样，减少中间向量。 |
| `linkedSamplers=true` | 对原版资源复用 sampler 名称和链接位置。仍按序读取全部 12 个槽，apply 绑定当次纹理。 |
| `itemQuads=true` | 仅对确认的物品网格和消费者复用亮度、光照输入与法线向量。 |
| `modelParts=true` | 原版模型叶子部件复用临时姿态和顶点向量。不复用访客、自定义 Cube、子树或普通 pushPose 的姿态。 |
| `particleQuads=true` | 仅对原版 Flame、Smoke、EndRod、Dust 粒子复用旋转临时量。 |
| `immediateSort=true` | 复用原版 BufferSource 尾批的临时中心和稳定索引排序，不影响地形重排。检测到 ImmediatelyFast 时停用。 |
| `terrainStats=true` | 每秒输出地形上传、容量、退役、命中、编码、提交和交接数据，关闭世界时汇总。 |
| `diagnostics=true` | 记录后处理、sampler 和即时排序等路径的选择。 |

地形保留原有 VBO，**额外**使用 96 MiB（单层）或 160 MiB（多层）顶点镜像，`ordered` 另用 16 MiB 动态索引，另有共享索引及小型命令缓冲。检测到 Sodium、Embeddium、Rubidium、Iris、Oculus 或 VulkanMod 时让出全部渲染钩子。未知 shader、附件、网格或没有足够镜像空间时允许原版执行。不会拦截任意第三方 raw GL。

## 构建与开发

使用 JDK 21。默认查找同级的 `learnopengl`（Haikalat v0.29.2）和 `HKLBenchmark`。在已经检出目标标签的 Core 工作区构建薄 JAR：

```powershell
git -C ..\learnopengl rev-parse 'v0.29.2^{commit}'
..\learnopengl\gradlew.bat -p ..\learnopengl jar
.\gradlew.bat build
.\gradlew.bat runClient "-Phaikalathost.terrain=ordered" "-Phaikalathost.postGraph=true"
```

ModDev 客户端用 `-Phaikalathost.*` 转交参数；不会写入发布包。可传 `-PhaikalatJar=<file>`、`-PhaikalatApiDir=<dir>` 和 `-PhklBenchmarkDir=<dir>` 指定其他路径。构建校验 Core 版本、修订、许可、回放服务、[API 名单](gradle/haikalat-api.allowlist)及产物隔离。游戏提供 fastutil 8.5.12、LWJGL 与 JOML。

## 性能排查

先用 **HKLBenchmark 自带无头入口** 检查 CPU 热点，只有需要游戏语义、实际 GPU 或整帧回归时才启动客户端。

```powershell
.\gradlew.bat benchmark --args="--list"
.\gradlew.bat benchmarkReplay "-PmcInput=D:\bench\world.hks"
.\gradlew.bat benchmark --args="--preset host-solid-batch --variant resident --forks 1 --warmup 6 --iterations 3 --time-ms 5000 --jfr"
.\gradlew.bat benchmark --args="--preset host-quad-order --ab merge,radix --forks 6 --warmup 6 --iterations 3 --time-ms 5000"
.\gradlew.bat benchmarkApi
```

- `benchmarkReplay` 直接委托上游 `minecraftBenchmark`，使用其既定的六对 JVM 和 HKS 输入（每进程预热 4 × 250 ms）。需要每进程 30 秒预热时，用 `.\gradlew.bat benchmark --args="--preset mc-faces --input D:/bench/world.hks --ab scalar,bitmask --forks 6 --warmup 6 --iterations 3 --time-ms 5000"`。
- `benchmark` 启动 HKLBenchmark 的 JMH runner 和生产 JAR。`host-solid-batch` 包含 `direct/mdi/ordered/resident`，`host-quad-order` 包含 `merge/radix`。上面的 Host 示例每个 fork 预热 30 秒。`--jfr` 诊断和正式配对结果分开看，不要把微基准换算成 FPS。
- `benchmarkApi` 生成仅供独立游戏探针使用的 API。客户端帧测量默认每场景预热至少 30 秒且至少 2,000 帧；正确性回归等待世界、网格及附件就绪，不计 FPS。
