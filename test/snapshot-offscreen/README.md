# Minecraft 26.4 Snapshot 10 离屏基准

这是独立的 Fabric 客户端模组，使用 Java 25 和 Fabric Loader 0.20.1。基准在主菜单加载完成后执行。它用 Minecraft 的 `SectionBufferBuilder` 烘焙区段，再用原版 `ChunkSectionsToRender.DrawSeparate` 和 `SOLID` 着色器将网格绘制到独立的 RGBA8 与 D32 渲染目标。

从 HaikalatHost 的项目根目录执行，`JAVA_HOME` 指向 Java 25。两个命令使用各自的运行目录并验证 Minecraft 实际启用的后端。

```powershell
.\gradlew.bat -p test/snapshot-offscreen runClient -Pbackend=opengl
.\gradlew.bat -p test/snapshot-offscreen runClient -Pbackend=vulkan
```

默认分辨率为 640×360，绘制 512 个区段，每区段 16 个四边形，共 16,384 个三角形。预热至少 120 帧且持续至少 2 秒。预热后测 4 轮，每轮 200 帧，每 16 帧等一次 GPU fence。可用 `-Pwidth`、`-Pheight`、`-Psections`、`-PquadsPerSide`、`-Pwarmup`、`-PwarmupMs`、`-Pframes`、`-Prounds` 和 `-Pbatch` 覆盖默认值。

`build/runs/<backend>/benchmark-results` 保存以下数据。

- `frames.csv` 保存每次绘制的 CPU 提交墙钟时间和 GPU 时间戳差值，单位为纳秒。CPU 提交时间包含编码、驱动调用及 `submit()` 内部的等待。
- `rounds.csv` 保存每轮的平均值、P50、P95、P99，以及分批等待 GPU 完成后的平均墙钟时间，单位为毫秒。
- `run.properties` 记录设备、驱动、工作量和颜色／深度回读校验。哈希以行方向归一化，可在两个后端之间核对相同图像。该文件在采样完成后写入。

计时覆盖离屏清屏和原版不透明地形绘制。网格烘焙、静态上传、着色器编译与像素回读都在正式采样前完成。窗口交换在采样循环外执行。

用 `gradlew.bat -p test/snapshot-offscreen build` 可单独打包模组。JAR 位于本项目的 `build/libs`，可以放入 26.4 Snapshot 10 的 Fabric 实例。在实例 JVM 参数里添加 `-Dsnapshotbench.offscreen=true` 来启用，需自动退出时再加 `-Dsnapshotbench.exit=true`。结果写入实例目录下的 `benchmark-results`。
