package com.dsh.leatool;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * LEA Toolbox v2.0.0 —— 单 Activity、两屏全部用代码构建。
 *
 * <pre>
 * Tab 1 状态      ：三态判定 + 一键修复 + 过程日志（{@link StatusView}）
 * Tab 2 蓝牙管理  ：设备清单 / 连接 / 删除配对 / 批量多选（{@link BtManagerView}）
 * </pre>
 *
 * <p>安全边界：只做 dumpsys 读取 + 模块广播（connect / forget / bond / status），
 * 绝不向耳机发送任何蓝牙厂商命令，也不写固件。
 */
public class MainActivity extends Activity {

    static final int TAB_STATUS = 0;
    static final int TAB_BT = 1;
    static final int REQ_BLE = 101;

    /** 采集完成回调（主线程）。 */
    interface SnapshotCb {
        void onSnapshot(DeviceInventory.Snapshot s);
    }

    private Handler ui;
    private ExecutorService io;

    private LinearLayout header;
    private TextView pill;
    private FrameLayout content;

    private final TextView[] tabText = new TextView[2];
    private final View[] tabBar = new View[2];

    private StatusView statusView;
    private BtManagerView btView;

    /** 模块 com.dsh.lea 的 RESULT 广播（onCreate 注册，onDestroy 注销）。 */
    private BroadcastReceiver moduleReceiver;

    private int tab = TAB_STATUS;
    private boolean destroyed;

    /** 采集状态：同一时间只跑一次，多个页面等同一份结果。 */
    private boolean collecting;
    private final List<SnapshotCb> waiters = new ArrayList<SnapshotCb>();

    // -------------------------------------------------------------- 生命周期

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ui = new Handler(Looper.getMainLooper());
        io = Executors.newSingleThreadExecutor();

        buildUi();
        ModuleBridge.init(this);
        registerModuleReceiver();
        ensurePerms();

        // 先探测 root（后台），再让第一屏拉一次状态
        postIo(new Runnable() {
            @Override
            public void run() {
                final boolean root = Shell.rootAvailable();
                onUi(new Runnable() {
                    @Override
                    public void run() {
                        updatePill(root);
                    }
                });
            }
        });
        statusView.onShown();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (tab == TAB_STATUS) {
            statusView.onShown();
        } else {
            btView.onShown();
        }
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        if (statusView != null) {
            statusView.onDestroy();
        }
        if (btView != null) {
            btView.onDestroy();
        }
        ui.removeCallbacksAndMessages(null);
        unregisterModuleReceiver();
        ModuleBridge.shutdown();
        io.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (tab != TAB_STATUS) {
            selectTab(TAB_STATUS);
        } else {
            super.onBackPressed();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_BLE) {
            return;
        }
        boolean granted = grantResults != null && grantResults.length > 0;
        for (int r : grantResults) {
            if (r != PackageManager.PERMISSION_GRANTED) {
                granted = false;
            }
        }
        if (!granted) {
            toastLong("蓝牙权限被拒绝：删除配对 / 连接需要「附近的设备」权限，请到系统设置里授予");
        }
    }

    // ------------------------------------------------------- 模块广播（RESULT）

    /**
     * 注册模块回包接收器。API 33+ 必须显式声明 RECEIVER_EXPORTED（模块是另一个应用）；
     * 29~32 走老的两参数重载（默认就是导出的）。
     */
    private void registerModuleReceiver() {
        moduleReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                ModuleBridge.onReceive(intent);
            }
        };
        try {
            IntentFilter f = new IntentFilter(ModuleBridge.ACTION_RESULT);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(moduleReceiver, f, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(moduleReceiver, f);
            }
        } catch (Throwable t) {
            moduleReceiver = null;
            toastLong("模块广播接收器注册失败：" + t.getClass().getSimpleName()
                    + "（仍可查看状态，但不能连接 / 删除配对）");
        }
    }

    private void unregisterModuleReceiver() {
        if (moduleReceiver == null) {
            return;
        }
        try {
            unregisterReceiver(moduleReceiver);
        } catch (Throwable ignored) {
            // 已注销 / 进程销毁，忽略
        }
        moduleReceiver = null;
    }

    // ------------------------------------------------------------------ 权限

    private String[] neededPerms() {
        if (Build.VERSION.SDK_INT >= 31) {
            return new String[]{Manifest.permission.BLUETOOTH_SCAN,
                    Manifest.permission.BLUETOOTH_CONNECT};
        }
        return new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
    }

    /** 首次进入就申请 BLUETOOTH_SCAN / CONNECT（旧版扫描页的逻辑搬到这里）。 */
    private void ensurePerms() {
        try {
            List<String> need = new ArrayList<String>();
            for (String p : neededPerms()) {
                if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) {
                    need.add(p);
                }
            }
            if (!need.isEmpty()) {
                requestPermissions(need.toArray(new String[0]), REQ_BLE);
            }
        } catch (Throwable t) {
            toast("申请蓝牙权限失败：" + t.getClass().getSimpleName());
        }
    }

    // ------------------------------------------------------------------ 界面

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.C_BG);

        // ---- 顶部标题
        header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setBackgroundColor(Ui.C_HEADER);
        header.setPadding(dp(16), dp(14), dp(16), dp(12));

        LinearLayout hrow = Ui.row(this);
        LinearLayout hcol = Ui.column(this);
        TextView title = new TextView(this);
        title.setText("LEA Toolbox");
        title.setTextSize(20f);
        title.setTextColor(0xFFFFFFFF);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        hcol.addView(title);
        TextView sub = new TextView(this);
        sub.setText("LE Audio · 状态 / 修复 + 蓝牙管理");
        sub.setTextSize(11f);
        sub.setTextColor(0xFF9FB3CC);
        hcol.addView(sub);
        hrow.addView(hcol, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        pill = new TextView(this);
        pill.setText("检测中…");
        pill.setTextSize(10.5f);
        pill.setTextColor(0xFFFFFFFF);
        pill.setTypeface(Typeface.DEFAULT_BOLD);
        pill.setPadding(dp(9), dp(5), dp(9), dp(5));
        pill.setBackground(pillBg(0x33FFFFFF));
        hrow.addView(pill, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        header.addView(hrow);

        root.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ---- Tab 栏
        LinearLayout tabs = Ui.row(this);
        tabs.setBackgroundColor(0xFFFFFFFF);
        String[] names = {"状态", "蓝牙管理"};
        for (int i = 0; i < names.length; i++) {
            LinearLayout item = Ui.column(this);
            item.setGravity(Gravity.CENTER_HORIZONTAL);
            final int idx = i;
            TextView t = new TextView(this);
            t.setText(names[i]);
            t.setTextSize(13.5f);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, dp(11), 0, dp(9));
            item.addView(t, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            View bar = new View(this);
            bar.setBackgroundColor(Ui.C_ACCENT);
            item.addView(bar, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(2)));
            item.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    selectTab(idx);
                }
            });
            tabText[i] = t;
            tabBar[i] = bar;
            tabs.addView(item, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        root.addView(tabs, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View line = new View(this);
        line.setBackgroundColor(Ui.C_LINE);
        root.addView(line, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        // ---- 内容区
        content = new FrameLayout(this);
        root.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        statusView = new StatusView(this);
        btView = new BtManagerView(this);
        content.addView(statusView.view(), fullParams());
        content.addView(btView.view(), fullParams());

        setContentView(root);
        selectTab(TAB_STATUS);

        // 边到边（API 30+）：把系统栏高度变成 header / 内容的内边距
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            final LinearLayout rootRef = root;
            rootRef.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
                @Override
                public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                    android.graphics.Insets bars =
                            insets.getInsets(WindowInsets.Type.systemBars());
                    header.setPadding(dp(16), dp(14) + bars.top, dp(16), dp(12));
                    rootRef.setPadding(0, 0, 0, bars.bottom);
                    return insets;
                }
            });
            rootRef.requestApplyInsets();
        }
    }

    private FrameLayout.LayoutParams fullParams() {
        return new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    private GradientDrawable pillBg(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(20));
        return g;
    }

    void selectTab(int idx) {
        tab = idx;
        View[] pages = {statusView.view(), btView.view()};
        for (int i = 0; i < pages.length; i++) {
            pages[i].setVisibility(i == idx ? View.VISIBLE : View.GONE);
            tabText[i].setTextColor(i == idx ? Ui.C_ACCENT : Ui.C_SUB);
            tabText[i].setTypeface(i == idx ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            tabBar[i].setVisibility(i == idx ? View.VISIBLE : View.INVISIBLE);
        }
        if (idx == TAB_STATUS) {
            statusView.onShown();
        } else {
            btView.onShown();
        }
    }

    // ------------------------------------------------------------ 公共工具

    int dp(float v) {
        return Ui.dp(this, v);
    }

    void onUi(Runnable r) {
        if (!destroyed && r != null) {
            ui.post(r);
        }
    }

    void postIo(Runnable r) {
        if (destroyed || r == null) {
            return;
        }
        try {
            io.execute(r);
        } catch (Throwable ignored) {
            // executor 已关闭（Activity 正在销毁）
        }
    }

    void toast(String s) {
        if (!destroyed && s != null) {
            Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
        }
    }

    void toastLong(String s) {
        if (!destroyed && s != null) {
            Toast.makeText(this, s, Toast.LENGTH_LONG).show();
        }
    }

    void updatePill(Boolean root) {
        if (pill == null) {
            return;
        }
        if (root == null) {
            pill.setText("检测中…");
            pill.setBackground(pillBg(0x33FFFFFF));
        } else if (root) {
            pill.setText("ROOT 已授权");
            pill.setBackground(pillBg(0x3327C06D));
        } else {
            pill.setText("只读模式 · 无 root");
            pill.setBackground(pillBg(0x33FFB020));
        }
    }

    /** 二次确认（默认「确认执行 / 取消」）。 */
    void confirm(String title, String message, final Runnable onConfirm, final Runnable onCancel) {
        confirm(title, message, "确认执行", onConfirm, onCancel);
    }

    /** 二次确认（自定义确认按钮文案）。 */
    void confirm(String title, String message, String positive,
                 final Runnable onConfirm, final Runnable onCancel) {
        if (destroyed) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(message)
                .setCancelable(true)
                .setNegativeButton("取消", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        if (onCancel != null) {
                            onCancel.run();
                        }
                    }
                })
                .setPositiveButton(positive == null ? "确认执行" : positive,
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int w) {
                                if (onConfirm != null) {
                                    onConfirm.run();
                                }
                            }
                        })
                .setOnCancelListener(new DialogInterface.OnCancelListener() {
                    @Override
                    public void onCancel(DialogInterface d) {
                        if (onCancel != null) {
                            onCancel.run();
                        }
                    }
                })
                .show();
    }

    /** 打开 Roselink（柔水）；没装就跳应用市场。 */
    void openRoselink() {
        try {
            Intent direct = getPackageManager()
                    .getLaunchIntentForPackage(DeviceInventory.PKG_ROSELINK);
            if (direct != null) {
                startActivity(direct);
                return;
            }
        } catch (Throwable ignored) {
            // 落到市场
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW,
                    Uri.parse("market://details?id=" + DeviceInventory.PKG_ROSELINK)));
        } catch (Throwable t) {
            toastLong("打不开 Roselink：没装 App，也没找到应用市场");
        }
    }

    // ------------------------------------------------------------ 采集调度

    /**
     * 采集一次设备清单。同一时间只跑一个采集任务，后来的请求复用同一份结果
     * （避免两屏同时刷新时重复跑 4 条 su 命令）。
     */
    void loadSnapshot(SnapshotCb cb) {
        if (destroyed) {
            if (cb != null) {
                cb.onSnapshot(null);
            }
            return;
        }
        synchronized (waiters) {
            waiters.add(cb);
            if (collecting) {
                return;
            }
            collecting = true;
        }
        postIo(new Runnable() {
            @Override
            public void run() {
                DeviceInventory.Snapshot s = null;
                try {
                    s = DeviceInventory.collect();
                } catch (Throwable ignored) {
                    // 采集不允许崩
                }
                final DeviceInventory.Snapshot fs = s;
                onUi(new Runnable() {
                    @Override
                    public void run() {
                        List<SnapshotCb> list = new ArrayList<SnapshotCb>();
                        synchronized (waiters) {
                            collecting = false;
                            list.addAll(waiters);
                            waiters.clear();
                        }
                        updatePill(fs == null ? null : Boolean.valueOf(!fs.needsRoot));
                        for (SnapshotCb c : list) {
                            try {
                                c.onSnapshot(fs);
                            } catch (Throwable ignored) {
                                // 单个页面出错不影响其它页面
                            }
                        }
                    }
                });
            }
        });
    }
}
