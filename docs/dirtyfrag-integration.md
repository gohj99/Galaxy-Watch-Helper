# DirtyFrag 集成说明

当前实现把 DirtyFrag 的 ARM64 和 ARM32 helper、bootstrap 都放进 APK，由 CMake 从 Native
源码编译。运行时根据设备用户空间 ABI 提取对应条目，并通过对应的 Android linker 启动。

## 已接入内容

- `Settings → Temporary Root` 页面
- `IpSecManager`、SPI、AES-CBC 参数准备
- ARM64/ARM32 `libdfroot.so` 和 `libbootstrap.so` 的 Native 源码构建
- `splicehelper.c`、ARM32 Thumb shellcode、ELF32/ELF64 parser 和 KMI 内核模块表
- BakaSU `libksud.so` 检测与 device-protected storage staging
- 按 `androidNN` KMI 和 `5.10/5.15/6.1/6.6/6.12/6.18` 内核线选择内置模块
- 自动探测 system、system_ext、product、vendor、odm 和 Android Runtime APEX 中的 32/64 位运行时路径
- DirtyFrag 的 GPL-2.0 许可证文本

DirtyFrag 内核模块内部使用 `/data/user_de/0/df.root`。GWH 的 shellcode 在触发模块前创建
指向 GWH device-protected 数据目录的临时符号链接，因此不需要改变 GWH 的 applicationId。

## 当前边界

`dirtyfrag/ko` 中按 KMI 组织多份 `.ko`，运行时由 helper 根据内核 release 选择对应内核线。
这些模块是 KMI 级别的通用镜像，不按 Galaxy Watch 型号单独生成。当前 `android14-6.1` 模块已使用
本地 Android 14、6.1.134 内核源码、设备配置和 Android Clang 工具链重新编译。应用 `.so`、
`bootstrap` 和 `splicehelper` 都由当前项目的 CMake 从源码编译。
不同设备仍需实机日志确认厂商内核的 vermagic、符号 CRC、目标文件布局和模块签名策略是否兼容。
32 位用户空间使用 ARM32 helper、crash_dump32、ELF32 parser 和 Thumb shellcode，64 位用户空间
使用对应 ARM64 payload。内核仍必须是 ARM64，并且需要匹配内置 KMI 模块表。

helper 会在写入 `crash_dump` 或 vendor 文件前检查模块 ABI。带有 `__versions` 的 KMI 镜像按
符号 CRC 工作，可以跨同一 KMI 的 release 字符串使用。没有 CRC 表的镜像必须与运行中的完整
kernel release 相同，否则会直接停止并在日志中给出两边的版本，不再触发 shellcode。

首次测试失败时应重启手表后再尝试。DirtyFrag 的 `/dev/df` 互斥标记使同一次开机不能安全地
重复执行 exploit。

vendor 文件的 CBC 写入先通过 `crash_dump32/64` bridge 读取旧字节，用于计算每个 16 字节块的
CBC 参数。正式写入时，另一个常驻 bridge 按偏移直接把 vendor 文件页 `splice` 到发包 pipe，保留
DirtyFrag 修改 page cache 所需的文件页引用。bridge 在整份模块写完后退出，避免每个块都启动进程。

`insmod` 的状态位不能单独证明模块没进入初始化函数。GWH 模块可能在 `dfroot_init` 中早期返回，
而 `/dev/dfm0` 只在后续 usermodehelper 阶段创建。ARM32 shellcode 会把 insmod stderr 写到
`/data/user_de/0/df.root/insmod.stderr`，让 GWH helper 在等待完成后读取具体加载器错误。
