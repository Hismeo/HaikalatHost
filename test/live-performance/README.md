# 独立 Minecraft 客户端性能测试

运行 NeoForge 21.1.267 的生产客户端，不使用开发启动器。`vanilla` 表示同一 NeoForge 客户端只有观测探针、没有更换原版渲染器。每个变体从同一份只读存档复制到独立实例；JAR、存档、窗口与启动参数在输出目录留档。基线为指定 JAR，不从日期、文件名或 Git 状态推断。可选 Sodium 参考独立运行，不与 Host 共存。

缺少已固定版本的 Prism 依赖时，可通过 `--runtime-cache` 读取备用文件；只用于缺失项且仍校验启动清单的 SHA-1，不写入 Prism。

```powershell
$env:JAVA_HOME = 'C:\path\to\jdk-21'
.\gradlew.bat jar --offline
$before = '<冻结的优化前 Host JAR 的绝对路径>'
$after = '<优化后 Host JAR 的绝对路径>'
$world = '<测试存档目录的绝对路径>'
$out = Join-Path $env:LOCALAPPDATA 'HaikalatHost\release-perf\paired-example'
python -B test/live-performance/run.py --out $out --world $world --variant vanilla `
    --variant "before=$before" --variant "after=$after" --distance 16 --repeats 2
```

- 固定相机与按实时时长转一周分别采样，样本包含相邻窗口交换的间隔。渲染距离、模拟距离、实际帧缓冲尺寸、画质、限帧/VSync 及焦点会核查。开启 `--allow-unfocused` 的运行不要用于对比。
- 计数器记录真正在渲染线程使用的 CPU 时间；`render_wall_ns` 是渲染事件间的墙钟，包含驱动等待。成对的 OpenGL GPU 时间戳覆盖同一渲染事件范围，不含最终呈现，也不等同于 GPU 忙碌时间。采样时只读取已可用的查询，未取到的帧留空；阶段结束后在计时外回收余下查询。
- `gpu-system.csv` 与 `summary.csv` 的 `vram_system_*` 来自 NVIDIA 适配器总占用，包含其他进程。不能作为 Host 独占显存，非 NVIDIA 或未采到时保持为空。
- `--repeats 2` 第二轮反序；请避免同时编译、运行其他游戏或基准。记录可能干扰的后台负载，不能用受干扰帧证明收益。`--jfr` 只做诊断，单独跑；用 `java test/live-performance/JfrProfile.java <单次运行目录>` 生成采样热点表。
- `--variant-property after:key=value` 配置 JVM 参数 `haikalathost.key`；`--variant-config after=文件路径` 则安装真实 TOML 配置进行启动验证。普通窗口保存证据后会正常退出，超时保留线程栈；如需手工查看窗口，可加 `--keep-window`。

## 冷区块移动与缓存诊断

`--traverse` 用客户端收到并渲染后才确认的服务器位置步进替代固定/转动。它在同一主世界副本上从指定高度朝东走完固定路程，等待最后一步两秒后停止；需要可证明的客户端区块加载和卸载，缺任何一个都不接受结果。它是可重复的脚本位移压力测量，不声称等同于玩家连续飞行，也不保证加载的区块此前未在磁盘生成。

比较移动组时，除了同一路线和区块流入／流出数，还核对 `result.properties` 里的 `upload_ready_at_end`。值为 `false` 只是说采样结束时原版未报告所有区段已就绪，不能假设两边完成了完全相同的上传工作。

```powershell
python -B test/live-performance/run.py --out $out --world $world --variant vanilla `
    --variant "before=$before" --variant "after=$after" --distance 16 --yaw -90 `
    --traverse --travel-steps 64 --travel-step-blocks 16 --travel-interval-ticks 6
```

另跑一次带 `--host-property terrainStats=true` 的诊断，可以从支持该诊断的构建导出 `terrain-storage.csv`。其中 `sourceVertex/Index` 是从原版上传钩子观察到的常见地形输入字节，`v/iReplica` 为 Host 写入副本的字节，`v/iMigration` 为扩容迁移字节，`v/iStorage`/`v/iLive` 为已分配及有效逻辑字节，单位都是字节。`*Ns` 是 CPU 墙钟，包含驱动等待，不能当作 GPU 执行时间。跨过采集边界的秒桶不归入场景；原始日志保留。诊断结果不与未启用计时的正式 FPS 结果混用。

## 同一客户端往返压力与缓存观测

`--travel-legs` 大于 1 时交替东行和返回原点。`--travel-steps` 是每程的步数。每个终点必须同时满足当程有客户端区块加载和卸载、区块数量稳定且绘制队列连续三秒就绪，才进入下一程。`route-legs.csv` 给出终点、每程事件数和稳定区间；`terrain-leg-storage.csv` 只纳入完全落在稳定区间内的存储秒桶。应比较同一端点（东端与东端，起点与起点）。缓存容量不要求在同一世界中收缩；须同时观察有效字节、容量上限和是否在重复相同负载后仍持续增长。换存档和关闭时的释放另由生命周期断言验证。

```powershell
python -B test/live-performance/run.py --out $out --world $world --variant "after=$after" `
    --distance 16 --yaw -90 --travel-altitude 190 --traverse --travel-steps 64 `
    --travel-legs 8 --travel-interval-ticks 10 --timeout 900 --host-property terrainStats=true
```

这个带诊断的多程结果不与未插桩、单程移动的 FPS 混用，也不是长时间覆盖不同材质包、模组组合或驱动的保证。

### Windows 渲染线程等待诊断（不用于 FPS 验收）

`prepare_wait_trace.py` 从现有 `renderlevel-causes` 证据目录复制一份独立探针，原目录和正式 Host JAR 均不修改。仅适用于 Windows x64。探针用 WinSDK `winternl.h` 的 `SystemProcessInformation` 记录布局，在被测 GL 调用持续至少 2 ms 时，由进程内的独立线程查询渲染线程状态；不挂起线程，不插入 GL fence 或 GPU 查询。实验前以已知 sleep 和 spin 校准，校准失败或丢记录则不能解释结果。

```powershell
$source = 'run/release-evidence/renderlevel-causes-20261129'
$trace = 'run/release-evidence/renderlevel-waits-20261129'
python -B test/live-performance/prepare_wait_trace.py $source $trace
python -B "$trace/tools/run.py" --java-home $env:JAVA_HOME --out "$trace/sample-r01" `
    --world $world --variant "candidate=$after" --distance 16 --traverse --travel-steps 64 `
    --travel-interval-ticks 8 --travel-altitude 190 --yaw -90 --no-vram --no-gpu-timing
python -B test/live-performance/summarize_wait_trace.py "$trace/sample-r01"
```

`thread-state-call-summary.csv` 对齐单次 GL 调用和一帧，保留没有观测到状态的长调用；`thread-state-path-summary.csv` 按路径和耗时阈值列出样本覆盖。`Waiting` 或 `Ready` 只是在该次快照里观测到的状态，不能用快照率换算等待时长，也不能用原生等待原因枚举判定 GPU、驱动事件或锁的所有者。完整调度与 GPU 事件时间轴仍需要单独的系统级观测。
