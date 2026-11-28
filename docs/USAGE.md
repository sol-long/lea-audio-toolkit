# LEA Toolbox 使用手册

> 适用：一加 Ace 3V / ColorOS 16 / ROSE OpenFeel MK2（中科蓝讯 BT8952F）
> 目标：让第三方 LE Audio 耳机在 ColorOS 上**同时**获得「系统卡片 + 电量 + LC3 音频 + App 可用」

---

## 一、原理（一句话）

ColorOS 默认只让自家白名单耳机用 LE Audio。这套方案做两件事：

1. **模块**（Xposed，跑在蓝牙进程里）伪造 UUID 家族，绕过白名单判定
2. **双模并存**：经典链路负责「卡片 / 电量 / App」，LE Audio 链路负责「LC3 音频」

两条链路同时在线，互不干扰。模块里还有一个**看门狗**：当你从耳机仓取出耳机、
经典链路先连上而 LE 组还是空的时候，它会在后台按 8s / 15s / 30s / 60s 退避重试，
把 LE Audio 拉起来——所以正常情况下你什么都不用做。

---

## 二、首次配置

### 前置条件

| 项 | 要求 | 怎么确认 |
| --- | --- | --- |
| Root | ReSukiSU / KernelSU 已授权给 LEA Toolbox | 右上角显示「ROOT 已授权」 |
| 模块 | `com.dsh.lea` 已启用（Vector / LSPosed） | 模块列表里勾选，作用域选「蓝牙」 |
| 模块已注入 | 蓝牙日志里有 `[LeaEnabler]` 行 | 没有就重启一次蓝牙 |
| 双模开关 | `persist.bluetooth.enable_dual_mode_audio = true` | 状态页「详细状态」第 1 项 |
| 白名单 | `persist.sys.oplus.bt.le_audio_white_list_enable = false` | 属性查询 |
| Roselink | 已安装（用于切 LC3 / AAC 模式） | — |

### 四步走

| 步 | 你要做什么 | 判据 |
| --- | --- | --- |
| 1 | 装模块 + 装 App，模块在框架里启用，作用域选「蓝牙」 | 蓝牙日志出现 `[LeaEnabler]` |
| 2 | 蓝牙设置里配对 **`ROSE OpenFeel MK2`**（不带 -LEA） | 配对列表出现经典身份，A2DP 已连接 |
| 3 | Roselink 切 **LC3 / L3**（耳机会重启，等 10 秒） | 状态页不再是「耳机不在 LC3 模式」 |
| 4 | 打开 App 看结论；不是「LEA 正常」就点 **一键修复** | 状态变绿、路由 `ble_headset` |

第 4 步之后，以后**开蓝牙会自动连 LE Audio**，不用再手动配。

> 耳机换过手机 / 恢复过出厂，会出现「LEA 配对缺失」——这是系统清理了 LE-only 配对，
> 点一次「一键修复」，第 2 步会重新配对（系统会弹「蓝牙配对请求」，点「配对」即可）。

---

## 三、日常使用

### 正常状态应该是什么样

状态页显示：

```
● LEA 正常
组：1    路由：ble_headset    编码：AAC
电量：左 80% 右 77% 仓 100%
音乐正走 LE Audio（ble_headset），组 1 已激活，不需要修复。
```

| 检查 | 期望值 |
| --- | --- |
| 蓝牙设置页 | `ROSE OpenFeel MK2` 显示「使用中，电量 xx%」 |
| 音频路由 | `dumpsys audio` 里 MUSIC → `ble_headset` |
| LE Audio 组 | `currentlyActiveGroupId: 1` |
| 编码 | 日志 `active configuration name` 含 `Lc3_48_2_...` |
| 经典链路 | `A2dpStateMachine: CONNECTED`（保留卡片和电量） |

### 在两种模式间切换

| 想用 | 操作 |
| --- | --- |
| **LC3（低延迟）** | Roselink 切 LC3 → 耳机重启 → 看门狗自动拉起（约 10–40 秒） |
| **AAC（兼容/省心）** | Roselink 切 AAC → 耳机重启 → 经典链路自动回连 |

长时间没连上（比如超过 1 分钟还是 AAC），点状态页「一键修复」。

### 掉了又回到 AAC？先看是哪一态

| 状态页显示 | 说明 | 动作 |
| --- | --- | --- |
| **LEA 未连接** | 配对还在，组没起来（取仓顺序、系统抢占） | 点「一键修复」，一般 8–30 秒恢复 |
| **LEA 配对缺失** | 系统把 LE-only 配对删了（`com.oplus.nas` 清理） | 点「一键修复」→ 同意重配 → 系统弹框点「配对」 |
| **耳机不在 LC3 模式** | 耳机自己在 AAC 模式，不广播 LE | 去 Roselink 打开 LC3/L3 |
| **LEA 正常** 但没声音 | 路由到了别处 / 音量 / 播放器 | 看「详细状态」第 3 项 MUSIC 设备 |

> 这就是之前「必须删掉两个 LEA 设备再重新配对才能恢复」的真相：
> 系统会周期性清理只有 LE 的配对，配对没了自然怎么都连不上。
> 现在不用手动删，点一次一键修复就够。

---

## 四、一键修复做了什么

```
[1/3] 触发连接 …            用模块 status 拿到 auto_mac，发 connect；轮询 3 次组 id
[2/3] 检查是否需要重配配对    没有 -LEA 配对 → 弹确认 → 发起 LE 配对；有配对但组空 → 删掉重配
[3/3] 仍未恢复 → 告诉你去 Roselink 打开 LC3，并给出「打开 Roselink」按钮
```

- 全过程写进「过程日志」，可长按整段复制（贴日志求助很方便）
- 每次都以「组 id ≥ 0」作为唯一成功判据，不猜
- 修复只发广播给模块，不直接改系统属性、不给耳机发任何命令

---

## 五、蓝牙管理（僵尸配对清理）

**系统蓝牙页面里看不到已连上的 `-LEA` 设备**，也删不掉那些已经不存在的旧配对，
所以单独做了一页：

| 想做什么 | 怎么做 |
| --- | --- |
| 看现在连着哪些设备 | 「蓝牙管理」页，分「音频设备 / 其他」两组 |
| 断开 LE（不影响经典） | 该行点「断开」 |
| 删掉一条配对 | 该行点「删除配对」（二次确认，立即生效，不用重启蓝牙） |
| 清理一堆旧配对（恢复出厂后残留） | 点「选择」→ 勾选 → 底部「删除选中（N）」 |
| 找僵尸配对 | 橙色 `[可能失效]` 标签：LE + `-LEA` + 非领机 + 未连接 + A2DP 未连 |

> 打码地址（`XX:XX:…`）不允许发命令，会提示你去系统设置里操作。
> 删配对是**破坏性**操作：删了要重新配对才能用。

---

## 六、故障排查

### A. 配对卡住 / 一直失败

**症状**：点配对后等 30 秒没反应，或日志出现 `status: 9`（认证失败）

**原因**：多半是**僵尸配对**——耳机恢复出厂后，手机里还留着旧地址的配对，系统一直去连旧地址。

**解决**：「蓝牙管理」页删掉旧配对（可多选），再重新配对。

### B. 列表里找不到 `ROSE OpenFeel MK2`（只有 -LEA）

**原因**：耳机在 LC3 模式，此时**不广播经典**。

**解决**：Roselink 切回 AAC。如果 Roselink 连不上：两只耳机放回仓、开盖、长按仓键 10 秒复位，默认回 AAC。

### C. 只连上一条 -LEA（单耳）

**原因**：双耳是两条独立配对（CSIS 组），领机连上后另一只应该自动跟上。

**解决**：在「蓝牙管理」页看是否两条都在、组是不是 1；缺一条就点「一键修复」重配。
仍不行就两只都放回仓再取出。

### D. 配好了但没声音 / 仍是 AAC

按顺序检查：

1. 状态页结论是不是「LEA 正常」
2. 媒体是否真的在播（ASE 只有推流时才 Streaming）
3. 「详细状态」第 3 项 MUSIC 是否走 `ble_headset`
4. 蓝牙日志里 `active configuration name` 是否含 `Lc3`

四项都满足才算成功。

### E. 没有电量显示

**原因**：电量来自经典链路 + 厂商 App 通知。

**解决**：
- 确认经典链路 CONNECTED（状态页「详细状态」第 2 项）
- 打开 Roselink 让它推一次设备状态通知，再回 App 点「刷新」
- 状态页会显示 `电量：左 xx% 右 xx% 仓 xx%`

### F. App 显示「需要 root 授权」

**原因**：ReSukiSU 管理器没运行，su 授权弹窗弹不出来。

**解决**：先打开一次 ReSukiSU，再回 App 点「刷新」。

### G. 模块装了但没生效

**原因**：模块 hook 只在蓝牙进程启动时注入。

**解决**：重启一次蓝牙。

```bash
su -c 'svc bluetooth disable; sleep 2; kill -9 $(pidof com.android.bluetooth); svc bluetooth enable'
```

然后确认蓝牙日志里有 `[LeaEnabler]`。

### H. 以前能用，OTA 之后全失效

**原因**：ColorOS 升级可能改了 hook 点或属性名。

**解决**：重新核对 [docs/FINDINGS.md](FINDINGS.md) 里的 hook 点；`isLeAudioAllowed`、
`DeviceProperties#setUuids` 这两个是最关键的。

---

## 七、配置项速查

### 模块属性（`persist.sys.lea.*`）

| 属性 | 作用 | 典型值 |
| --- | --- | --- |
| `auto_mac` | 每次开蓝牙自动连的 LE 地址 | `84:1E:1A:0C:74:04` |
| `target_macs` | 参与 UUID 注入的目标地址（逗号分隔） | `…74:04,…B1:7F` |
| `match` | 设备名关键字（同时用于识别「被管理的耳机」） | `OpenFeel` |
| `enable` | 模块总开关 | `1` |
| `forget_mac` | 一次性删配对（执行后自动清空） | `MAC1,MAC2` |
| `connect_mac` | 一次性触发连接（执行后自动清空） | `MAC` |
| `bond_mac` | 一次性发起 LE 配对（执行后自动清空） | `MAC` |

### 系统属性

| 属性 | 作用 | 值 |
| --- | --- | --- |
| `persist.bluetooth.enable_dual_mode_audio` | **双模共存开关（核心）** | `true` |
| `persist.sys.oplus.bt.le_audio_white_list_enable` | 厂商白名单 | `false` |

### 广播命令（免重启蓝牙）

```bash
# 探活
adb shell am broadcast -a com.dsh.lea.action.CMD --es cmd ping --es req t1

# 查状态（组 id / auto_mac / 是否已配对）
adb shell am broadcast -a com.dsh.lea.action.CMD --es cmd status --es req s1

# 立即连接 LE Audio
adb shell am broadcast -a com.dsh.lea.action.CMD \
  --es cmd connect --es mac 84:1E:1A:0C:74:04 --es req c1

# 发起 LE 配对
adb shell am broadcast -a com.dsh.lea.action.CMD \
  --es cmd bond --es mac 84:1E:1A:0C:74:04 --es req b1

# 断开 LE Audio
adb shell am broadcast -a com.dsh.lea.action.CMD --es cmd disconnect --es req d1

# 删除配对（可多个，逗号分隔）
adb shell am broadcast -a com.dsh.lea.action.CMD \
  --es cmd forget --es macs "84:1E:1A:0C:74:04,84:1E:1A:0C:B1:7F" --es req f1
```

结果通过 `com.dsh.lea.action.RESULT` 回传（extras：`req`、`msg`）。

---

## 八、已知限制

1. **卡片上的编码器徽标显示 AAC** —— 卡片反映经典链路，实际媒体走 LC3（系统 UI 能力所限）
2. **`-LEA` 显示在「可用设备」区但标「使用中」** —— ColorOS 对双模设备的显示怪癖
3. **重启手机后需要几秒** 才自动连上 LE Audio（`onBluetoothReady` + 看门狗重试）
4. **模块更新后 Vector 会自动禁用** —— 每次更新 APK 要重新启用一次
5. **ColorOS OTA 可能导致 hook 失效** —— 升级后需要重新核对 hook 点
6. **系统会清理 LE-only 配对** —— 需要偶尔点一次「一键修复」重配（不自动做，因为要弹系统对话框）
7. **看门狗只在被管理的耳机经典已连接时才工作** —— 其它耳机连着时它 30 分钟才醒一次，几乎不耗电
