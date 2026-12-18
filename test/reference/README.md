# 回归基线

下表保留世界渲染阶段的对照输入。整帧构建见[验证记录](../../docs/verification.md#同线程整帧)，本次构建的校验值见发行包中的 `SHA256SUMS`。

| 输入 | 版本或 SHA-256 |
| --- | --- |
| `remake` | Git `1625481d22898204dc7f430f9d9a36ec154edf59` |
| 本机基线模组 | `0d197dc819e78c44f31e25f31bad9a59b7c8bd08c0d51e525cff90fe2183d67b` |
| `reremake` 世界渲染主包（`0b4837a`） | `7daeaf10e98663c46f4fe91c4133b9d4a652804556abddb70da7fd7121043c44` |
| 调整网格数组池前的主包 | `1fbb08e70e7c3c98def8fff94e85e3d75f0c06b6923f6271a026d040ff01c506` |
| 世界渲染主包配套 ASM 库 | `67ab9bbfc02bae688bcfdb22be7b76eb657e9d2b7402c03e9b092f05d2e37247` |
| 前轮 39 组对照主包 | `ca4c31df83fed97d59ef1b51a05b6b5986fb820ab78d26c7ea90a82a48fb5b80` |
| 前轮可选 ASM 库 | `939aa1c7629e698e63053bcbc3bf24554c7174cb07af847d98325a57dc0f40e4` |
| 仅测试用的 `hostfixture` | `a2ade373c24c133c169e248e8ea38d6464fdc2b2ce3ae7aacc1de07bf34d120c` |
| Haikalat Core | 0.29.2，修订 `a86a5bce524dba2d5c9d5596f0bdacba0bc14933` |
| HKLBenchmark | 修订 `d8f2f26053dcb95ff54665384c4327fd065a36cd` |
| 客户端 | Minecraft 1.21.1，NeoForge 21.1.267，JDK 21 |
| Sodium | `sodium-neoforge-0.8.15.jar`，`2cb5842101f43d21ebeaa03dc0cf3cd5c88e3893306d00431f276ddfa599bb9a` |
| 冻结世界 `level.dat` | `097204f48b3ac9d51c7f657554e211036403c385e1e1f7fb44712f1c3571de0b` |
| 冻结世界文件清单摘要 | `6f6ffd817f7100a330cdef9a4d5a8fd696bfdaaaad9d32debb96b1e743aaa4e0` |

`export_results.py` 对本轮清单中各文件的相对路径和 SHA-256 映射排序，按紧凑 JSON 的 UTF-8 字节取 SHA-256。冻结存档和游戏文件不随包分发。[按种子准备输入](../live-benchmark/README.md#用固定种子准备输入)可用来验证新旧版本，重新生成的存档应按新摘要单独分组。

## 在独立目录重建旧版

在项目根目录使用现有 Git 历史。命令输出到新目录，保留当前分支和未提交修改。使用与当前开发环境相同的 Core 路径。完整发行 ZIP 不含 Git 历史。

```powershell
$commit = "1625481d22898204dc7f430f9d9a36ec154edf59"
$dir = Join-Path (Get-Location) "run/reference-$commit"
if ((Test-Path -LiteralPath $dir) -or (Test-Path -LiteralPath "$dir.zip")) { throw "Choose a fresh output directory" }
New-Item -ItemType Directory -Path $dir | Out-Null
git archive --format=zip --output="$dir.zip" $commit gradle gradlew gradlew.bat settings.gradle build.gradle gradle.properties src
if ($LASTEXITCODE) { throw "Cannot archive reference" }
Expand-Archive -LiteralPath "$dir.zip" -DestinationPath $dir
$core = (Resolve-Path ../learnopengl).Path
& "$dir/gradlew.bat" -p $dir jar verifyHostArtifact "-PhaikalatSourceDir=$core"
if ($LASTEXITCODE) { throw "Cannot build reference" }
Get-FileHash -Algorithm SHA256 -LiteralPath "$dir/build/libs/haikalathost-1.0-alpha-mc1.21.1-neoforge.jar"
```

## 同场景比较

- 画面以相同输入、没有 Host 的独立客户端为准。`remake` 与 Sodium 供性能对照。
- 两个 Host 都传 `-Dhaikalathost.optimized=true`。其他选项按变体记录。`run.py` 给每个进程创建独立世界副本，保留启动参数、探针、模组和每个输入文件的哈希。
- `level.dat` 仅供识别世界。比较时核对完整的 `world_sha256` 映射、选项、探针内容和运行场景。分辨率、预热、显示器状态和计时开关也要相同。
- 成对试验交替正序和倒序。保留未配对记录，不能拿不同显示器状态的帧率相减。
- [客户端运行方法](../live-benchmark/README.md) · [离线基准](../hkl-benchmark/README.md) · [验证与限制](../../docs/performance.md)

## 可选的长时对照

以下命令留作后续完整复测，未计入当前包的短测结果。

先构建 `build benchmarkApi`，准备与本页哈希匹配的基线和 Sodium。下例沿用上面的 `$dir`，`$world` 指向冻结存档副本。每个输出目录都必须是新目录。每一轮倒换一次启动顺序，`twin` 和 `host` 的安装及参数完全相同。表格使用的是客户端启动顺序中的标签。

```powershell
$run = 'test/live-benchmark/run.py'
$mod = 'build/libs/haikalathost-1.0-alpha-mc1.21.1-neoforge.jar'
$previous = Join-Path $dir $mod
$addon = 'build/optional/haikalathost-asm-1.0-alpha.jar'
$targets = 'net.neoforged.neoforge.client.BlockEntityRenderBoundsDebugRenderer,net.neoforged.neoforge.client.ParticleBoundsDebugRenderer'
$common = @('--world',$world,'--hidden','--compact','--no-vram','--allow-unfocused','--require-gl46',
    '--graphics','FANCY','--width','1280','--height','720','--distance','16','--warmup-frames','2000',
    '--seconds','10','--timeout','360','--host-property','optimized=true','--repeats','8')
$normal = @('--variant',"host=$mod",'--variant',"remake=$previous",'--variant',"fast=$mod")
$optional = @('--variant',"full=$mod",'--variant-library',"full=$addon",'--variant-property','full:asm=true',
    '--variant-property',"full:asm.classes=$targets",'--variant',"twin=$mod")
foreach ($feature in 'deferredWorld','doubleBuffer','gpuFaces','gpuModels') {
    $normal += @('--variant-property',"fast:experimental.$feature=true")
    $optional += @('--variant-property',"full:experimental.$feature=true")
}
$control = @('--sodium','build/world/sodium-neoforge-0.8.15.jar','--variant','sodium=sodium')
$route = @('--traverse','--travel-steps','24','--travel-legs','2','--travel-step-blocks','16',
    '--travel-interval-ticks','6','--travel-altitude','190','--yaw','-90')
$regular = @('--warmup','30','--matched-orders','3')
python -B $run @common @regular @route @normal @control @optional --out run/perfReleaseMotion
if ($LASTEXITCODE) { throw 'Motion failed' }
python -B $run @common @regular @normal @control @optional --out run/perfReleaseStatic
if ($LASTEXITCODE) { throw 'Static failed' }
python -B $run @common @regular @normal @control @optional --mixed --out run/perfReleaseMixed
if ($LASTEXITCODE) { throw 'Mixed failed' }
python -B $run @common @route @normal @optional --out run/perfReleaseLoad --warmup 14 --matched-orders 2 `
    --section-timing --host-property diagnostics=true --host-property terrainStats=true
if ($LASTEXITCODE) { throw 'Load failed' }
python -B test/live-benchmark/export_results.py run/perfReleaseMotion run/perfReleaseStatic run/perfReleaseMixed `
    run/perfReleaseLoad --require-owners --noise host twin --out run/release-summary
```

`Motion` 按去程、回程的移动帧分别统计。`Static` 在同一进程里先固定机位再转向。`Mixed` 使用固定视角和预设的实体、粒子及界面负载。`Load` 另开诊断，记录就绪时间、区段队列和顶点传输。Sodium 缺少同口径的区段采样，故该组不含 Sodium。
