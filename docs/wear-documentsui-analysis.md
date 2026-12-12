# DocumentsUI 补全排查与 GWH 接入方案

2026-12-12。先通过无线 ADB 排查连接的 Galaxy Watch，再检查 GWH 和
`F:/gw7/WearOS-Webview` 的现有实现。现已在 GWH 源码实现自有文件管理提供器、独立
Wear Material 3 文件管理 Activity、设置页和 system_server SAF 重定向。现已完成本地
Debug 构建、27 项单元测试与 Android lint；未安装到手表做端到端验证，手表组件状态、
角色和权限未修改。

## 当前实现

- 设置 → 文件管理提供器：默认关闭的开关、打开文件管理器、检查存储连接、Root/系统
  Hook 状态和撤销已有 URI 授权。
- `ui/documents/DocumentsActivity.kt`：独立 Material 3 Activity，文件夹优先的卡片列表、
  路径导航、文件类型图标、主操作强调色、重命名和删除确认、长按文件夹管理。
  同一 Activity 按请求 action 提供文件选择、多选、保存与目录授权模式。
- `utils/WearDocumentsHooks.kt`：在 AMS/ATMS 改写四类标准 SAF 请求的目标 Intent，
  保留原来的结果返回链、MIME、extras 和 flags；显式指定第三方选择器、联系人 cursor
  选择以及其他 Wear stub 组件不被接管。未启用、目标组件缺失或 hook 出错时保留原请求。
- `documents/GwhDocumentsProvider.kt`：自有 authority 为
  `com.gohj99.galaxywatchhelper.documents`，通过标准 DocumentsProvider/URI grants 控制
  文件和树访问，支持创建、重命名、删除、目录关系及可寻址文件描述符。
- `RootFileWorker.java` / `RootDocumentBackend.kt`：用 GWH 自身 APK 里的 Java worker
  在 `su + app_process` 子进程执行 I/O，无额外 APK、可访问 socket 或系统服务。
  私有二进制管道带协议校验，操作超时 30 秒；读取/写入用 FileChannel，代理 FD 支持
  offset、size、truncate、append 和 fsync。句柄释放及取消时关闭 worker。
- 操作限定于当前 Android 用户的 `/storage/emulated/<user>`，拒绝路径越界及符号链接；
  新建同名文件加序号，重命名不覆盖目标。UI 和 provider 保留 GWH 应用 UID，只有文件
  后端进程使用 root。

原生下载/媒体 provider 的根目录仍只作为排查证据，初版显示这些文件所在的实际内部
存储文件夹，未整合其他 UID 的 provider，也不自动维护 MediaStore 的索引。
下一次安装新 GWH 后，需要重启加载新增系统 hook，再从设置页启用功能。运行时的
代理 FD/FUSE 支持、跨应用 URI 回传和重启后的持久授权仍需实机验收。

## 手表实测

设备为 SM-L315F，Android 16 / SDK 36，32 位 `armeabi-v7a,armeabi`，固件
`L315FXXS3BZF4`，安全补丁 2026-07-05。ADB shell 可调用 `su`，返回 UID 0；
已安装 Magic Mount-rs、NeoZygisk、Vector 和 wearos_webview 等模块。

| 检查项 | 实测结果 | 对补全的影响 |
| --- | --- | --- |
| `com.google.android.documentsui` | 包不存在 | Google 版文件界面未预装 |
| `com.android.documentsui` | 包不存在 | AOSP 版文件界面也未预装 |
| `com.android.externalstorage` | 包不存在 | 还需要补本地共享存储的 DocumentsProvider |
| `com.android.externalstorage.documents` | 查询 `/root` 返回找不到 provider | DocumentsUI 无法凭空恢复内部存储根目录 |
| `OPEN_DOCUMENT`，MIME `application/pdf` | 默认解析为 Wear `DocumentsStub`，优先级 100 | 第三方选择器存在也未成为默认处理器 |
| `GET_CONTENT`，MIME `application/pdf` | 候选包括 Wear stub、MT、AnExplorer、ReSukiSU | 当前有第三方文件选择能力，但不能据此认定系统 SAF 完整 |
| `CREATE_DOCUMENT`，MIME `text/plain` | 默认解析为 Wear `DocumentsStub`，优先级 100 | 保存文件入口同样需要处理 |
| `OPEN_DOCUMENT_TREE`，无 MIME | `No activities found` | 目录选择入口缺失 |
| `SYSTEM_DOCUMENT_MANAGER` 角色 | `com.google.android.wearable.frameworkpackagestubs` | 需要核实并完成系统文件管理器角色交接 |
| `ro.control_privapp_permissions` | `enforce` | 特权权限必须配套正确的同分区白名单 |

Wear 占位组件的完整名称是：

```text
com.google.android.wearable.frameworkpackagestubs/.Stubs$DocumentsStub
```

使用 `am start -W -a android.intent.action.OPEN_DOCUMENT -c
android.intent.category.OPENABLE -t application/pdf` 实际启动时，ADB 也报告进入这个
stub。UIAutomator 返回 `null root node`，本次没有取得可检查的界面树，不能据此描述
stub 的可见提示或认定选择文件成功。

下载和媒体 provider 均保留。普通 shell 查询被 SAF 权限检查拒绝；通过 root 只查询
根目录元数据，得到：

```text
com.android.providers.downloads.documents:
  root_id=downloads, document_id=downloads, flags=15, title=Downloads

com.android.providers.media.documents:
  root_id=images_root, document_id=images_root, flags=14, title=Images
  root_id=videos_root, document_id=videos_root, flags=14, title=Videos
  root_id=audio_root, document_id=audio_root, flags=10, title=Audio
  root_id=documents_root, document_id=documents_root, flags=14, title=Documents
```

因此，下载和媒体服务可以优先复用；内部共享存储还需要单独恢复。没有查询用户文件列表
或执行创建、覆盖、删除文件操作。

## AOSP 源码与包名

核对了 `android-16.0.0_r1` 的以下官方源码：

- [DocumentsUI 构建定义](https://android.googlesource.com/platform/packages/apps/DocumentsUI/+/android-16.0.0_r1/Android.bp)
- [DocumentsUI 清单](https://android.googlesource.com/platform/packages/apps/DocumentsUI/+/android-16.0.0_r1/AndroidManifest.xml)
- [ExternalStorageProvider 清单](https://android.googlesource.com/platform/frameworks/base/+/android-16.0.0_r1/packages/ExternalStorageProvider/AndroidManifest.xml)
- [ExternalStorageProvider 构建定义](https://android.googlesource.com/platform/frameworks/base/+/android-16.0.0_r1/packages/ExternalStorageProvider/Android.bp)
- [DocumentsUI 特权权限白名单](https://android.googlesource.com/platform/frameworks/base/+/android-16.0.0_r1/data/etc/com.android.documentsui.xml)
- [系统角色定义](https://android.googlesource.com/platform/packages/modules/Permission/+/android-16.0.0_r1/PermissionController/res/xml/roles.xml)
- [UriGrantsManagerService 授权检查](https://android.googlesource.com/platform/frameworks/base/+/android-16.0.0_r1/services/core/java/com/android/server/uri/UriGrantsManagerService.java)

用户给出的 `com.google.android.documentsui` 是 Google 版包名。AOSP 原版是
`com.android.documentsui`；`com.android.documentsui.files.FilesActivity` 是文件管理
界面，选择文件、保存和选目录由 picker 组件处理。Android 16 清单同时包含
`picker.PickActivity` 和受 feature flag 控制的 `picker.TrampolineActivity`。
GWH 应检测最终 APK 的包名和实际解析结果，同时识别 Google 与 AOSP 两种包名。

对应源码目录分别是：

```text
AOSP/packages/apps/DocumentsUI/
AOSP/frameworks/base/packages/ExternalStorageProvider/
```

两个 APK 的 AOSP 构建定义都指定平台签名和特权应用。用 AOSP 自有构建密钥签名，不会
获得三星平台签名身份。现有 GWH 是 Gradle/Compose 应用，工作区没有这两个 AOSP 源码
工程；应在匹配的 AOSP 构建环境中产出 APK，再提供给补全模块。

## 权限和默认入口必须一起验收

以下保护级别已从这台手表的 `dumpsys package permissions` 读回：

| 权限 | 手表实际保护级别 |
| --- | --- |
| `MANAGE_DOCUMENTS` | `signature|role` |
| `CACHE_CONTENT` | `signature|role` |
| `WRITE_MEDIA_STORAGE` | `signature|privileged` |
| `MOUNT_UNMOUNT_FILESYSTEMS` | `signature|privileged` |

AOSP 的 `android.app.role.SYSTEM_DOCUMENT_MANAGER` 是隐藏、静态、仅限系统应用的
独占角色，授予 `MANAGE_DOCUMENTS`、`CACHE_CONTENT`、`REMOVE_TASKS` 等权限。
该设备当前角色持有者是 Wear stub 包。将 DocumentsUI 放进 `priv-app`、增加
privapp XML，本身不能解决 `signature|role` 权限。

实现时需要确认固件的静态角色选择和重算行为，让新增的系统 DocumentsUI 获得角色，
再读回角色及实际权限。不能将普通的运行时 `pm grant` 当作这些权限的授权办法，也不能
把写入 XML 当作授权成功。ExternalStorageProvider 另需核实其声明的存储权限、
`MANAGE_EXTERNAL_STORAGE` 对应 AppOp 和 SELinux 访问结果。

入口方面，AOSP Android 16 的直接 picker filter 优先级为 100，flag 控制的 trampoline
filter 为 120；Wear stub 实测为 100。需要根据最终构建中生效的组件验证默认解析。
优先利用正常的系统角色和 intent 解析机制；若必须调整 stub，只处理 DocumentsStub
这一组件并保存原状态，卸载时恢复。整个 frameworkpackagestubs 包还承载其他 Wear
占位功能，不应整包禁用。

角色交接、目标 APK 实际授权、stub 调整后系统行为和圆屏适配均尚未实机验证。

## Xposed + GWH 替代路径

2026-12-12 补充。离线拉取本机的
`/system/priv-app/ClockworkFrameworkPackageStubs/ClockworkFrameworkPackageStubs.apk`
并读取 DEX 后，确认 `Stubs$DocumentsStub` 继承 `Stubs$BaseActivity`，没有覆盖
`onCreate`；基类 `onCreate(Bundle)` 调用 `showToast()` 再 `finish()`。所以它是一个实际
显示提示后立即结束的轻量 stub，并非藏着可以恢复的 AOSP picker。

提议验证一个**纯 GWH 分发、没有附带 AOSP APK 的 Xposed + GWH 方案**：Xposed 拦截系统
请求，GWH 实现圆屏文件选择 UI、自己的 `DocumentsProvider` 和 root-backed 文件操作。
这不是 Xposed 单独“改资源”：如果只写 hook，不实现 chooser/provider/backend，就仍然
没有能够选取和访问的文件。GWH 已经有 system_server hook，并且通过现有 Vector 设置
启用 `system/0` scope，值得先做一个限定 authority 的试验。

可以在现有 AMS/ATMS Activity 启动 hook 中，按精确 action 识别四种 picker 请求，创建
指向 GWH 文件选择 Activity 的显式 Intent，再替换启动参数中的原 Intent。现在的
`WearVpnConfirmationRedirect` 已展示如何保留 ActivityManager 原始的 `resultTo`、
`requestCode` 和调用方，并通过**直接替换目标**让目标 Activity 仍收到原始 Activity
result。组件名与 Intent filter 可直接覆盖问题 1–4：`OPEN_DOCUMENT`、`GET_CONTENT`、
`CREATE_DOCUMENT` 和 `OPEN_DOCUMENT_TREE`；添加前先排除 GWH 自己的请求，并完整保留
MIME、原有 flags、额外参数和取消结果。这个入口 hook 位于系统启动路径，可能影响所有
应用的相应请求，须有开关和精确日志。

建议单独 hook 已实测的 `DocumentsStub` 组件，只作为故障时的回退和精确目标补救：让
它跳过基类展示提示及 `finish()`，转而启动 GWH picker 并转交结果。这样需要把
`com.google.android.wearable.frameworkpackagestubs` 加入 Vector scope，并保证 stub 与
子 Activity 的返回值、重入和取消处理正确。正常实现可优先用 system_server 的直接
替换目标，不必扩大到整个 framework stub 包的 Hook。无论采取哪个 hook，都只处理
Documents 组件/action，不能全局跳过所有 stub 的 `onCreate`。

这条路不移交 `SYSTEM_DOCUMENT_MANAGER` 角色，也不安装 AOSP 的
`com.android.externalstorage`；而是让 GWH 自己成为所选文件 URI 的 provider。为了实现
真正可用的 `OPEN_DOCUMENT_TREE`，provider 要维护稳定的 document IDs、目录树成员关系
和持久化 grants，并通过 root-backed 文件操作列出、读取、创建、重命名和删除已选目录
内的文件。对于通常由 MediaProvider 管理的图片/媒体记录，初版可明确只支持底层文件
和 URI，而不要暗示自动更新 MediaStore 数据库。

手表已有的 root 足以让独立 root 子进程读写共享存储路径；**GWH UI/provider 仍运行在
应用 UID**。读写服务须使用受限的 root bridge，明确白名单为用户文件目录，把 document ID
映射到规范化后的真实路径，并拒绝 `..`、符号链接逃逸及 `/data` 等未授权位置。Vector
把 hook 注入 system_server 并不会让该进程自动成为 root；实际 I/O 需要 GWH app 的受控
root 命令通道或独立受限的 root 服务。

自定义 `DocumentsProvider` 也不是仅加 `android:permission` 字符串就能工作的普通
provider：AOSP `DocumentsProvider.attachInfo` 会拒绝没有导出、没有 URI 授权，或读写
权限不是 `MANAGE_DOCUMENTS` 的 provider；这个权限在手表上是 `signature|role`。
上述清单保护不意味着 GWH 自己必须持有 `MANAGE_DOCUMENTS`。Android 16 AOSP 的
`checkHoldingPermissionsInternalUnlocked` 在 `pi.applicationInfo.uid == uid` 时直接
返回 true。因此，当 picker 与 provider 同属 GWH UID 时，GWH 可以访问并正常授权自己
provider 的 URI；客户端依靠用户选择后获得的 URI grant 访问，不必持有全局
`MANAGE_DOCUMENTS`。访问其他 UID 所有的系统 provider 则是另一回事。

先测以下三个最小端到端用例，再决定是否扩展，而不是直接 hook 通用 permission API：

1. `GET_CONTENT` 返回一个实际可读的 GWH `FileProvider` 缓存副本，验证原调用方收到
   URI 和可读 URI grant。
2. `CREATE_DOCUMENT` 返回一个 GWH provider 新建的文件，验证调用方可打开输出流并且
   写入的数据能经 root-backed 后端落到用户选中的目录。
3. `OPEN_DOCUMENT_TREE` 返回一个 prefix + persistable tree URI，另一个测试 app 在重启
   后可 queryChildren、读和写测试目录。

URI grant 可以沿用标准机制，无需预设要 hook `UriGrantsManagerService`：

1. GWH picker 与自有 `DocumentsProvider` 使用相同应用 UID，provider 允许 URI grants。
2. picker 以 GWH 的正常应用身份通过 Activity result 返回本 provider 的 `content://` URI，
   按选择模式附带 read/write flags；多选使用 `ClipData`。
3. 目录选择返回 tree URI，提供 prefix 和 persistable flags；调用方需要持久访问时再调用
   `takePersistableUriPermission`。provider 通过稳定 document IDs 和 `isChildDocument`
   保证访问范围，读写后端用 root 执行实际文件操作。
4. 系统按已有 Activity result、UriGrants 和 DocumentsProvider 机制完成授权与检查。

GWH provider 的 `MANAGE_DOCUMENTS` 声明用于挡住没有 URI grant 的其他应用，而不是要求
provider 自身也持有该权限。先前把这两件事混为一谈、把 URI-grant hook 设为前置条件是不
准确的，已按 same-UID 源码分支更正。root 用于底层文件 I/O；正常 URI 授权以 GWH UID
发起，不能让 root/system UID 代替应用作为 grant 来源。

因此优先方案是 **Xposed 接管入口 + GWH picker/provider + root 文件后端 + Android 标准
URI grants**。它不要求移交系统文档管理角色，也不要求给 GWH 全局放行
`MANAGE_DOCUMENTS`。只有确实要整合其他 UID 的系统 DocumentsProvider，才需要另行
处理那些 provider 的管理权限。以上已核对 AOSP 源码，尚未声称在 One UI 手表上完成
跨应用和重启后持久授权验证；本地构建、27 项单元测试和 Android lint 已通过。

### 这条路线的边界

- Xposed **可以把 picker 请求从会 toast/finish 的 Wear stub 路由给 GWH**，也可以把
  stub 精确替换为真正的文件选择 Activity。GWH 需要提供自己的选择 UI；无需修改系统
  “资源”来达到这个目的。
- Xposed 可以 hook system_server 的调用点；它不会凭空安装一个
  `ExternalStorageProvider`、创造 `content://com.android.externalstorage.documents/`
  根目录，或让下载/媒体以外的文件自动成为系统文件。
- GWH 的图标、文案、布局或 XML 资源最多改变自己页面或现有 stub 的表现，不能补出
  `DocumentsProvider`、content URI 能力或系统角色。
- `FileProvider` 可以用于经 URI grant 分享一个由 GWH 实际可读写的普通文件；它不是
  通用 tree provider。目录树使用 GWH 自有 `DocumentsProvider` 和标准持久 URI grants。
  两种接口都不能保证所有直接使用 `file://`、绝对路径或依赖 MediaStore 私有行为的旧 app
  兼容。

GWH 已有的 system_server VPN consent redirect 与这里的路由 PoC 可共用
AMS/ATMS 启动识别、组件有效性检查和 fail-open 日志结构；**VPN 的 Activity、信任条件
和 AppOps 授权不能复用到 Documents picker**。

## 在 GWH 中的接入位置

当前优先方案不附带额外 APK 或新增 KSU payload：GWH APK 实现选择器 Activity、自己的
DocumentsProvider 和 root bridge；已有的 `SystemServerHook` 接入精确的 SAF 路由，URI
授权沿用系统标准机制。GWH 设置页增加“文件管理”入口，可打开自身文件界面、检查 root
连接、Xposed scope 和 SAF 测试状态。系统角色与 stub 保持原状，不作为安装成功的假指标。

可直接参考的现有代码：

| 现有文件 | 可复用的职责 | DocumentsUI 的新增工作 |
| --- | --- | --- |
| `utils/SystemServerHook.kt` 与 `utils/WearVpnConfirmationRedirect.kt` | Android System 注入、AMS/ATMS 精确启动参数识别与安全 fallback | 新增 SAF 路由，保留调用方和结果返回链；不复用 VPN 条件 |
| `utils/ModuleManager.kt` | 已有 root 通道及权限状态检查 | 增加受限的文件后端 API；不要在 UI/provider 主进程伪称 root |
| `app/src/main/AndroidManifest.xml` | GWH Activity、`FileProvider` 注册方式 | 声明 DocumentsPicker Activity 和自有 DocumentsProvider |
| `ui/main/settings/SettingsPage.kt` | 设置菜单 | 增加文件管理补全入口 |
| `ui/Routes.kt`、`ui/MainActivity.kt` | 页面路由 | 注册文件列表与 picker 页面 |
| `res/values/strings.xml` 及其他语言资源 | 设置文案 | 增加对应本地化字符串 |

文件路径表以 `app/src/main/java/com/gohj99/galaxywatchhelper/` 为代码基准。
WebView 的下载和安装实现可以参考，但其 APK 协议、增强预加载及 provider 修复脚本
不适用于 DocumentsUI，不能直接套用。

只有原型显示必须保留 AOSP `FilesActivity` UI、AOSP provider authority 或 OEM MediaStore
集成时，再评估可选的 KSU 系统组件 payload。那时需要先验证 signed APK、角色/权限和
boot 后 provider 路径，再接 GWH 的安装、诊断和恢复 UI；当前没有把这些二进制作为前提。

## 待实机验收

1. 实际文件管理界面能够显示内部共享存储及其中的下载、媒体文件夹；圆屏上导航、菜单及确认
   按钮可操作。
2. GWH 或独立测试 Activity 分别发起 `GET_CONTENT`、`OPEN_DOCUMENT`、
   `CREATE_DOCUMENT`、`OPEN_DOCUMENT_TREE`，确认均能返回正确结果；结果回到
   原调用方，取消也能正常返回。
3. 检查 MIME 过滤、单选/多选和返回的 URI flags。`OPEN_DOCUMENT` 与目录选择需验证
   持久化授权，使用应用自建临时文件验证重启后的访问；不能只以界面能启动作为成功。
4. 禁用与重启 GWH hook 后，四类 intent 返回原系统行为；root bridge 拒绝测试目录之外
   的路径。自有 URI grants 可以被读回及按需撤销，用户文件留在原位置。

## 本地验证

已执行并通过：

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug --max-workers=1 --no-parallel --console=plain '-Pkotlin.compiler.execution.strategy=in-process'
```

27 项单元测试全部通过，0 失败、0 跳过。其中新增 `RootFileWorkerTest` 的 8 项测试覆盖：
路径越界与绝对路径拒绝、同名创建不覆盖、重命名不覆盖、随机读写与 EOF、truncate/append、
非法 I/O 范围、根目录保护与递归删除、符号链接拒绝。测试使用隔离临时目录，不需要
root 或 Android 设备；入口仍限定为 `/storage/emulated/<user>`。

产物为 `app/build/outputs/apk/debug/app-debug.apk`。lint 对现有系统 WebView Hook 的隐藏
API 检查和全应用查询权限作了局部说明；未全局禁用相关检查。项目仍有既有警告。
这些检查不能代替上面的手表端验收。
