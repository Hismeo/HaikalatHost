# 同线程整帧

启用 `-Dhaikalathost.optimized=true` 后，Host 尝试接管清屏到 `Window.updateDisplay()` 这一段。窗口、GL 上下文、游戏对象和所有模组回调仍在原来的渲染线程。加上 `-Dhaikalathost.fullFrame=false` 可只接管世界。

```mermaid
flowchart TD
    A[Minecraft.runTick · 游戏逻辑与计时开始] --> B{入口和目标可用}
    B -- 否 --> V[保留原帧入口]
    B -- 是 --> C[清屏 · 绑定主目标 · 鼠标]
    C --> D{允许绘制}
    D -- 否 --> P
    D -- 是 --> E[RenderFrame.Pre · 焦点]
    E --> F[/采集窗口、时间与世界状态/]
    F -- 跳过绘制 --> O
    F -- 菜单或加载 --> J
    F -- 游戏中 --> G[/采集相机、投影与 WorldInput/]
    G --> H[WorldRenderer → WorldGraph → Core]
    H --> I[AFTER_LEVEL · 校验目标]
    I --> L[/确定可见手和姿态/]
    L --> M[每只手采集物品与进度 · 事件 · 刷新物品 · 绘制]
    M --> FX[屏幕效果]
    FX --> N[截图 · 轮廓 · 当前后处理链]
    N --> J[/采集 GUI 投影与 HUD 状态/]
    J -- 游戏中 --> K[HUD · 逐层 Pre / 绘制 / Post]
    K --> S[/重新读取 Overlay 或 Screen/]
    J -- 菜单或加载 --> S
    S --> T[界面 · 旁白 · 保存提示 · 通知 · 刷新]
    T --> O[RenderFrame.Post]
    O --> P[可选性能饼图]
    P --> Q[/读取最新窗口尺寸、颜色纹理与 blit 着色器/]
    Q --> R[Core 静态四边形 · 结束计时 · 换帧一次]
    R --> Z[回到 runTick · 限帧、暂停与统计]
    V --> Z
```

## 数据边界

- [FrameLayout](../host-renderer/src/main/java/com/haikalat/host/renderer/frame/FrameLayout.java) 用 Core 的 `PassDependencyCompiler` 在初始化时编译游玩和菜单顺序，负责取消、条件分支、提交和异常清理。[世界图](world-passes.md)继续管理世界的 GPU 命令。窗口交换和同步模组回调由 CPU 直接执行。
- [ClientCollector](../host-neoforge/src/main/java/com/haikalat/host/minecraft/frame/ClientCollector.java) 更新相机、读取游戏状态，生成 [FrameData](../host-renderer/src/main/java/com/haikalat/host/renderer/api/frame/FrameData.java)。[ClientDrawer](../host-neoforge/src/main/java/com/haikalat/host/minecraft/frame/ClientDrawer.java) 使用采集结果设置 GL 状态，执行绘制、事件和窗口操作。手持物、界面对象和着色器等借用引用只留在适配器，帧结束即释放。
- 采集按回调分段。世界直接走 `WorldRuntime.collect → draw`，保留世界内部按阶段读取的实体、粒子和区段输入。数据只在当前线程和当前帧有效。
- `AFTER_LEVEL` 后确定可见手。每只手在自己的回调前采集装备进度和物品，回调允许绘制时再读一次物品引用。主手回调更换双手物品时，两只手当帧都能看到变化。HUD 事件能打开新界面，所以最后再选 Overlay 或 Screen。帧末重新获取窗口尺寸和颜色纹理。
- 继续使用游戏的拾取、相机与 FOV 扩展、单手模型、屏幕特效、后处理链、已注册 GUI 层、Screen、Overlay 和窗口 API。取消某个手或 GUI 层只跳过该项。取消整个 HUD 时不派发对应 Post，后面的屏幕仍可正常绘制。

## 入口保护

[FrameGuard](../host-neoforge/src/main/java/com/haikalat/host/bootstrap/FrameGuard.java) 核对两个已审计 NeoForge 版本的帧入口、相机和手部流程、GUI 层管理及 blit 方法。加载时只给已知的 `runTick` 添加一条分支，成功时越过原清屏到换帧区间。原帧保留给未接管的情况。此入口与[可选 ASM 监听器适配器](asm-adapter.md)独立。

整帧入口发生冲突时保留原版整帧调度，世界仍按自己的检查决定是否接管。若世界关键方法或 GL 能力不满足要求，整帧也让权。MixinExtras 的 `@WrapMethod` 可能晚于方法指纹检查生效。发现匹配被跳过方法签名的外部包装时会保守让权。已开始执行的帧遇到异常会清理借用状态并向上抛出，避免重复派发和重复换帧。

整帧外部回调返回后，[FrameTarget](../host-neoforge/src/main/java/com/haikalat/host/minecraft/frame/FrameTarget.java) 检查主目标对象、FBO、尺寸和纹理编号，重新绑定目标与视口。手部和界面恢复各自的投影。主目标变更时查询实际附件，避免每个 HUD 层反复同步查询驱动。暂不支持绕过游戏对象、直接通过 GL 更换同一 FBO 附件的模组。

主目标输出复用 [ScreenQuad](../host-renderer/src/main/java/com/haikalat/host/renderer/frame/ScreenQuad.java) 的静态顶点和 VAO，着色器取自当前资源包。最后一次绘制前清除 Blaze3D 的即时缓冲绑定缓存，绘制后解绑 VAO，下一帧按需重新绑定。

## 实机验证

`test/live-benchmark/run.py --verify-semantics --verify-frame` 在四个世界检查点后验证回调、手持物、HUD、界面、后处理和跳过绘制。窗口换帧前读回主目标与后缓冲 RGB，记录 `frame-order.txt`、`frame-owner.txt` 和各场景 PNG。计时入口按实际构建选择，整帧模式的探针直接测 Host 的世界区间，避免改写被校验的原版方法。

`compare_semantics.py` 加 `--require-reference --exact-all --client-frame host` 比对干净原版进程和整帧构建。用 `--client-frame native` 核对整帧关闭或遇到 `--competing-frame`、`--wrapped-frame` 测试钩子的情况。[复现命令](../test/live-benchmark/README.md#生命周期与像素)。

## 移动对照

同一份主包、同一冻结存档，正序和逆序各一轮。两组都启用世界延迟提交、双缓冲、GPU 面筛选和模型，8 个区段构建线程。对照组额外设置 `fullFrame=false`。NeoForge 21.1.267，RTX 3050 Laptop，FANCY，1280×720，视距 16，隐藏窗口。每次预热至少 30 秒和 2000 帧。每程 24 步，每 6 tick 移动 16 格，飞行高度 190。[复现命令](../test/live-benchmark/README.md#隔离整帧调度的成本)。

| 指标 | 去程仅世界 | 去程整帧 | 返程仅世界 | 返程整帧 |
| --- | ---: | ---: | ---: | ---: |
| 移动 FPS | 224.49 | 226.55 | 239.18 | 238.94 |
| 1% low FPS | 73.86 | 76.76 | 91.12 | 91.67 |
| 帧时 P95，ms | 7.11 | 6.92 | 5.73 | 5.71 |
| 帧时 P99，ms | 9.24 | 9.56 | 8.94 | 9.10 |
| 区段排队 P95，ms | 75.08 | 74.45 | 17.93 | 16.82 |
| 构建 P95，ms | 1.14 | 1.15 | 0.94 | 0.96 |
| 批次上传 P95，ms | 0.57 | 0.54 | 0.54 | 0.61 |
| 首次可见 P95，ms | 82.41 | 81.25 | 26.49 | 25.73 |

表中是两轮单程指标的中位数。移动帧排除端点停留，1% low 取最慢 1% 帧的平均耗时再换算成 FPS。P95 在两轮中的变化方向相反，P99 汇总值略升。样本仅用于排查回归，未做同包噪声对照，不能据此断言稳定提速。

计入端点停留，整帧组有 9 帧达到 20 ms，均与 JVM GC 暂停重叠。最长 33.01 ms，其中世界区间 18.94 ms，世界之后至帧事件结束 13.43 ms，GC 暂停 12.58 ms。GC 与绘制计时重叠，不可相加。仅世界组的 10 个长帧中有 8 个与 GC 重叠。时间对齐按进程的采样起点和逐帧间隔估算，四次运行的结束时刻与日志相差不超过 1.3 ms。

四个进程的 GPU 核心频率采样均为 780 MHz，显存为 6000 MHz。此前试跑中，同一个对照配置的 GPU 时间中位数从 1.26 ms 波动到 2.91 ms，该次试跑未合并入上表。

[运行参数和指纹](measurements/reremake/client-frame/route/inputs.csv) · [分程帧时](measurements/reremake/client-frame/route/frames.csv) · [区段分段计时](measurements/reremake/client-frame/route/phases.csv) · [长帧和 GC](measurements/reremake/client-frame/route/long-frames.csv) · [频率采样](measurements/reremake/client-frame/route/clocks.csv) · [渲染线程](measurements/reremake/client-frame/route/work.csv) · [构建线程](measurements/reremake/client-frame/route/workers.csv)
