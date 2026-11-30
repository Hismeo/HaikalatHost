# Spark 热点排名：LevelRenderer.renderLevel

只取 **`Render thread → net.minecraft.client.renderer.LevelRenderer.renderLevel`**。不包含外层 `GameRenderer.renderLevel` 的其它路径，也不把 `MinecraftFramePipeline` 或 `RenderGraph` 的父节点再次计入。使用 **Host `d2cfee2a`、16 区块冷移动**的两份 Spark 1.10.124 已冻结原始 profile（截图那轮及反序复测），用原 JAR 的 protobuf 解码复核。Java `EXECUTION` sampler，间隔 3 ms；两轮 profile 约 57.29 秒，`renderLevel` 有 **12,109 个栈样本 / 36.327 秒累计采样权重**。这是取样估算，含观察到的原生调用等待，**不是单帧、单调用的精确定时，不是 GPU 时间**。一份 profile 的线程根与子树权重差一份 3 ms 样本；下表以所选子树的可对账样本为分母。

**常态看累计：天空、地形层、区块编译/上传、云排前四；卡顿看长帧：优先查上传绑定，其次地形合批的源缓冲大小查询。** `glBindVertexArray` 作为叶子在不同调用者下累计 **19.695 秒（54.22%）**。这定位的是线程停在哪个 GL 边界，不足以判定驱动内部是执行、同步还是线程调度。

## 1. 阶段排序（完整 38 项）

按 `renderLevel` 下一层调用分组。各阶段不重叠。两轮前四的顺序一致；“栈停在方法”代表采样未捕获更深的子帧，不能细分给某条指令。

| 排名 | 直接调用 / 栈终点 | 累计采样秒 | 占 `renderLevel` | 第一轮 | 第二轮 |
| --- | --- | --- | --- | --- | --- |
| 1 | `LevelRenderer.renderSky` | 10.104 | 27.81% | 29.02% | 26.64% |
| 2 | `LevelRenderer.renderSectionLayer` | 8.739 | 24.06% | 24.05% | 24.06% |
| 3 | `LevelRenderer.compileSections` | 7.371 | 20.29% | 18.25% | 22.28% |
| 4 | `LevelRenderer.renderClouds` | 2.793 | 7.69% | 7.68% | 7.70% |
| 5 | 采样栈停在 `renderLevel`，未见更深调用 | 1.269 | 3.49% | 3.50% | 3.49% |
| 6 | `LevelRenderer.renderEntity` | 1.236 | 3.40% | 3.50% | 3.31% |
| 7 | `LevelRenderer.handler$zzk000$haikalathost$collectVisibleLayers` | 0.885 | 2.44% | 2.54% | 2.33% |
| 8 | `LevelRenderer.setupRender` | 0.738 | 2.03% | 2.22% | 1.84% |
| 9 | `FogRenderer.setupColor` | 0.675 | 1.86% | 1.91% | 1.81% |
| 10 | `MultiBufferSource$BufferSource.endLastBatch` | 0.630 | 1.73% | 1.94% | 1.53% |
| 11 | `LevelLightEngine.runLightUpdates` | 0.561 | 1.54% | 1.42% | 1.66% |
| 12 | `EntityRenderDispatcher.shouldRender` | 0.426 | 1.17% | 1.27% | 1.08% |
| 13 | `ClientLevel.pollLightUpdates` | 0.339 | 0.93% | 0.87% | 0.99% |
| 14 | `FogRenderer.setupFog` | 0.108 | 0.30% | 0.38% | 0.21% |
| 15 | `ParticleEngine.render` | 0.084 | 0.23% | 0.32% | 0.15% |
| 16 | `MultiBufferSource$BufferSource.endBatch` | 0.054 | 0.15% | 0.17% | 0.13% |
| 17 | `LevelRenderer.handler$zzk000$haikalathost$beginFrame` | 0.042 | 0.12% | 0.13% | 0.10% |
| 18 | `ClientHooks.dispatchRenderStage` | 0.042 | 0.12% | 0.12% | 0.11% |
| 19 | `BlockEntityRenderDispatcher.render` | 0.033 | 0.09% | 0.12% | 0.07% |
| 20 | `RenderTarget.clear` | 0.030 | 0.08% | 0.08% | 0.08% |
| 21 | `LevelHeightAccessor.isOutsideBuildHeight` | 0.027 | 0.07% | 0.07% | 0.08% |
| 22 | `Iterators$1.hasNext` | 0.021 | 0.06% | 0.03% | 0.08% |
| 23 | `ClientHooks.isBlockEntityRendererVisible` | 0.021 | 0.06% | 0.05% | 0.07% |
| 24 | `Iterators$1.next` | 0.015 | 0.04% | 0.07% | 0.02% |
| 25 | `LevelRenderer.handler$zzk000$haikalathost$endFrame` | 0.015 | 0.04% | 0.05% | 0.03% |
| 26 | `RenderType.entitySolid` | 0.012 | 0.03% | 0.03% | 0.03% |
| 27 | `Minecraft.shouldEntityAppearGlowing` | 0.009 | 0.02% | 0.05% | 0.00% |
| 28 | `RenderType.entityCutoutNoCull` | 0.009 | 0.02% | 0.03% | 0.02% |
| 29 | `RenderType.entitySmoothCutout` | 0.006 | 0.02% | 0.02% | 0.02% |
| 30 | `DebugRenderer.render` | 0.006 | 0.02% | 0.00% | 0.03% |
| 31 | `Level.getGameTime` | 0.006 | 0.02% | 0.03% | 0.00% |
| 32 | `RenderTarget.bindWrite` | 0.003 | 0.01% | 0.00% | 0.02% |
| 33 | `RenderSystem.depthMask` | 0.003 | 0.01% | 0.00% | 0.02% |
| 34 | `Invokers$Holder.linkToTargetMethod` | 0.003 | 0.01% | 0.00% | 0.02% |
| 35 | `LambdaForm$MH/0x00000220834a1c00.linkToTargetMethod` | 0.003 | 0.01% | 0.02% | 0.00% |
| 36 | `LevelRenderer.checkPoseStack` | 0.003 | 0.01% | 0.02% | 0.00% |
| 37 | `Level.getProfiler` | 0.003 | 0.01% | 0.02% | 0.00% |
| 38 | `Matrix4fStack.popMatrix` | 0.003 | 0.01% | 0.02% | 0.00% |

## 2. 具体热点（阶段 × 最深采样方法）

此处同一函数会按调用来源分开，例如天空、上传、云、MDI 中的 VAO 绑定。以下为前 20，完整 **507** 项见 `renderlevel-stage-leaf-rank.csv`。未观察到更深方法不等于方法自用 CPU 精确值。

| 排名 | 阶段 | 最深采样方法 | 累计采样秒 | 占 `renderLevel` |
| --- | --- | --- | --- | --- |
| 1 | `LevelRenderer.renderSky` | `GL30C.glBindVertexArray` | 9.396 | 25.87% |
| 2 | `LevelRenderer.compileSections` | `GL30C.glBindVertexArray` | 4.533 | 12.48% |
| 3 | `LevelRenderer.renderSectionLayer` | `GL45C.nglGetNamedBufferParameteriv` | 2.472 | 6.80% |
| 4 | `LevelRenderer.renderClouds` | `GL30C.glBindVertexArray` | 2.400 | 6.61% |
| 5 | `LevelRenderer.renderSectionLayer` | `GL30C.glBindVertexArray` | 2.307 | 6.35% |
| 6 | 采样栈停在 `renderLevel`，未见更深调用 | 采样栈停在 `renderLevel`，未见更深调用 | 1.269 | 3.49% |
| 7 | `LevelRenderer.compileSections` | `LevelRenderer.compileSections` | 1.011 | 2.78% |
| 8 | `LevelRenderer.renderSectionLayer` | `LevelRenderer.renderSectionLayer$mixinextras$wrapped$142` | 1.002 | 2.76% |
| 9 | `LevelRenderer.handler$zzk000$haikalathost$collectVisibleLayers` | `LevelRenderer.handler$zzk000$haikalathost$collectVisibleLayers` | 0.870 | 2.39% |
| 10 | `MultiBufferSource$BufferSource.endLastBatch` | `GL30C.glBindVertexArray` | 0.555 | 1.53% |
| 11 | `LevelRenderer.compileSections` | `GL15C.nglBufferData` | 0.549 | 1.51% |
| 12 | `LevelRenderer.renderSectionLayer` | `Objects.equals` | 0.531 | 1.46% |
| 13 | `LevelRenderer.renderEntity` | `GL30C.glBindVertexArray` | 0.504 | 1.39% |
| 14 | `LevelRenderer.compileSections` | `ByteBuffer.hashCode` | 0.501 | 1.38% |
| 15 | `LevelRenderer.renderSectionLayer` | `HashMap.get` | 0.447 | 1.23% |
| 16 | `LevelRenderer.renderSectionLayer` | `ObjectArraySet.findKey` | 0.396 | 1.09% |
| 17 | `LevelRenderer.renderSectionLayer` | `TerrainMultiDraw.replay` | 0.234 | 0.64% |
| 18 | `FogRenderer.setupColor` | `LevelReader.getNoiseBiome` | 0.222 | 0.61% |
| 19 | `LevelRenderer.setupRender` | `ViewArea.repositionCamera` | 0.195 | 0.54% |
| 20 | `EntityRenderDispatcher.shouldRender` | `Entity.shouldRender` | 0.195 | 0.54% |

## 3. 前四阶段各自拆开

同一个阶段内下面各项互斥。天空直接绑定不含 `BufferUploader` 的间接绑定；地形的源 `GL_BUFFER_SIZE` 校验和真正发起的副本调用分别记。很低的 GPU 提交叶子权重只能说明 CPU 采样少，不能代表 GPU 没工作。

### `renderSky`

| 阶段内排名 | 调用路径 | 累计采样秒 | 占本阶段 |
| --- | --- | --- | --- |
| 1 | direct sky VertexBuffer.bind → GL VAO | 8.220 | 81.35% |
| 2 | other sky VAO call | 1.176 | 11.64% |
| 3 | sky color / biome lookup | 0.246 | 2.43% |
| 4 | other sky work | 0.180 | 1.78% |
| 5 | sky BufferUploader | 0.171 | 1.69% |
| 6 | sky drawWithShader (excluding VAO) | 0.111 | 1.10% |

### `renderSectionLayer`

| 阶段内排名 | 调用路径 | 累计采样秒 | 占本阶段 |
| --- | --- | --- | --- |
| 1 | submit → arena source GL_BUFFER_SIZE query | 2.472 | 28.29% |
| 2 | submit → MDI path → bind VAO | 1.839 | 21.04% |
| 3 | per-section queue / original layer presence / VBO lookup | 1.368 | 15.65% |
| 4 | layer loop stack ends in method (no deeper frame) | 1.002 | 11.47% |
| 5 | other layer (shaders, events, draw state, etc.) | 0.873 | 9.99% |
| 6 | other batch submit / plan / draw | 0.711 | 8.14% |
| 7 | submit → immediate replay → bind VAO | 0.459 | 5.25% |
| 8 | VAO outside Host batch submit | 0.009 | 0.10% |
| 9 | submit → GL replica copy call | 0.006 | 0.07% |

### `compileSections`

| 阶段内排名 | 调用路径 | 累计采样秒 | 占本阶段 |
| --- | --- | --- | --- |
| 1 | upload drain → bind VAO | 4.518 | 61.29% |
| 2 | compileSections stack ends in method (no deeper frame) | 1.011 | 13.72% |
| 3 | upload drain → glBufferData | 0.549 | 7.45% |
| 4 | upload drain → instance deduplication / hashing | 0.483 | 6.55% |
| 5 | other upload drain work | 0.465 | 6.31% |
| 6 | other compileSections work | 0.312 | 4.23% |
| 7 | section dispatch / scheduling (not upload drain) | 0.018 | 0.24% |
| 8 | upload drain → unbind VAO | 0.015 | 0.20% |

### `renderClouds`

| 阶段内排名 | 调用路径 | 累计采样秒 | 占本阶段 |
| --- | --- | --- | --- |
| 1 | cloud VAO bind/unbind | 2.400 | 85.93% |
| 2 | other cloud work | 0.297 | 10.63% |
| 3 | cloud drawWithShader (excluding VAO) | 0.057 | 2.04% |
| 4 | cloud culling (excluding VAO) | 0.039 | 1.40% |

## 4. 只看 >50 ms 长帧

同两份 Spark，42 个长帧中 39 个取得渲染线程快照，35 个捕获了 `renderLevel` 栈。这里只用在完整帧边界内且距上次交换至少 20 ms 的 **603 条 `renderLevel` 栈**，**只能比命中数，不能乘 3 ms 反推单帧耗时**。

1. `compileSections` **395 条**（其中上传绑定/解绑的 `glBindVertexArray` **335 条，命中 30 帧**）。
2. `renderSectionLayer` **159 条**（其中 `TerrainBufferArena.copy → GL_BUFFER_SIZE` **123 条，命中 29 帧**）。
3. 其余合计 **49 条**，其中 `renderClouds` 11 条，`renderSky` 2 条。不能据此排除独立直测里的偶发天空长帧。

独立的**无 Spark**直测中，默认 Host 两轮共五个 >50 ms 帧，已直接量的三个互不重叠的区间如下（不是这些帧的全部时间）：

| 排名 | 范围 | 五帧累计墙钟 ms | 单帧最大 ms |
| --- | --- | --- | --- |
| 1 | 上传队列排空 | 201.82 | 77.32 |
| 2 | 五个 `renderSectionLayer` 合计 | 66.34 | 20.32 |
| 3 | `renderSky` | 56.56 | 53.25 |

例如第一轮 #3781 完整帧 **98.65 ms**，上传段 **77.32 ms**，其中 VAO 绑定 **69.98 ms**；第二轮 #4133 完整帧 **72.66 ms**，天空绑定单独 **53.11 ms**。[无 Spark 的逐帧诊断](sky-layer-wall-d2cfee2a.zh-CN.md)。

## 原始排序和复核

- [38 个阶段](../../../run/release-evidence/renderlevel-hotspots-20261129/renderlevel-stage-rank.csv)
- [507 个阶段 × 叶子](../../../run/release-evidence/renderlevel-hotspots-20261129/renderlevel-stage-leaf-rank.csv)
- [按叶子合并（不分阶段）](../../../run/release-evidence/renderlevel-hotspots-20261129/renderlevel-leaf-rank.csv)
- [四大阶段的互斥细分](../../../run/release-evidence/renderlevel-hotspots-20261129/renderlevel-local-rank.csv)
- [653 条完整样本路径](../../../run/release-evidence/renderlevel-hotspots-20261129/renderlevel-all-paths.tsv)
- [带包含权重/叶子权重的全树](../../../run/release-evidence/renderlevel-hotspots-20261129/renderlevel-inclusive-tree.tsv)
- [旧 Host 的阶段排名（同样两轮）](../../../run/release-evidence/renderlevel-hotspots-20261129/renderlevel-stage-rank-old-host.csv)
- [Spark 长帧分阶段](../../../run/release-evidence/renderlevel-hotspots-20261129/spark-slow-stage-rank.csv)
- [Spark 长帧分叶子](../../../run/release-evidence/renderlevel-hotspots-20261129/spark-slow-leaf-rank.csv)
- [无 Spark 长帧分段](../../../run/release-evidence/renderlevel-hotspots-20261129/no-spark-slow-frames.csv)
- [原始 profile 与译码指纹](../../../run/release-evidence/renderlevel-hotspots-20261129/inputs.json)
- [原始解码核验](../../../run/release-evidence/renderlevel-hotspots-20261129/raw-decoder-verification.txt)
