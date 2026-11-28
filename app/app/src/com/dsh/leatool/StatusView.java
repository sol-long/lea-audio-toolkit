package com.dsh.leatool;

import android.graphics.Typeface;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * 第一屏「状态 / 修复」。
 *
 * <pre>
 * [图标] LEA 正常 / LEA 未连接 / 耳机不在 LC3 模式
 * 组：1    路由：ble_headset    编码：Lc3_48_2
 * 电量：左 87% 右 84% 仓 100%
 * [ 一键修复 ]        [ 刷新 ]
 * ──────────────
 * 过程日志（可复制）：
 * </pre>
 *
 * <p>三态判据在 {@link DeviceInventory#stateOf}，修复流程在 {@link RepairFlow}。
 * 本类只负责绘制 + 把 Host 回调接到界面上。
 */
final class StatusView implements RepairFlow.Host {

    private final MainActivity a;
    private final ScrollView root;
    private final LinearLayout content;

    private View dot;
    private TextView tvState;
    private TextView tvMeta;
    private TextView tvBattery;
    private TextView tvHint;
    private TextView tvLog;
    private Button btnRepair;
    private Button btnRefresh;
    private Button btnRoselink;

    /** 详细状态（原「状态页 1/2/3」）三个块 */
    private TextView tvDetailDual;
    private TextView tvDetailGroup;
    private TextView tvDetailRoute;

    private final StringBuilder logText = new StringBuilder();

    private DeviceInventory.Snapshot last;
    private RepairFlow repair;
    private boolean loading;
    private boolean repairing;
    private boolean dead;
    private boolean firstShown;
    private String lastIssuesKey = "";

    StatusView(MainActivity a) {
        this.a = a;
        root = new ScrollView(a);
        root.setFillViewport(true);
        content = Ui.column(a);
        content.setPadding(0, a.dp(6), 0, a.dp(28));
        root.addView(content, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        build();
    }

    View view() {
        return root;
    }

    // ---------------------------------------------------------------- 构建

    private void build() {
        LinearLayout card = Ui.cardShell(a, content);

        // ---- 状态：图标 + 大字
        LinearLayout head = Ui.row(a);
        card.addView(head, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, 0));
        dot = Ui.circle(a, Ui.C_SUB, 12);
        LinearLayout.LayoutParams dlp =
                (LinearLayout.LayoutParams) dot.getLayoutParams();
        dlp.setMarginEnd(a.dp(10));
        head.addView(dot);

        tvState = new TextView(a);
        tvState.setText("检测中…");
        tvState.setTextSize(19f);
        tvState.setTypeface(Typeface.DEFAULT_BOLD);
        tvState.setTextColor(Ui.C_TXT);
        head.addView(tvState, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // ---- 组 / 路由 / 编码
        tvMeta = new TextView(a);
        tvMeta.setTextSize(13f);
        tvMeta.setTextColor(Ui.C_TXT);
        tvMeta.setLineSpacing(a.dp(3), 1f);
        tvMeta.setTextIsSelectable(true);
        card.addView(tvMeta, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, a.dp(8), 0, 0));

        // ---- 电量（无通知时整行隐藏）
        tvBattery = new TextView(a);
        tvBattery.setTextSize(13f);
        tvBattery.setTextColor(Ui.C_OK);
        tvBattery.setVisibility(View.GONE);
        card.addView(tvBattery, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, a.dp(5), 0, 0));

        // ---- 一句人话提示
        tvHint = new TextView(a);
        tvHint.setTextSize(12f);
        tvHint.setTextColor(Ui.C_SUB);
        tvHint.setLineSpacing(a.dp(2), 1f);
        card.addView(tvHint, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, a.dp(7), 0, 0));

        // ---- 唯一主按钮 + 刷新
        btnRepair = Ui.button(a, "一键修复", true);
        btnRepair.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startRepair();
            }
        });
        btnRefresh = Ui.button(a, "刷新", false);
        btnRefresh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                refresh(true);
            }
        });
        Ui.buttonRow(a, card, btnRepair, btnRefresh);

        // ---- 打开 Roselink（只在第 3 步失败后出现）
        btnRoselink = Ui.button(a, "打开 Roselink", true);
        btnRoselink.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                a.openRoselink();
            }
        });
        btnRoselink.setVisibility(View.GONE);
        card.addView(btnRoselink, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, a.dp(8), 0, 0));

        Ui.divider(a, card);

        // ---- 过程日志
        LinearLayout logHead = Ui.row(a);
        card.addView(logHead, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, 0));
        TextView logTitle = Ui.caption(a, "过程日志（可复制）");
        logTitle.setTypeface(Typeface.DEFAULT_BOLD);
        logHead.addView(logTitle, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button clear = Ui.small(a, "清空", false);
        clear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                logText.setLength(0);
                renderLog();
            }
        });
        logHead.addView(clear);

        tvLog = Ui.monoBlock(a);
        tvLog.setText("— 还没有操作。点「一键修复」开始，日志会写在这里。");
        card.addView(tvLog, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, a.dp(6), 0, 0));

        // ================= 详细状态（原来的状态页 1 / 2 / 3） =================
        LinearLayout detail = Ui.cardShell(a, content);

        TextView dTitle = Ui.caption(a, "详细状态（原始值）");
        dTitle.setTypeface(Typeface.DEFAULT_BOLD);
        detail.addView(dTitle);

        detail.addView(Ui.caption(a, "1 · 双模开关属性"));
        tvDetailDual = Ui.monoBlock(a);
        tvDetailDual.setText("—");
        detail.addView(tvDetailDual, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, a.dp(2), 0, a.dp(8)));

        detail.addView(Ui.caption(a, "2 · 蓝牙管理器 dumpsys bluetooth_manager"));
        tvDetailGroup = Ui.monoBlock(a);
        tvDetailGroup.setText("—");
        detail.addView(tvDetailGroup, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, a.dp(2), 0, a.dp(8)));

        detail.addView(Ui.caption(a, "3 · 音频路由 dumpsys audio"));
        tvDetailRoute = Ui.monoBlock(a);
        tvDetailRoute.setText("—");
        detail.addView(tvDetailRoute, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, a.dp(2), 0, 0));
    }

    // ------------------------------------------------------------- 生命周期

    void onShown() {
        if (dead) {
            return;
        }
        // 第一次进来刷一次；离开超过 30 秒再回来也刷一次（切 Tab 不会每次都跑 dumpsys）
        boolean stale = last == null
                || System.currentTimeMillis() - last.time > 30000L;
        if (!firstShown || stale) {
            firstShown = true;
            refresh(false);
        }
    }

    void onDestroy() {
        dead = true;
        if (repair != null) {
            repair.cancel();
        }
    }

    // ---------------------------------------------------------------- 刷新

    /** @param manual 手动点「刷新」：即使正在采集也给个反馈 */
    void refresh(boolean manual) {
        if (dead) {
            return;
        }
        if (loading) {
            if (manual) {
                a.toast("正在采集，请稍候…");
            }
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
                if (s == null) {
                    renderError("采集失败（未知异常）");
                } else {
                    render(s);
                }
            }
        });
    }

    void render(DeviceInventory.Snapshot s) {
        if (dead || s == null) {
            return;
        }
        last = s;
        logIssues(s);

        if (s.needsRoot) {
            tvState.setText("需要 root 授权");
            tvState.setTextColor(Ui.C_WARN);
            setDotColor(Ui.C_WARN);
            tvMeta.setText("组：—    路由：—    编码：—");
            if (tvDetailDual != null) {
                renderDetail(null);
            }
            tvBattery.setVisibility(View.GONE);
            tvHint.setTextColor(Ui.C_WARN);
            tvHint.setText("dumpsys / 蓝牙日志 / 通知都走 su：请在 ReSukiSU 或 Magisk 里"
                    + "给本应用授权，然后点「刷新」。");
            btnRepair.setEnabled(false);
            if (!repairing) {
                btnRepair.setText("一键修复");
            }
            return;
        }

        int state = DeviceInventory.stateOf(s);
        tvState.setText(DeviceInventory.stateLabel(state));
        tvState.setTextColor(state == DeviceInventory.ST_NORMAL ? Ui.C_OK
                : (state == DeviceInventory.ST_NOT_LC3 ? Ui.C_ERR : Ui.C_WARN));
        setDotColor(state == DeviceInventory.ST_NORMAL ? Ui.C_OK
                : (state == DeviceInventory.ST_NOT_LC3 ? Ui.C_ERR : Ui.C_WARN));
        if (state == DeviceInventory.ST_NO_PAIR) {
            tvState.setTextColor(Ui.C_WARN);
            setDotColor(Ui.C_WARN);
        }

        tvMeta.setText(metaLine(s));

        String battery = DeviceInventory.batteryLabel(s.batteryText);
        if (battery == null) {
            tvBattery.setVisibility(View.GONE);
        } else {
            tvBattery.setVisibility(View.VISIBLE);
            tvBattery.setText(battery);
            tvBattery.setTextColor(Ui.C_OK);
        }

        tvHint.setTextColor(Ui.C_SUB);
        tvHint.setText(hintOf(state, s));
        btnRepair.setEnabled(!repairing);
        if (!repairing) {
            btnRepair.setText("一键修复");
        }
        renderDetail(s);
    }

    /** 详细状态：原「状态页 1 / 2 / 3」三项原始值。 */
    private void renderDetail(DeviceInventory.Snapshot s) {
        if (tvDetailDual == null) {
            return;
        }
        if (s == null) {
            tvDetailDual.setText("—");
            tvDetailGroup.setText("—");
            tvDetailRoute.setText("—");
            return;
        }
        tvDetailDual.setText("persist.bluetooth.enable_dual_mode_audio\n"
                + (s.dualModeProp == null ? "—（读取为空）" : s.dualModeProp));

        StringBuilder g = new StringBuilder();
        g.append("currentlyActiveGroupId: ").append(s.groupId);
        g.append("\nmActiveAudioOutDevice: ")
                .append(s.activeAudioOut == null ? "null" : s.activeAudioOut);
        g.append("\nisDualModeAudioEnabled: ")
                .append(s.dualModeFlag == null ? "—" : s.dualModeFlag);
        g.append("\nA2dpStateMachine · mConnectionState: ")
                .append(s.a2dpState == null ? "—" : s.a2dpState);
        tvDetailGroup.setText(g.toString());

        tvDetailRoute.setText(s.musicRaw == null
                ? "—（未读到 AUDIO_STREAM_MUSIC）" : s.musicRaw);
    }

    /** 采集提示只在变化时写一行进日志（避免每次刷新都刷屏）。 */
    private void logIssues(DeviceInventory.Snapshot s) {
        StringBuilder sb = new StringBuilder();
        synchronized (s.issues) {
            int n = 0;
            for (String i : s.issues) {
                if (n++ >= 4) {
                    break;
                }
                sb.append("· ").append(i).append(' ');
            }
        }
        String key = sb.toString().trim();
        if (key.equals(lastIssuesKey)) {
            return;
        }
        lastIssuesKey = key;
        if (!key.isEmpty()) {
            appendLog("采集提示：" + key);
        }
    }

    void renderError(String msg) {
        if (dead) {
            return;
        }
        tvState.setText("采集失败");
        tvState.setTextColor(Ui.C_ERR);
        setDotColor(Ui.C_ERR);
        tvHint.setTextColor(Ui.C_ERR);
        tvHint.setText(msg == null ? "" : msg);
    }

    private void setDotColor(int color) {
        if (dot == null) {
            return;
        }
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        g.setColor(color);
        dot.setBackground(g);
    }

    private static String metaLine(DeviceInventory.Snapshot s) {
        String group = s.hasLeaGroup() ? String.valueOf(s.groupId) : "无";
        String codec = DeviceInventory.codecLabel(s.lc3Name);
        if (codec == null) {
            codec = s.codecName;
        }
        return "组：" + group
                + "    路由：" + Ui.nz(s.audioRoute)
                + "    编码：" + Ui.nz(codec);
    }

    /** Two-OneChan-SnkAse-Lc3_48_2_155octs_… → Lc3_48_2（见 {@link DeviceInventory#codecLabel}）。 */
    private static String hintOf(int state, DeviceInventory.Snapshot s) {
        switch (state) {
            case DeviceInventory.ST_NORMAL:
                return "音乐正走 LE Audio（ble_headset），组 " + s.groupId
                        + " 已激活，不需要修复。";
            case DeviceInventory.ST_NOT_LC3:
                if (!s.hasLeaPaired()) {
                    return "没有任何 -LEA 配对：耳机现在不是 LC3 模式。"
                            + "到 Roselink 把 LC3/L3 开关打开，耳机重启后再回来修复。";
                }
                return "最近日志里没有 LE 广播（btm_ble_process_adv_addr）："
                        + "耳机可能还在经典模式。到 Roselink 打开 LC3/L3 开关后再修复。";
            case DeviceInventory.ST_NO_PAIR:
                return "耳机在广播 LE，但配对记录没了（系统会清理 LE-only 配对）。"
                        + "点「一键修复」→ 第 2 步会重新配对，届时请点系统弹框的「配对」。";
            default:
                return (s.classicConnected() ? "经典链路（BR/EDR）连着，但 LEA 组没起来。" : "")
                        + "点「一键修复」：先触发连接，必要时删除并重配 -LEA 配对。";
        }
    }

    // ---------------------------------------------------------------- 日志

    void appendLog(String line) {
        if (dead || line == null) {
            return;
        }
        String text = logText.length() == 0
                ? "" : logText.toString();
        // 只保留最近 120 行，避免无限增长
        String merged = text.isEmpty() ? line : (text + "\n" + line);
        String[] lines = merged.split("\n");
        if (lines.length > 120) {
            StringBuilder sb = new StringBuilder();
            for (int i = lines.length - 120; i < lines.length; i++) {
                sb.append(lines[i]).append('\n');
            }
            merged = sb.toString().trim();
        }
        logText.setLength(0);
        logText.append(merged);
        renderLog();
    }

    private void renderLog() {
        if (tvLog == null) {
            return;
        }
        String t = logText.toString().trim();
        tvLog.setText(t.isEmpty() ? "— 还没有操作。点「一键修复」开始，日志会写在这里。" : t);
        if (root != null) {
            root.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (root != null) {
                        root.fullScroll(View.FOCUS_DOWN);
                    }
                }
            }, 60L);
        }
    }

    // ------------------------------------------------------ RepairFlow.Host

    @Override
    public void log(String line) {
        appendLog(line);
    }

    @Override
    public void setBusy(boolean busy, String label) {
        repairing = busy;
        if (btnRepair != null) {
            btnRepair.setEnabled(!busy);
            btnRepair.setText(busy ? (label == null ? "修复中…" : label) : "一键修复");
        }
        if (btnRefresh != null) {
            btnRefresh.setEnabled(!busy);
        }
    }

    @Override
    public void confirm(String title, String message, String positiveLabel,
                        Runnable onConfirm, Runnable onCancel) {
        a.confirm(title, message, positiveLabel, onConfirm, onCancel);
    }

    @Override
    public void showRoselink(boolean show) {
        if (btnRoselink != null) {
            btnRoselink.setVisibility(show ? View.VISIBLE : View.GONE);
        }
    }

    @Override
    public void toast(String msg) {
        a.toastLong(msg);
    }

    @Override
    public void refreshNow() {
        refresh(false);
    }

    @Override
    public boolean alive() {
        return !dead;
    }

    // ---------------------------------------------------------------- 修复

    private void startRepair() {
        if (repairing || dead) {
            return;
        }
        DeviceInventory.Snapshot s = last;
        if (s != null && s.needsRoot) {
            a.toastLong("一键修复需要 root 授权（ReSukiSU / Magisk）");
            return;
        }
        repairing = true;
        repair = new RepairFlow(a, this);
        repair.start(s);
    }
}
