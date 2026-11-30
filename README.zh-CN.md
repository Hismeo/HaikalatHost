# Haikalat Host

[English](README.md) | 简体中文

**1.0-alpha** · Minecraft **1.21.1** · NeoForge **21.1.215** · Java **21**

Haikalat Host 是把 Haikalat 接入 Minecraft 客户端的渲染优化模组。它沿用原版的区段网格、可见列表和材质，把兼容的地形绘制合批，减少渲染线程逐区段上传偏移、绑定缓冲和发起绘制的开销。 [Haikalat 上游仓库](https://github.com/KLjiana/haikalat)

## 安装与配置

- 将 `mc1.21.1-neoforge` JAR 放进**客户端** `mods`。它内置 Haikalat Core **0.28.2**，不必另装 Core。使用 Minecraft 1.21.1、Java 21 和 NeoForge 21.1.215 或更高的 21.1 系列版本。服务器不需要安装。
- Native 路径要求满足 Core 能力检查的 **OpenGL 4.6 core** 上下文。未满足条件时保留原版渲染，并把原因写入日志。排查问题时，也可用 `-Dhaikalathost.disableNativeRendering=true` 强制使用原版路径。
- **不要与 Sodium 同时安装。**加载器会拦截这个组合；性能对比中的 Sodium 启动于单独实例。
- 在 **模组 → Haikalat Host → 配置** 或 `config/haikalathost-client.toml` 中可切换地形选项，修改后需要重启；`-Dhaikalathost.*` 地形参数优先于配置文件。`directUpload` 依赖 `sharedLayout`；`sourceReuse` 依赖 `multiDraw`（后者也依赖 `sharedLayout`）。

## 客户端实测

[发行版验收记录](docs/release-qualification.zh-CN.md)按 JAR 哈希归档各轮测试。下面的历史基准使用较早的 `1.0-alpha` 构建，不是本轮发行候选。原版渲染、Sodium `0.6.13` 和 Host 使用同一份单人存档。测试主机使用 Core i7-12650H 和 RTX 3050 Laptop GPU，分辨率为 1280 × 720，渲染距离和模拟距离均为 32 区块。每种渲染方案跑一轮，固定镜头和原地转一圈各采样 17 秒。

![原版、Sodium 和 Haikalat Host 在固定镜头与原地转镜头时的平均 FPS 和中位帧时间（P50）条形图](docs/benchmarks/2026-11-23/renderer-comparison.png)

- **平均帧率（FPS）** 衡量整段采样的出帧速度，等于有效帧数除以采样时长（秒）。数值越高，每秒输出的帧越多。
- **P50 帧时间** 是帧间隔的中位数，单位为毫秒。约一半的帧间隔不超过这个值。P50 越低，典型的帧间隔越短。

| 镜头 | 渲染方案 | 平均 FPS ↑ | P50 帧时间 ↓ | P95 帧时间 ↓ | P99 帧时间 ↓ |
| --- | --- | ---: | ---: | ---: | ---: |
| 固定 | 原版 | 28.05 | 34.37 ms | 42.52 ms | 52.64 ms |
| 固定 | Sodium | 357.41 | 2.62 ms | 4.30 ms | 5.29 ms |
| 固定 | Host | **430.78** | **2.20 ms** | **3.46 ms** | **4.31 ms** |
| 转动 | 原版 | 25.78 | 37.51 ms | 50.53 ms | 55.66 ms |
| 转动 | Sodium | 328.95 | 2.85 ms | **4.93 ms** | **6.34 ms** |
| 转动 | Host | **373.99** | **2.30 ms** | 5.26 ms | 7.82 ms |

本轮固定和转动镜头下，Host 的平均帧率最高、中位帧时间最短。转镜头时，Sodium 的 P95 和 P99 更短。

**P95** 和 **P99** 分别是第 95 和第 99 百分位，约有 5% 和 1% 的帧间隔超过对应的值。两项都是越低越好。

帧时间取相邻两次窗口交换结束的间隔，剔除跨采样边界的帧。合并两个场景计算后，渲染线程的每帧 CPU 时间为原版 **34.440 ms**、Sodium **2.765 ms**、Host **2.168 ms**。

基准数据与测试设置见 `docs/benchmarks/2026-11-23/`。

## 渲染优化

- **地形合批**使用 MixinExtras 接入 `solid`、`cutout_mipped`、`cutout` 和 `translucent` 四个原版图层。兼容的区段通过共享顶点和索引缓冲执行间接多重绘制，提交计划可以跨帧复用。网格逐字节相同且满足条件的小型不透明批次可以交给 Haikalat 的 `InstancedMeshBatch` 一次绘制。
- **区块上传**只在已建立布局的原版区段更新时跳过临时 VAO 绑定。已确认分配成功的源缓冲可在限定额外容量内复用，减少复制前的同步大小查询。初次建立布局、共享索引扩容和无法确认的缓冲保留原有路径。
- **有序回退**在无法缓存某个区段时先提交前面的间接批次，再以共享 VAO 绘制该区段，然后接上剩余批次。半透明继续沿用原版区段顺序和区段内排序索引。资源包替换地形着色器，或运行时重编译后的着色器缺少 Host 合批输入时，对应图层走原版提交。
- **跳过空图层和视锥外的云**。Host 在编译阶段记录区段的非空图层，每帧按原版可见顺序构建逐层列表。原版云网格完全离开视锥时跳过提交。
- **帧合成**在 Haikalat RenderGraph 中执行 Minecraft 的场景和 UI 绘制，接管原版后处理的提交和主目标的全屏呈现。

较早的 `d2cfee2a` 在[32 区块对照](docs/benchmarks/2026-11-29/fancy32-d2cfee2a.zh-CN.md)和[冷区块移动对照](docs/benchmarks/2026-11-29/cold16-d2cfee2a.zh-CN.md)中明显快于原版，但对更早的 Host 没有一致的平均帧率或长尾改善。候选 `2dec3ad7` 的冷移动 P99、剩余天空尖峰和单独复测的兼容性结果见[上传优化报告](docs/benchmarks/2026-11-29/renderlevel-upload-optimization.zh-CN.md)。

## 兼容性与已知限制

- 发布前复测基线为 ImmediatelyFast、Entity Culling、Particle Rain、3D Skin Layers、Not Enough Animations、Cobblemon、Eternal Starlight、Timeless and Classics Zero、Confluence、Oritech。每次只加载一个目标及其依赖，单项通过后再合并；旧构建的实测结果不代表新构建已经通过。
- 所测 Confluence 版本的教徒、分身和幻影龙在不装 Host 时也是占位模型。已有战斗、仪式和占位渲染证据，不能据此确认正式模型。固定模组合并时，Simple Bedrock Model 对 `confluence:rainbow_expiration_ball.particle` 的解析错误在有无 Host 时都出现；该特效未通过验证。
- 间接绘制在原版 VBO 之外持有缓存副本。显存紧张可关掉 `multiDraw`；仍遇到渲染异常可关掉 `sharedLayout` 并附上客户端日志、显卡/驱动、画质及模组列表。
- [发行版验收记录](docs/release-qualification.zh-CN.md) 区分已测和待测项目，[HUD 尾批复测](docs/benchmarks/2026-11-29/notes.zh-CN.md) 单独记录承接开销，不等同于整帧加速。

## 模组绘制接口

`RenderStage.AFTER_PARTICLES` 在 NeoForge 的世界粒子事件结束后执行，使用进入事件时的视图、绘制 FBO 和视口。极佳画质下，这个 FBO 带有粒子颜色目标和从主场景复制的深度。`RenderStage.HUD` 接在 `RenderGuiEvent.Post` 后，使用当时的正交投影。只有注册了 Host 回调的阶段才进行交接。 使用这些回调前可检查 `RenderStage.isAvailable()`；原版回退模式不执行 Host 阶段，集成模组应保留自己的原版绘制路径。

```java
RenderStage.AFTER_PARTICLES.register(context -> {
    Vec3 offset = worldPosition.subtract(context.view().origin());
    model.translation((float) offset.x, (float) offset.y, (float) offset.z);
    context.draw(mesh, shader, model, BlendMode.ALPHA, true);
});
```

同一 Pass 的回调共享只读 `RenderView`。着色器按 `ProjMat * ViewMat * ModelMat` 变换顶点。提交时 Host 将模型矩阵的 16 个浮点值复制到 CPU 帧数据区，调用方可立即复用矩阵。同一帧内的多个 draw 和 Pass 可共用一次 `context.snapshotModel(model)` 返回的句柄。`register` 返回的句柄可用于注销回调。

交接时，Blaze3D 先提交该阶段共享缓冲中的前序批次，执行原事件，再用消费时的矩阵提交监听器留下的批次。模组自建的缓冲由其所有者在对应阶段提交。Host 回调可通过 `context.externalGl(...)` 插入原生 GL 绘制，前序 draw 会先执行。自定义阴影管线由其所有者在阴影目标有效时调用 `RenderStage.SHADOW.render(view, target)`，传入光源视图、FBO 和视口。

## 地形提交开销

离屏基准在同一个 OpenGL 上下文中，将 512 个预烘焙地形区段渲染到 640 × 360 的帧缓冲区。每条路径预热 120 帧，每轮采样 200 帧，四轮测试轮换执行顺序。三条路径每帧均提交 **16,384 个三角形**，RGBA 和深度一致性校验均通过。

| 提交路径 | 提交墙钟 ms/帧 ↓ | 等待批次完成后 ms/帧 ↓ |
| --- | ---: | ---: |
| 原版逐区段绘制 | 0.1643 | 0.1654 |
| Host 共享 VAO 逐区段绘制 | 0.1665 | 0.1673 |
| Host 间接多重绘制 | **0.0366** | **0.0505** |

本场景中，间接多重绘制把等待完成后的耗时降低约 **69.5%**。共享 VAO 路径仍逐区段绘制，耗时与原版接近。计时在网格上传后开始，提交时间包含驱动等待，完成时间在每批末用 `glFinish` 计入 GPU 完成。

场景中的批处理要维护原版 VBO 的 GPU 副本。默认顶点缓存按需增长到 **256 MiB**，排序索引缓存上限 **24 MiB**。网格重建、区段重用和卸载会使旧副本失效，约两秒未参与批量提交的副本会释放缓存空间。两次开发期诊断使用同一存档和 256 MiB 顶点预算。固定镜头阶段的区段绘制回退率为零。转动阶段有 **4.02%–4.47%** 的区段绘制因顶点缓存碎片回退，涉及 **29.19%–34.74%** 的批次。

## 从源码构建

使用 JDK 21，并先将精确版本的 `com.kaleblangley:haikalat:0.28.2` 安装到本地 Maven 仓库；Host 不会从公共镜像下载 Core。执行 `./gradlew jar`（Windows 用 `.\gradlew.bat jar`），客户端 JAR 生成在 `build/libs`。JAR 内置 Core，不打包测试探针或第三方内容模组。[测试说明](test/README.md)包含离屏、生命周期和独立客户端验证步骤。
