package com.dsh.leatool;

import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 第二屏「蓝牙管理」。
 *
 * <pre>
 * LEA 组 1 · 领机 右耳（B1:7F）              [选择] [刷新]
 * ── 音频设备 ──────────────────────────────
 * ROSE OpenFeel MK2-LEA
 * [LE] [右耳] [Connected] [领机]
 * XX:XX:XX:XX:B1:7F
 *                                 [连接] [删除配对]
 * ── 其他 ──────────────────────────────────
 * …
 * </pre>
 *
 * <p>操作边界：只发广播（forget / connect），不写属性、不碰耳机。
 */
final class BtManagerView {

    private final MainActivity a;
    private final LinearLayout root;
    private final ScrollView scroll;
    private final LinearLayout content;
    private final LinearLayout footer;
    private final Button btnDeleteSelected;

    private TextView tvSummary;
    private Button btnSelect;
    private Button btnRefresh;

    private DeviceInventory.Snapshot last;
    private boolean selectMode;
    private boolean loading;
    private boolean dead;
    private final Set<String> selected = new LinkedHashSet<String>();

    BtManagerView(MainActivity a) {
        this.a = a;

        root = Ui.column(a);
        root.setBackgroundColor(Ui.C_BG);

        scroll = new ScrollView(a);
        scroll.setFillViewport(true);
        content = Ui.column(a);
        content.setPadding(0, a.dp(6), 0, a.dp(28));
        scroll.addView(content, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        footer = Ui.row(a);
        footer.setBackgroundColor(0xFFFFFFFF);
        footer.setPadding(a.dp(12), a.dp(8), a.dp(12), a.dp(8));
        btnDeleteSelected = Ui.button(a, "删除选中（0）", true);
        btnDeleteSelected.setEnabled(false);
        btnDeleteSelected.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                deleteSelected();
            }
        });
        Button cancel = Ui.button(a, "取消", false);
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setSelectMode(false);
            }
        });
        LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 2f);
        footer.addView(btnDeleteSelected, dp);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cp.setMarginStart(a.dp(8));
        footer.addView(cancel, cp);
        footer.setVisibility(View.GONE);
        root.addView(footer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        buildTop();
    }

    View view() {
        return root;
    }

    void onShown() {
        if (dead) {
            return;
        }
        refresh();
    }

    void onDestroy() {
        dead = true;
    }

    // ---------------------------------------------------------------- 构建

    private void buildTop() {
        LinearLayout card = Ui.cardShell(a, content);

        LinearLayout head = Ui.row(a);
        card.addView(head, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, 0));
        tvSummary = new TextView(a);
        tvSummary.setText("LEA 组未激活");
        tvSummary.setTextSize(13.5f);
        tvSummary.setTextColor(Ui.C_TXT);
        tvSummary.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        head.addView(tvSummary, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        btnSelect = Ui.small(a, selectMode ? "完成" : "选择", false);
        btnSelect.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                setSelectMode(!selectMode);
            }
        });
        head.addView(btnSelect);

        btnRefresh = Ui.small(a, "刷新", true);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.setMarginStart(a.dp(8));
        btnRefresh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                refresh();
            }
        });
        head.addView(btnRefresh, rp);

        TextView hint = Ui.caption(a, "点「选择」可多选批量删除配对；删除只影响配对记录，不需要重启蓝牙。");
        hint.setTextSize(11f);
        card.addView(hint, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, a.dp(8), 0, 0));
    }

    // ---------------------------------------------------------------- 刷新

    void refresh() {
        if (dead || loading) {
            return;
        }
        loading = true;
        if (btnRefresh != null) {
            btnRefresh.setEnabled(false);
            btnRefresh.setText("刷新中…");
        }
        a.loadSnapshot(new MainActivity.SnapshotCb() {
            @Override
            public void onSnapshot(DeviceInventory.Snapshot s) {
                loading = false;
                if (btnRefresh != null) {
                    btnRefresh.setEnabled(true);
                    btnRefresh.setText("刷新");
                }
                if (dead) {
                    return;
                }
                if (s == null) {
                    a.toastLong("设备清单采集失败（未知异常）");
                    return;
                }
                render(s);
            }
        });
    }

    void render(DeviceInventory.Snapshot s) {
        last = s;
        // 采集结果换了以后，已选中的地址可能已经不存在
        List<String> alive = new ArrayList<String>();
        for (String m : selected) {
            if (s.byAddress(m) != null) {
                alive.add(m);
            }
        }
        selected.retainAll(alive);

        rebuildList(s);
        tvSummary.setText(summaryOf(s));
        updateFooter();
    }

    private String summaryOf(DeviceInventory.Snapshot s) {
        if (!s.hasLeaGroup()) {
            return "LEA 组未激活";
        }
        String lead = s.leadSummary();
        return "LEA 组 " + s.groupId + " · 领机 " + (lead == null ? "未知" : lead);
    }

    private void rebuildList(DeviceInventory.Snapshot s) {
        content.removeAllViews();
        buildTop();

        List<DeviceInventory.Device> audio = s.audioDevices();
        List<DeviceInventory.Device> other = s.otherDevices();
        sort(audio);
        sort(other);

        addSection("音频设备", audio.size());
        if (s.needsRoot) {
            LinearLayout card = Ui.cardShell(a, content);
            TextView t = Ui.note(a, "需要 root：读取配对列表 / LEA 组都走 su。"
                    + "请在 ReSukiSU 或 Magisk 里给本应用授权后点「刷新」。");
            t.setTextColor(Ui.C_WARN);
            card.addView(t);
        } else if (s.devices.isEmpty()) {
            LinearLayout card = Ui.cardShell(a, content);
            TextView t = Ui.note(a, "没有读到已配对设备（dumpsys bluetooth_manager 为空）。");
            t.setTextColor(Ui.C_WARN);
            card.addView(t);
        }
        for (DeviceInventory.Device d : audio) {
            addDeviceCard(s, d);
        }

        if (!other.isEmpty()) {
            addSection("其他", other.size());
            for (DeviceInventory.Device d : other) {
                addDeviceCard(s, d);
            }
        }

        TextView foot = Ui.caption(a, "操作只发广播给 LSPosed 模块（forget / connect），"
                + "不写属性、不向耳机发送任何命令。");
        foot.setTextSize(10.5f);
        content.addView(foot, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, a.dp(16), a.dp(10), a.dp(16), a.dp(6)));
    }

    private void addSection(String title, int count) {
        TextView t = new TextView(a);
        t.setText(title + "（" + count + "）");
        t.setTextSize(11.5f);
        t.setTextColor(Ui.C_SUB);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        t.setLetterSpacing(0.05f);
        t.setPadding(a.dp(16), a.dp(12), a.dp(16), a.dp(2));
        content.addView(t);
    }

    private void sort(List<DeviceInventory.Device> list) {
        Collections.sort(list, new Comparator<DeviceInventory.Device>() {
            @Override
            public int compare(DeviceInventory.Device x, DeviceInventory.Device y) {
                int gx = x.inGroup() ? 0 : (x.a2dpConnected ? 1 : 2);
                int gy = y.inGroup() ? 0 : (y.a2dpConnected ? 1 : 2);
                if (gx != gy) {
                    return gx - gy;
                }
                return x.displayName().compareToIgnoreCase(y.displayName());
            }
        });
    }

    // ------------------------------------------------------------ 单张卡片

    private void addDeviceCard(final DeviceInventory.Snapshot s,
                               final DeviceInventory.Device d) {
        LinearLayout card = Ui.cardShell(a, content);

        LinearLayout nameRow = Ui.row(a);
        card.addView(nameRow, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, 0));

        if (selectMode) {
            CheckBox cb = new CheckBox(a);
            cb.setChecked(selected.contains(d.address));
            cb.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(CompoundButton v, boolean checked) {
                    if (checked) {
                        selected.add(d.address);
                    } else {
                        selected.remove(d.address);
                    }
                    updateFooter();
                }
            });
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                    a.dp(34), ViewGroup.LayoutParams.WRAP_CONTENT);
            cp.setMarginEnd(a.dp(2));
            nameRow.addView(cb, cp);
        }

        TextView name = new TextView(a);
        name.setText(d.displayName());
        name.setTextSize(14f);
        name.setTextColor(Ui.C_TXT);
        name.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        nameRow.addView(name, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout tags = Ui.tagRow(a);
        card.addView(tags, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, a.dp(5), 0, 0));
        for (TextView t : tagsOf(d)) {
            tags.addView(t);
        }

        TextView addr = new TextView(a);
        addr.setText(d.address);
        addr.setTextSize(11.5f);
        addr.setTextColor(Ui.C_SUB);
        addr.setTypeface(android.graphics.Typeface.MONOSPACE);
        addr.setTextIsSelectable(true);
        card.addView(addr, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, a.dp(4), 0, 0));

        LinearLayout actions = Ui.row(a);
        actions.setGravity(Gravity.END);
        card.addView(actions, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, a.dp(7), 0, 0));

        Button connect = Ui.small(a, "连接", true);
        connect.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                doConnect(d);
            }
        });
        actions.addView(connect);

        if (d.isLe()) {
            Button disconnect = Ui.small(a, "断开", false);
            LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dp.setMarginStart(a.dp(8));
            disconnect.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    doDisconnect(d);
                }
            });
            actions.addView(disconnect, dp);
        }

        Button forget = Ui.small(a, "删除配对", false);
        LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fp.setMarginStart(a.dp(8));
        forget.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmForget(d);
            }
        });
        actions.addView(forget, fp);
    }

    /** 一行标签：[LE] / [经典] / [左耳|右耳] / [Connected|Disconnected] / [领机] / [可能失效]。 */
    private List<TextView> tagsOf(DeviceInventory.Device d) {
        List<TextView> out = new ArrayList<TextView>();
        if (d.isLe()) {
            out.add(Ui.tag(a, "LE", Ui.T_LE_FG, Ui.T_LE));
        } else {
            out.add(Ui.tag(a, "经典", Ui.T_CLASSIC_FG, Ui.T_CLASSIC));
        }
        String ear = d.earLabel();
        if (ear != null) {
            out.add(Ui.tag(a, ear, Ui.C_TXT, Ui.T_GRAY));
        }
        if (d.isLe()) {
            if (d.leaState != null) {
                out.add(d.leaConnected()
                        ? Ui.tag(a, "Connected", Ui.C_OK, Ui.T_OK)
                        : Ui.tag(a, "Disconnected", Ui.C_ERR, Ui.T_ERR));
            } else if (d.a2dpConnected) {
                out.add(Ui.tag(a, "A2DP 已连接", Ui.C_OK, Ui.T_OK));
            } else {
                out.add(Ui.tag(a, "未连接", Ui.C_SUB, Ui.T_GRAY));
            }
            if (d.groupLead) {
                out.add(Ui.tag(a, "领机", Ui.C_ACCENT, Ui.T_LE));
            }
        } else {
            if (d.a2dpConnected) {
                out.add(Ui.tag(a, "A2DP 已连接" + (d.codec == null ? "" : "/" + d.codec),
                        Ui.C_OK, Ui.T_OK));
            } else {
                out.add(Ui.tag(a, "A2DP 未连接", Ui.C_SUB, Ui.T_GRAY));
            }
        }
        if (d.zombieCandidate) {
            out.add(Ui.tag(a, "可能失效", 0xFFFFFFFF, Ui.C_WARN));
        }
        return out;
    }

    // ---------------------------------------------------------------- 操作

    /** 主动断开某台 LE 设备的 LE Audio（走模块广播，不用重启蓝牙）。 */
    private void doDisconnect(final DeviceInventory.Device d) {
        if (dead) {
            return;
        }
        if (!DeviceInventory.usableMac(d.address)) {
            a.toastLong("地址被打码（XX:XX:…），无法按地址断开");
            return;
        }
        a.toast("正在请求断开：" + d.displayName());
        ModuleBridge.send("disconnect", d.address, null, 3500L, new ModuleBridge.Callback() {
            @Override
            public void onResult(boolean ok, String msg, boolean timeout) {
                if (dead) {
                    return;
                }
                if (timeout) {
                    a.toastLong("模块 3.5 秒没响应：确认模块已启用、蓝牙进程已重启");
                } else if (!ok) {
                    a.toastLong("断开失败：" + Ui.nz(msg));
                } else {
                    a.toast("已发送断开请求：" + Ui.nz(msg));
                    refresh();
                }
            }
        });
    }

    private void doConnect(final DeviceInventory.Device d) {
        if (dead) {
            return;
        }
        if (!DeviceInventory.usableMac(d.address)) {
            a.toastLong("地址被打码（XX:XX:…），无法按地址连接；请在系统蓝牙设置里点连接");
            return;
        }
        a.toast("正在请求连接：" + d.displayName());
        ModuleBridge.send("connect", d.address, null, 3500L, new ModuleBridge.Callback() {
            @Override
            public void onResult(boolean ok, String msg, boolean timeout) {
                if (dead) {
                    return;
                }
                if (timeout) {
                    a.toastLong("模块 3.5 秒没响应：确认 LSPosed 模块已启用、蓝牙进程已重启");
                } else if (!ok) {
                    a.toastLong("连接失败：" + Ui.nz(msg)
                            + (d.isClassic() ? "（经典设备请到系统蓝牙设置里点连接）" : ""));
                } else {
                    a.toast("已发送连接请求：" + Ui.nz(msg));
                    refresh();
                }
            }
        });
    }

    private void confirmForget(final DeviceInventory.Device d) {
        if (!DeviceInventory.usableMac(d.address)) {
            a.toastLong("地址被打码（XX:XX:…），模块无法按此地址删除；请在系统蓝牙设置里删除");
            return;
        }
        a.confirm("删除配对",
                "将删除这条配对：\n\n[" + (d.isLe() ? "LE" : "BR/EDR") + "] "
                        + d.displayName() + "\n" + d.address
                        + (d.groupLead ? "\n（它是当前 LEA 组的领机，删除后组会断开）" : "")
                        + "\n\n删除后需要重新配对。",
                new Runnable() {
                    @Override
                    public void run() {
                        doForget(Collections.singletonList(d.address), "删除配对");
                    }
                }, null);
    }

    private void deleteSelected() {
        final List<String> macs = new ArrayList<String>(selected);
        if (macs.isEmpty()) {
            a.toast("先勾选要删除的配对");
            return;
        }
        StringBuilder body = new StringBuilder("将删除下面 " + macs.size() + " 条配对：\n\n");
        for (String m : macs) {
            DeviceInventory.Device d = last == null ? null : last.byAddress(m);
            body.append("· ").append(d == null ? "" : d.displayName()).append(' ').append(m)
                    .append('\n');
        }
        body.append("\n删除后需要重新配对；不会重启蓝牙。");
        a.confirm("删除选中的 " + macs.size() + " 条配对", body.toString(),
                new Runnable() {
                    @Override
                    public void run() {
                        doForget(macs, "删除选中的 " + macs.size() + " 条配对");
                    }
                }, null);
    }

    private void doForget(final List<String> macs, final String what) {
        final String joined = DeviceInventory.joinMacs(macs);
        if (joined.isEmpty()) {
            a.toast("没有可删除的地址");
            return;
        }
        a.toast("正在发送删除：" + what);
        ModuleBridge.send("forget", null, joined, 4000L, new ModuleBridge.Callback() {
            @Override
            public void onResult(boolean ok, String msg, boolean timeout) {
                if (dead) {
                    return;
                }
                if (timeout) {
                    a.toastLong("模块 4 秒没响应：确认 LSPosed 模块已启用、蓝牙进程已重启");
                } else if (!ok) {
                    a.toastLong("删除失败：" + Ui.nz(msg));
                } else {
                    a.toast("已发送删除，无需重启蓝牙");
                    selected.clear();
                    setSelectMode(false);
                }
                refresh();
            }
        });
    }

    // ------------------------------------------------------------ 多选模式

    private void setSelectMode(boolean on) {
        selectMode = on;
        if (!on) {
            selected.clear();
        }
        if (btnSelect != null) {
            btnSelect.setText(on ? "完成" : "选择");
        }
        footer.setVisibility(on ? View.VISIBLE : View.GONE);
        updateFooter();
        if (last != null) {
            rebuildList(last);
        }
    }

    private void updateFooter() {
        if (btnDeleteSelected == null) {
            return;
        }
        btnDeleteSelected.setText("删除选中（" + selected.size() + "）");
        btnDeleteSelected.setEnabled(!selected.isEmpty());
    }

    boolean selectMode() {
        return selectMode;
    }
}
