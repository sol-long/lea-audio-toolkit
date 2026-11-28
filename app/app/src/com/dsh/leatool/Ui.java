package com.dsh.leatool;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 纯代码 UI 的小工具集（无任何 XML 布局）。v2 只保留两屏用到的组件。 */
final class Ui {

    static final int C_BG = 0xFFF3F4F6;
    static final int C_CARD = 0xFFFFFFFF;
    static final int C_TXT = 0xFF1F2328;
    static final int C_SUB = 0xFF6B7280;
    static final int C_ACCENT = 0xFF2F6FED;
    static final int C_OK = 0xFF1B8A4B;
    static final int C_WARN = 0xFFB26B00;
    static final int C_ERR = 0xFFC62828;
    static final int C_LINE = 0xFFE3E7ED;
    static final int C_HEADER = 0xFF1B2A41;
    static final int C_BTN2 = 0xFFE8EBF0;

    /** 标签底色（浅色 pill）。 */
    static final int T_LE = 0xFFE8F0FE;
    static final int T_LE_FG = 0xFF1A56DB;
    static final int T_CLASSIC = 0xFFF1EFE7;
    static final int T_CLASSIC_FG = 0xFF6B5B2E;
    static final int T_OK = 0xFFE7F5EC;
    static final int T_ERR = 0xFFFBE7E7;
    static final int T_GRAY = 0xFFEDEFF3;

    private Ui() {
    }

    static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                c.getResources().getDisplayMetrics()));
    }

    static LinearLayout column(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    /** 可换行的标签行（标签多时自动折行）。 */
    static LinearLayout tagRow(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    static ViewGroup.MarginLayoutParams lp(int w, int h, int l, int t, int r, int b) {
        ViewGroup.MarginLayoutParams p = new ViewGroup.MarginLayoutParams(w, h);
        p.setMargins(l, t, r, b);
        return p;
    }

    /** 空白卡片外壳（无标题），供需要自定义头部的页面使用。 */
    static LinearLayout cardShell(Context c, LinearLayout parent) {
        LinearLayout card = column(c);
        styleCard(c, card);
        card.setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 12));
        card.setElevation(dp(c, 1.5f));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.setMargins(dp(c, 12), dp(c, 5), dp(c, 12), dp(c, 5));
        parent.addView(card, p);
        return card;
    }

    /** 卡片背景（圆角 + 细描边）。 */
    private static void styleCard(Context c, LinearLayout card) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(C_CARD);
        bg.setCornerRadius(dp(c, 14));
        bg.setStroke(dp(c, 1), 0x11000000);
        card.setBackground(bg);
    }

    static TextView caption(Context c, String s) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(11.5f);
        t.setTextColor(C_SUB);
        return t;
    }

    static TextView note(Context c, String s) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(12f);
        t.setTextColor(C_SUB);
        t.setLineSpacing(dp(c, 2), 1f);
        return t;
    }

    /** 可复制的等宽文本块（过程日志）。 */
    static TextView monoBlock(Context c) {
        TextView t = new TextView(c);
        t.setTextSize(11f);
        t.setTextColor(C_TXT);
        t.setTypeface(Typeface.MONOSPACE);
        t.setTextIsSelectable(true);
        t.setLineSpacing(dp(c, 2), 1f);
        return t;
    }

    static void divider(Context c, LinearLayout parent) {
        View v = new View(c);
        v.setBackgroundColor(C_LINE);
        parent.addView(v, lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(c, 1),
                0, dp(c, 10), 0, dp(c, 8)));
    }

    static Button button(Context c, String text, boolean primary) {
        Button b = new Button(c);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(14f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(primary ? 0xFFFFFFFF : C_TXT);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(primary ? C_ACCENT : C_BTN2);
        bg.setCornerRadius(dp(c, 11));
        b.setBackground(new RippleDrawable(
                ColorStateList.valueOf(primary ? 0x55FFFFFF : 0x22000000), bg, null));
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(dp(c, 14), dp(c, 10), dp(c, 14), dp(c, 10));
        b.setStateListAnimator(null);
        b.setElevation(0);
        return b;
    }

    static Button small(Context c, String text, boolean primary) {
        Button b = button(c, text, primary);
        b.setTextSize(12f);
        b.setPadding(dp(c, 10), dp(c, 6), dp(c, 10), dp(c, 6));
        return b;
    }

    /** 横向排列一排按钮（等分宽度）。 */
    static LinearLayout buttonRow(Context c, LinearLayout parent, Button... buttons) {
        LinearLayout r = row(c);
        parent.addView(r, lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, dp(c, 8), 0, 0));
        for (int i = 0; i < buttons.length; i++) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) {
                p.setMarginStart(dp(c, 8));
            }
            r.addView(buttons[i], p);
        }
        return r;
    }

    /** 小标签 pill（[LE] [右耳] [Connected] …）。 */
    static TextView tag(Context c, String text, int fg, int bg) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(10f);
        t.setTextColor(fg);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(dp(c, 6), dp(c, 2), dp(c, 6), dp(c, 2));
        GradientDrawable g = new GradientDrawable();
        g.setColor(bg);
        g.setCornerRadius(dp(c, 20));
        t.setBackground(g);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.setMarginEnd(dp(c, 5));
        t.setLayoutParams(p);
        return t;
    }

    /** 圆形状态点（第一屏的图标）。 */
    static View circle(Context c, int color, int sizeDp) {
        View v = new View(c);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        v.setBackground(g);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(c, sizeDp), dp(c, sizeDp)));
        return v;
    }

    static String nz(String s) {
        return (s == null || s.trim().isEmpty()) ? "—" : s;
    }
}
