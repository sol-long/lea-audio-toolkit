package com.dsh.leatool;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 纯字符串解析（不依赖 Android API）。
 *
 * <p>v2.0.0 只保留两屏用得到的解析：
 * <ul>
 *   <li>{@link #bondedDevices(String)} 已配对设备</li>
 *   <li>{@link #leaGroup(String)} LeAudioService 的组 / 领机 / 每台设备状态</li>
 *   <li>{@link #a2dpState(String)} A2dpStateMachine 的连接状态与编解码器</li>
 *   <li>{@link #audioMusicRoute(String)} dumpsys audio 的音乐路由</li>
 *   <li>{@link #lc3ConfigName(String)} 蓝牙日志里的 LC3 配置名</li>
 *   <li>{@link #batteryText(String, String)} 通知里的电量文本</li>
 *   <li>{@link #sameDevice(String, String)} 打码地址（XX:XX:…）的尾两段比较</li>
 * </ul>
 *
 * <p>所有方法对 null / 空串 / 异常都返回 null 或空集合，不抛异常。
 */
final class Parsers {

    private Parsers() {
    }

    // ------------------------------------------------------------------ 通用

    /** 多行文本里最后一条非空行（已去掉行尾 \r）。 */
    static String lastLine(String out) {
        if (out == null) {
            return null;
        }
        String[] lines = out.replace("\r", "").split("\n");
        for (int i = lines.length - 1; i >= 0; i--) {
            String s = lines[i].trim();
            if (!s.isEmpty()) {
                return s;
            }
        }
        return null;
    }

    /** 正则取第 group 组；找不到 / 空串返回 null。 */
    private static String find(String text, String regex) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        try {
            Matcher m = Pattern.compile(regex, Pattern.MULTILINE).matcher(text);
            if (m.find()) {
                int g = m.groupCount() >= 1 ? 1 : 0;
                String v = m.group(g);
                if (v != null) {
                    v = v.trim();
                    return v.isEmpty() ? null : v;
                }
            }
        } catch (Throwable ignored) {
            // 正则写错也不允许把界面搞崩
        }
        return null;
    }

    private static int intOf(String s, int def) {
        if (s == null) {
            return def;
        }
        try {
            return Integer.parseInt(s.trim());
        } catch (Throwable t) {
            return def;
        }
    }

    // ------------------------------------------------------------ 已配对设备

    /**
     * 一条已配对设备。真实格式（ColorOS，见 dbg_bt_connected.txt）：
     * <pre>
     *   Bonded devices:
     *     84:1E:1A:0C:74:51 [BR/EDR][ 0x240404 ] ROSE OpenFeel MK2
     *     CC:FF:90:3C:E7:C5 [  LE  ][ 0x000000 ] HUAWEI Band 9-7C5
     *     84:1E:1A:0C:B1:7F [  LE  ][ 0x240404 ] ROSE OpenFeel MK2-LEA
     * </pre>
     */
    static final class Bonded {
        final String mac;
        /** BR/EDR | LE | DUAL | ? */
        final String transport;
        /** 原始 flags（如 0x240404），可能为 null。 */
        final String flags;
        final String name;

        Bonded(String mac, String transport, String flags, String name) {
            this.mac = mac == null ? "" : mac.toUpperCase(Locale.US);
            this.transport = transport == null ? "?" : transport;
            this.flags = flags;
            this.name = name == null ? "" : name;
        }

        boolean isLe() {
            return "LE".equals(transport);
        }

        boolean isClassic() {
            return "BR/EDR".equals(transport) || "DUAL".equals(transport);
        }

        /** LE 且名字带 -LEA：LE Audio 身份（会进 LEA 组）。 */
        boolean isLeaIdentity() {
            return isLe() && name.toUpperCase(Locale.US).contains("-LEA");
        }

        boolean nameContains(String keyword) {
            if (keyword == null || keyword.trim().isEmpty()) {
                return true;
            }
            return name.toLowerCase(Locale.US).contains(keyword.trim().toLowerCase(Locale.US));
        }

        String label() {
            return "[" + transport + "] " + mac + "  " + name;
        }
    }

    private static final Pattern BONDED_LINE = Pattern.compile(
            "^\\s*((?:[0-9A-Fa-fXx]{2}:){5}[0-9A-Fa-fXx]{2})\\s*"
                    + "\\[\\s*([A-Za-z/]+)\\s*\\]\\s*"
                    + "(?:\\[\\s*([^\\]]*?)\\s*\\])?\\s*(.*)$");

    /**
     * 解析 "Bonded devices:" 段。整份 dumpsys 或已经 sed 裁过的片段都能吃。
     * 空输入 / 没有该段都返回空列表。
     */
    static List<Bonded> bondedDevices(String dump) {
        List<Bonded> out = new ArrayList<Bonded>();
        if (dump == null || dump.isEmpty()) {
            return out;
        }
        String text = dump.replace("\r", "");
        int idx = text.indexOf("Bonded devices");
        if (idx < 0) {
            return out;
        }
        String[] lines = text.substring(idx).split("\n");
        boolean started = false;
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i];
            Matcher m = BONDED_LINE.matcher(line);
            if (m.matches()) {
                started = true;
                String transport = m.group(2).toUpperCase(Locale.US).replace(" ", "");
                out.add(new Bonded(m.group(1), transport, m.group(3),
                        (m.group(4) == null ? "" : m.group(4).trim())));
                continue;
            }
            if (started) {
                if (line.trim().isEmpty()) {
                    continue;
                }
                break;
            }
        }
        return out;
    }

    // ----------------------------------------------------------- LEA 组

    /** LEA 组里的一台设备。 */
    static final class LeaDevice {
        final String mac;
        /** Connected / Disconnected / null（没读到状态机行）。 */
        String state;
        /** mSinkAudioLocation：1 = 左耳，2 = 右耳，-1 = 未知。 */
        int sinkLocation = -1;

        LeaDevice(String mac) {
            this.mac = mac == null ? "" : mac.toUpperCase(Locale.US);
        }

        boolean connected() {
            return "Connected".equalsIgnoreCase(state);
        }

        /** L / R / null。 */
        String ear() {
            if (sinkLocation == 1) {
                return "L";
            }
            if (sinkLocation == 2) {
                return "R";
            }
            return null;
        }

        String label() {
            return "[" + (state == null ? "?" : state) + "] "
                    + (ear() == null ? "未知耳" : ("L".equals(ear()) ? "左耳" : "右耳"))
                    + "  " + mac;
        }
    }

    /** LeAudioService 段解析结果。groupId &lt; 0 表示没有激活的组。 */
    static final class LeaGroup {
        int groupId = -1;
        /** mActiveAudioOutDevice（可能为 null / 被打码）。 */
        String activeAudioOut;
        /** group lead 地址（可能为 null / 被打码）。 */
        String lead;
        final List<LeaDevice> devices = new ArrayList<LeaDevice>();

        boolean active() {
            return groupId >= 0;
        }

        LeaDevice find(String mac) {
            for (LeaDevice d : devices) {
                if (sameDevice(d.mac, mac)) {
                    return d;
                }
            }
            return null;
        }

        /** 该地址是不是领机。 */
        boolean isLead(String mac) {
            return lead != null && sameDevice(lead, mac);
        }
    }

    private static final Pattern LEA_DEV_HEAD =
            Pattern.compile("^\\s*mDevice:\\s*((?:[0-9A-Fa-fXx]{2}:){5}[0-9A-Fa-fXx]{2})");
    private static final Pattern LEA_STATE = Pattern.compile(
            "StateMachine:\\s*name=LeAudioStateMachine\\s+state=([A-Za-z_]+)");
    private static final Pattern LEA_LOCATION =
            Pattern.compile("mSinkAudioLocation\\s*:\\s*(-?\\d+)");

    /**
     * 解析 {@code Profile: LeAudioService} 段（到下一个 {@code Profile:} 为止）：
     * <pre>
     *   currentlyActiveGroupId: 1
     *   mActiveAudioOutDevice: XX:XX:XX:XX:B1:7F
     *   Group: 1
     *     group lead: XX:XX:XX:XX:B1:7F
     *   mDevice: XX:XX:XX:XX:74:04
     *     StateMachine: name=LeAudioStateMachine state=Connected
     *       mSinkAudioLocation: 2
     * </pre>
     */
    static LeaGroup leaGroup(String dump) {
        LeaGroup g = new LeaGroup();
        if (dump == null || dump.isEmpty()) {
            return g;
        }
        String text = dump.replace("\r", "");
        int start = text.indexOf("Profile: LeAudioService");
        if (start < 0) {
            // 有些 ROM 直接给 Activity 段，退化成全文找 group lead
            start = text.indexOf("currentlyActiveGroupId");
            if (start < 0) {
                return g;
            }
        }
        int end = text.indexOf("\nProfile:", start + 10);
        String seg = end > start ? text.substring(start, end) : text.substring(start);

        String id = find(seg, "^\\s*currentlyActiveGroupId\\s*:\\s*(-?\\d+)");
        if (id == null) {
            // 组信息里也有 "Group: 1"，但 -1 表示无组，只在前者缺失时兜底
            id = find(seg, "^\\s*Group\\s*:\\s*(-?\\d+)");
        }
        g.groupId = intOf(id, -1);

        String out = find(seg, "^\\s*mActiveAudioOutDevice\\s*:\\s*(\\S+)");
        g.activeAudioOut = usableValue(out);

        String lead = find(seg, "^\\s*group lead\\s*:\\s*(\\S+)");
        g.lead = usableValue(lead);

        LeaDevice cur = null;
        for (String line : seg.split("\n")) {
            Matcher m = LEA_DEV_HEAD.matcher(line);
            if (m.find()) {
                cur = new LeaDevice(m.group(1));
                g.devices.add(cur);
                continue;
            }
            if (cur == null) {
                continue;
            }
            m = LEA_STATE.matcher(line);
            if (m.find()) {
                cur.state = m.group(1);
                continue;
            }
            m = LEA_LOCATION.matcher(line);
            if (m.find()) {
                cur.sinkLocation = intOf(m.group(1), -1);
            }
        }
        return g;
    }

    /** "null" / "Optional.empty" / 空串都当成没有值。 */
    private static String usableValue(String v) {
        if (v == null) {
            return null;
        }
        String s = v.trim();
        if (s.isEmpty() || "null".equalsIgnoreCase(s)
                || "optional.empty".equalsIgnoreCase(s)) {
            return null;
        }
        return s;
    }

    // -------------------------------------------------------------- A2DP

    /** A2dpStateMachine 解析结果：连接状态 + 每台的编解码器。 */
    static final class A2dp {
        /** MAC（大写）-> CONNECTED / DISCONNECTED / … */
        final Map<String, String> states = new LinkedHashMap<String, String>();
        /** MAC（大写）-> AAC / LDAC / … */
        final Map<String, String> codecs = new LinkedHashMap<String, String>();
        /** 标题里带 (Active) 的那台。 */
        String activeMac;

        boolean connected(String mac) {
            for (Map.Entry<String, String> e : states.entrySet()) {
                if (sameDevice(e.getKey(), mac) && "CONNECTED".equalsIgnoreCase(e.getValue())) {
                    return true;
                }
            }
            return false;
        }

        String codec(String mac) {
            for (Map.Entry<String, String> e : codecs.entrySet()) {
                if (sameDevice(e.getKey(), mac)) {
                    return e.getValue();
                }
            }
            return null;
        }

        boolean anyConnected() {
            for (String v : states.values()) {
                if ("CONNECTED".equalsIgnoreCase(v)) {
                    return true;
                }
            }
            return false;
        }
    }

    private static final Pattern A2DP_HEAD = Pattern.compile(
            "A2dpStateMachine for\\s+((?:[0-9A-Fa-fXx]{2}:){5}[0-9A-Fa-fXx]{2})\\s*"
                    + "(?:\\(([^)]*)\\))?");
    private static final Pattern A2DP_STATE =
            Pattern.compile("mConnectionState\\s*[:=]\\s*([A-Za-z_][A-Za-z_0-9]*)");
    private static final Pattern A2DP_CODEC =
            Pattern.compile("mCodecConfig\\s*:\\s*\\{\\s*codecName\\s*:\\s*([A-Za-z0-9+_. -]+?)\\s*,");

    /**
     * 解析所有 {@code A2dpStateMachine for XX:XX:… (Active) ===} 块。
     * MAC 可能被打码，所以只认 17 位的 6 段地址（允许 XX）。
     */
    static A2dp a2dpState(String dump) {
        A2dp out = new A2dp();
        if (dump == null || dump.isEmpty()) {
            return out;
        }
        String text = dump.replace("\r", "");
        String cur = null;
        for (String line : text.split("\n")) {
            Matcher h = A2DP_HEAD.matcher(line);
            if (h.find()) {
                cur = h.group(1).toUpperCase(Locale.US);
                if (!out.states.containsKey(cur)) {
                    out.states.put(cur, "?");
                }
                String flag = h.group(2);
                if (flag != null && flag.toLowerCase(Locale.US).contains("active")) {
                    out.activeMac = cur;
                }
                continue;
            }
            if (cur == null) {
                continue;
            }
            Matcher s = A2DP_STATE.matcher(line);
            if (s.find()) {
                out.states.put(cur, s.group(1).toUpperCase(Locale.US));
                continue;
            }
            Matcher c = A2DP_CODEC.matcher(line);
            if (c.find()) {
                String name = c.group(1).trim();
                if (!name.isEmpty()) {
                    out.codecs.put(cur, name);
                }
            }
        }
        return out;
    }

    // --------------------------------------------------------- 音频路由

    private static final String[] ROUTE_KEYS = {
            "ble_headset", "le_audio", "ble_speaker", "ble_broadcast",
            "bt_a2dp", "usb", "wired", "speaker"};

    /**
     * 取 AUDIO_STREAM_MUSIC 段的 {@code Devices:} 行，返回归一化的路由名
     * （如 {@code ble_headset} / {@code speaker, ble_headset} / {@code bt_a2dp}）。
     *
     * <p>三态判据只依赖返回值里是否包含 {@code ble_headset}，所以这里保留
     * 命中关键字的原样名字（多个用逗号分隔）。
     */
    /** MUSIC 段的原始 Devices 行（给「详细状态」展示用）。 */
    static String audioMusicRaw(String dump) {
        if (dump == null || dump.isEmpty()) {
            return null;
        }
        String line = musicDevicesLine(dump);
        return line == null ? null : line.trim();
    }

    static String audioMusicRoute(String dump) {
        if (dump == null || dump.isEmpty()) {
            return null;
        }
        String line = musicDevicesLine(dump);
        if (line == null) {
            return null;
        }
        String low = line.toLowerCase(Locale.US);
        List<String> hits = new ArrayList<String>();
        for (String k : ROUTE_KEYS) {
            if (!low.contains(k)) {
                continue;
            }
            // bt_a2dp_hardware_offload 只记 bt_a2dp 一次
            if ("bt_a2dp".equals(k) && hits.contains("bt_a2dp")) {
                continue;
            }
            if (!hits.contains(k)) {
                hits.add(k);
            }
        }
        // 蓝牙路由存在时不再啰嗦 speaker（AUDIO_STREAM_MUSIC 的 Devices 行常带它）
        if ((hits.contains("ble_headset") || hits.contains("bt_a2dp"))
                && hits.contains("speaker")) {
            hits.remove("speaker");
        }
        if (!hits.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (String h : hits) {
                if (sb.length() > 0) {
                    sb.append(", ");
                }
                sb.append(h);
            }
            return sb.toString();
        }
        // 没有已知关键字：把括号里的原始内容抛出去，方便排查
        int col = line.indexOf(':');
        String raw = col >= 0 ? line.substring(col + 1).trim() : line.trim();
        return raw.isEmpty() ? null : raw;
    }

    /** AUDIO_STREAM_MUSIC 段里的 Devices 行；没有段落时按关键字兜底。 */
    private static String musicDevicesLine(String dump) {
        String text = dump.replace("\r", "");
        String[] lines = text.split("\n");
        int start = -1;
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i].toUpperCase(Locale.US);
            if (l.contains("AUDIO_STREAM_MUSIC") || l.contains("STREAM_MUSIC")) {
                start = i;
                break;
            }
        }
        Pattern dev = Pattern.compile("^\\s*Device[s]?\\s*:\\s*(.+)$", Pattern.CASE_INSENSITIVE);
        if (start >= 0) {
            for (int i = start + 1; i < lines.length && i < start + 80; i++) {
                Matcher m = dev.matcher(lines[i]);
                if (m.find()) {
                    return m.group(0).trim();
                }
            }
        }
        // 回退 1：任意一行 Devices: 里带路由关键字
        String any = find(text,
                "(?i)^\\s*Device[s]?\\s*:.*(?:ble_headset|bt_a2dp|speaker).*$");
        if (any != null) {
            return any;
        }
        // 回退 2：直接找提到 ble_headset / bt_a2dp 的第一行
        return find(text, "(?i)^.*(?:ble_headset|bt_a2dp).*$");
    }

    // -------------------------------------------------------- LC3 配置名

    /**
     * 蓝牙日志里 {@code active configuration name: Xxx} 行的值。
     * 输入通常是 {@code grep -a "active configuration name" | tail -1} 的输出。
     */
    static String lc3ConfigName(String logOut) {
        String line = lastLine(logOut);
        if (line == null) {
            return null;
        }
        String low = line.toLowerCase(Locale.US);
        int at = low.indexOf("active configuration name");
        if (at < 0) {
            return null;
        }
        int colon = line.indexOf(':', at + "active configuration name".length());
        if (colon < 0) {
            return null;
        }
        String v = line.substring(colon + 1).trim();
        if (v.isEmpty() || "null".equalsIgnoreCase(v)) {
            return null;
        }
        return v;
    }

    // ------------------------------------------------------------- 电量

    /**
     * 从 {@code dumpsys notification --noredact} 里取目标包通知的 android.text。
     *
     * <p>两种输入都吃：
     * <ul>
     *   <li>整份 dump（含 NotificationRecord 分块）→ 按块找最后一条属于 pkg 的</li>
     *   <li>已经 grep 过的一小段 / 一行（没有 NotificationRecord）→ 直接取最后一个
     *       android.text</li>
     * </ul>
     */
    static String batteryText(String dump, String pkg) {
        if (dump == null || dump.isEmpty()) {
            return null;
        }
        String text = dump.replace("\r", "");
        String found = null;
        if (text.contains("NotificationRecord") && pkg != null && !pkg.isEmpty()) {
            String[] lines = text.split("\n");
            int i = 0;
            while (i < lines.length) {
                if (lines[i].contains("NotificationRecord")) {
                    int end = lines.length;
                    for (int j = i + 1; j < lines.length; j++) {
                        if (lines[j].contains("NotificationRecord")) {
                            end = j;
                            break;
                        }
                    }
                    StringBuilder sb = new StringBuilder();
                    for (int j = i; j < end; j++) {
                        sb.append(lines[j]).append('\n');
                    }
                    String block = sb.toString();
                    if (block.contains(pkg)) {
                        String t = extractTextField(block);
                        if (t != null) {
                            found = t;
                        }
                    }
                    i = end;
                } else {
                    i++;
                }
            }
            if (found != null) {
                return found;
            }
            // 退化：包名出现位置之后 120 行内找 android.text
            int at = pkg.isEmpty() ? -1 : text.indexOf(pkg);
            if (at >= 0) {
                String[] tl = text.substring(at).split("\n");
                StringBuilder sb = new StringBuilder();
                for (int k = 0; k < tl.length && k < 120; k++) {
                    sb.append(tl[k]).append('\n');
                }
                return extractTextField(sb.toString());
            }
            return null;
        }
        return extractTextField(text);
    }

    /** 取一段文本里最后一个非空 android.text= 值。 */
    private static String extractTextField(String block) {
        if (block == null || block.isEmpty()) {
            return null;
        }
        String result = null;
        int from = 0;
        while (true) {
            int idx = block.indexOf("android.text=", from);
            if (idx < 0) {
                break;
            }
            int eol = block.indexOf('\n', idx);
            if (eol < 0) {
                eol = block.length();
            }
            String raw = block.substring(idx + "android.text=".length(), eol).trim();
            String v = cleanTextValue(raw);
            if (v != null) {
                result = v;
            }
            from = eol;
        }
        return result;
    }

    private static String cleanTextValue(String raw) {
        if (raw == null) {
            return null;
        }
        String v = raw.trim();
        // 同一行后面还跟着别的 key（如 , android.bigText=...）时截断
        int cut = v.indexOf(", android.");
        if (cut <= 0) {
            cut = v.indexOf(",android.");
        }
        if (cut > 0) {
            v = v.substring(0, cut).trim();
        }
        v = stripTail(v, "}]");
        if (v.isEmpty() || "null".equals(v)) {
            return null;
        }
        // 常见的包装：String (...)、SpannableString(...)、StringBuilder{...}
        String[] wrappers = {"String (", "SpannableString(", "StringBuilder{"};
        for (String w : wrappers) {
            char end = w.endsWith("{") ? '}' : ')';
            if (v.startsWith(w) && v.length() > w.length() && v.charAt(v.length() - 1) == end) {
                v = v.substring(w.length(), v.length() - 1).trim();
                break;
            }
        }
        v = stripTail(v, "}]\")',");
        v = v.replace("\\n", " ").replace("\r", " ").trim();
        if (v.length() >= 2 && ((v.startsWith("\"") && v.endsWith("\""))
                || (v.startsWith("'") && v.endsWith("'")))) {
            v = v.substring(1, v.length() - 1).trim();
        }
        if (v.isEmpty() || "null".equals(v)) {
            return null;
        }
        return v;
    }

    private static String stripTail(String v, String chars) {
        String s = v == null ? "" : v;
        while (!s.isEmpty() && chars.indexOf(s.charAt(s.length() - 1)) >= 0) {
            s = s.substring(0, s.length() - 1).trim();
        }
        return s;
    }

    // ------------------------------------------------------------- 地址比较

    /** 地址是否被打码（ColorOS 会把前 4 段写成 XX）。 */
    static boolean isMaskedMac(String mac) {
        return mac != null && mac.toUpperCase(Locale.US).contains("XX");
    }

    /**
     * 两个地址是否指同一台设备：完全相同，或一方被打码、最后两段相同
     * （系统 dump 里 84:1E:1A:0C:74:04 会变成 XX:XX:XX:XX:74:04）。
     */
    static boolean sameDevice(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        String x = a.toUpperCase(Locale.US);
        String y = b.toUpperCase(Locale.US);
        if (x.equals(y)) {
            return true;
        }
        if (!isMaskedMac(x) && !isMaskedMac(y)) {
            return false;
        }
        String[] xs = x.split(":");
        String[] ys = y.split(":");
        if (xs.length != 6 || ys.length != 6) {
            return false;
        }
        return xs[4].equals(ys[4]) && xs[5].equals(ys[5]);
    }
}
