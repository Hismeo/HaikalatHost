# HaikalatHost · reremake

## 开发原则

- 写新功能前，先查 `gradle/haikalat.gradle` 锁定版本的 Core 源码和 `gradle/haikalat-api.allowlist`。优先复用，缺什么补什么。
- Host 定义 Minecraft 的渲染流程和 Pass。Core 提供通用渲染能力，不引入游戏逻辑。
- 接管一个阶段，就移除对应的原版绘制和多余补丁。禁止用包装方法把整段绘制转回原版。
- 先读现有实现，保留验证有效的算法。避免重复扫描、重复构建和每帧全量复制。

## 隔离与兼容

- `host-renderer` 必须能脱离 Minecraft、Blaze3D、NeoForge、Mixin 和 ASM 独立编译。
- 游戏数据读取、资源转换和模组回调集中在 `host-neoforge`。渲染器定义接口，适配器实现接口。
- 优先用公开 API 和事件。Mixin 只做入口、必要通知和字段访问，业务代码不得导入 `mixin` 包。
- NeoForge 事件按原顺序派发一次。外部绘制返回后，重新校验渲染目标和状态。
- ASM Adapter 可关闭。每条 GL 调用只执行一次，无法确认覆盖时提前交权。

## 验证与沟通

- 代码写完后统一跑 `gradlew.bat check`。改动渲染流程时，实机核对画面和事件顺序。
- 性能结论用同场景实测。区段加载分别测排队、构建、上传和首次可见耗时。
- 回复简洁，先说结果、风险和未验证项，不复述需求。
