package com.dsh.leatool;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 纯 JVM 自测（不需要手机）：只依赖 Parsers / Shell / DeviceInventory（都没有 Android API）。
 *
 * <p>覆盖 v2.0.0 的全部解析与判定：
 * 已配对设备（含打码地址）、LeAudioService 组（lead / state / 左右耳）、
 * A2dpStateMachine、音频路由、LC3 配置名、通知电量、僵尸候选、三态判定、
 * MAC / 名称 / 文案工具，以及 build() 全链路。
 */
public class ParseSelfTest {

    private static int pass;
    private static int fail;

    /** 报告行：最后以 UTF-8 落盘，避免 Windows 控制台编码把中文弄乱。 */
    private static final List<String> REPORT = new ArrayList<String>();

    private static void p(String s) {
        REPORT.add(s);
    }

    private static void p() {
        REPORT.add("");
    }

    private static void ok(String what, boolean cond) {
        if (cond) {
            pass++;
            p("  PASS  " + what);
        } else {
            fail++;
            p("  FAIL  " + what);
        }
    }

    private static void eq(String what, Object got, Object want) {
        boolean same = (got == null) ? (want == null) : got.equals(want);
        if (same) {
            pass++;
            p("  PASS  " + what + "  = " + got);
        } else {
            fail++;
            p("  FAIL  " + what + "\n        got  = " + got
                    + "\n        want = " + want);
        }
    }

    private static String read(File f) throws Exception {
        return new String(Files.readAllBytes(Paths.get(f.getAbsolutePath())),
                StandardCharsets.UTF_8);
    }

    public static void main(String[] args) throws Exception {
        String dbg = System.getProperty("dbg", "../lea-enabler/dbg");
        String fixtures = System.getProperty("fixtures", ".");
        p("LEA Toolbox v2.0.0 — 解析自测");
        p("dump 目录: " + new File(dbg).getAbsolutePath());
        p("fixtures: " + new File(fixtures).getAbsolutePath());
        p();

        testRealConnected(fixtures);
        testRealNoGroup(dbg);
        testRealGroup(dbg);
        testBonded();
        testLeaGroup();
        testA2dp();
        testAudioRoute();
        testLc3();
        testBattery();
        testZombie();
        testThreeState();
        testHelpers();
        testFullPipeline(fixtures, dbg);
        testShellSmoke();

        p();
        p("结果: " + pass + " passed, " + fail + " failed");

        String out = System.getProperty("out", "");
        if (!out.isEmpty()) {
            try {
                StringBuilder sb = new StringBuilder();
                for (String line : REPORT) {
                    sb.append(line).append('\n');
                }
                Files.write(Paths.get(out), sb.toString().getBytes(StandardCharsets.UTF_8));
            } catch (Throwable t) {
                System.err.println("write report failed: " + t);
            }
        }
        System.out.println("RESULT pass=" + pass + " fail=" + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }

    // ------------------------------------------------------- 真实 dump：连接态

    private static void testRealConnected(String fixtures) throws Exception {
        p("[1] 真实 bluetooth dump（dbg_bt_connected.txt，MAC 在部分段落被打码）");
        File f = new File(fixtures, "dbg_bt_connected.txt");
        if (!f.exists()) {
            p("  SKIP  找不到 " + f.getAbsolutePath());
            return;
        }
        String d = read(f);

        List<Parsers.Bonded> bonded = Parsers.bondedDevices(d);
        eq("已配对数量", Integer.valueOf(bonded.size()), Integer.valueOf(4));

        Parsers.Bonded classic = null;
        Parsers.Bonded left = null;
        Parsers.Bonded right = null;
        Parsers.Bonded band = null;
        for (Parsers.Bonded b : bonded) {
            if ("84:1E:1A:0C:74:51".equals(b.mac)) {
                classic = b;
            }
            if ("84:1E:1A:0C:74:04".equals(b.mac)) {
                left = b;
            }
            if ("84:1E:1A:0C:B1:7F".equals(b.mac)) {
                right = b;
            }
            if (b.mac.endsWith("E7:C5")) {
                band = b;
            }
        }
        ok("经典身份是 BR/EDR", classic != null && classic.isClassic());
        eq("经典身份名字", classic == null ? null : classic.name, "ROSE OpenFeel MK2");
        ok("74:04 是 LE + -LEA", left != null && left.isLe() && left.isLeaIdentity());
        ok("B1:7F 是 LE + -LEA", right != null && right.isLe() && right.isLeaIdentity());
        ok("经典身份不是 -LEA 身份", classic != null && !classic.isLeaIdentity());
        ok("手环是 LE 但不是 -LEA 身份", band != null && band.isLe() && !band.isLeaIdentity());

        Parsers.LeaGroup g = Parsers.leaGroup(d);
        eq("组 id", Integer.valueOf(g.groupId), Integer.valueOf(1));
        eq("组 lead", g.lead, "XX:XX:XX:XX:74:04");
        eq("mActiveAudioOutDevice", g.activeAudioOut, "XX:XX:XX:XX:74:04");
        eq("组内设备数", Integer.valueOf(g.devices.size()), Integer.valueOf(2));
        Parsers.LeaDevice dl = g.find("84:1E:1A:0C:74:04");
        Parsers.LeaDevice dr = g.find("84:1E:1A:0C:B1:7F");
        ok("74:04 在组内且 Connected", dl != null && dl.connected());
        eq("74:04 mSinkAudioLocation=2 → 右耳", dl == null ? null : dl.ear(), "R");
        ok("B1:7F 在组内且 Connected", dr != null && dr.connected());
        eq("B1:7F mSinkAudioLocation=1 → 左耳", dr == null ? null : dr.ear(), "L");
        ok("lead 判定（打码地址按尾两段匹配）", g.isLead("84:1E:1A:0C:74:04"));
        ok("非 lead 判定", !g.isLead("84:1E:1A:0C:B1:7F"));

        Parsers.A2dp a2dp = Parsers.a2dpState(d);
        eq("A2DP 状态机数量", Integer.valueOf(a2dp.states.size()), Integer.valueOf(1));
        eq("A2DP 状态值只取第一个词",
                a2dp.states.get("XX:XX:XX:XX:74:51"), "CONNECTED");
        eq("A2DP active 标记", a2dp.activeMac, "XX:XX:XX:XX:74:51");
        eq("A2DP 编解码器", a2dp.codec("84:1E:1A:0C:74:51"), "AAC");
        ok("打码地址也能判定已连接", a2dp.connected("84:1E:1A:0C:74:51"));
        ok("未连接的 LE 身份不算 A2DP 已连接",
                !a2dp.connected("84:1E:1A:0C:74:04"));
        ok("anyConnected", a2dp.anyConnected());

        DeviceInventory.Snapshot s = DeviceInventory.build(d, null, null, null);
        eq("build：设备数", Integer.valueOf(s.devices.size()), Integer.valueOf(4));
        DeviceInventory.Device dl2 = s.byAddress("84:1E:1A:0C:74:04");
        ok("build：74:04 是领机", dl2 != null && dl2.groupLead);
        eq("build：74:04 是右耳", dl2 == null ? null : dl2.ear, "R");
        eq("build：74:04 状态 Connected", dl2 == null ? null : dl2.leaState, "Connected");
        DeviceInventory.Device dr2 = s.byAddress("84:1E:1A:0C:B1:7F");
        eq("build：B1:7F 是左耳", dr2 == null ? null : dr2.ear, "L");
        ok("build：B1:7F 不是领机", dr2 != null && !dr2.groupLead);
        eq("build：经典设备 AAC", s.codecName, "AAC");
        ok("build：经典设备 A2DP 已连接", s.classicConnected());
        ok("build：有 -LEA 配对", s.hasLeaPaired());
        eq("build：没有僵尸候选", Integer.valueOf(s.zombieCandidates().size()),
                Integer.valueOf(0));
        eq("build：音频设备 3 条", Integer.valueOf(s.audioDevices().size()),
                Integer.valueOf(3));
        eq("build：其他 1 条", Integer.valueOf(s.otherDevices().size()),
                Integer.valueOf(1));
        eq("build：领机描述", s.leadSummary(), "右耳（74:04）");
        eq("build：没有音频 dump 时路由为 null", s.audioRoute, null);
        eq("build：组在但没路由 → 未连接",
                Integer.valueOf(DeviceInventory.stateOf(s)),
                Integer.valueOf(DeviceInventory.ST_NOT_CONNECTED));
        ok("build：没有日志时 logRead=false", !s.logRead);
    }

    // ------------------------------------------------ 真实 dump：组未激活（bt2）

    private static void testRealNoGroup(String dbg) throws Exception {
        p();
        p("[2] 真实 dump bt2.txt（currentlyActiveGroupId: -1，且没有 -LEA 配对）");
        File f = new File(dbg, "bt2.txt");
        if (!f.exists()) {
            p("  SKIP  找不到 " + f.getAbsolutePath());
            return;
        }
        String d = read(f);
        Parsers.LeaGroup g = Parsers.leaGroup(d);
        eq("组 id", Integer.valueOf(g.groupId), Integer.valueOf(-1));
        eq("组内设备数", Integer.valueOf(g.devices.size()), Integer.valueOf(0));
        eq("lead 为空", g.lead, null);
        ok("active()=false", !g.active());
        eq("空组时 mActiveAudioOutDevice 为 null", g.activeAudioOut, null);

        List<Parsers.Bonded> bonded = Parsers.bondedDevices(d);
        eq("已配对数量", Integer.valueOf(bonded.size()), Integer.valueOf(3));
        eq("空组时 A2DP 状态机为空",
                Integer.valueOf(Parsers.a2dpState(d).states.size()), Integer.valueOf(0));

        DeviceInventory.Snapshot s = DeviceInventory.build(d, null, null, null);
        ok("没有 -LEA 配对", !s.hasLeaPaired());
        eq("没有 -LEA → 耳机不在 LC3 模式",
                Integer.valueOf(DeviceInventory.stateOf(s)),
                Integer.valueOf(DeviceInventory.ST_NOT_LC3));
    }

    // ------------------------------------------------ 真实 dump：组已激活（bt4）

    private static void testRealGroup(String dbg) throws Exception {
        p();
        p("[3] 真实 dump bt4.txt（组 1 激活 + 2 条 -LEA）");
        File f = new File(dbg, "bt4.txt");
        if (!f.exists()) {
            p("  SKIP  找不到 " + f.getAbsolutePath());
            return;
        }
        String d = read(f);
        Parsers.LeaGroup g = Parsers.leaGroup(d);
        eq("组 id", Integer.valueOf(g.groupId), Integer.valueOf(1));
        eq("组 lead", g.lead, "XX:XX:XX:XX:74:04");
        eq("组内设备数", Integer.valueOf(g.devices.size()), Integer.valueOf(2));

        DeviceInventory.Snapshot s = DeviceInventory.build(d, null, null, null);
        eq("设备数", Integer.valueOf(s.devices.size()), Integer.valueOf(3));
        eq("领机描述", s.leadSummary(), "右耳（74:04）");
        eq("组在但路由未知 → 未连接",
                Integer.valueOf(DeviceInventory.stateOf(s)),
                Integer.valueOf(DeviceInventory.ST_NOT_CONNECTED));

        String cfgLine = null;
        for (String line : d.split("\n")) {
            if (line.contains("active configuration name")) {
                cfgLine = line.trim();
            }
        }
        eq("日志里的 LC3 配置名", Parsers.lc3ConfigName(cfgLine),
                "Two-OneChan-SnkAse-Lc3_48_2_155octs_High_Reliability_2");
        eq("配置名压短", DeviceInventory.codecLabel(Parsers.lc3ConfigName(cfgLine)),
                "Lc3_48_2");
    }

    // ------------------------------------------------------ 已配对解析（合成）

    private static void testBonded() {
        p();
        p("[4] Bonded devices 解析（打码地址 / LEA 条目 / 截断）");
        String dump = "Bonded devices:\n"
                + "    XX:XX:XX:XX:74:04 [  LE  ][ 0x240404 ] ROSE OpenFeel MK2-LEA\n"
                + "    XX:XX:XX:XX:74:51 [BR/EDR][ 0x240404 ] ROSE OpenFeel MK2\n"
                + "    84:1E:1A:0C:B1:7F [  LE  ][ 0x240404 ] ROSE OpenFeel MK2-LEA\n"
                + "\n"
                + "Scan Mode Changes:\n"
                + "    84:1E:1A:0C:AA:AA [  LE  ][ 0x0 ] Phantom Device\n";
        List<Parsers.Bonded> list = Parsers.bondedDevices(dump);
        eq("条目数（Scan Mode 之后的行不算）", Integer.valueOf(list.size()),
                Integer.valueOf(3));
        Parsers.Bonded a = list.get(0);
        eq("打码地址原样保留", a.mac, "XX:XX:XX:XX:74:04");
        ok("打码地址尾两段匹配真实地址",
                Parsers.sameDevice(a.mac, "84:1E:1A:0C:74:04"));
        ok("打码地址也能识别 -LEA", a.isLeaIdentity());
        eq("transport 规范化（去掉空格）", list.get(1).transport, "BR/EDR");
        ok("BR/EDR 身份不是 LE", !list.get(1).isLe());
        ok("经典身份不是 -LEA 身份", !list.get(1).isLeaIdentity());
        eq("名字带 -LEA", list.get(2).name, "ROSE OpenFeel MK2-LEA");
        ok("关键字匹配不区分大小写", list.get(1).nameContains("openfeel"));
        ok("关键字不命中", !list.get(2).nameContains("Band"));
        ok("label 含地址与名字", list.get(1).label().contains("XX:XX:XX:XX:74:51")
                && list.get(1).label().contains("ROSE OpenFeel MK2"));

        // 只用 sed 裁出来的一段也能解析
        String seg = "  Bonded devices:\n"
                + "    CC:FF:90:3C:E7:C5 [  LE  ][ 0x000000 ] HUAWEI Band 9-7C5\n";
        eq("sed 片段也能解析", Integer.valueOf(Parsers.bondedDevices(seg).size()),
                Integer.valueOf(1));
        ok("空段返回空", Parsers.bondedDevices("Bonded devices:\n").isEmpty());
        ok("无该段返回空", Parsers.bondedDevices("nothing here").isEmpty());
        ok("null 安全", Parsers.bondedDevices(null).isEmpty());
        ok("空串安全", Parsers.bondedDevices("").isEmpty());
        // CRLF
        eq("CRLF 行尾也能解析",
                Integer.valueOf(Parsers.bondedDevices(
                        "Bonded devices:\r\n"
                                + "    84:1E:1A:0C:74:04 [  LE  ][ 0x240404 ] A-LEA\r\n").size()),
                Integer.valueOf(1));
    }

    // ------------------------------------------------- LeAudioService 段解析

    private static void testLeaGroup() {
        p();
        p("[5] LeAudioService 段：组 id / lead / 每台 state / 左右耳");
        String dump = "Profile: VolumeControlService\n"
                + "  mDevice: XX:XX:XX:XX:99:99\n"
                + "    StateMachine: name=VolumeControlStateMachine state=Connected\n"
                + "Profile: LeAudioService\n"
                + "  isDualModeAudioEnabled: true\n"
                + "  Active Groups information: \n"
                + "    currentlyActiveGroupId: 2\n"
                + "    mActiveAudioOutDevice: XX:XX:XX:XX:B1:7F\n"
                + "    mHfpHandoverDevice:null\n"
                + "  Group: 2\n"
                + "    group lead: XX:XX:XX:XX:B1:7F\n"
                + "  mDevice: XX:XX:XX:XX:B1:7F\n"
                + "    StateMachine: name=LeAudioStateMachine state=Connected\n"
                + "      mAclConnected: true\n"
                + "      mSinkAudioLocation: 1\n"
                + "  mDevice: XX:XX:XX:XX:74:04\n"
                + "    StateMachine: name=LeAudioStateMachine state=Disconnected\n"
                + "      mSinkAudioLocation: -1\n"
                + "Profile: TbsService\n"
                + "TbsService instance:\n";
        Parsers.LeaGroup g = Parsers.leaGroup(dump);
        eq("组 id", Integer.valueOf(g.groupId), Integer.valueOf(2));
        eq("lead", g.lead, "XX:XX:XX:XX:B1:7F");
        eq("activeAudioOut", g.activeAudioOut, "XX:XX:XX:XX:B1:7F");
        eq("只统计 LeAudioService 段的设备", Integer.valueOf(g.devices.size()),
                Integer.valueOf(2));
        Parsers.LeaDevice r = g.find("84:1E:1A:0C:B1:7F");
        eq("B1:7F 状态", r == null ? null : r.state, "Connected");
        eq("location 1 → 左耳", r == null ? null : r.ear(), "L");
        Parsers.LeaDevice l = g.find("84:1E:1A:0C:74:04");
        eq("74:04 状态", l == null ? null : l.state, "Disconnected");
        eq("location -1 → 左右耳未知", l == null ? null : l.ear(), null);
        ok("Disconnected 的 connected() 为 false", l != null && !l.connected());
        ok("lead 判定", g.isLead("84:1E:1A:0C:B1:7F"));
        ok("非 lead 判定", !g.isLead("84:1E:1A:0C:74:04"));

        // 没有组：currentlyActiveGroupId: -1，Group 段完全不存在
        String noGroup = "Profile: LeAudioService\n"
                + "  currentlyActiveGroupId: -1\n"
                + "  mActiveAudioOutDevice: null\n"
                + "\n"
                + "Profile: TbsService\n";
        Parsers.LeaGroup g2 = Parsers.leaGroup(noGroup);
        eq("无组时 groupId=-1", Integer.valueOf(g2.groupId), Integer.valueOf(-1));
        eq("无组时 mActiveAudioOutDevice=null", g2.activeAudioOut, null);
        ok("无组时没有设备", g2.devices.isEmpty());
        ok("无组时 active()=false", !g2.active());

        // 只有 grep 出来的一行也能取组 id（groupIdNow 的兜底）
        eq("单行 grep 也能取组 id",
                Integer.valueOf(Parsers.leaGroup(
                        "    currentlyActiveGroupId: 7\n").groupId),
                Integer.valueOf(7));

        // 组信息里 Group: N 在 currentlyActiveGroupId 缺失时兜底
        eq("Group 行兜底",
                Integer.valueOf(Parsers.leaGroup(
                        "Profile: LeAudioService\n  Group: 3\n  group lead: null\n").groupId),
                Integer.valueOf(3));
        eq("lead 为 null 时不误判", Parsers.leaGroup(
                "Profile: LeAudioService\n  group lead: null\n").lead, null);
        ok("完全无该段时返回空组",
                Parsers.leaGroup("nothing").devices.isEmpty()
                        && Parsers.leaGroup("nothing").groupId == -1);
        ok("null 安全", Parsers.leaGroup(null).groupId == -1);
    }

    // ------------------------------------------------------------- A2DP 解析

    private static void testA2dp() {
        p();
        p("[6] A2dpStateMachine：连接状态 / 编解码器 / 打码地址");
        String dump = "Profile: A2dpService\n"
                + "  mActiveDevice: 84:1E:1A:0C:74:51\n"
                + "  === A2dpStateMachine for XX:XX:XX:XX:B1:7F (Active) ===\n"
                + "    mConnectionState: CONNECTED, mLastConnectionState: CONNECTING\n"
                + "    mCodecConfig: {codecName:AAC,mCodecType:1,mCodecPriority:2001}\n"
                + "  === A2dpStateMachine for XX:XX:XX:XX:74:04 ===\n"
                + "    mConnectionState: DISCONNECTED, mLastConnectionState: CONNECTED\n"
                + "    mCodecConfig: {codecName:aptX Adaptive,mCodecType:16}\n"
                + "Profile: HeadsetService\n"
                + "  mConnectionState: 2\n";
        Parsers.A2dp a = Parsers.a2dpState(dump);
        eq("状态机数量", Integer.valueOf(a.states.size()), Integer.valueOf(2));
        eq("B1:7F 状态", a.states.get("XX:XX:XX:XX:B1:7F"), "CONNECTED");
        eq("74:04 状态不被后面的数字污染",
                a.states.get("XX:XX:XX:XX:74:04"), "DISCONNECTED");
        eq("active 标记", a.activeMac, "XX:XX:XX:XX:B1:7F");
        eq("AAC 编解码器", a.codec("84:1E:1A:0C:B1:7F"), "AAC");
        eq("带空格的编解码器", a.codec("84:1E:1A:0C:74:04"), "aptX Adaptive");
        ok("打码地址判连接", a.connected("84:1E:1A:0C:B1:7F"));
        ok("未连接判 false", !a.connected("84:1E:1A:0C:74:04"));
        ok("anyConnected", a.anyConnected());

        String noBlock = "Profile: A2dpService\n  mActiveDevice: 84:1E:1A:0C:74:04\n";
        ok("没有状态机块时为空", Parsers.a2dpState(noBlock).states.isEmpty());
        ok("没有块时 anyConnected=false", !Parsers.a2dpState(noBlock).anyConnected());
        ok("空输入安全", Parsers.a2dpState(null).states.isEmpty());
        ok("空串安全", Parsers.a2dpState("").states.isEmpty());
        ok("无编解码器时返回 null", Parsers.a2dpState("A2dpStateMachine for "
                + "84:1E:1A:0C:74:51:\n  mConnectionState: CONNECTED\n")
                .codec("84:1E:1A:0C:74:51") == null);
    }

    // ------------------------------------------------------------- 音频路由

    private static void testAudioRoute() {
        p();
        p("[7] dumpsys audio 音乐路由");
        String audio = "AudioService:\n"
                + "  Stream volumes (device: index)\n"
                + "  - STREAM_MUSIC:\n"
                + "      Muted: false\n"
                + "      Devices: 2 (speaker, ble_headset)\n"
                + "  - STREAM_RING:\n"
                + "      Devices: 1 (speaker)\n";
        eq("ble_headset（speaker 不啰嗦）", Parsers.audioMusicRoute(audio),
                "ble_headset");
        eq("经典路由", Parsers.audioMusicRoute(
                "  - STREAM_MUSIC:\n      Devices: 1 (bt_a2dp)\n"), "bt_a2dp");
        eq("双通道同时存在", Parsers.audioMusicRoute(
                "  - STREAM_MUSIC:\n      Devices: 3 (speaker, ble_headset, bt_a2dp)\n"),
                "ble_headset, bt_a2dp");
        eq("外放", Parsers.audioMusicRoute(
                "  - STREAM_MUSIC:\n      Devices: 1 (speaker)\n"), "speaker");
        eq("有线 / USB", Parsers.audioMusicRoute(
                "  - STREAM_MUSIC:\n      Devices: 2 (usb_device, wired_headset)\n"),
                "usb, wired");
        eq("无段落时按关键字兜底", Parsers.audioMusicRoute(
                "whatever\n   Devices: 1 (bt_a2dp)\n"), "bt_a2dp");
        eq("完全没有 Devices 行时兜底到提及 ble_headset 的行",
                Parsers.audioMusicRoute("AudioPolicy: route ble_headset active\n"),
                "ble_headset");
        ok("无信息返回 null", Parsers.audioMusicRoute("nothing") == null);
        ok("null 安全", Parsers.audioMusicRoute(null) == null);
        ok("空串安全", Parsers.audioMusicRoute("") == null);
        eq("未知设备原样返回", Parsers.audioMusicRoute(
                "  - STREAM_MUSIC:\n      Devices: 1 (remote_submix)\n"),
                "1 (remote_submix)");
    }

    // ---------------------------------------------------------- LC3 配置名

    private static void testLc3() {
        p();
        p("[8] 蓝牙日志 active configuration name");
        String line = "10-28 15:06:15.123  1234  5678 I bt_le_audio: "
                + "active configuration name: Two-OneChan-SnkAse-Lc3_48_2_155octs";
        eq("取冒号后的值", Parsers.lc3ConfigName(line),
                "Two-OneChan-SnkAse-Lc3_48_2_155octs");
        eq("多行取最后一行", Parsers.lc3ConfigName(
                "active configuration name: Old_Config\n"
                        + "active configuration name: New_Lc3_48_2\n"), "New_Lc3_48_2");
        eq("行首有多余空白", Parsers.lc3ConfigName(
                "   active configuration name:   Lc3_48_4  "), "Lc3_48_4");
        ok("不是配置行返回 null", Parsers.lc3ConfigName("nothing useful") == null);
        ok("值为 null 返回 null",
                Parsers.lc3ConfigName("active configuration name: null") == null);
        ok("空值返回 null",
                Parsers.lc3ConfigName("active configuration name:   ") == null);
        ok("null 安全", Parsers.lc3ConfigName(null) == null);
        ok("空串安全", Parsers.lc3ConfigName("") == null);
    }

    // --------------------------------------------------------- 通知电量文本

    private static void testBattery() {
        p();
        p("[9] 通知电量（android.text）");
        String dump = "Notification List:\n"
                + "  NotificationRecord(0x1111: pkg=com.other uid=1000\n"
                + "    extras=Bundle[{android.title=别的东西, android.text=hello world}]\n"
                + "  )\n"
                + "  NotificationRecord(0x2222: pkg=cn.ikaile.ruoshui.client uid=10234\n"
                + "    extras=Bundle[{android.title=ROSE OpenFeel MK2, "
                + "android.text=左耳: 87% 右耳: 84% 充电仓: 100%}]\n"
                + "  )\n";
        eq("按包名取 android.text", Parsers.batteryText(dump, "cn.ikaile.ruoshui.client"),
                "左耳: 87% 右耳: 84% 充电仓: 100%");
        eq("grep 出来的一行也能解析",
                Parsers.batteryText("    android.text=左耳: 12% 右耳: 13%",
                        "cn.ikaile.ruoshui.client"),
                "左耳: 12% 右耳: 13%");
        eq("String(...) 包装", Parsers.batteryText("android.text=String (左耳: 55%)", null),
                "左耳: 55%");
        ok("android.text=null 丢弃",
                Parsers.batteryText("android.text=null", null) == null);
        ok("不含包名的通知不误取",
                Parsers.batteryText("NotificationRecord(0x1: pkg=com.other\n"
                        + "  android.text=1%\n)", "cn.ikaile.ruoshui.client") == null);
        ok("null 安全", Parsers.batteryText(null, "x") == null);
        ok("空串安全", Parsers.batteryText("", "x") == null);
        // 显示文案
        eq("电量行转换", DeviceInventory.batteryLabel("左耳: 87% 右耳: 84% 充电仓: 100%"),
                "电量：左 87% 右 84% 仓 100%");
        eq("中文冒号也能转", DeviceInventory.batteryLabel("左耳：50% 右耳：40%"),
                "电量：左 50% 右 40%");
        ok("空电量返回 null", DeviceInventory.batteryLabel("  ") == null);
        ok("null 电量返回 null", DeviceInventory.batteryLabel(null) == null);
    }

    // ------------------------------------------------------------ 僵尸候选

    private static void testZombie() {
        p();
        p("[10] 僵尸候选判定（在组内不算 / A2DP 连接不算 / 两者都不是才算）");
        String bt = "  Bonded devices:\n"
                + "    84:1E:1A:0C:00:01 [  LE  ][ 0x240404 ] ROSE OpenFeel MK2-LEA\n"
                + "    84:1E:1A:0C:00:02 [  LE  ][ 0x240404 ] ROSE OpenFeel MK2-LEA\n"
                + "    84:1E:1A:0C:00:03 [  LE  ][ 0x240404 ] ROSE OpenFeel MK2-LEA\n"
                + "    84:1E:1A:0C:00:04 [  LE  ][ 0x240404 ] ROSE OpenFeel MK2-LEA\n"
                + "    84:1E:1A:0C:00:05 [BR/EDR][ 0x240404 ] ROSE OpenFeel MK2\n"
                + "    CC:FF:90:3C:E7:C5 [  LE  ][ 0x000000 ] HUAWEI Band 9-7C5\n"
                + "\n"
                + "Profile: LeAudioService\n"
                + "  currentlyActiveGroupId: 1\n"
                + "  Group: 1\n"
                + "    group lead: 84:1E:1A:0C:00:02\n"
                + "  mDevice: XX:XX:XX:XX:00:01\n"
                + "    StateMachine: name=LeAudioStateMachine state=Connected\n"
                + "      mSinkAudioLocation: 1\n"
                + "  mDevice: XX:XX:XX:XX:00:02\n"
                + "    StateMachine: name=LeAudioStateMachine state=Connected\n"
                + "      mSinkAudioLocation: 2\n"
                + "Profile: A2dpService\n"
                + "  === A2dpStateMachine for 84:1E:1A:0C:00:03 (Active) ===\n"
                + "    mConnectionState: CONNECTED\n"
                + "    mCodecConfig: {codecName:AAC,mCodecType:1}\n";
        DeviceInventory.Snapshot s = DeviceInventory.build(bt, null, null, null);

        DeviceInventory.Device inGroup = s.byAddress("84:1E:1A:0C:00:01");
        ok("组内 Connected 的 -LEA 不算僵尸",
                inGroup != null && !inGroup.zombieCandidate);
        ok("组内设备 leaConnected=true", inGroup != null && inGroup.leaConnected());
        eq("组内设备左耳标注", inGroup == null ? null : inGroup.ear, "L");

        DeviceInventory.Device lead = s.byAddress("84:1E:1A:0C:00:02");
        ok("领机不算僵尸", lead != null && !lead.zombieCandidate);
        ok("领机 groupLead=true", lead != null && lead.groupLead);
        eq("领机右耳标注", lead == null ? null : lead.ear, "R");

        DeviceInventory.Device a2dp = s.byAddress("84:1E:1A:0C:00:03");
        ok("A2DP 连接的 -LEA 不算僵尸",
                a2dp != null && a2dp.a2dpConnected && !a2dp.zombieCandidate);

        DeviceInventory.Device dead = s.byAddress("84:1E:1A:0C:00:04");
        ok("既不在组也不在 A2DP → 僵尸候选",
                dead != null && dead.zombieCandidate);
        ok("僵尸候选没有组状态", dead != null && dead.leaState == null);

        DeviceInventory.Device classic = s.byAddress("84:1E:1A:0C:00:05");
        ok("经典设备永远不是僵尸候选",
                classic != null && classic.isClassic() && !classic.zombieCandidate);

        DeviceInventory.Device band = s.byAddress("CC:FF:90:3C:E7:C5");
        ok("不带 -LEA 的 LE 设备不是僵尸候选",
                band != null && band.isLe() && !band.zombieCandidate);

        eq("僵尸候选数量", Integer.valueOf(s.zombieCandidates().size()),
                Integer.valueOf(1));
        eq("LEA 配对数量", Integer.valueOf(s.leaPairs().size()), Integer.valueOf(4));
    }

    // ------------------------------------------------------------ 三态判定

    private static void testThreeState() {
        p();
        p("[11] 三态判定（LEA 正常 / LEA 未连接 / 耳机不在 LC3 模式）");
        String groupOn = "Profile: LeAudioService\n"
                + "  currentlyActiveGroupId: 1\n"
                + "  Group: 1\n"
                + "    group lead: 84:1E:1A:0C:74:04\n"
                + "  mDevice: 84:1E:1A:0C:74:04\n"
                + "    StateMachine: name=LeAudioStateMachine state=Connected\n"
                + "      mSinkAudioLocation: 2\n"
                + "Bonded devices:\n"
                + "    84:1E:1A:0C:74:04 [  LE  ][ 0x240404 ] ROSE OpenFeel MK2-LEA\n"
                + "    84:1E:1A:0C:74:51 [BR/EDR][ 0x240404 ] ROSE OpenFeel MK2\n";
        String groupOff = "Profile: LeAudioService\n"
                + "  currentlyActiveGroupId: -1\n"
                + "Bonded devices:\n"
                + "    84:1E:1A:0C:74:04 [  LE  ][ 0x240404 ] ROSE OpenFeel MK2-LEA\n"
                + "    84:1E:1A:0C:74:51 [BR/EDR][ 0x240404 ] ROSE OpenFeel MK2\n";
        String noLeaPair = "Profile: LeAudioService\n"
                + "  currentlyActiveGroupId: -1\n"
                + "Bonded devices:\n"
                + "    84:1E:1A:0C:74:51 [BR/EDR][ 0x240404 ] ROSE OpenFeel MK2\n"
                + "A2dpStateMachine for 84:1E:1A:0C:74:51:\n"
                + "  mConnectionState: CONNECTED\n";
        String bleRoute = "  - STREAM_MUSIC:\n      Devices: 2 (speaker, ble_headset)\n";
        String a2dpRoute = "  - STREAM_MUSIC:\n      Devices: 1 (bt_a2dp)\n";
        String advLog = "LC3=active configuration name: Two-OneChan-Lc3_48_2\nADV=42";
        String noAdvLog = "LC3=active configuration name: Two-OneChan-Lc3_48_2\nADV=0";

        eq("组 1 + ble_headset → 正常",
                Integer.valueOf(DeviceInventory.stateOf(
                        DeviceInventory.build(groupOn, bleRoute, advLog, null))),
                Integer.valueOf(DeviceInventory.ST_NORMAL));
        eq("组 1 + ble_headset + bt_a2dp 同时存在 → 仍然正常",
                Integer.valueOf(DeviceInventory.stateOf(DeviceInventory.build(groupOn,
                        "  - STREAM_MUSIC:\n      Devices: 3 (speaker, ble_headset, bt_a2dp)\n",
                        advLog, null))),
                Integer.valueOf(DeviceInventory.ST_NORMAL));
        eq("组 1 但音乐走 bt_a2dp → 未连接",
                Integer.valueOf(DeviceInventory.stateOf(
                        DeviceInventory.build(groupOn, a2dpRoute, advLog, null))),
                Integer.valueOf(DeviceInventory.ST_NOT_CONNECTED));
        eq("组 1 且没有路由信息 → 未连接",
                Integer.valueOf(DeviceInventory.stateOf(DeviceInventory.build(groupOn,
                        null, advLog, null))),
                Integer.valueOf(DeviceInventory.ST_NOT_CONNECTED));

        eq("组 -1 + 有广播但没配对 → 配对缺失",
                Integer.valueOf(DeviceInventory.stateOf(
                        DeviceInventory.build(noLeaPair, a2dpRoute, advLog, null))),
                Integer.valueOf(DeviceInventory.ST_NO_PAIR));
        eq("组 -1 + 没广播也没配对 → 不在 LC3 模式",
                Integer.valueOf(DeviceInventory.stateOf(
                        DeviceInventory.build(noLeaPair, a2dpRoute, noAdvLog, null))),
                Integer.valueOf(DeviceInventory.ST_NOT_LC3));
        eq("组 -1 + 有 -LEA 但日志没有 LE 广播 → 不在 LC3 模式",
                Integer.valueOf(DeviceInventory.stateOf(
                        DeviceInventory.build(groupOff, a2dpRoute, noAdvLog, null))),
                Integer.valueOf(DeviceInventory.ST_NOT_LC3));
        eq("组 -1 + 有 -LEA + 有 LE 广播 → 未连接",
                Integer.valueOf(DeviceInventory.stateOf(
                        DeviceInventory.build(groupOff, a2dpRoute, advLog, null))),
                Integer.valueOf(DeviceInventory.ST_NOT_CONNECTED));
        eq("组 -1 + 有 -LEA + 日志读不到 → 不敢判 LC3，算未连接",
                Integer.valueOf(DeviceInventory.stateOf(
                        DeviceInventory.build(groupOff, a2dpRoute, null, null))),
                Integer.valueOf(DeviceInventory.ST_NOT_CONNECTED));
        eq("日志 NO_LOG 时 logRead=false", Boolean.valueOf(
                DeviceInventory.build(groupOff, a2dpRoute, "NO_LOG", null).logRead),
                Boolean.FALSE);
        eq("空快照按未连接处理",
                Integer.valueOf(DeviceInventory.stateOf(null)),
                Integer.valueOf(DeviceInventory.ST_NOT_CONNECTED));

        eq("正常标签", DeviceInventory.stateLabel(DeviceInventory.ST_NORMAL), "LEA 正常");
        eq("未连接标签", DeviceInventory.stateLabel(DeviceInventory.ST_NOT_CONNECTED),
                "LEA 未连接");
        eq("不在 LC3 标签", DeviceInventory.stateLabel(DeviceInventory.ST_NOT_LC3),
                "耳机不在 LC3 模式");
    }

    // -------------------------------------------------------------- 工具

    private static void testHelpers() {
        p();
        p("[12] 名称分类 / MAC 工具 / 文案");
        ok("OpenFeel 是音频设备", DeviceInventory.isAudioName("ROSE OpenFeel MK2"));
        ok("手环不是音频设备", !DeviceInventory.isAudioName("HUAWEI Band 9-7C5"));
        ok("中文耳机也命中", DeviceInventory.isAudioName("小米真无线降噪耳机 3"));
        ok("空名字不算", !DeviceInventory.isAudioName(""));
        ok("null 不算", !DeviceInventory.isAudioName(null));

        ok("完整 MAC 可用", DeviceInventory.usableMac("84:1E:1A:0C:74:04"));
        ok("打码 MAC 不可用", !DeviceInventory.usableMac("XX:XX:XX:XX:74:04"));
        ok("不完整 MAC 不可用", !DeviceInventory.usableMac("84:1E:1A"));
        ok("null MAC 不可用", !DeviceInventory.usableMac(null));
        ok("乱码 MAC 不可用", !DeviceInventory.usableMac("ZZ:ZZ:ZZ:ZZ:ZZ:ZZ"));

        eq("尾两段", DeviceInventory.shortAddr("XX:XX:XX:XX:B1:7F"), "B1:7F");
        eq("null 地址", DeviceInventory.shortAddr(null), "—");
        eq("不完整地址原样返回", DeviceInventory.shortAddr("bad"), "bad");

        eq("MAC 列表拼接", DeviceInventory.joinMacs(
                Arrays.asList("84:1e:1a:0c:74:04", "84:1E:1A:0C:B1:7F")),
                "84:1E:1A:0C:74:04,84:1E:1A:0C:B1:7F");
        eq("空列表", DeviceInventory.joinMacs(new ArrayList<String>()), "");
        eq("null 列表", DeviceInventory.joinMacs(null), "");

        eq("配置名压短",
                DeviceInventory.codecLabel(
                        "Two-OneChan-SnkAse-Lc3_48_2_155octs_High_Reliability_2"),
                "Lc3_48_2");
        eq("不匹配形状时长名截断", DeviceInventory.codecLabel(
                "Two-OneChan-SnkAse-Something_Else_Entirely_2_xyz").length(),
                Integer.valueOf(29));
        ok("null 配置名", DeviceInventory.codecLabel(null) == null);

        DeviceInventory.Snapshot empty = DeviceInventory.build(null, null, null, null);
        ok("空 dump 得到空清单", empty.devices.isEmpty());
        ok("空 dump isEmpty", empty.isEmpty());
        ok("空 dump 无组", !empty.hasLeaGroup());
        ok("空 dump 领机描述为 null", empty.leadSummary() == null);
    }

    // ------------------------------------------------------- build() 全链路

    private static void testFullPipeline(String fixtures, String dbg) throws Exception {
        p();
        p("[13] build() 全链路（真实 dump + 合成 audio / 日志 / 通知）");
        File f = new File(fixtures, "dbg_bt_connected.txt");
        String audio = "  - STREAM_MUSIC:\n      Devices: 2 (speaker, ble_headset)\n";
        String log = "LC3=10-28 15:11:02.000 bt_le_audio: active configuration name: "
                + "Two-OneChan-SnkAse-Lc3_48_2_155octs_High_Reliability_2\nADV=17";
        String notif = "    android.text=左耳: 87% 右耳: 84% 充电仓: 100%\n";
        if (!f.exists()) {
            p("  SKIP  找不到 " + f.getAbsolutePath());
        } else {
            String d = read(f);
            DeviceInventory.Snapshot s = DeviceInventory.build(d, audio, log, notif);
            eq("设备数", Integer.valueOf(s.devices.size()), Integer.valueOf(4));
            eq("组 id", Integer.valueOf(s.groupId), Integer.valueOf(1));
            eq("路由", s.audioRoute, "ble_headset");
            eq("LC3 配置名", s.lc3Name,
                    "Two-OneChan-SnkAse-Lc3_48_2_155octs_High_Reliability_2");
            eq("编码（压短）", DeviceInventory.codecLabel(s.lc3Name), "Lc3_48_2");
            eq("电量原文", s.batteryText, "左耳: 87% 右耳: 84% 充电仓: 100%");
            eq("电量显示行", DeviceInventory.batteryLabel(s.batteryText),
                    "电量：左 87% 右 84% 仓 100%");
            eq("三态", Integer.valueOf(DeviceInventory.stateOf(s)),
                    Integer.valueOf(DeviceInventory.ST_NORMAL));
            ok("logRead", s.logRead);
            ok("hasLeaAdv", s.hasLeaAdv);
            eq("领机描述", s.leadSummary(), "右耳（74:04）");
            ok("没有 issues", s.issues.isEmpty());
            ok("没有 root 需求", !s.needsRoot);
        }

        // 经典连着但完全没有 -LEA（bt3）：三态必须是「不在 LC3 模式」
        File bt3 = new File(dbg, "bt3.txt");
        if (bt3.exists()) {
            String d3 = read(bt3);
            DeviceInventory.Snapshot s3 = DeviceInventory.build(d3, audio, log, null);
            ok("bt3：经典 A2DP 已连接", s3.classicConnected());
            ok("bt3：没有 -LEA 配对", !s3.hasLeaPaired());
            eq("bt3：三态 = 配对缺失（有广播但没配对）",
                    Integer.valueOf(DeviceInventory.stateOf(s3)),
                    Integer.valueOf(DeviceInventory.ST_NO_PAIR));
            eq("bt3：经典编解码器", s3.codecName, "AAC");
        } else {
            p("  SKIP  找不到 " + bt3.getAbsolutePath());
        }

        // auto_mac 优先级：模块 status > 配对列表第一条 -LEA > null
        String bt = "Bonded devices:\n"
                + "    84:1E:1A:0C:74:04 [  LE  ][ 0x240404 ] ROSE OpenFeel MK2-LEA\n"
                + "    84:1E:1A:0C:B1:7F [  LE  ][ 0x240404 ] ROSE OpenFeel MK2-LEA\n";
        DeviceInventory.Snapshot sb = DeviceInventory.build(bt, null, null, null);
        eq("status 的 auto_mac 优先",
                DeviceInventory.autoMac(sb,
                        "group=1; mac=84:1E:1A:0C:74:04; bonded=1"),
                "84:1E:1A:0C:74:04");
        eq("status 为空时取第一条 -LEA",
                DeviceInventory.autoMac(sb, "group=-1; mac=; bonded=0"),
                "84:1E:1A:0C:74:04");
        eq("status 打码时回退到配对列表",
                DeviceInventory.autoMac(sb, "group=-1; mac=XX:XX:XX:XX:74:04; bonded=1"),
                "84:1E:1A:0C:74:04");
        eq("没有 status 时取第一条 -LEA", DeviceInventory.autoMac(sb, null),
                "84:1E:1A:0C:74:04");
        String maskedOnly = "Bonded devices:\n"
                + "    XX:XX:XX:XX:74:04 [  LE  ][ 0x240404 ] ROSE OpenFeel MK2-LEA\n";
        eq("只有打码地址时取不到 auto_mac",
                DeviceInventory.autoMac(DeviceInventory.build(maskedOnly, null, null, null),
                        null), null);
        eq("空清单取不到 auto_mac", DeviceInventory.autoMac(null, null), null);
    }

    // ------------------------------------------------------------- Shell

    private static void testShellSmoke() {
        p();
        p("[14] Shell 无 root 降级（本机没有 su 也必须是安全失败）");
        eq("quote 转义", Shell.quote("a'b"), "'a'\\''b'");
        eq("quote 空串", Shell.quote(null), "''");

        Shell.Result empty = Shell.run("", 1000);
        ok("空命令直接返回", empty != null && empty.ok());

        boolean threw = false;
        Shell.Result r = null;
        try {
            r = Shell.run("echo lea", 4000);
        } catch (Throwable t) {
            threw = true;
        }
        ok("执行命令不抛异常", !threw && r != null);
        p("        本机执行结果: code=" + (r == null ? "?" : r.code)
                + " error=" + (r == null ? "?" : r.error)
                + " out=" + (r == null ? "?" : r.out.trim()));

        boolean rootThrew = false;
        boolean root = false;
        try {
            root = Shell.rootAvailable();
        } catch (Throwable t) {
            rootThrew = true;
        }
        ok("root 探测不抛异常", !rootThrew);
        p("        本机 rootAvailable=" + root + "（Windows 上应为 false）");
        ok("rootCached 已可读", Shell.rootCached() != null);
        ok("无 root 时 groupIdNow 返回 -1", DeviceInventory.groupIdNow() == -1);
    }
}
