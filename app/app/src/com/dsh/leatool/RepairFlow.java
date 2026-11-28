package com.dsh.leatool;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 一键修复状态机（在独立线程里顺序执行，进度通过 {@link Host} 写进过程日志）。
 *
 * <pre>
 * [1/3] 广播 connect（mac = auto_mac）→ 轮询 3 次 × 2 秒检查组 id
 * [2/3] 组仍为空且有 -LEA 配对 → 确认后 forget → 等 2 秒 → 逐条 bond → 轮询 6 次 × 2 秒
 * [3/3] 仍未恢复 → 提示去 Roselink 打开 LC3/L3，并显示「打开 Roselink」按钮
 * </pre>
 *
 * <p>auto_mac 只能来自模块 {@code status} 命令或已配对列表里第一条 -LEA，
 * 绝不提供 MAC 输入框；地址被打码（XX:XX:…）时无法用于连接，会明确写日志。
 */
final class RepairFlow {

    /** 进度回调（全部在主线程调用）。 */
    interface Host {
        void log(String line);

        void setBusy(boolean busy, String label);

        void confirm(String title, String message, String positiveLabel,
                     Runnable onConfirm, Runnable onCancel);

        void showRoselink(boolean show);

        void toast(String msg);

        void refreshNow();

        boolean alive();
    }

    private static final int CONNECT_POLLS = 3;
    private static final int REBOND_POLLS = 6;
    private static final long POLL_INTERVAL_MS = 2000L;

    private final MainActivity a;
    private final Host host;

    private volatile boolean running;
    private volatile boolean cancelled;
    private Thread worker;
    private long startedAt;

    RepairFlow(MainActivity a, Host host) {
        this.a = a;
        this.host = host;
    }

    boolean running() {
        return running;
    }

    void start(final DeviceInventory.Snapshot initial) {
        if (running) {
            return;
        }
        running = true;
        cancelled = false;
        startedAt = System.currentTimeMillis();
        worker = new Thread(new Runnable() {
            @Override
            public void run() {
                runFlow(initial);
            }
        }, "lea-repair");
        worker.setDaemon(true);
        worker.start();
    }

    void cancel() {
        cancelled = true;
        Thread t = worker;
        if (t != null) {
            try {
                t.interrupt();
            } catch (Throwable ignored) {
            }
        }
    }

    // ------------------------------------------------------------ 主流程

    private void runFlow(DeviceInventory.Snapshot initial) {
        boolean ok = false;
        try {
            setBusy(true, "修复中…");
            showRoselink(false);
            log("开始一键修复");

            DeviceInventory.Snapshot s = initial;
            if (s == null || s.devices.isEmpty()) {
                s = DeviceInventory.collect();
            }
            int state = DeviceInventory.stateOf(s);
            log("当前状态：" + DeviceInventory.stateLabel(state)
                    + "（组 " + (s.hasLeaGroup() ? s.groupId : "无")
                    + " · 路由 " + Ui.nz(s.audioRoute) + "）");

            if (state == DeviceInventory.ST_NORMAL) {
                log("已经是 LEA 正常，不需要修复。");
                ok = true;
                return;
            }

            ok = stepConnect(s);
            if (ok) {
                log("[2/3] 跳过：LEA 组已激活，不需要重配配对");
                log("[3/3] 跳过：耳机已在 LC3 模式");
            } else {
                ok = stepRebond();
                if (ok) {
                    log("[3/3] 跳过：重配后 LEA 组已激活");
                } else {
                    stepHint();
                }
            }
            if (ok) {
                log("✓ 修复完成（耗时 "
                        + ((System.currentTimeMillis() - startedAt) / 1000) + " 秒）");
            }
        } catch (Throwable t) {
            log("✗ 修复异常：" + t.getClass().getSimpleName()
                    + (t.getMessage() == null ? "" : ("：" + t.getMessage())));
        } finally {
            finish(ok);
        }
    }

    /** [1/3] 广播 connect + 轮询组 id。 */
    private boolean stepConnect(DeviceInventory.Snapshot s) {
        log("[1/3] 触发连接 …");
        String status = sendSync("status", null, null, 2500L);
        if (status != null) {
            log("  模块 status：" + status);
        }
        String mac = DeviceInventory.autoMac(s, status);
        if (mac == null) {
            log("  失败：拿不到可用的 auto_mac（模块没回 status，配对列表里也没有未打码的 -LEA）");
            return false;
        }
        log("  auto_mac = " + mac);
        String r = sendSync("connect", mac, null, 3000L);
        log("  模块返回：" + describe(r));
        if (cancelled) {
            return false;
        }
        boolean up = pollGroup(CONNECT_POLLS);
        log(up ? "  ✓ [1/3] 成功：LEA 组已激活" : "  ✗ [1/3] 失败：LEA 组仍为空");
        refreshNow();
        return up;
    }

    /** [2/3] 删除并重配 -LEA 配对（需要用户确认）。 */
    private boolean stepRebond() {
        log("[2/3] 检查是否需要重配 -LEA 配对 …");
        DeviceInventory.Snapshot s;
        try {
            s = DeviceInventory.collect();
        } catch (Throwable t) {
            log("  失败：重新采集设备清单异常（" + t.getClass().getSimpleName() + "）");
            return false;
        }
        List<DeviceInventory.Device> lea = s.leaPairs();

        // 没有 -LEA 配对：可能是用户/系统把配对删了。此时直接按 auto_mac 配一次。
        if (lea.isEmpty()) {
            String st = sendSync("status", null, null, 2500L);
            String mac = DeviceInventory.autoMac(s, st);
            if (mac == null || !DeviceInventory.usableMac(mac)) {
                log("  跳过：没有 -LEA 配对，也拿不到可用的 auto_mac（耳机可能不在 LC3 模式）");
                return false;
            }
            log("  没有 -LEA 配对，转为按 auto_mac 重新配对：" + DeviceInventory.shortAddr(mac));
            boolean go = askConfirm("重新配对 LEA 身份",
                    "将向 " + mac + " 发起 LE 配对。\n\n"
                            + "系统会弹出「蓝牙配对请求」对话框，需要你点一次「配对」。",
                    "开始配对");
            if (!go) {
                log("  已取消：用户选择不配对");
                return false;
            }
            String br = sendSync("bond", mac, null, 4000L);
            log("  配对 " + DeviceInventory.shortAddr(mac) + " → " + describe(br));
            boolean up = pollGroup(REBOND_POLLS);
            log(up ? "  ✓ [2/3] 成功：LEA 组已激活" : "  ✗ [2/3] 失败：配对后 LEA 组仍为空");
            refreshNow();
            return up;
        }
        final List<String> macs = new ArrayList<String>();
        for (DeviceInventory.Device d : lea) {
            if (DeviceInventory.usableMac(d.address)) {
                macs.add(d.address);
            }
        }
        if (macs.isEmpty()) {
            log("  跳过：-LEA 地址全部被打码（XX:XX:…），无法删除/重配");
            return false;
        }
        log("  找到 " + macs.size() + " 条 -LEA 配对：" + DeviceInventory.joinMacs(macs));

        boolean yes = askConfirm("删除并重配 " + macs.size() + " 条 LEA 配对",
                "将删除并重配 " + macs.size() + " 条 LEA 配对，约 15 秒，期间可能短暂断音。"
                        + "\n\n删除的只是配对记录，不会改耳机设置；重配后系统会重新建立 LEA 组。",
                "删除并重配");
        if (!yes) {
            log("  已取消：用户选择不重配（可直接去 Roselink 检查 LC3 开关）");
            return false;
        }

        log("  删除 " + macs.size() + " 条配对 …");
        String r = sendSync("forget", null, DeviceInventory.joinMacs(macs), 6000L);
        log("  模块返回：" + describe(r));
        sleep(2000L);

        for (String mac : macs) {
            if (cancelled) {
                return false;
            }
            String br = sendSync("bond", mac, null, 4000L);
            log("  重新配对 " + DeviceInventory.shortAddr(mac) + " → " + describe(br));
        }

        boolean up = pollGroup(REBOND_POLLS);
        log(up ? "  ✓ [2/3] 成功：LEA 组已激活" : "  ✗ [2/3] 失败：重配后 LEA 组仍为空");
        refreshNow();
        return up;
    }

    /** [3/3] 仍未恢复：提示去 Roselink 打开 LC3，并露出按钮。 */
    private void stepHint() {
        log("[3/3] 仍未恢复：耳机不在 LC3 模式");
        log("  请到 Roselink 把 LC3/L3 开关打开（耳机需重启一次），再点「一键修复」");
        showRoselink(true);
        toast("耳机不在 LC3 模式：请到 Roselink 打开 LC3/L3 开关");
    }

    // -------------------------------------------------------------- 轮询

    private boolean pollGroup(int times) {
        for (int i = 1; i <= times; i++) {
            if (cancelled) {
                return false;
            }
            if (!sleep(POLL_INTERVAL_MS)) {
                return false;
            }
            int g = DeviceInventory.groupIdNow();
            log("  轮询 " + i + "/" + times + "：组 id = " + (g >= 0 ? String.valueOf(g) : "无"));
            if (g >= 0) {
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------- 广播等待

    /** 发一条命令并等模块回包；超时 / 未初始化返回 null。 */
    private String sendSync(final String cmd, final String mac, final String macs,
                            long timeoutMs) {
        if (cancelled || !host.alive()) {
            return null;
        }
        final CountDownLatch latch = new CountDownLatch(1);
        final String[] msg = new String[1];
        final boolean[] timedOut = new boolean[1];
        final long timeout = timeoutMs;
        a.onUi(new Runnable() {
            @Override
            public void run() {
                ModuleBridge.send(cmd, mac, macs, timeout, new ModuleBridge.Callback() {
                    @Override
                    public void onResult(boolean ok, String m, boolean to) {
                        msg[0] = m;
                        timedOut[0] = to;
                        latch.countDown();
                    }
                });
            }
        });
        try {
            if (!latch.await(timeout + 2500L, TimeUnit.MILLISECONDS)) {
                return null;
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return null;
        }
        return timedOut[0] ? null : msg[0];
    }

    private boolean askConfirm(String title, String message, String yesLabel) {
        if (cancelled || !host.alive()) {
            return false;
        }
        final CountDownLatch latch = new CountDownLatch(1);
        final boolean[] yes = new boolean[1];
        final String t = title;
        final String m = message;
        final String label = yesLabel;
        a.onUi(new Runnable() {
            @Override
            public void run() {
                host.confirm(t, m, label, new Runnable() {
                    @Override
                    public void run() {
                        yes[0] = true;
                        latch.countDown();
                    }
                }, new Runnable() {
                    @Override
                    public void run() {
                        yes[0] = false;
                        latch.countDown();
                    }
                });
            }
        });
        try {
            if (!latch.await(180000L, TimeUnit.MILLISECONDS)) {
                return false;
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return false;
        }
        return yes[0];
    }

    // -------------------------------------------------------------- 工具

    private static String describe(String msg) {
        if (msg == null) {
            return "无响应（超时）";
        }
        String s = msg.trim();
        if (s.isEmpty()) {
            return "（空）";
        }
        return s.length() > 200 ? s.substring(0, 200) + "…" : s;
    }

    private void log(final String line) {
        if (cancelled || !host.alive()) {
            return;
        }
        a.onUi(new Runnable() {
            @Override
            public void run() {
                if (host.alive()) {
                    host.log(line);
                }
            }
        });
    }

    private void setBusy(final boolean busy, final String label) {
        a.onUi(new Runnable() {
            @Override
            public void run() {
                if (host.alive()) {
                    host.setBusy(busy, label);
                }
            }
        });
    }

    private void showRoselink(final boolean show) {
        a.onUi(new Runnable() {
            @Override
            public void run() {
                if (host.alive()) {
                    host.showRoselink(show);
                }
            }
        });
    }

    private void toast(final String msg) {
        a.onUi(new Runnable() {
            @Override
            public void run() {
                if (host.alive()) {
                    host.toast(msg);
                }
            }
        });
    }

    private void refreshNow() {
        a.onUi(new Runnable() {
            @Override
            public void run() {
                if (host.alive()) {
                    host.refreshNow();
                }
            }
        });
    }

    private void finish(final boolean success) {
        running = false;
        a.onUi(new Runnable() {
            @Override
            public void run() {
                if (!host.alive()) {
                    return;
                }
                host.setBusy(false, null);
                if (success) {
                    host.toast("修复完成：LEA 组已激活");
                }
                host.refreshNow();
            }
        });
    }

    /** 可被 cancel 打断的 sleep；返回 false 表示已被取消。 */
    private boolean sleep(long ms) {
        long deadline = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < deadline) {
            if (cancelled) {
                return false;
            }
            long left = deadline - System.currentTimeMillis();
            try {
                Thread.sleep(Math.max(1L, Math.min(200L, left)));
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return !cancelled;
    }
}
