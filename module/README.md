# 模块：LEA Enabler

Xposed 模块，注入蓝牙进程（`com.android.bluetooth`），负责四件事：

1. **UUID 家族注入** —— 让系统认为这台设备支持完整的 LE Audio profile（含 CSIS `0x1846`）
2. **白名单绕过** —— 让 `isLeAudioAllowed` 返回 true
3. **自动连接** —— 蓝牙开启后主动拉起 LE Audio
4. **看门狗兜底** —— 组掉了以后自动重试，不用人管；并提供 App 用的命令通道

## 构建

```bash
python -X utf8 tools/get_sdk.py    # 首次：下载 aapt2 / android.jar
python -X utf8 tools/build.py      # 产出 dist/LEAEnabler.apk
```

产物会自动用 `build/lea.keystore` 签名（首次构建时自动生成）。

## Hook 点

| 类 / 方法 | 作用 |
| --- | --- |
| `RemoteDevices$DeviceProperties#setUuids` / `#getUuids` | 注入完整 LE Audio UUID 家族 |
| `AdapterService#isLeAudioAllowed(BluetoothDevice)` | 绕过厂商白名单 |
| `AdapterService#createBond(...)` | 记录配对来源（可选强制 LE 传输） |
| `BluetoothDevice#getUuids` | 公共 API 侧补 UUID |
| `AdapterProperties#onBluetoothReady` | 蓝牙就绪后启动看门狗并尝试连接 |
| `A2dpService#connectionStateChanged` | 经典链路接上时踢一下看门狗（取仓顺序总是经典先连） |
| —（广播接收器） | `com.dsh.lea.action.CMD` 命令通道 |

## 看门狗

只连一次是不够的：从耳机仓取出时经典链路先连上，LE 组是空的，系统就停在 AAC。

```
loop:
  适配器关了 / 模块关了 → 退出         （开机后先给 30 秒宽限，避免误判）
  被管理的耳机经典没连着 → 睡 30 分钟   （不相关的耳机连着时几乎不耗电）
  组已经激活             → 睡 60 秒
  配对不见了             → 睡 60 秒，等用户去 App 里一键修复（不自动弹配对框）
  否则                   → connect() → 2.5 秒 → 复查组 → 退避 8s / 15s / 30s / 60s
```

- 「被管理的耳机」= 名字含 `persist.sys.lea.match`（默认 `OpenFeel`）的设备，地址在
  `setUuids` 时被记下来，之后按地址比对，避免名字还没解析出来时误判
- 等待用 `wait/notify` 而不是轮询，被事件踢醒（A2DP 连上、命令下发）就立刻重试
- 正常情况唤醒频率约 1440 次/天（60 秒一次），无关设备在场时 48 次/天

## 命令通道

```bash
# 探活
adb shell am broadcast -a com.dsh.lea.action.CMD --es cmd ping --es req t1

# 查状态：group=<id>; mac=<auto_mac>; bonded=<0|1>
adb shell am broadcast -a com.dsh.lea.action.CMD --es cmd status --es req s1

# 立即连接 LE Audio
adb shell am broadcast -a com.dsh.lea.action.CMD \
  --es cmd connect --es mac 84:1E:1A:0C:74:04 --es req c1

# 发起 LE 配对
adb shell am broadcast -a com.dsh.lea.action.CMD \
  --es cmd bond --es mac 84:1E:1A:0C:74:04 --es req b1

# 断开 LE Audio
adb shell am broadcast -a com.dsh.lea.action.CMD --es cmd disconnect --es req d1

# 删除配对（僵尸配对清理）
adb shell am broadcast -a com.dsh.lea.action.CMD \
  --es cmd forget --es macs "MAC1,MAC2" --es req f1
```

结果通过 `com.dsh.lea.action.RESULT` 广播回传（extras：`req`、`msg`）。

> ⚠️ 命令通道**不做发送方鉴权**（蓝牙进程里拿不到可靠的 sender uid）。
> 任何能发广播的 App 都可以触发；影响限于删除配对、发起配对、连接/断开。
> 自用设备可接受，公共场景请自行加 token 校验。

> 📌 App 发命令时**不要**调用 `setPackage(...)`：接收器是蓝牙进程里动态注册的，
> 只有隐式广播能送达（写 `com.dsh.lea` 或 `com.android.bluetooth` 都收不到）。

## 属性

| 属性 | 作用 |
| --- | --- |
| `persist.sys.lea.enable` | 模块总开关 |
| `persist.sys.lea.match` | 设备名关键字（默认 `OpenFeel`），同时决定「被管理的耳机」 |
| `persist.sys.lea.auto_mac` | 每次蓝牙开启自动连接的 LE 地址 |
| `persist.sys.lea.target_macs` | 参与 UUID 注入的目标地址（逗号分隔） |
| `persist.sys.lea.forget_mac` / `connect_mac` / `bond_mac` | 一次性动作（执行后自动清空） |

## 安全边界

模块**只做系统侧适配**：改属性、调用蓝牙栈 Java API、删配对。
不发送任何厂商私有协议命令，不与耳机固件交互。
