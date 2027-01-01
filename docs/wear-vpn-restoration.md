# Wear OS VPN 实验性恢复（当前实现）

## Android 17 适配进展

在 SM-L315F 的 L315FXXU3CZK2（SDK 37）上，原版开关已经为 `1`，但 `service check vpn_management` 返回 `not found`。
Clash 的崩溃日志显示 `VpnService.prepare()` 在空的 `IVpnManager` 上调用 `prepareVpn()`。此时尚未进入应用授权或创建隧道的流程。

手表的 `services.jar`、`libandroid_servers.so` 和 Connectivity APEX 的五个 JAR 与本地 CZK2 固件的 SHA-256 一致。
对比 BZF4 和 CZK2 的 DEX 可以看到两处不兼容。

- `SystemServer` 的启动回调从 `$r8$lambda$_Ik9fEJxxT_3L9POeIJQOWRQjbw` 变成 `$r8$lambda$tzFF_TagKSRqSQK71ru_nTOd1oY`。原代码按旧名字查找，找不到就退出。
- CZK2 的 `services.jar` 没有原来的 `com.android.server.connectivity.Vpn` 类。即使底层仍导出 JNI 注册函数，原 Java 桥也无法使用。该导出的 REA 静态记录为 `ev_d692edcd3fe25a3b5a64b5dfd18c921fdd0245d67945c961411c563ac1b331db`。

本次已核对 CZK2 的 52 项方法签名和 29 个 Binder 事务编号。本地 `:app:testDebugUnitTest` 通过。
**新代码尚未在手表上运行。服务注册、授权页、TUN 和实际联网仍待验证。**

## Android 16 历史记录

2026-11-27，SM-L315F / fresh7ul，Android 16 / SDK 36，增量 L315FXXS3BZF4。
**代码已集成进原 GWH。普通 VpnService 的服务端路径已实现；这版恢复代码尚未在手表上运行，不能称修复成功。**

2026-11-28：用户已尝试上一版，报告创建NetworkAgent失败。已修复直接实例化抽象类的错误，
改为GWH具体子类；新版构建及15项本地测试通过，重新上表结果待确认。
见 [本次修复和产物](wear-vpn-networkagent-fix.md)。

用户在固件确认被裁剪后扩大任务范围，授权通过 GWH 补回缺失逻辑，并由 GWH 为所选 VPN 应用设置
ACTIVATE_VPN。本实现据此新增自身 Binder 后端，不再尝试拦截一个已经从服务端消失的标志调用。
没有独立 Xposed 模块，没有替换 services.jar、全局改 watch 特征或关闭 SELinux。

2026-12-11：按用户要求删除恢复后端和系统 VPN 确认页的型号、设备代号、Build.ID、固件增量版本
及 Android API 版本白名单，不再根据这些信息拒绝启用或跳过启动。
恢复后端和确认页是两个独立开关；应用授权、平台接口和启动状态检查保留。
此次仅修改源码，未编译、未运行测试。

## Android 16 实机记录

在用户连接的手表上执行了只读 Root 查询，并把文件拉到
`F:/gw7/root/vpn/live-20261127/`；之后按用户要求停止访问手表，可以断开 ADB。

- `service check vpn_management`：`Service vpn_management: not found`。
- `cmd vpn_management help`：退出码20，`cmd: Can't find service: vpn_management`。
- services.jar/framework.jar 的哈希与最初附件完全相同。
- 实际 boot/system-server/standalone classpath，加上 system_server 已映射的其他系统 JAR，
  共85个 JAR、91个 DEX、93597个 class_defs。全部扫描未发现主 VpnManagerService
  或任何 IVpnManager.Stub 的子类；service-connectivity.jar 中也没有迁移后的实现。
- 原 `com.android.server.connectivity.Vpn` 只剩部分方法，没有 prepare/establish 主路径；
  所以单独补注册、Hook 标志或 ART 去优化都不够。
- `/dev/tun` 存在，标签 `tun_device`，权限0660、system:vpn；内核 `CONFIG_TUN=y`。
- connectivity、netd、network_management、**netpolicy**、ipsec、network_stack、dnsresolver 均 found。
  初次查询中的 `network_policy` 不是该服务实际 Binder 名，后续已用 netpolicy 纠正。
- `/system/lib/libandroid_servers.so` 仍导出 VPN JNI 注册函数；7个 JNI 方法的名字、签名、
  ARM 实现和原 Vpn 类相符。这些函数不访问 receiver 的 Java 字段。
- 系统 VPN 授权组件实际指向
  `com.google.android.wearable.frameworkpackagestubs/.Stubs$VpnStub`；
  它继承的 BaseActivity.onCreate 只显示 Toast 然后 finish，没有授权实现。
  因此授权页由 GWH 在 system_server 的 Activity 启动入口按该资源动态重定向，用户确认后经 Root
  设置对应 VPN 包的 AppOps。
- 实际 `ro.build.id` 是 **BP2A.250325.020**，`ro.build.display.id` 才包含三星增量后缀。
  已修正最初安全门中错误拼接的 Build.ID。

关键原始证据：`classpath-dex-audit.txt`、`vpn-surface-audit.txt`、
`jar-inventory.json`、`extra-jar-inventory.json`、`vpn-dialog-smali/`、
`kernel-vpn-config.stdout.txt`、`firmware-hashes.stdout.txt`。
所有采集命令及退出码另存同目录 JSON，stdout/stderr 分开保留；没有过滤掉错误文件。
启动日志缓冲中未找到目标历史日志，不能把该负结果当作没有执行过启动代码的证据。

原件及 Smali 的更早分析见 [固件分析记录](wear-vpn-analysis.md)。其中的“受阻开关”描述是
用户扩大范围前的初次版本，当前行为以本文件为准。

## 恢复路径和启动安全

仍使用传统 Xposed API82和项目打包的Vector v2.2-3080，不加入libxposed。

1. `SystemServerHook` 的原 android/system_server 入口调用 `WearVpnRestore`。
   不检查型号、设备代号、Build.ID、固件增量版本或 Android API 版本。
   若 activity Binder 已存在，按晚注入跳过，不在已运行系统里补注册。
2. `startServiceFromJar` 命中 `ConnectivityServiceInitializer` 时记录系统服务管理器。阶段 550 也能取得管理器。
   按参数类型识别 `SystemServer` 的启动调用者并尝试去优化。即使找不到该方法，已经安装的回调仍然保留。
3. 在 `startBootPhase` 进入阶段 600 前尝试恢复。如果阶段回调没有命中或初始化失败，在按参数特征唯一匹配的 `SystemServer` 启动回调正常返回后再尝试一次。
   两条路径都无需反射访问 Android 17 限制的 `ConnectivityManager.systemReady()`。
   使用系统 Context 读取 `gw_wear_vpn_restore_enabled`，只有值为 `1` 且系统尚未注册 `vpn_management` 才继续。
4. 验证平台接口、29 个 Binder 事务编号和可用的 TUN 实现。先初始化网络提供者，再发布 Binder 并读回确认身份。
   成功后移除临时回调，按设置安装授权页 Hook。任一入口已完成注册，其他入口都不会重复注册。
5. 初始化失败时清理 GWH 创建的资源，保留原始系统调用结果。可通过 `GWSystemServerHook` 日志区分接口检查、服务注册和隧道建立。

## 系统 VPN 确认页

`WearVpnConfirmationRedirect` 在 `ActivityManagerService.startActivityAsUserWithFeature`
和 `ActivityTaskManagerService.startActivityAsUser` 中按实际参数类型定位 Intent、调用包、result Binder
和 requestCode。它只处理同时满足以下条件的启动：

- VPN 提供服务已启用，且 `gw_wear_vpn_consent_enabled` 为 `1` 或未设置。读取失败时保留系统行为。
- 调用包声明了受 `BIND_VPN_SERVICE` 保护的 `VpnService`。
- Intent 组件等于运行时资源 `android:string/config_customVpnConfirmDialogComponent` 的当前值。
- 启动有有效 result Binder 和非负 requestCode。

命中后只复制 Intent 并替换为导出的
`com.gohj99.galaxywatchhelper.ui.vpn.VpnConsentActivity`，保留原 result 路由。
Activity 再次校验调用包、VPN 服务和开关；“允许”按钮执行 `ACTIVATE_VPN allow`，读回确认成功
后才返回 `RESULT_OK`，失败停留在页面并显示命令输出。禁用开关后下一次重启不会产生有效重定向。
去优化仅针对已确认的启动方法；反射、定位、去优化失败都会保留平台原始启动行为。

## 普通 VPN 应用路径

`WearVpnBinder`遵循实际固件的IVpnManager wire协议，使用平台VpnConfig/Network Parcelable，
本功能不在APK中打包IVpnManager、NetworkAgent、VpnConfig等平台实现或三星二进制。

- prepare：核对调用UID、包名、所属用户及ACTIVATE_VPN；切换owner时撤销旧owner的netd protect许可，
  为当前owner允许protect。跨用户与管理员调用保留对应平台权限检查。
- establish：重新核对授权、用户限制、包UID和受BIND_VPN_SERVICE保护的服务声明；
  创建TUN、设置地址、绑定实际VpnService、注册VPN NetworkAgent，并返回PFD给原应用。
- NetworkAgent设置VPN transport、owner/admin UID、当前用户及受限子用户的UID范围、
  allowed/disallowed应用及SDK sandbox范围、DNS、路由、代理、MTU、计费和underlying网络。
  未允许的地址族添加unreachable默认路由，避免地址族意外绕过。
- 支持动态add/removeAddress、setUnderlyingNetworks、getVpnConfig和基本状态查询。
- 应用关闭TUN、服务断开、授权撤销、包卸载/重装、用户停止/移除会清理自身会话。
  每约 3 秒检查接口状态。GWH 的 NetworkAgent 子类直接接收 `onNetworkUnwanted()` 回调，忽略已被替换的实例。
  netd保护许可撤销失败保留待重试UID，阻止在未处理旧授权时准备新owner。
- **不支持平台内置IKEv2/旧式profile、profile存储、always-on/lockdown。**
  查询返回相应空状态；请求启用这些功能明确抛不支持，绝不返回虚假成功。
  软件名称里的WireGuard/OpenVPN等不影响判断，关键是它使用应用VpnService处理自身协议。

### TUN 实现选择

- 若系统保留 `Vpn` 和七个匹配的 JNI 方法，使用 `NativeVpnBridge`。它通过 `Unsafe.allocateInstance` 获取接收对象，先对回环接口做只读检查。
- 若该接口不可用，`ConnectivityVpnBridge` 通过已启动的 Connectivity APEX 类加载器查找 `ServiceConnectivityJni.createTunTap` 和 `bringUpInterface`。用 netd 配置 MTU、增删地址和停用接口。仍由 VPN 自己的 NetworkAgent 处理路由和 UID 范围。
- 仅在获授权的应用调用 `establish` 时创建 TUN。开机检查不会创建测试网络。

## GWH 内的应用授权

设置 → VPN 管理器补全。提供服务默认关闭，授权提示默认开启，提供服务生效后才会显示提示。修改启动设置后需重启。
“选择VPN应用”复用既有软件列表，仅列出声明受BIND_VPN_SERVICE保护的VpnService的应用。
选中记录仅用于UI，不参与开机早期配置读取。

点击授权/撤销时重新校验包名和VPN服务，限定当前Android用户及所选包执行：

```sh
su -c "cmd appops set --user 0 <已选择且验证的包名> ACTIVATE_VPN allow"
su -c "cmd appops get --user 0 <同一包名> ACTIVATE_VPN"
su -c "cmd appops set --user 0 <同一包名> ACTIVATE_VPN ignore"
```

上例user0与本机手表对应，代码按当前UID计算用户号，不硬编码所有用户。
代码拒绝含Shell元字符的包名，保存写后读回的完整输出，只有结果相符才显示已确认。
按钮操作由用户主动执行；本次离线开发没有为任何设备应用实际授权。
授权不创建服务，也不自动启动VPN应用或VPN连接。

## 修改文件

| 文件 | 用途 |
| --- | --- |
| utils/WearVpnRestore.kt、SystemServerHook.kt | 原模块启动集成、启动阶段保护、精确去优化、早期配置、注册/ready日志 |
| utils/vpn/VpnTun.java、NativeVpnBridge.java、ConnectivityVpnBridge.java | 按接口能力选择 TUN 实现 |
| utils/vpn/VpnPlatform.java | 精确平台反射、LinkProperties/NetworkCapabilities/NetworkAgent/用户范围 |
| utils/vpn/WearVpnService.java | 自有会话、权限、AppOps、TUN、生命周期和资源清理 |
| utils/vpn/WearVpnBinder.java | 实际IVpnManager协议及明确的不支持路径 |
| utils/vpn/VpnUidPolicy.java | 可独立测试的用户/应用/SDK sandbox UID路由计算 |
| utils/ModuleManager.kt、WearVpnApplications.kt、WearVpnAppOpsAuthorization.java | 配置、候选验证、选择、单应用Root授权及读回 |
| ui/main/settings/WearVpnSettingsPage.kt、WearVpnApplicationSelectionPage.kt | VPN恢复和应用授权界面 |
| utils/WearVpnConfirmationRedirect.kt、WearVpnConsentContract.kt、ui/vpn/VpnConsentActivity.kt、utils/WearVpnAuthorizationFlow.kt | 系统确认页重定向、导出授权Activity、Root AppOps授权及读回 |
| WalletTargetSelectionPage.kt | 软件列表最小泛化，钱包原默认行为保持 |
| MainActivity.kt、Routes.kt、SettingsPage.kt、英/中文strings | 现有导航与设置集成 |
| app/build.gradle.kts、app/src/test/... | JUnit依赖及路由/命令安全测试 |

没有更换注入框架、修改Manifest权限或旧侧键/Freecess业务函数。原未提交改动和暂存状态保留。

## 验收与后续上表验证

Android 16 历史构建命令如下。

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease --console=plain
.\gradlew.bat :app:lintDebug --console=plain
```

本地测试覆盖UID范围/跨用户/SDK sandbox/排除列表、Shell包名注入、按用户及包限制授权、
不确定AppOps读回不报成功。另对实提固件核对35项平台方法签名和全部29个Binder transaction编号。
这些验证不能替代Android Binder、JNI、netd和Connectivity在手表上联动运行。
最终Debug/Release构建及11项测试通过；完整lint仍有原QUERY_ALL_PACKAGES错误。
APK哈希、签名、准确命令和日志位置见 [本轮构建记录](wear-vpn-restoration-build.md)。

手表上建议按以下顺序验收，均保留完整输出，未执行的不能算已通过：

1. 用户安装与现有签名相容的GWH APK，在Vector为原GWH模块选Android系统作用域。
2. 打开“启用 VPN 提供服务”，按需打开授权提示，然后完整重启手表。
3. 确认日志出现 `TUN backend=ConnectivityVpnBridge`（CZK2）或 `TUN backend=NativeVpnBridge`（BZF4），随后应出现 `vpn_management ready via`。
4. 触发 VPN 应用的 `VpnService.prepare()`，确认系统启动被重定向到 GWH 授权页；允许后确认 AppOps
   读回 `allow`，再由该应用正常发起 VPN 连接。也可继续使用 GWH 列表中的主动授权入口。
5. 检查establish日志、实际隧道及真实网络访问；测试断开、重连、关闭TUN及撤销授权后的清理。

```sh
su -c "service check vpn_management"
su -c "dumpsys vpn_management"
su -c "logcat -d -v threadtime -s GWSystemServerHook:I '*:S'"
```

found只证明Binder名字存在；dumpsys应显示ready=true。建立TUN和实际联网要分别验证。
aflags仍显示enabled/read-only不是此实现失败的证据，因为没有修改该编译期配置记录。
日志不记录DNS、路由内容、流量、订阅、密钥或隧道配置。

禁用：GWH关闭恢复开关后手动完整重启；立即停用特定VPN可撤销该应用授权。
若需禁用整个GWH模块，实际Vector CLI为：

```sh
su -c "/data/adb/modules/zygisk_vector/cli modules disable com.gohj99.galaxywatchhelper"
```

之后完整重启。此命令需要可用Root shell与Vector daemon；无法开机时不保证可运行。
若能进入KSU管理器可禁用实际Vector模块；没有设备已验证的按键安全模式，不编造恢复步骤。

新版本的真机验证状态见文首。
