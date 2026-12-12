# WebView 补充实现

2026-12-12。两个源码仓库共同更新：GWH 与 `F:/gw7/WearOS-Webview`。

GWH 新增设置入口、GitHub 下载管理和系统侧 Xposed 生命周期诊断。全部 WebView 二进制
仍由 WearOS-Webview 模块提供，GWH 不增加 WebView ZIP/APK/SO/JAR assets。

优先读取 GitHub 已发布资产
`https://github.com/gohj99/WearOS-Webview/releases/latest/download/update.json`，
避免匿名 REST API 配额影响模块下载；旧版 Release 缺少该文件时，回退到
`https://api.github.com/repos/gohj99/WearOS-Webview/releases/latest`。
只接受本仓库的稳定 Release 资产，验证 `SHA256SUMS`、大小、模块 ID 和
`webviewProtocol=1`，不把旧的 0.3.x 包作为增强模块安装。模块的 payload 预检保持启用。
新版模块必须先发布到 GitHub，下载按钮才会取得支持该协议的版本；对应模块版本为 0.4.0。

网络请求不附带 GitHub token，API 使用 JSON Accept，文件下载使用通用 Accept。
统一禁止缓存，并在签名资产地址返回 401/403 时从原始地址重新获取一次重定向。
错误提示包含原始请求的 host/path、失败 host、HTTP 状态及 API 限流信息，不显示签名
URL 的查询参数。浏览器 UA 不能解除 API 配额，下载仍执行 SHA-256 与协议校验。

模块安装页显示独立的版本检查、连接、下载、校验、准备安装、KSU 安装与增强配置阶段。
已知 Content-Length 或 Release 大小时显示真实下载进度条、百分比和已下载/总大小；
未知总大小时显示忙碌指示器与已下载字节，不估算百分比。下载进度按单调时钟最多每
250ms 更新一次，文件下载完成后切换到校验、安装阶段，不能将下载 100% 当成安装完成。
进度状态保存在进程级管理器中，离开页面后重新进入仍能看到正在执行的安装进度。

安装成功后，GWH 调用待生效模块的 `control.sh enhanced`。模块在第一次重启前就完成
公共库配置生成；`post-fs-data.sh` 在下次挂载前再次准备配置。此处的“一次重启”是正常
激活 KSU 模块所需的重启，不支持运行中热加载整个 WebView 系统恢复链。

模块保留系统底包，使 provider 保持系统应用身份。首次开机后，模块脚本用包管理器将
同签名 APK 安装到 `/data/app`，校验 signer、版本、FLAG_SYSTEM 和实际 sourceDir，
不会直接写 data/app 或自动降级。已安装的较新同签名 data provider 保留。安装失败保留
系统底包，并允许 GWH 手动重试；这次 APK 安装不再要求额外重启。
已有 OEM 独立 provider 只重新安装它自身的签名 APK，不换成模块包；split APK 暂不
自动重装，以免仅安装 base.apk 导致缺少拆分组件，失败时保留原 provider。

basic 模式保持原来的 `nopreload`；enhanced 模式让系统 native-loader 提前加载
plat_support，并由 fork 继承映射。loader 沿用框架原有 zygote 初始化。
公共库配置改变的是下一次开机的行为；不热卸载、不重新挂回其他模块、不修改 KSU
对任何应用的撤销设置。恢复 basic 或卸载 GWH 都不自动删除 data provider。

Xposed 的 `WearWebViewHooks` 记录平台服务启动及 provider 路径，不改 result/throwable、
不伪造系统应用标志，不关闭签名、版本或 UID 校验。它使用现有 Android System 作用域，
普通应用无需加入 GWH 作用域；增强加载本身由模块启动配置执行。

本地曾在用户要求停止编译测试前完成 GWH debug 构建及 19 项单元测试；新增模块决策
与模式测试通过，但并行运行的完整模块测试中有 JVM 因 Windows 提交内存不足而启动失败。
随后按用户指示停止编译/测试，最终源码修改未重新编译或测试。未连接手表、未验证增强
渲染链路，不能用 BOOT_MODE=enhanced 或 provider found 代替真实渲染结论。

设备验收需要确认 data 路径、zygote 的桥接库映射、撤销开启后的普通应用加载，以及
WebView 子 zygote/隔离渲染器的离线 JS/Canvas、HTTPS、输入和滚动。增强预加载的失败可能
影响 zygote 启动，沿用模块已有的恢复方法，不能承诺任意固件无条件支持。
