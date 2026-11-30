# 首个预发布构建验收记录

范围：Minecraft 1.21.1 / NeoForge / Java 21，内置 Core 0.28.2。以实际构建的 SHA-256 和场景为验收单位，不把旧版本结论自动继承给新构建。

通过本地预发布验收的版本为 **1.0-alpha**，JAR 未上传。阶段候选 SHA-256：`421a4e3a30b5e791ddb8ee90ab7adab31114bb0d94f88c44bd5a7403a5be50ee`。新存储候选 SHA-256：`d2cfee2ae9ad04a39115c9437387dcbb2ab25b9445abc81418464e82641c7344`。原始结果保存在本机 `HaikalatHost/release-perf`（`release-candidate-smoke-02`、`qualification-421a4e3a`）；新存储候选的证据落盘在工作区 `run/release-evidence/candidate-storage-d2cfee2a`，不占用系统盘上的原数据。

| 门槛 | 当前证据与缺口 |
| --- | --- |
| 真实性能收益 | [最终 JAR 的 HUD 尾批双轮 A/B](benchmarks/2026-11-29/hud-d2cfee2a.zh-CN.md)确认局部 CPU 墙钟收益，不代表整帧。[32 区块固定/转动](benchmarks/2026-11-29/fancy32-d2cfee2a.zh-CN.md)与[16 区块移动](benchmarks/2026-11-29/cold16-d2cfee2a.zh-CN.md)均用原版、旧 Host 和独立 Sodium 对照。最终候选明显快于测试中的原版，但对旧 Host 没有一致的整帧提升，冷区块仍有长帧。[421a4e3a 的历史实测](benchmarks/2026-11-29/fancy32.zh-CN.md)不计入最终 JAR 的结论。 |
| 场景与状态保真 | 精美/极佳的承接、按像素验证的 HUD 尾批、异常排空后的 GL 状态、地形着色器替换和重链回退均有实机断言。开发客户端完成窗口缩放、资源重载、主世界/下界往返、退出并开启另一存档、保存退出。离屏套件的 RGBA、深度、有序半透明回退、顶点/索引区复用和实例化断言通过。[`d2cfee2a` 往返及世界释放](benchmarks/2026-11-29/storage-d2cfee2a.zh-CN.md)已通过 8 程、5 分 34 秒的区块流入/回收；在主菜单核验旧存档的 GPU 对象和 Native scratch 已释放，新存档重建成功。没有长期多驱动证据。 |
| 10 个第三方模组 | 优化前构建有单项 56/56 和合并 58/58 的证据。[`421a4e3a` 的复测](benchmarks/2026-11-29/compatibility-421a4e3a.zh-CN.md)已核验 10 个单项 56/56 和合并 58/58，均正常退出、未记录 GL 错误。[`d2cfee2a` 独立复测](benchmarks/2026-11-29/compatibility-d2cfee2a.zh-CN.md)也已验收同样十个单项 56/56 和合并 58/58。保留合并首轮的凋灵观测失败证据；仅让探针镜头跟踪凋灵，不改游戏断言或 Host JAR，经 Oritech 单项和完整合并复测通过。所测 Confluence 的三个角色在无 Host 对照也用占位模型，不能声明正式模型验证通过。 |
| 安装与诊断 | `d2cfee2a` 安装包的 1,533 个 Core 条目已逐字节对照本地 0.28.2，未发现重复条目或测试探针。客户端加载后会按主 GL 上下文决定是否使用 Native。Native 禁用时不接管原版画面，Sodium 宣告为客户端互斥。当前 `d2cfee2a` 在独立 NeoForge 21.1.267 客户端通过了强制原版路径和真实 TOML 配置的精简验证；关闭共享布局时，多重绘制和实例化不会启用。选项需重启。低于 OpenGL 4.6 的真实硬件、多厂商长期运行仍需补证；强制回退不是实测低版本驱动。 |
| 发布 | 安装包、SHA-256、安装说明及本地验收索引在 `run/release-evidence/release-1.0-alpha-d2cfee2a`；只交付精确通过验收的 JAR。仍是 alpha，未上传任何发布平台。 |

下一阶段优化优先定位移动和冷区块的 P99：对齐慢帧、原版上传、驱动等待与合批提交，保持画面和顺序等价。其它显卡/驱动和长期用户数据仍需扩展。 [第一季 Spark 复测的慢帧堆栈](benchmarks/2026-11-29/spark-cold16-d2cfee2a.zh-CN.md)已把原版上传绑定与 Host 源缓冲查询列为优先复验点；带 Spark 的结果只用于诊断，不计入性能验收。

`d2cfee2a` 保留旧存储直到新区域确认取得 GL 存储，不在拒绝后提交无效切片，并在换存档时释放间接缓冲和 Native 临时内存。离屏上下文的故障注入验证的是“新缓冲名称未取得存储”，不代表在显卡真实 OOM 下完成了测试。独立客户端最初的短程烟测完成 12 步 / 192 格，观测 228 次区块加载和 228 次卸载；启用了诊断，不当作 FPS 对照。合并首轮的凋灵观测失败记录、长时诊断首轮的失焦记录及各轮成功证据均保留。

补充：[RenderLevel 上传优化候选 `2dec3ad7`](benchmarks/2026-11-29/renderlevel-upload-optimization.zh-CN.md) 独立通过离屏、上面的十个模组单项与合并、配置回退和冷移动反序 A/B。旧发布包 `d2cfee2a` 未替换；候选的收益与剩余天空尖峰见该报告。
