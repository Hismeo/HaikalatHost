# NeoForge 阶段回调与可选 ASM

目标是让空监听器保留尚未提交的绘制。改变纹理、读取目标或发出外部绘制时，仍要让调用方看到正确的前序结果。

## 如何启用

主模组单独安装即可运行。另一个 JAR 在 `build/optional/haikalathost-asm-1.0-alpha.jar`，是带 `ICoreMod` 服务的 `LIBRARY`。要测试它，把该文件也放入同一实例的 `mods/`。以下参数只选择 NeoForge 自带的两个调试监听器。

```text
-Dhaikalathost.optimized=true
-Dhaikalathost.asm=true
-Dhaikalathost.asm.classes=net.neoforged.neoforge.client.BlockEntityRenderBoundsDebugRenderer,net.neoforged.neoforge.client.ParticleBoundsDebugRenderer
-Dhaikalathost.diagnostics=true
```

重启后查看 `ASM covered X of Y stage listeners`。诊断中的 `events` 统计世界内部阶段，`handoffs` 只计有 Host 前序工作待提交的阶段交权，`externalDraws` 另记对象绘制。没有命中时仍通过平台事件总线派发。移走可选库并重启即可停用。

## 如何判断能否保留前序命令

```mermaid
flowchart TD
    S[到达原定世界阶段] --> B{当前事件总线与监听器列表通过核对}
    B -- 否 --> E[提交前序并走平台派发]
    B -- 是 --> L[按总线原顺序读取下个监听器]
    L --> V{该监听器已验证}
    V -- 否 --> P[先提交前序再进原监听器]
    V -- 是 --> X{执行到哪一步}
    X -- 直接返回 --> R[继续保留待执行工作]
    X -- 调试绘制分支 --> P2[进入分支前提交前序]
    X -- 已知 GL 调用 --> G[落实前序并执行调用或记录命令]
    P --> T[结束本监听器的命令]
    P2 --> T
    G --> T
    R --> N{还有监听器}
    T --> N
    N -- 是 --> L
    N -- 否 --> D[核对目标和状态后继续]
    E --> D
```

- [SiteCore](../host-neoforge/src/asmAdapter/java/com/haikalat/host/transform/SiteCore.java) 仅处理明确指定的类。`ModScan` 查找普通 JAR 和嵌套依赖，排除有歧义的来源。加载服务不依赖游戏类，也不直接引用运行期渲染器。
- `BridgeVisibility` 检查调用方能否找到运行期桥。`CallbackSites` 从静态阶段订阅方法检查同类静态调用，未知调用、动态句柄和无法确认的指令不能直接翻译。原文件已经带覆盖标记也不能作为转换成功的证明。
- `StageBranch` 另行识别入口处直接比较阶段、未命中立即返回的监听器。如果该类的每个订阅都能证明这一点，则只在匹配分支前提交，分支内容原样执行。存在异常处理、继承、额外订阅或前置副作用时拒绝这项优化。
- `DebugGuard` 单独核对两个平台监听器的调试开关和提前返回结构。只在真正进入调试分支时触发边界。普通模组没有这项特例。
- [StageDelivery](../host-neoforge/src/main/java/com/haikalat/host/minecraft/neoforge/stage/StageDelivery.java) 只在已核对的事件总线上读取监听器列表和注册者。`Subscribers` 检查 bus 8.0.5 的三个类的联合 SHA-256。列表变化后重新匹配。缺少服务、访问失败、版本不同或无命中时保留平台派发。
- 空区段在已核对的总线上读取附加几何监听器快照。仅当数组为空才向这个数组派发一次事件并直接完成空区段。其余情况在取得光照和邻列后正常收集附加几何。
- 在未验证的监听器之前立即提交。已验证的监听器按实际执行路径处理，返回时不重放任何先前事件。外层 `AFTER_LEVEL`、通用后处理、实体和方块实体扩展不在此扫描范围。

## 覆盖的调用点

| 所有者 | 方法和描述符 | 行为 |
| --- | --- | --- |
| `GL11`、`GL11C` | `glBindTexture(II)V` | 先执行待处理命令，调用原方法一次，记录可能失效的纹理单元 |
| `GL11`、`GL11C` | `glDrawArrays(III)V` | 默认执行原方法。`-Dhaikalathost.asm.translate=true` 仅允许满足条件的相邻绘制交给 Core |

绘制翻译限定为三角形、三角带和线段，检查计数、程序、VAO、目标及颜色和深度附件。`DrawState` 记录深度、混合和纹理状态。只有能确定相邻绘制期间这些资源与状态不会改变，才复用这份状态。在下一个物理操作或监听器退出时提交。窗口上下文不一致、无有效作用域和重入时保留原调用。

目前没有统一接管 `ngl*`、反射调用、任意 JNI、跨模组绘制链或任意可变 VBO。`glDrawArrays` 翻译仍要先执行 Host 前序，不能据此把整场回调挪到帧尾。共享 `BufferSource` 的顶点归属按实际结束批次的时机判断。

## 复现

先执行[客户端回归](../test/live-benchmark/README.md#准备)的准备步骤，沿用其中的 `$world`、`$hostJar`、`$run` 和 `$compare`。四个客户端都安装同一个测试模组 `hostfixture`，仅参考进程不安装 Host。`physical` 使用原生调用，`missing` 请求翻译但不装服务。

```powershell
$mod = 'build/fixtures/hostfixture-1.0-alpha.jar'
$lib = 'build/optional/haikalathost-asm-1.0-alpha.jar'
$targets = 'fixture.host.Draw,fixture.host.Empty,fixture.host.Unknown'
$cases = @('--variant','vanilla','--variant-addon',"vanilla:hostfixture=$mod")
foreach ($v in 'asm','physical','missing') {
    $translate = if ($v -eq 'physical') { 'false' } else { 'true' }
    $cases += @('--variant',"$v=$hostJar",'--variant-addon',"$($v):hostfixture=$mod",
        '--variant-property',"$($v):asm=true",'--variant-property',"$($v):asm.classes=$targets",
        '--variant-property',"$($v):asm.translate=$translate")
    if ($v -ne 'missing') { $cases += @('--variant-library',"$v=$lib") }
}
python -B $run --world $world --out run/asm --hidden --compact --no-vram --verify-semantics `
    --graphics FABULOUS --distance 8 --width 960 --height 540 --timeout 210 --resort --tripwire `
    --camera-step --post-boundary --host-property optimized=true --host-property diagnostics=true `
    --host-property terrainStats=true @cases
if ($LASTEXITCODE) { throw 'ASM fixture failed' }
foreach ($v in 'asm','physical','missing') {
    $mode = if ($v -eq 'asm') { 'translated' } else { $v }
    python -B $compare run/asm/01-vanilla "run/asm/01-$v" --require-reference --world-renderer `
        --exact-all --drained --post-boundary --tripwire --resort --adapter $mode
    if ($LASTEXITCODE) { throw "ASM comparison failed for $v" }
}
```

夹具会读取绘制结果并检查调用次数。无读回监听器时的交权次数另用 [`--quiet-frame`](../test/live-benchmark/README.md#回调与让权) 验证。结果见[实机验证](verification.md)。
