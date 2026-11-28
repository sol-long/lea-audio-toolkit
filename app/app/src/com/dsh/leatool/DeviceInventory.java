package com.dsh.leatool;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 设备清单采集：一次拿齐「已配对 / LEA 组 / 经典 A2DP / 音频路由 / LC3 配置 / 电量」。
 *
 * <p>数据源全部通过 {@link Shell#run} 走 su：
 * <ul>
 *   <li>{@code dumpsys bluetooth_manager} → 已配对、LeAudioService 组、A2dpStateMachine</li>
 *   <li>{@code dumpsys audio} → AUDIO_STREAM_MUSIC 的 Devices</li>
 *   <li>最新蓝牙日志 → {@code active configuration name}（LC3 配置名）+ 是否有 LE 广播</li>
 *   <li>{@code dumpsys notification --noredact} → Roselink 通知里的电量</li>
 * </ul>
 *
 * <p>本类不依赖 Android API（只用 {@link Shell} 的进程执行），所以自测可以把
 * {@link #build} 当成纯函数直接跑。无 root 时返回空的 {@link Snapshot} 并置
 * {@code needsRoot}。
 */
final class DeviceInventory {

    /** Roselink（柔水）包名：电量通知的来源，也用于「打开 Roselink」。 */
    static final String PKG_ROSELINK = "cn.ikaile.ruoshui.client";

    static final String T_BR_EDR = "BR_EDR";
    static final String T_LE = "LE";

    /** 三态：LEA 正常。 */
    static final int ST_NORMAL = 0;
    /** 三态：LEA 未连接。 */
    static final int ST_NOT_CONNECTED = 1;
    /** 三态：耳机不在 LC3 模式。 */
    static final int ST_NOT_LC3 = 2;
    /** 耳机在广播 LE，但没有 -LEA 配对记录（配对被系统清掉了）。 */
    static final int ST_NO_PAIR = 3;

    static final String CMD_BT_DUMP = "dumpsys bluetooth_manager";
    static final String CMD_AUDIO_DUMP = "dumpsys audio";

    /**
     * 一次 su 拿到「LC3 配置名 + 有没有 LE 广播」。
     * 日志目录不可读时输出 NO_LOG，由调用方区分「读不到」和「没有广播」。
     */
    static final String CMD_BT_LOG =
            "F=$(ls -t /data/misc/bluetooth/logs/bluetooth_*.log 2>/dev/null | head -n 1); "
                    + "if [ -z \"$F\" ]; then echo NO_LOG; else "
                    + "echo \"LC3=$(grep -a 'active configuration name' \"$F\" | tail -n 1)\"; "
                    + "echo \"ADV=$(grep -ac 'btm_ble_process_adv_addr' \"$F\")\"; fi";

    static final String CMD_NOTIF =
            "dumpsys notification --noredact 2>/dev/null "
                    + "| grep -a -A 100 'cn\\.ikaile\\.ruoshui\\.client' "
                    + "| grep -a 'android\\.text=' | grep -aE '[0-9]+%|\u8033|\u4ed3' | tail -n 1";

    /** 只读组 id，用于一键修复时的高频轮询。 */
    static final String CMD_GROUP =
            "dumpsys bluetooth_manager | grep -m1 'currentlyActiveGroupId'";

    private DeviceInventory() {
    }

    // ---------------------------------------------------------------- 模型

    /** 一台已配对设备（合并了 LEA 组 / A2DP 的信息）。 */
    static final class Device {
        final String name;
        final String address;
        /** {@link #T_BR_EDR} 或 {@link #T_LE}。 */
        final String type;

        boolean a2dpConnected;
        /** Connected / Disconnected / null。 */
        String leaState;
        /** L / R / null。 */
        String ear;
        boolean groupLead;
        /** 僵尸候选：LE + 名字带 -LEA，但既不在组里也不是 A2DP 连接设备。 */
        boolean zombieCandidate;
        /** 经典链路的编解码器（AAC / LDAC / …），没有则 null。 */
        String codec;

        Device(String name, String address, String type) {
            this.name = name == null ? "" : name;
            this.address = address == null ? "" : address.toUpperCase(Locale.US);
            this.type = type == null ? T_BR_EDR : type;
        }

        boolean isLe() {
            return T_LE.equals(type);
        }

        boolean isClassic() {
            return !isLe();
        }

        /** LE + 名字带 -LEA。 */
        boolean isLea() {
            return isLe() && name.toUpperCase(Locale.US).contains("-LEA");
        }

        /** LEA 组里处于 Connected。 */
        boolean leaConnected() {
            return "Connected".equalsIgnoreCase(leaState);
        }

        boolean inGroup() {
            return groupLead || leaConnected();
        }

        /** 地址尾两段，如 B1:7F。 */
        String shortAddr() {
            return DeviceInventory.shortAddr(address);
        }

        String earLabel() {
            if ("L".equals(ear)) {
                return "左耳";
            }
            if ("R".equals(ear)) {
                return "右耳";
            }
            return null;
        }

        String displayName() {
            return name.isEmpty() ? "（无名字）" : name;
        }
    }

    /** 一次采集的结果。 */
    static final class Snapshot {
        long time;
        /** 没有 root：其余字段全是默认值。 */
        boolean needsRoot;

        int groupId = -1;
        String leadAddr;
        String activeAudioOut;
        /** 归一化后的音乐路由（如 ble_headset / bt_a2dp）。 */
        String audioRoute;
        /** 经典链路编解码器（AAC / LDAC / …）。 */
        String codecName;
        /** 蓝牙日志里的 LC3 配置名。 */
        String lc3Name;
        /** 通知里的电量文本（左耳: 87% 右耳: 84% 充电仓: 100%）。 */
        String batteryText;

        /** persist.bluetooth.enable_dual_mode_audio 的值（true / false / null）。 */
        String dualModeProp;
        /** dumpsys 里的 isDualModeAudioEnabled（true / false / null）。 */
        String dualModeFlag;
        /** A2dpStateMachine 的 mConnectionState（CONNECTED / DISCONNECTED / null）。 */
        String a2dpState;
        /** MUSIC 段原始 Devices 行，如 "Devices: ble_headset(20000000)"。 */
        String musicRaw;

        /** 是否读到了蓝牙日志（读不到时不能断言「没有 LE 广播」）。 */
        boolean logRead;
        /** 最近日志里是否有 LE 广播（btm_ble_process_adv_addr）。 */
        boolean hasLeaAdv;

        final List<Device> devices = new ArrayList<Device>();
        final List<String> issues = Collections.synchronizedList(new ArrayList<String>());

        boolean hasLeaGroup() {
            return groupId >= 0;
        }

        /** 当前 LEA 组的领机设备（可能不在配对列表里，如被打码）。 */
        Device lead() {
            if (leadAddr == null) {
                return null;
            }
            for (Device d : devices) {
                if (Parsers.sameDevice(d.address, leadAddr)) {
                    return d;
                }
            }
            return null;
        }

        /** 所有 -LEA 身份的已配对设备。 */
        List<Device> leaPairs() {
            List<Device> out = new ArrayList<Device>();
            for (Device d : devices) {
                if (d.isLea()) {
                    out.add(d);
                }
            }
            return out;
        }

        boolean hasLeaPaired() {
            for (Device d : devices) {
                if (d.isLea()) {
                    return true;
                }
            }
            return false;
        }

        /** 有 [BR/EDR] 设备且 A2DP 已连接。 */
        boolean classicConnected() {
            for (Device d : devices) {
                if (d.isClassic() && d.a2dpConnected) {
                    return true;
                }
            }
            return false;
        }

        List<Device> zombieCandidates() {
            List<Device> out = new ArrayList<Device>();
            for (Device d : devices) {
                if (d.zombieCandidate) {
                    out.add(d);
                }
            }
            return out;
        }

        List<Device> audioDevices() {
            List<Device> out = new ArrayList<Device>();
            for (Device d : devices) {
                if (isAudioName(d.name)) {
                    out.add(d);
                }
            }
            return out;
        }

        List<Device> otherDevices() {
            List<Device> out = new ArrayList<Device>();
            for (Device d : devices) {
                if (!isAudioName(d.name)) {
                    out.add(d);
                }
            }
            return out;
        }

        Device byAddress(String mac) {
            for (Device d : devices) {
                if (Parsers.sameDevice(d.address, mac)) {
                    return d;
                }
            }
            return null;
        }

        boolean isEmpty() {
            return devices.isEmpty() && audioRoute == null && lc3Name == null
                    && batteryText == null && groupId < 0;
        }

        /** 「右耳（B1:7F）」这类领机描述；没有组时返回 null。 */
        String leadSummary() {
            Device d = lead();
            if (d != null) {
                return (d.earLabel() == null ? "领机" : d.earLabel())
                        + "（" + d.shortAddr() + "）";
            }
            if (leadAddr != null) {
                return shortAddr(leadAddr);
            }
            return null;
        }
    }

    // ------------------------------------------------------------- 纯解析

    /** 从原始 dump 构造快照（不碰 shell，自测直接调）。 */
    static Snapshot build(String btDump, String audioDump, String logOut, String batteryRaw) {
        Snapshot s = new Snapshot();
        s.time = System.currentTimeMillis();

        List<Parsers.Bonded> bonded = Parsers.bondedDevices(btDump);
        Parsers.LeaGroup group = Parsers.leaGroup(btDump);
        Parsers.A2dp a2dp = Parsers.a2dpState(btDump);

        s.groupId = group.groupId;
        s.leadAddr = group.lead;
        s.activeAudioOut = group.activeAudioOut;

        for (Parsers.Bonded b : bonded) {
            Device d = new Device(b.name, b.mac, b.isLe() ? T_LE : T_BR_EDR);
            Parsers.LeaDevice ld = group.find(b.mac);
            if (ld != null) {
                d.leaState = ld.state;
                d.ear = ld.ear();
            }
            d.groupLead = group.isLead(b.mac);
            // 有些耳机经典 / LE 共用一个 MAC，所以 A2DP 状态对两类身份都要认
            d.a2dpConnected = a2dp.connected(b.mac);
            if (d.a2dpConnected) {
                d.codec = a2dp.codec(b.mac);
            }
            s.devices.add(d);
        }

        // 僵尸候选：LE + -LEA，但不在组里（既不是领机、也不是 Connected），也不在 A2DP 上
        for (Device d : s.devices) {
            d.zombieCandidate = d.isLea() && !d.inGroup() && !d.a2dpConnected;
        }

        s.audioRoute = Parsers.audioMusicRoute(audioDump);
        s.musicRaw = Parsers.audioMusicRaw(audioDump);

        // isDualModeAudioEnabled: true/false
        if (btDump != null) {
            java.util.regex.Matcher md = java.util.regex.Pattern
                    .compile("isDualModeAudioEnabled:\\s*(\\w+)").matcher(btDump);
            if (md.find()) {
                s.dualModeFlag = md.group(1);
            }
        }
        // A2dpStateMachine 的 mConnectionState（优先 Active 那台）
        if (a2dp.activeMac != null && a2dp.states.containsKey(a2dp.activeMac)) {
            s.a2dpState = a2dp.states.get(a2dp.activeMac);
        } else {
            for (String v : a2dp.states.values()) {
                if ("CONNECTED".equalsIgnoreCase(v)) {
                    s.a2dpState = v;
                    break;
                }
            }
        }
        applyLog(s, logOut);

        // 经典编解码器：优先取当前 A2DP 连接的那台
        for (Device d : s.devices) {
            if (d.isClassic() && d.a2dpConnected && d.codec != null) {
                s.codecName = d.codec;
                break;
            }
        }
        if (s.codecName == null) {
            for (Device d : s.devices) {
                if (d.codec != null) {
                    s.codecName = d.codec;
                    break;
                }
            }
        }

        s.batteryText = Parsers.batteryText(batteryRaw, PKG_ROSELINK);
        return s;
    }

    private static void applyLog(Snapshot s, String logOut) {
        if (logOut == null || logOut.trim().isEmpty()) {
            return;
        }
        String text = logOut.replace("\r", "");
        if (text.contains("NO_LOG")) {
            s.issues.add("蓝牙日志目录不可读（/data/misc/bluetooth/logs 需要 root）");
            return;
        }
        for (String line : text.split("\n")) {
            String t = line.trim();
            if (t.startsWith("LC3=")) {
                s.lc3Name = Parsers.lc3ConfigName(t.substring(4));
                s.logRead = true;
            } else if (t.startsWith("ADV=")) {
                s.hasLeaAdv = intOf(t.substring(4), 0) > 0;
                s.logRead = true;
            }
        }
    }

    // --------------------------------------------------------------- 三态

    /**
     * 三态判定：
     * <ol>
     *   <li>{@link #ST_NORMAL}：组 id ≥ 0 且音乐路由含 ble_headset</li>
     *   <li>{@link #ST_NOT_LC3}：组 id &lt; 0，且（没有任何 -LEA 配对，或最近日志里没有 LE 广播）</li>
     *   <li>{@link #ST_NOT_CONNECTED}：其余（组 id &lt; 0，有 -LEA 配对 / 有广播但组没起来）</li>
     * </ol>
     *
     * <p>「耳机不在 LC3 模式」先于「LEA 未连接」判断：没有 -LEA 配对时说明耳机根本
     * 没进 LEA 模式（要去 Roselink 打开 LC3），这时报「未连接」会误导。
     */
    static int stateOf(Snapshot s) {
        if (s == null) {
            return ST_NOT_CONNECTED;
        }
        if (s.groupId >= 0 && s.audioRoute != null && s.audioRoute.contains("ble_headset")) {
            return ST_NORMAL;
        }
        if (s.groupId >= 0) {
            return ST_NOT_CONNECTED;
        }
        if (s.logRead && s.hasLeaAdv) {
            // 耳机在广播 LE：有配对说明只是组没起来，没配对说明配对被清掉了
            return s.hasLeaPaired() ? ST_NOT_CONNECTED : ST_NO_PAIR;
        }
        if (!s.hasLeaPaired()) {
            // 没配对：大概率耳机根本没进 LC3
            return ST_NOT_LC3;
        }
        // 有配对但没读到广播：日志读到了就判「不在 LC3」，读不到则保守判「未连接」
        return s.logRead ? ST_NOT_LC3 : ST_NOT_CONNECTED;
    }

    static String stateLabel(int state) {
        switch (state) {
            case ST_NORMAL:
                return "LEA 正常";
            case ST_NOT_LC3:
                return "耳机不在 LC3 模式";
            case ST_NO_PAIR:
                return "LEA 配对缺失";
            default:
                return "LEA 未连接";
        }
    }

    // ----------------------------------------------------------- 名称分类

    /** 耳机 / 音频设备关键词（名称不区分大小写）。 */
    private static final String[] AUDIO_KEYS = {
            "openfeel", "rose", "lea", "earbud", "buds", "airpod", "freebud",
            "headphone", "headset", "soundcore", "\u8033\u673a"};

    /** 名称是否像耳机 / 音频设备（决定它排在「音频设备」还是「其他」）。 */
    static boolean isAudioName(String name) {
        if (name == null || name.trim().isEmpty()) {
            return false;
        }
        String low = name.toLowerCase(Locale.US);
        for (String k : AUDIO_KEYS) {
            if (low.contains(k)) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------ 显示文案

    /**
     * LC3 配置名压成短的编码名：
     * {@code Two-OneChan-SnkAse-Lc3_48_2_155octs_High_Reliability_2} → {@code Lc3_48_2}。
     */
    static String codecLabel(String lc3Name) {
        if (lc3Name == null || lc3Name.trim().isEmpty()) {
            return null;
        }
        String n = lc3Name.trim();
        Matcher m = Pattern.compile("(?i)lc3[_\\- ]?(\\d+)[_\\- ](\\d+)").matcher(n);
        if (m.find()) {
            return "Lc3_" + m.group(1) + "_" + m.group(2);
        }
        return n.length() > 28 ? n.substring(0, 28) + "\u2026" : n;
    }

    /**
     * 通知电量文本转成第一屏的一行：
     * {@code 左耳: 87% 右耳: 84% 充电仓: 100%} → {@code 电量：左 87% 右 84% 仓 100%}。
     */
    static String batteryLabel(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return null;
        }
        String t = raw.trim()
                .replace("\u5de6\u8033", "\u5de6")
                .replace("\u53f3\u8033", "\u53f3")
                .replace("\u5145\u7535\u4ed3", "\u4ed3")
                .replace("\uff1a", ":");
        t = t.replaceAll(":\\s*", " ");
        t = t.replaceAll("\\s+", " ").trim();
        return t.isEmpty() ? null : ("\u7535\u91cf\uff1a" + t);
    }

    // -------------------------------------------------------------- 采集

    /** 采集一次完整快照（耗时命令，禁止在主线程调用）。 */
    private static final String CMD_DUAL_PROP = "getprop persist.bluetooth.enable_dual_mode_audio";

    static Snapshot collect() {
        long t0 = System.currentTimeMillis();
        Snapshot base = new Snapshot();
        base.time = t0;
        if (!Shell.rootAvailable()) {
            base.needsRoot = true;
            base.issues.add("无 root：dumpsys / 蓝牙日志 / 通知都需要 su 授权");
            return base;
        }
        String bt = runText(CMD_BT_DUMP, 15000, base.issues, "dumpsys bluetooth_manager", false);
        String audio = runText(CMD_AUDIO_DUMP, 12000, base.issues, "dumpsys audio", false);
        String log = runText(CMD_BT_LOG, 15000, base.issues, "蓝牙日志", true);
        String notif = runText(CMD_NOTIF, 20000, base.issues, "通知电量", true);

        Shell.Result dr = Shell.run(CMD_DUAL_PROP, 6000);
        String dualRaw = dr == null || dr.out == null ? null : dr.out.trim();

        Snapshot built = build(bt, audio, log, notif);
        built.dualModeProp = dualRaw == null || dualRaw.isEmpty() ? null : dualRaw;
        built.time = t0;
        built.needsRoot = false;
        synchronized (base.issues) {
            for (String i : base.issues) {
                built.issues.add(i);
            }
        }
        if (built.batteryText == null) {
            built.issues.add("未找到电量通知：打开 Roselink（柔水）让它推一次设备状态通知后再刷新");
        }
        return built;
    }

    /** 只读当前 LEA 组 id（一键修复的轮询用，-1 = 没有激活的组）。 */
    static int groupIdNow() {
        if (!Shell.rootAvailable()) {
            return -1;
        }
        Shell.Result r = Shell.run(CMD_GROUP, 8000);
        if (r != null && r.out != null && r.out.contains("currentlyActiveGroupId")) {
            return Parsers.leaGroup(r.out).groupId;
        }
        Shell.Result full = Shell.run(CMD_BT_DUMP, 15000);
        if (full == null) {
            return -1;
        }
        return Parsers.leaGroup(full.out).groupId;
    }

    /**
     * 一键修复用的目标地址：优先模块 {@code status} 命令回的 auto_mac，
     * 其次已配对列表里第一条 -LEA（地址被打码时不可用，返回 null）。
     */
    static String autoMac(Snapshot s, String moduleStatus) {
        if (moduleStatus != null) {
            Matcher m = Pattern.compile("mac\\s*=\\s*([^;\\s]+)").matcher(moduleStatus);
            if (m.find() && usableMac(m.group(1))) {
                return m.group(1).trim().toUpperCase(Locale.US);
            }
        }
        if (s != null) {
            for (Device d : s.devices) {
                if (d.isLea() && usableMac(d.address)) {
                    return d.address;
                }
            }
        }
        return null;
    }

    /** 是否是完整可用的 MAC（打码的 XX:XX:… 不能用于 connect / forget）。 */
    static boolean usableMac(String mac) {
        if (mac == null) {
            return false;
        }
        String s = mac.trim().toUpperCase(Locale.US);
        if (!s.matches("^[0-9A-F]{2}(:[0-9A-F]{2}){5}$")) {
            return false;
        }
        return true;
    }

    /** 地址尾两段，如 B1:7F。 */
    static String shortAddr(String mac) {
        if (mac == null) {
            return "—";
        }
        String[] p = mac.split(":");
        if (p.length != 6) {
            return mac;
        }
        return p[4] + ":" + p[5];
    }

    /** 逗号拼接 MAC（forget 广播用）。 */
    static String joinMacs(List<String> macs) {
        StringBuilder sb = new StringBuilder();
        if (macs == null) {
            return "";
        }
        for (String m : macs) {
            if (m == null || m.trim().isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(m.trim().toUpperCase(Locale.US));
        }
        return sb.toString();
    }

    // ----------------------------------------------------------------- 工具

    private static String runText(String cmd, long timeoutMs, List<String> issues,
                                  String what, boolean quietEmpty) {
        Shell.Result r = Shell.run(cmd, timeoutMs);
        if (r == null) {
            issues.add(what + "：无输出");
            return null;
        }
        if (r.timedOut) {
            issues.add(what + "：超时（" + timeoutMs + "ms）");
            return null;
        }
        if (r.error != null) {
            issues.add(what + "：" + r.error);
            return null;
        }
        String t = r.out == null ? "" : r.out.trim();
        if (t.isEmpty()) {
            if (!quietEmpty) {
                issues.add(what + "：空输出" + (r.code != 0 ? ("（exit " + r.code + "）") : ""));
            }
            return null;
        }
        String low = t.toLowerCase(Locale.US);
        if (low.contains("permission denial") || low.contains("permission denied")
                || low.contains("operation not permitted")) {
            issues.add(what + "：权限不足（需要 root）");
            return null;
        }
        return t;
    }

    private static int intOf(String s, int def) {
        try {
            return Integer.parseInt(s == null ? "" : s.trim());
        } catch (Throwable t) {
            return def;
        }
    }
}
