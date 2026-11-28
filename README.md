# LEA Audio Toolkit

[![build-and-release](https://github.com/sol-long/lea-audio-toolkit/actions/workflows/build-and-release.yml/badge.svg)](https://github.com/sol-long/lea-audio-toolkit/actions/workflows/build-and-release.yml)
[![release](https://img.shields.io/github/v/release/sol-long/lea-audio-toolkit)](https://github.com/sol-long/lea-audio-toolkit/releases)

让 **第三方 LE Audio 耳机**（不走 OPPO/一加白名单）在 ColorOS 上同时获得：

- 🎧 **LC3 音频**（LE Audio unicast，48kHz / 高可靠）
- 📱 **系统设备卡片 + 电量显示**（来自同时保留的经典蓝牙链路）
- 🔧 **厂商 App 可用**（经典链路在，Roselink 等 App 仍能连）
- 🔁 **重启后自动恢复，掉回 AAC 也能自愈**（模块看门狗 + App 一键修复）

## 测试环境

本项目在下列环境完整验证（含两次恢复出厂重配、重启后自动恢复、掉回 AAC 后一键修复）。

| 项 | 值 |
| --- | --- |
| 手机型号 | 一加 Ace 3V（PJF110） |
| 系统 | ColorOS **V16.0.0** |
| 固件版本 | `PJF110_16.0.5.1001(CN01)` |
| Android | **16** |
| 内核 | `6.1.141-android14-11-o-gffc54a6d2287`（aarch64，SMP PREEMPT） |
| Root | **ReSukiSU 4.2.0-rc3**（KernelSU 分支，`ksud 4.2.0-rc3-81-gd5e9e025`，uapi 6） |
| Xposed 框架 | **Vector 2.2**（libxposed API 102） |
| 耳机 | **ROSE OpenFeel MK2**（主控：中科蓝讯 BT8952F） |

> 原理是通用的，但 hook 点与系统属性是 ColorOS 特有的，其它机型需要自行适配。
> 例外：`persist.bluetooth.enable_dual_mode_audio` 是 AOSP 属性，理论上原生 Android 也可用。

---

## 界面

App 只有两页——**状态 / 修复** 与 **蓝牙管理**：

| 状态（正常时） | 状态（一键修复过程） | 蓝牙管理 |
| --- | --- | --- |
| ![状态](docs/images/status.jpg) | ![修复](docs/images/repair.jpg) | ![蓝牙管理](docs/images/manager.jpg) |

- **状态页**：一句话结论（四态）+ 组 id / 音频路由 / 编码 + 电量，下面是「详细状态（原始值）」三条；
  出问题点 **一键修复**，全过程写进可复制的日志。
- **蓝牙管理页**：系统蓝牙页面里看不到已连上的 `-LEA` 设备，所以单独做一页——列出所有配对、
  标出 `[LE]` / `[经典]` / `[领机]` / `[可能失效]`，支持单条 连接 / 断开 / 删除配对，以及多选批量删除。

---

## 原理

ColorOS 只允许自家白名单耳机使用 LE Audio。第三方耳机配对后：

- 能看到 LE Audio 配对，但**连不上**（`device not a valid group member`）
- 或者能连上，但**只是 LE-only**：没有设备卡片、没有电量、App 连不上

本项目的做法是**两条链路并存**：

| 链路 | 作用 | 承载 |
| --- | --- | --- |
| 经典（BR/EDR） | 设备卡片、电量、厂商 App | A2DP（AAC） |
| LE Audio（LE） | 实际播放的音频 | LC3 unicast |

关键开关是系统属性 `persist.bluetooth.enable_dual_mode_audio=true`，让系统允许同一设备同时保持两条链路。

模块负责四件事：

1. **伪造 UUID 家族**：在 `DeviceProperties#setUuids` 注入完整 LE Audio UUID（含 CSIS `0x1846`，缺了这个会被 `checkIfGroupMember` 判定「不是组员」）
2. **绕过白名单判定**：hook `AdapterService#isLeAudioAllowed`
3. **自动拉起 LE Audio**：hook `AdapterProperties#onBluetoothReady`，每次蓝牙开启后主动 `LeAudioService#connect()`
4. **看门狗兜底**：只连接一次是不够的——从耳机仓取出时经典链路总是先连上，LE 组是空的，
   于是系统就停在 AAC。看门狗在「被管理的耳机经典已连接但 LE 组为空」时按 8s / 15s / 30s / 60s
   退避重试，直到组激活；不相关的耳机连着时完全休眠（30 分钟一次空转）。

---

## 仓库结构

```
module/          Xposed 模块（跑在蓝牙进程里）
  app/src/...    LeaEnabler（hook + 看门狗 + 命令通道）/ BatteryProbe / SppProbe
  tools/         build.py（aapt2→javac→d8→apksigner）、get_sdk.py

app/             调试 App「LEA Toolbox」（2 页）
  app/src/...    MainActivity / StatusView / RepairFlow / BtManagerView
                 DeviceInventory（采集 + 判定）/ Parsers / ModuleBridge / Shell / Ui
  tools/         build.py、selftest.py

tools/           btsnoop 抓包分析（协议逆向用）
docs/            FINDINGS.md（技术记录）、USAGE.md（使用手册）
```

---

## 快速开始

### 1. 编译模块

```bash
cd module
python -X utf8 tools/get_sdk.py      # 首次：下载 aapt2 / android.jar（约 120 MB）
python -X utf8 tools/build.py        # 产出 dist/LEAEnabler.apk
```

### 2. 编译 App

```bash
cd app
python -X utf8 tools/build.py        # 复用 ../module/sdk，产出 dist/LEAToolbox.apk
```

也可以直接用 [Releases](https://github.com/sol-long/lea-audio-toolkit/releases) 里的构建产物（CI 自动构建）。

### 3. 安装与配置

1. 安装模块 APK，在 LSPosed / Vector 里**启用**，作用域选「蓝牙」
2. 安装 App，打开 → **状态**页看结论
3. 显示「LEA 正常」就结束了；显示其它三态就点 **一键修复**
4. 正常播过一次之后，往后再开蓝牙都会自动连上

详细步骤见 [docs/USAGE.md](docs/USAGE.md)。

---

## 前置条件

- Android 13+（LE Audio 需要），ColorOS / OxygenOS 已验证
- Root + LSPosed（或 Vector / 其它 libxposed API 102 兼容框架）
- 支持 LE Audio 的耳机
- 能切换 LC3/AAC 模式的厂商 App（如 Roselink）

---

## 这个方案解决什么、不解决什么

**解决**

- LC3 音频可用（48kHz、低延迟）
- 设备卡片 + 电量 + 厂商 App 同时保留
- 重启自动恢复；掉回 AAC 时模块自愈，配对被系统清理时 App 一键重配

**不解决**

- **没有标准 BAS 电量**：这副耳机不提供标准电池服务，电量只能靠厂商 App 的通知
- **卡片上的编码器徽标仍显示 AAC**：系统 UI 反映的是经典链路，实际音频走 LC3
- **`-LEA` 身份出现在「可用设备」区**：ColorOS 对双模设备的显示怪癖
- **系统会定期清理 LE-only 配对**：ColorOS 的 `com.oplus.nas` 会把只有 LE 的配对删掉
  （详见 [FINDINGS §14](docs/FINDINGS.md)），这也是「必须重新配对才能恢复」的元凶；
  模块不会自动补配对（会弹系统对话框），由 App 在用户点确认后补

---

## 文档

| 文件 | 内容 |
| --- | --- |
| [docs/USAGE.md](docs/USAGE.md) | 首次配置、四态判定、一键修复、蓝牙管理、故障排查、配置速查 |
| [docs/FINDINGS.md](docs/FINDINGS.md) | 完整技术记录：白名单绕过、双模发现过程、广播通道、两次恢复出厂验证、掉回 AAC 的根因 |

> 文档中的 MAC 地址均为开发用示例设备，请替换为你自己的。

---

## 开发说明

本项目在 **DeepSeek V4.1-FLASH 1017 / V4.1** 辅助下完成——包括系统 hook 点定位、协议抓包分析、
App 与两页式 UI 实现、看门狗状态机、文档整理与真机调试。

## 免责声明

- 本项目通过 hook 系统蓝牙栈实现，**属于非常规用法**，可能导致蓝牙异常、耗电增加
- 仅在你自己的设备上使用；因使用导致的任何问题由使用者自行承担
- 不包含任何厂商私有协议实现，不与耳机固件交互（只做系统侧适配）

## 许可

代码以 [MIT](LICENSE) 发布。
`module/libs/libxposed-api.jar` 来自 [libxposed/api](https://github.com/libxposed/api)（Apache-2.0）。
