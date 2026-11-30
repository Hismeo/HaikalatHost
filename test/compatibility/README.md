# 1.21.1 NeoForge 兼容性实机测试

测试对象采用用户实例中已经下载的文件，精确版本与 SHA-256 保存在 `build/reports/compatibility-20261129/candidates.json`。运行目录各自只加载 Host、一个目标模组、该模组必需的依赖和测试探针。组合实例在单项通过后建立。

## 测试前内容调查

调查使用作者项目描述、作者仓库，以及所测 JAR 自带的指南、语言文件、数据包和类签名。在线文档会随版本变化，场景中的注册名和行为以所测 JAR 再核对。来源快照保存在报告目录的 `research/`，下载结果和失败原因见 `sources.json`。

| 模组 | 所测版本 | 了解的内容与场景 |
| --- | --- | --- |
| ImmediatelyFast | 1.6.15+1.21.1 | 作者说明优化实体、方块实体、粒子、文本、地图与 GUI 的即时绘制。场景包含多个带名称实体、箱子、告示牌、地图、物品栏以及 Host 世界和 HUD 阶段。 |
| Entity Culling | 1.12.2 | 异步遮挡剔除。建立墙后实体和拆墙后的同一批实体，记录实际渲染调用及 `isCulled`，覆盖剔除和重新出现。 |
| Particle Rain | 4.0.4 | 粒子天气替换。分别在平原、雪地和沙漠测试降雨、降雪和沙尘，统计粒子并检查截图。 |
| 3D Skin Layers | 1.11.4 | 玩家外层皮肤体素化，支持透明像素，远距离有简化。探针提供确定的含透明外层皮肤，第三人称测试裸装和盔甲，读取各部位网格生成情况。 |
| Not Enough Animations | 1.12.7 | 补充第三人称动作。测试食用、饮用、手持地图与物品切换，记录动画状态，拍摄第三人称画面。 |
| Cobblemon | 1.8.4 | 宝可梦模型、粒子、捕获和 Showdown 对战。该版本项目描述提到 Alpha 宝可梦。测试高等级大型宝可梦、Alpha、实际回合对战与界面，逐项核对具体模型和可用内容。依赖 Kotlin for Forge。 |
| Eternal Starlight | 0.9.1 | 星光维度，寻觅之眼和微光石板引导寻找 Boss。JAR 指南说明星光傀儡的能量护盾、过热和补能机制，永冻者的冰系攻击，月藤巨怪的火焰破壳机制。场景使用傀儡锻造间、能量装置、诅咒花园相关场景与 Boss，保留攻击阶段及生命值记录。 |
| TACZ | 1.2.0-hotfix NeoForge 移植版 | 枪械数据包、第一人称模型、瞄准、射击、换弹、第三人称持枪。用户目录提供的是 MUKSC/TACZ-1.21.1 移植构建，记录该构建身份。使用自带枪包核验可用枪型和配件，实测射击、瞄准、换弹及命中。 |
| Confluence | 1.2.12 | 泰拉瑞亚式推进、恶魔／猩红祭坛、召唤物、Boss 血条与多部件 Boss。JAR 包含机械三王、邪教徒、血肉 Boss，含地震装置和双闪灯塔。先构造并激活召唤装置和祭坛，再覆盖对应 Boss 的攻击与变阶段。依赖 Curios、GeckoLib，JAR 自带多项子模组。 |
| Oritech | 1.2.14 | 科技推进包括可运行核反应堆、粒子加速器、多方块结构及魔法设备。JAR 指南明确反应堆需矩形外壳、内部组件垂直一致、燃料口与燃料棒对应，配合散热和供能。构建并验证有效反应堆、加速器运行和机器界面。依赖 Architectury、Athena、GeckoLib。 |

## 主要官方来源

- ImmediatelyFast 作者说明 https://github.com/RaphiMC/ImmediatelyFast
- Entity Culling 作者说明 https://github.com/tr7zw/EntityCulling
- Particle Rain 作者说明 https://github.com/PigCart/particle-rain
- 3D Skin Layers 作者说明 https://github.com/tr7zw/3d-Skin-Layers
- Not Enough Animations 作者说明 https://github.com/tr7zw/NotEnoughAnimations
- Cobblemon Wiki https://wiki.cobblemon.com/index.php/Commands
- Cobblemon 源码 https://gitlab.com/cable-mc/cobblemon
- Eternal Starlight 官方 Wiki https://leominecraftmodding.github.io/eternal-starlight-wiki/
- Eternal Starlight 作者源码 https://github.com/LeoMinecraftModding/eternal-starlight
- TACZ 作者源码 https://github.com/MCModderAnchor/TACZ
- TACZ NeoForge 移植源码 https://github.com/MUKSC/TACZ-1.21.1
- Confluence 作者源码 https://github.com/Magic-team-jvav/Confluence
- Oritech 作者源码 https://github.com/Rearth/Oritech
- Oritech 官方指南 https://moddedmc.org/en/mod/oritech/docs

## 实机环境与数据

使用 Java 21、Minecraft 1.21.1、NeoForge 21.1.267，真实窗口 OpenGL 上下文，初始窗口 960×540，渲染距离和模拟距离 5，关闭垂直同步，新实例初始帧率设置为 60。保留已有实例设置，复测可能有不同帧率上限与分辨率，以运行记录和实际帧间隔为准。探针在客户端自行建造固定种子创造测试世界，游戏窗口保持可见。完成或内容断言失败后导出结果，释放模拟按键并暂停游戏，保留客户端供查看。FANCY 和 FABULOUS 分别执行相同场景。Boss 战转为生存状态并使用抗性效果，保留攻击行为。

- `manifest.json` 保存每次运行加载的精确文件、哈希和场景哈希。
- `result.json` 保存最终状态、实体实际渲染次数、GPU、错误和各场景结果。
- `run.json` 保存结果新鲜度、清单哈希、进程号及客户端是否保留。测试完成时客户端仍可运行，退出码在用户关闭后产生。运行器以新导出的结果判断本轮是否完成。
- `actions.log` 保存服务端动作及命令执行返回值。
- `server-samples.json` 保存每 20 tick 的实体种类、位置、生命值和 NBT，以及维度和玩家物品状态。
- PNG 保存实际渲染画面。探针验证非黑画面和世界／HUD 标记，最终还需结合截图、日志与内容断言逐项核验。
- `frames.csv` 保存逐帧渲染 CPU 墙钟耗时、帧间隔和粒子数量。采样窗口为场景第 70 tick 至结束前 10 tick。新探针逐帧附带主帧缓冲宽高，汇总也读取实际 PNG 尺寸，供核对窗口调整后的分辨率。
- `handoff.csv` 保存 Host 世界与 HUD 承接的逐阶段 CPU 墙钟耗时。阶段包括旧工作排空、目标查询、状态捕获、先前批次提交、原管线回调、批次状态恢复、后续批次提交、状态恢复、Host 阶段执行。

计时通过系统属性 `haikalathost.profileHandoff` 启用，样本暂存内存后导出。数据包含计时调用的开销。批次排空和回调列包含对应实际绘制工作，优化时可单独统计状态捕获／恢复。GPU 执行时间需要后续专用测量。本轮数据服务于定位承接成本，帧率上限和较短场景预热均需随数据一起解释。

## 运行

```powershell
$env:JAVA_HOME = 'C:\path\to\jdk-21'
$mods = 'C:\path\to\instance\.minecraft\mods'
.\gradlew.bat build compileStageCheckJava --offline
.\gradlew.bat runStageCheck --offline
python test/compatibility/research.py --mods-dir $mods --online
python test/compatibility/prepare.py --case immediatelyfast
python test/compatibility/run.py immediatelyfast-host
```

汇总中的 `PREPARED_PENDING_RUN` 表示该实例已重新准备，现存结果属于此前的清单。每次准备前会归档已有证据。`IN_PROGRESS` 表示当前进程已写入场景进度，还没有新的最终结果。

运行器会保留测试窗口及超时现场。传入多组测试时，上一窗口由用户关闭后才启动下一组。无人值守测试可加 `--auto-close`：先写证据，再让客户端正常保存并退出，超时现场仍会留存。`baseline-host --exercise-late-drain` 额外绘制并核验 HUD 尾批，用于对照 `batch_resume_ns`。采样期间建议保持游戏窗口尺寸，避免帧缓冲变化影响数据对比。

如果 Prism 没有下载启动清单中的某个库，可为 `prepare.py` 传入 `--runtime-cache`。只补缺失的文件，仍按该定版清单的 SHA-1 校验；不会更改 Prism 安装或覆盖已有但校验失败的库。

合并运行要求 10 个单项的目标模组与 Host JAR 哈希、场景及结果一致。会重新执行所有单项场景，再执行多模组同时活跃场景。空间不足时可让运行实例写到另一磁盘，保留原单项报告和冻结 JAR。

```powershell
$individual = (Resolve-Path .\build\reports\compatibility-20261129).Path
$combined = Join-Path $env:LOCALAPPDATA 'HaikalatHost\compatibility-20261129'
python test/compatibility/prepare.py --case combined --inputs $individual --out $combined
python test/compatibility/run.py combined-host --out $combined --timeout 7200
python test/compatibility/summarize.py --out $individual --include $combined
```

测试状态以报告及截图核验后的结论为准。初始化成功和进入世界只覆盖相应步骤。全部内容项完成后才能给出完整游玩兼容结论。

## 验收冻结 JAR

单项和合并使用同一份 JAR。单项结束后可加 `--singles` 先检查基础证据；合并后不加该参数才验收整个矩阵。校验器要求正常退出、真实产物与输入哈希吻合、每个场景有新截图且两种承接数据完整。它不代替对截图的人工检查，也不把 Confluence 占位模型视作正式模型。通过矩阵并不表示性能、长期稳定性或多显卡的门槛已完成。

```powershell
python -B test/compatibility/qualify.py --out $out --host-jar $frozenJar --singles
python -B test/compatibility/qualify.py --out $out --host-jar $frozenJar
```

Oritech 凋灵场景以真实物品交互完成灵魂沙和头颅结构。造出凋灵后固定玩家站位，只让镜头朝向活体，以免合并负载中它追逐其它生物、一直离开机台镜头；原有生成、战斗、护甲阶段和实际模型提交断言不变。
