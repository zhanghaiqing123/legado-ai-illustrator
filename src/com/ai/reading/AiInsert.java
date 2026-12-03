package com.ai.reading;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.ProgressDialog;
import android.content.DialogInterface;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.text.Layout;
import android.text.StaticLayout;
import android.provider.MediaStore;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.Base64;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import androidx.constraintlayout.widget.ConstraintLayout;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Method;
import java.security.MessageDigest;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 阶段一 A 包：
 * - 底部第 5 个图标「配词」+ 页脚 llm 转圈
 * - 静默配词（无弹窗、不跳转、保持阅读位置）
 * - 书架/阅读两个入口、多套 API、多套预设
 * - 显式测试（手动）保留原有弹窗流程
 */
public final class AiInsert {

    private static final Pattern P_BLOCK =
            Pattern.compile("<\\s*local_img\\s*>(.*?)<\\s*/\\s*local_img\\s*>",
                    Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    private static final Pattern P_VAR = Pattern.compile("\\$(\\d+)");

    private static final Pattern P_AI_IMG = Pattern.compile(
            "<img[^>]*src=[\"']ai://[^\"']*[\"'][^>]*>", Pattern.CASE_INSENSITIVE);

    private static final String PRESET_ADV = "默认-高级.txt";
    private static final String PRESET_SIMPLE = "默认-简单.simple";

    private static boolean silentRunning = false;
    private static boolean explicitRunning = false;

    private static final String DEF_BASE = "https://api.deepseek.com/v1";
    private static final String DEF_MODEL = "deepseek-chat";

    private AiInsert() {
    }

    // ================= 入口 =================

    /** 阅读页入口 */
    public static void start(final Activity a) {
        try {
            if (a == null || a.isFinishing()) {
                return;
            }
            ensureDefaults(a);
            showMenu(a, true);
        } catch (Throwable t) {
            showError(a, "初始化失败", t);
        }
    }

    /** 书架入口：只给配置 */
    public static void startConfig(final Activity a) {
        try {
            if (a == null || a.isFinishing()) {
                return;
            }
            ensureDefaults(a);
            showMenu(a, false);
        } catch (Throwable t) {
            showError(a, "初始化失败", t);
        }
    }

    private static void reopen(Activity a, boolean readMode) {
        try {
            if (a != null && !a.isFinishing()) {
                showMenu(a, readMode);
            }
        } catch (Throwable ignored) {
        }
    }

    private static Sheet activeSheet;
    private static final java.util.ArrayList<Sheet> sheetStack = new java.util.ArrayList<Sheet>();

    private static int attrColor(Activity a, int attr, int def) {
        try {
            android.util.TypedValue tv = new android.util.TypedValue();
            if (a.getTheme().resolveAttribute(attr, tv, true)) {
                if (tv.resourceId != 0) {
                    return a.getResources().getColor(tv.resourceId);
                }
                return tv.data;
            }
        } catch (Throwable ignored) {
        }
        return def;
    }

    private static final class Sheet {
        final Activity a;
        final Dialog d;
        final LinearLayout root;
        final LinearLayout body;
        final LinearLayout chips;
        TextView statusView;
        final int textColor;
        final int subColor;
        final int headingColor;
        final int directColor;
        boolean closing;
        String kind = "";
        boolean subPage;
        boolean readMode;

        Sheet(Activity a, String title, String status) {
            this(a, title, status, false, false);
        }

        Sheet(Activity a, String title, String status, boolean subPage, boolean readMode) {
            this.a = a;
            this.subPage = subPage;
            this.readMode = readMode;
            int bgColor = attrColor(a, android.R.attr.colorBackground, 0xFFFFFFFF);
            int lum = ((bgColor >> 16) & 0xff) + ((bgColor >> 8) & 0xff) + (bgColor & 0xff);
            boolean dark = lum < 384;
            this.textColor = dark ? 0xFFD6E0F5 : 0xFF1B3A6B;
            this.subColor = dark ? 0xFF9FB7E8 : 0xFF4A6A9A;
            this.headingColor = dark ? 0xFFB8C9EA : 0xFF1B3A6B;
            this.directColor = dark ? 0xFFE6E6E6 : 0xFF000000;
            d = new Dialog(a);
            d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
            root = new LinearLayout(a);
            root.setOrientation(LinearLayout.VERTICAL);
            int p = dp(a, 16);
            root.setPadding(p, dp(a, 6), p, p);
            android.graphics.drawable.GradientDrawable bg =
                    new android.graphics.drawable.GradientDrawable();
            bg.setColor(attrColor(a, android.R.attr.colorBackground, 0xFFFFFFFF));
            float r = dp(a, 18);
            bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
            root.setBackground(bg);

            LinearLayout head = new LinearLayout(a);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            TextView tvTitle = new TextView(a);
            tvTitle.setText(title);
            tvTitle.setTextSize(18);
            tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
            tvTitle.setTextColor(headingColor);
            head.addView(tvTitle, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView close = new TextView(a);
            close.setText(subPage ? "‹" : "✕");
            close.setTextSize(16);
            close.setTextColor(subColor);
            close.setPadding(dp(a, 8), dp(a, 4), dp(a, 8), dp(a, 4));
            close.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (subPage) {
                        dismissNow();
                        showMenu(a, readMode);
                    } else {
                        dismiss();
                    }
                }
            });
            head.addView(close);
            root.addView(head);

            if (status != null && status.length() > 0) {
                TextView st = new TextView(a);
                st.setText(status);
                st.setTextSize(12);
                st.setTextColor(headingColor);
                st.setPadding(0, dp(a, 2), 0, dp(a, 6));
                statusView = st;
                root.addView(st);
            }

            chips = new LinearLayout(a);
            chips.setOrientation(LinearLayout.HORIZONTAL);
            chips.setPadding(0, dp(a, 4), 0, dp(a, 6));
            root.addView(chips);

            ScrollView sv = new ScrollView(a);
            body = new LinearLayout(a);
            body.setOrientation(LinearLayout.VERTICAL);
            sv.addView(body);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            root.addView(sv, lp);

            d.setContentView(root);
            d.setCanceledOnTouchOutside(false);
            android.view.Window w = d.getWindow();
            if (w != null) {
                w.setBackgroundDrawable(new ColorDrawable(0x00000000));
                w.setGravity(Gravity.BOTTOM);
                int h = (int) (a.getResources().getDisplayMetrics().heightPixels * 0.85f);
                w.setLayout(android.view.WindowManager.LayoutParams.MATCH_PARENT, h);
                w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
                w.setDimAmount(0.45f);
            }
        }

        void chip(String text, final Runnable r) {
            TextView tv = new TextView(a);
            tv.setText(text);
            tv.setTextSize(13);
            tv.setTextColor(textColor);
            tv.setPadding(dp(a, 12), dp(a, 7), dp(a, 12), dp(a, 7));
            android.graphics.drawable.GradientDrawable bg =
                    new android.graphics.drawable.GradientDrawable();
            bg.setColor(attrColor(a, android.R.attr.colorControlHighlight, 0x11000000));
            bg.setCornerRadius(dp(a, 18));
            tv.setBackground(bg);
            tv.setClickable(true);
            tv.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    try {
                        r.run();
                    } catch (Throwable t) {
                        showError(a, "操作失败", t);
                    }
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(a, 8);
            chips.addView(tv, lp);
        }

        void section(String title) {
            TextView tv = new TextView(a);
            tv.setText(title);
            tv.setTextSize(12);
            tv.setTextColor(headingColor);
            tv.setPadding(dp(a, 4), dp(a, 14), 0, dp(a, 4));
            body.addView(tv);
        }

        void row(String icon, String title, String sub, final Runnable r) {
            row(icon, title, sub, false, r);
        }

        void row(String icon, String title, String sub, boolean direct, final Runnable r) {
            LinearLayout row = new LinearLayout(a);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(a, 4), dp(a, 10), dp(a, 4), dp(a, 10));
            row.setClickable(true);
            try {
                android.util.TypedValue tv = new android.util.TypedValue();
                if (a.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
                        && tv.resourceId != 0) {
                    row.setBackgroundResource(tv.resourceId);
                }
            } catch (Throwable ignored) {
            }
            TextView ic = new TextView(a);
            ic.setText(icon);
            ic.setTextSize(16);
            ic.setTextColor(subColor);
            ic.setGravity(Gravity.CENTER);
            row.addView(ic, new LinearLayout.LayoutParams(dp(a, 30),
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout txt = new LinearLayout(a);
            txt.setOrientation(LinearLayout.VERTICAL);
            TextView t1 = new TextView(a);
            t1.setText(title);
            t1.setTextSize(15);
            t1.setTextColor(textColor);
            txt.addView(t1);
            if (sub != null && sub.length() > 0) {
                TextView t2 = new TextView(a);
                t2.setText(sub);
                t2.setTextSize(12);
                t2.setTextColor(subColor);
                txt.addView(t2);
            }
            row.addView(txt, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView arrow = new TextView(a);
            arrow.setText(direct ? "▶" : "⋮");
            arrow.setTextSize(direct ? 12 : 16);
            arrow.setTextColor(direct ? directColor : subColor);
            row.addView(arrow);
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    try {
                        r.run();
                    } catch (Throwable t) {
                        showError(a, "操作失败", t);
                    }
                }
            });
            body.addView(row);
        }

        void setStatus(String s) {
            if (statusView != null && s != null) {
                statusView.setText(s);
            }
        }

        boolean isShowing() {
            return d.isShowing();
        }

        void show() {
            activeSheet = this;
            closing = false;
            root.setAlpha(0f);
            root.setTranslationY(dp(a, 24));
            root.animate().alpha(1f).translationY(0f).setDuration(220).start();
            d.setOnDismissListener(new DialogInterface.OnDismissListener() {
                @Override
                public void onDismiss(DialogInterface di) {
                    if (activeSheet == Sheet.this) {
                        activeSheet = null;
                    }
                }
            });
            d.show();
        }

        void dismissNow() {
            closing = true;
            try {
                d.dismiss();
            } catch (Throwable ignored) {
            }
        }

        void dismiss() {
            if (closing) {
                return;
            }
            closing = true;
            try {
                d.dismiss();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void dismissActiveSheet() {
        Sheet sh = activeSheet;
        activeSheet = null;
        if (sh != null) {
            sh.dismissNow();
        }
    }

    private static void post(final Activity a, final Runnable r) {
        try {
            new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (a == null || a.isFinishing()) {
                        return;
                    }
                    try {
                        r.run();
                    } catch (Throwable t) {
                        log(a, "post: " + t);
                    }
                }
            }, 150);
        } catch (Throwable t) {
            r.run();
        }
    }

    private static String readPanelStatus(Activity a, Cfg cfg, ImageCfg icfg, Info info) {
        int q = imgPending.size() + (imgRunning ? 1 : 0);
        if (info == null) {
            return "未打开章节";
        }
        return "第" + (info.index + 1) + "章 · "
                + (cfg.auto.promptEnabled ? "自动配词开" : "自动配词关")
                + " · 生图队列 " + q + " 张 · " + providerName(icfg.provider);
    }

    private static void showMenu(final Activity a, final boolean readMode) {
        post(a, new Runnable() {
            @Override
            public void run() {
                showMenuNow(a, readMode);
            }
        });
    }

    private static void showMenuNow(final Activity a, final boolean readMode) {
        dismissActiveSheet();
        Cfg cfg = loadConfig(a);
        Info info = null;
        if (readMode) {
            try {
                info = loadInfo();
            } catch (Throwable ignored) {
            }
        }
        final Info finfo = info;
        ImageCfg icfg = loadImageCfg(a);
        String status;
        if (readMode) {
            status = readPanelStatus(a, cfg, icfg, info);
        } else {
            status = "API：" + cfg.activeProfile + " · 预设：" + cfg.activePreset
                    + " · 生图：" + providerName(icfg.provider);
        }
        Sheet sh = new Sheet(a, readMode ? "AI 配图" : "AI 配图设置", status);

        if (readMode) {
            sh.chip("配词", new Runnable() {
                @Override
                public void run() {
                    if (finfo == null) {
                        toast(a, "请先打开一章");
                        return;
                    }
                    runSilent(a, finfo);
                }
            });
            sh.chip("生图当前页", new Runnable() {
                @Override
                public void run() {
                    imageFromCurrentPage(a);
                }
            });
            sh.chip("停止", new Runnable() {
                @Override
                public void run() {
                    stopImageQueue(a);
                }
            });
            sh.chip("刷新", new Runnable() {
                @Override
                public void run() {
                    refreshPage(a);
                }
            });

            sh.section("配词");
            sh.row("◇", "显式测试", "弹窗查看这次配词结果", true, new Runnable() {
                @Override
                public void run() {
                    if (finfo == null) {
                        toast(a, "请先打开一章");
                        return;
                    }
                    runExplicit(a, finfo);
                }
            });
            sh.row("◆", "静默配词", finfo == null ? "请先打开一章"
                    : ("当前章 " + finfo.content.length() + " 字"), true, new Runnable() {
                @Override
                public void run() {
                    if (finfo == null) {
                        toast(a, "请先打开一章");
                        return;
                    }
                    runSilent(a, finfo);
                }
            });
            sh.row("●", "自动模式", ("words".equals(cfg.auto.mode) ? "按块" : "按章节")
                    + " · " + (cfg.auto.promptEnabled ? "开" : "关"), new Runnable() {
                @Override
                public void run() {
                    manageAuto(a, true);
                }
            });
            sh.row("▤", "预设", cfg.activePreset, new Runnable() {
                @Override
                public void run() {
                    quickPreset(a, true, sh);
                }
            });
            sh.row("▣", "本书设定", "$2/$3… 自定义", new Runnable() {
                @Override
                public void run() {
                    manageBindings(a, true);
                }
            });
            sh.row("◈", "API 配置", cfg.activeProfile, new Runnable() {
                @Override
                public void run() {
                    quickProfile(a, true, sh);
                }
            });

            sh.section("生图");
            sh.row("▦", "生图（当前页起）", "按提前量 " + icfg.autoAhead
                    + ("chapters".equals(icfg.autoScope) ? " 章" : " 张"), true, new Runnable() {
                @Override
                public void run() {
                    imageFromCurrentPage(a);
                }
            });
            sh.row("▧", "生图设置", providerName(icfg.provider) + " · "
                    + (icfg.width + "×" + icfg.height), new Runnable() {
                @Override
                public void run() {
                    manageImage(a, true);
                }
            });
            sh.row("▶", "自动生图", icfg.autoEnabled ? "开" : "关", true, new Runnable() {
                @Override
                public void run() {
                    ImageCfg c = loadImageCfg(a);
                    c.autoEnabled = !c.autoEnabled;
                    try {
                        saveImageCfg(a, c);
                    } catch (Throwable t) {
                        showError(a, "保存失败", t);
                    }
                    toast(a, c.autoEnabled ? "自动生图已开" : "自动生图已关");
                    showMenu(a, true);
                }
            });

            sh.section("诊断");
            sh.row("◐", "上次发送", "原文 + 最终提示词", new Runnable() {
                @Override
                public void run() {
                    showLast(a);
                }
            });
            sh.row("◑", "AI 原始返回", "模型返回的原文", new Runnable() {
                @Override
                public void run() {
                    showAiResponse(a);
                }
            });
            sh.row("◒", "预览发送内容", "不发送，只看最终消息", new Runnable() {
                @Override
                public void run() {
                    previewMessages(a);
                }
            });

            sh.section("清理");
            sh.row("▨", "清除本章 AI 插图", "提示词卡 / 成图", new Runnable() {
                @Override
                public void run() {
                    clearInsertsMenu(a, true);
                }
            });
            sh.row("▩", "清除本书 AI 配图", "按范围 + 类型", new Runnable() {
                @Override
                public void run() {
                    clearBookMenu(a, true);
                }
            });
        } else {
            sh.section("配词");
            sh.row("◈", "API 配置", cfg.activeProfile, new Runnable() {
                @Override
                public void run() {
                    quickProfile(a, false, sh);
                }
            });
            sh.row("▤", "预设", cfg.activePreset, new Runnable() {
                @Override
                public void run() {
                    quickPreset(a, false, sh);
                }
            });
            sh.row("●", "自动模式", ("words".equals(cfg.auto.mode) ? "按块" : "按章节")
                    + " · " + (cfg.auto.promptEnabled ? "开" : "关"), new Runnable() {
                @Override
                public void run() {
                    manageAuto(a, false);
                }
            });
            sh.section("生图");
            sh.row("▧", "生图设置", providerName(icfg.provider) + " · "
                    + (icfg.width + "×" + icfg.height), new Runnable() {
                @Override
                public void run() {
                    manageImage(a, false);
                }
            });
            sh.row("▨", "图片清理", "全书架成图", new Runnable() {
                @Override
                public void run() {
                    manageCleanup(a, false);
                }
            });
        }
        sh.show();
        if (readMode) {
            final Handler h = new Handler(Looper.getMainLooper());
            final Runnable upd = new Runnable() {
                @Override
                public void run() {
                    if (sh.isShowing()) {
                        try {
                            Cfg c2 = loadConfig(a);
                            ImageCfg i2 = loadImageCfg(a);
                            Info in2 = null;
                            try {
                                in2 = loadInfo();
                            } catch (Throwable ignored) {
                            }
                            sh.setStatus(readPanelStatus(a, c2, i2, in2));
                        } catch (Throwable ignored) {
                        }
                        h.postDelayed(this, 2000);
                    }
                }
            };
            h.postDelayed(upd, 1500);
        }
    }

    private static void quickProfile(final Activity a, final boolean readMode, final Sheet sh) {
        final Cfg cfg = loadConfig(a);
        String[] items = new String[cfg.profiles.size() + 1];
        for (int i = 0; i < cfg.profiles.size(); i++) {
            Profile p = cfg.profiles.get(i);
            items[i] = (p.name.equals(cfg.activeProfile) ? "● " : "○ ") + p.name;
        }
        items[items.length - 1] = "＋ 管理…";
        new AlertDialog.Builder(a)
                .setTitle("切换 API 配置")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        if (which == cfg.profiles.size()) {
                            manageProfiles(a, readMode);
                            return;
                        }
                        cfg.activeProfile = cfg.profiles.get(which).name;
                        try {
                            saveConfig(a, cfg);
                        } catch (Throwable t) {
                            showError(a, "保存失败", t);
                        }
                        showMenu(a, readMode);
                    }
                })
                .show();
    }

    private static void quickPreset(final Activity a, final boolean readMode, final Sheet sh) {
        final Cfg cfg = loadConfig(a);
        final List<File> files = listPresets(a);
        String[] items = new String[files.size() + 1];
        for (int i = 0; i < files.size(); i++) {
            String n = files.get(i).getName();
            items[i] = (n.equals(cfg.activePreset) ? "● " : "○ ") + n;
        }
        items[items.length - 1] = "＋ 管理…";
        new AlertDialog.Builder(a)
                .setTitle("切换预设")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        if (which == files.size()) {
                            managePresets(a, readMode);
                            return;
                        }
                        cfg.activePreset = files.get(which).getName();
                        try {
                            saveConfig(a, cfg);
                        } catch (Throwable t) {
                            showError(a, "保存失败", t);
                        }
                        showMenu(a, readMode);
                    }
                })
                .show();
    }

    private static void showMenuLegacy(final Activity a, final boolean readMode) {
        final Cfg cfg = loadConfig(a);
        Info tmpInfo = null;
        if (readMode) {
            try {
                tmpInfo = loadInfo();
            } catch (Throwable ignored) {
            }
        }
        final Info info = tmpInfo;
        final List<String> labels = new ArrayList<String>();
        final List<Integer> acts = new ArrayList<Integer>();
        if (readMode) {
            labels.add("显式测试（手动）");
            acts.add(Integer.valueOf(1));
            labels.add(info == null ? "静默配词（请先打开一章）"
                    : "静默配词（当前章 " + info.content.length() + " 字）");
            acts.add(Integer.valueOf(2));
            labels.add("生图（当前页起）");
            acts.add(Integer.valueOf(11));
        }
        labels.add("API 配置：" + cfg.activeProfile);
        acts.add(Integer.valueOf(3));
        labels.add("预设：" + cfg.activePreset);
        acts.add(Integer.valueOf(4));
        if (readMode) {
            labels.add("本书设定（$2/$3…）");
            acts.add(Integer.valueOf(5));
        }
        labels.add("自动模式");
        acts.add(Integer.valueOf(6));
        if (!readMode) {
            labels.add("生图设置");
            acts.add(Integer.valueOf(10));
            labels.add("图片清理");
            acts.add(Integer.valueOf(13));
        }
        if (readMode) {
            labels.add("查看上次发送（原文+提示词）");
            acts.add(Integer.valueOf(7));
            labels.add("预览发送内容（不发送）");
            acts.add(Integer.valueOf(12));
            labels.add("查看 AI 原始返回");
            acts.add(Integer.valueOf(8));
            labels.add("清除本章 AI 插图");
            acts.add(Integer.valueOf(9));
            labels.add("清除本书 AI 配图");
            acts.add(Integer.valueOf(14));
        }
        new AlertDialog.Builder(a)
                .setTitle(readMode ? "配图设置与调试" : "AI 配图设置")
                .setItems(icons(labels), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        try {
                            int act = acts.get(which).intValue();
                            switch (act) {
                                case 1:
                                    if (info == null) {
                                        toast(a, "请先打开一章，且正文已经加载");
                                        return;
                                    }
                                    runExplicit(a, info);
                                    break;
                                case 2:
                                    if (info == null) {
                                        toast(a, "请先打开一章，且正文已经加载");
                                        return;
                                    }
                                    runSilent(a, info);
                                    break;
                                case 3:
                                    manageProfiles(a, readMode);
                                    break;
                                case 4:
                                    managePresets(a, readMode);
                                    break;
                                case 5:
                                    manageBindings(a, readMode);
                                    break;
                                case 6:
                                    manageAuto(a, readMode);
                                    break;
                                case 7:
                                    showLast(a);
                                    break;
                                case 8:
                                    showAiResponse(a);
                                    break;
                                case 9:
                                    clearInsertsMenu(a, readMode);
                                    break;
                                case 10:
                                    manageImage(a, readMode);
                                    break;
                                case 11:
                                    imageFromCurrentPage(a);
                                    break;
                                case 12:
                                    previewMessages(a);
                                    break;
                                case 13:
                                    manageCleanup(a, readMode);
                                    break;
                                case 14:
                                    clearBookMenu(a, readMode);
                                    break;
                                default:
                                    break;
                            }
                        } catch (Throwable t) {
                            showError(a, "操作失败", t);
                        }
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private static void showAutoPlaceholder(Activity a, final boolean readMode) {
        showTextReopen(a, "自动模式", "自动模式放到 B 包：\n"
                + "· 默认预配 3 章，一章一个请求\n"
                + "· 每章插图数量由预设提示词决定\n"
                + "· 最大并发可调（1~4）\n"
                + "· 同一章防重（内存 + 状态文件 + 正文标记）\n"
                + "· 非本地书缓存不够时先触发缓存\n"
                + "· 失败在页脚给一句提示", readMode);
    }

    // ================= 阅读页 UI =================

    /** 由 ReadBookActivity.onPostCreate 调用：插第 5 个底部图标。 */
    public static void installAbout(final Activity a) {
        if (a == null) {
            return;
        }
        try {
            a.getWindow().getDecorView().postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        int id = resId(a, "ll_about", "id");
                        View v = id == 0 ? null : a.findViewById(id);
                        if (!(v instanceof LinearLayout)) {
                            return;
                        }
                        LinearLayout ll = (LinearLayout) v;
                        if (ll.findViewWithTag("ai_about") != null) {
                            return;
                        }
                        TextView tv = new TextView(a);
                        tv.setTag("ai_about");
                        tv.setTextSize(12);
                        tv.setPadding(0, dp(a, 8), 0, dp(a, 4));
                        tv.setText("AI 插图版 2.2.2\n"
                                + "GitHub：zhanghaiqing123/legado-ai-illustrator\n"
                                + "基于 Legado 3.26.042717 · DSHA + DeepSeek v4.1 Flash");
                        tv.setClickable(true);
                        tv.setOnClickListener(new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                try {
                                    Intent i = new Intent(Intent.ACTION_VIEW,
                                            android.net.Uri.parse("https://github.com/zhanghaiqing123/legado-ai-illustrator"));
                                    a.startActivity(i);
                                } catch (Throwable ignored) {
                                }
                            }
                        });
                        ll.addView(tv);
                    } catch (Throwable ignored) {
                    }
                }
            }, 300L);
        } catch (Throwable ignored) {
        }
    }

    public static void installReadUi(final Activity a) {
        try {
            if (a == null || a.isFinishing()) {
                return;
            }
            startAutoPoll(a);
            refreshImageDisplay(a);
            maybeAutoClean(a);
            int id = resId(a, "ll_bottom_bg", "id");
            View bottom = id == 0 ? null : a.findViewById(id);
            if (!(bottom instanceof ViewGroup)) {
                return;
            }
            ViewGroup vg = (ViewGroup) bottom;
            if (vg.getChildCount() < 2) {
                return;
            }
            View rowView = vg.getChildAt(1);
            if (!(rowView instanceof ViewGroup)) {
                return;
            }
            final ViewGroup row = (ViewGroup) rowView;
            if (row.findViewWithTag("ai_word") != null) {
                return;
            }
            LinearLayout item = new LinearLayout(a);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER_HORIZONTAL);
            item.setTag("ai_word");
            item.setClickable(true);
            item.setPadding(0, 0, 0, dp(a, 7));
            item.setLayoutParams(new LinearLayout.LayoutParams(dp(a, 60), ViewGroup.LayoutParams.WRAP_CONTENT));

            int color = 0xFF000000;
            TextView sample = findFirstText(row);
            if (sample != null) {
                color = sample.getCurrentTextColor();
            }

            TextView ai = new TextView(a);
            ai.setText("AI");
            ai.setTextSize(11);
            ai.setTypeface(Typeface.DEFAULT_BOLD);
            ai.setTextColor(color);
            ai.setGravity(Gravity.CENTER);
            ai.setLayoutParams(new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(a, 20)));
            item.addView(ai);

            TextView tv = new TextView(a);
            tv.setText("词图");
            tv.setTextSize(12);
            tv.setSingleLine(true);
            tv.setTextColor(color);
            tv.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.topMargin = dp(a, 3);
            tv.setLayoutParams(tlp);
            item.addView(tv);

            item.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    try {
                        if (a.isFinishing()) {
                            return;
                        }
                        showMenu(a, true);
                    } catch (Throwable t) {
                        Busy.flash(a, "配词失败：" + shortMsg(t), 3000);
                        log(a, "silent click: " + t);
                    }
                }
            });

            int index = -1;
            int fontId = resId(a, "ll_font", "id");
            View font = fontId == 0 ? null : row.findViewById(fontId);
            if (font != null) {
                int fi = row.indexOfChild(font);
                if (fi >= 0 && fi + 2 <= row.getChildCount()) {
                    index = fi + 2;
                }
            }
            if (index < 0) {
                index = row.getChildCount() > 0 ? row.getChildCount() - 1 : 0;
            }
            row.addView(item, index);
            View spacer = new View(a);
            spacer.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 2.0f));
            spacer.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            row.addView(spacer, index + 1);
        } catch (Throwable t) {
            log(a, "installReadUi: " + t);
        }
    }

    private static TextView findFirstText(ViewGroup g) {
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            if (c instanceof TextView) {
                return (TextView) c;
            }
            if (c instanceof ViewGroup) {
                TextView t = findFirstText((ViewGroup) c);
                if (t != null) {
                    return t;
                }
            }
        }
        return null;
    }

    // ================= 静默模式 =================

    private static void runSilent(final Activity a, final Info info) {
        if (silentRunning) {
            Busy.flash(a, "正在配词…", 1500);
            return;
        }
        final Cfg cfg;
        final Profile pf;
        final Preset preset;
        try {
            cfg = loadConfig(a);
            pf = cfg.activeProfile();
            preset = loadActivePreset(a, cfg);
        } catch (Throwable t) {
            Busy.flash(a, "配词失败：" + shortMsg(t), 3000);
            log(a, "silent init: " + t);
            return;
        }
        if (pf == null || pf.apiKey.trim().length() == 0) {
            Busy.flash(a, "未配置 API key", 2500);
            return;
        }
        final String source = stripBlocks(info.content);
        final JSONArray messages;
        final String body;
        try {
            messages = buildMessages(preset, source, loadBindings(a, info.book), cfg.charsPerImage);
            body = buildBody(pf, messages);
        } catch (Throwable t) {
            Busy.flash(a, "预设错误：" + shortMsg(t), 3000);
            return;
        }
        final String ts = tsNow();
        saveRequestCopy(a, ts, body, info.content, source, messages);
        final CardStyle style = CardStyle.from(a);
        silentRunning = true;
        Busy.start(a, "llm配图中", true);

        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final String resp = post(pf, body);
                    writeText(new File(debugDir(a), ts + "_response.json"), resp);
                    final String aiText = extractContent(resp);
                    writeText(new File(debugDir(a), ts + "_ai_text.txt"), aiText);
                    writeText(new File(debugDir(a), "last_ai_text.txt"), aiText);
                    final Result r = applyInserts(info.content, aiText, cardRenderer(a, style, info.book));
                    a.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                silentRunning = false;
                                if (r.inserted > 0) {
                                    writeWithPosition(info, r);
                                    reloadChapter(info.index);
                                }
                                Busy.stop();
                                if (cfg.auto.promptEnabled) {
                                    try {
                                        autoTick(a, true);
                                    } catch (Throwable ignored) {
                                    }
                                }
                                Busy.flash(a, r.inserted > 0
                                        ? ("已配 " + r.inserted + " 处")
                                        : ("未插入：" + (r.skipped.isEmpty() ? "模型没返回标记" : r.skipped.get(0))), 2000);
                            } catch (Throwable t) {
                                Busy.stop();
                                Busy.flash(a, "写入失败：" + shortMsg(t), 3000);
                                log(a, "silent write: " + t);
                            }
                        }
                    });
                } catch (final Throwable t) {
                    a.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            silentRunning = false;
                            Busy.stop();
                            Busy.flash(a, "配词失败：" + shortMsg(t), 3000);
                        }
                    });
                    log(a, "silent: " + t);
                }
            }
        }, "ai-silent").start();
    }

    // ================= 显式测试（手动） =================

    private static void runExplicit(final Activity a, final Info info) {
        if (explicitRunning) {
            toast(a, "正在运行，请稍等");
            return;
        }
        final Cfg cfg;
        final Profile pf;
        final Preset preset;
        try {
            cfg = loadConfig(a);
            pf = cfg.activeProfile();
            preset = loadActivePreset(a, cfg);
        } catch (Throwable t) {
            showError(a, "读取配置/预设失败", t);
            return;
        }
        if (pf == null || pf.apiKey.trim().length() == 0) {
            toast(a, "请先在「API 配置」里填 api_key");
            return;
        }
        final String source = stripBlocks(info.content);
        final JSONArray messages;
        final String body;
        try {
            messages = buildMessages(preset, source, loadBindings(a, info.book), cfg.charsPerImage);
            body = buildBody(pf, messages);
        } catch (Throwable t) {
            showError(a, "组装请求失败", t);
            return;
        }
        final String ts = tsNow();
        saveRequestCopy(a, ts, body, info.content, source, messages);
        log(a, "explicit: " + info.bookName + "/" + info.index + " preset=" + preset.name + " model=" + pf.model);

        explicitRunning = true;
        final CardStyle style = CardStyle.from(a);
        final ProgressDialog pd = new ProgressDialog(a);
        pd.setMessage("正在调用模型…\n" + pf.model + "\n原文 " + source.length() + " 字");
        pd.setCancelable(false);
        pd.show();
        Busy.start(a, "llm配图中", true);

        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final String resp = post(pf, body);
                    writeText(new File(debugDir(a), ts + "_response.json"), resp);
                    final String aiText = extractContent(resp);
                    writeText(new File(debugDir(a), ts + "_ai_text.txt"), aiText);
                    writeText(new File(debugDir(a), "last_ai_text.txt"), aiText);
                    final Result r = applyInserts(info.content, aiText, cardRenderer(a, style, info.book));
                    a.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            explicitRunning = false;
                            try {
                                pd.dismiss();
                            } catch (Throwable ignored) {
                            }
                            Busy.stop();
                            boolean wrote = false;
                            String warn = "";
                            if (r.inserted > 0) {
                                try {
                                    writeWithPosition(info, r);
                                    wrote = true;
                                } catch (Throwable t) {
                                    warn = "\n写入失败：" + shortMsg(t);
                                }
                            }
                            if (wrote) {
                                try {
                                    reloadChapter(info.index);
                                } catch (Throwable t) {
                                    warn += "\n自动重载失败，可点「重新加载界面」";
                                }
                            }
                            StringBuilder sb = new StringBuilder();
                            sb.append("返回 ").append(r.blocks).append(" 块，插入 ").append(r.inserted).append(" 处");
                            if (!r.skipped.isEmpty()) {
                                sb.append("，跳过 ").append(r.skipped.size()).append(" 处：\n");
                                for (int i = 0; i < r.skipped.size() && i < 8; i++) {
                                    sb.append("· ").append(r.skipped.get(i)).append('\n');
                                }
                            }
                            sb.append(warn);
                            if (r.blocks == 0) {
                                sb.append("\n模型没有按格式返回，片段：\n").append(briefLong(aiText, 400));
                            }
                            sb.append("\n\n请求留存在：ai_debug/" + ts + "_*.json/txt");
                            new AlertDialog.Builder(a)
                                    .setTitle("AI 插图结果")
                                    .setMessage(sb.toString())
                                    .setPositiveButton("重新加载界面", new DialogInterface.OnClickListener() {
                                        @Override
                                        public void onClick(DialogInterface d, int w) {
                                            try {
                                                a.recreate();
                                            } catch (Throwable ignored) {
                                            }
                                        }
                                    })
                                    .setNegativeButton("关闭", null)
                                    .show();
                        }
                    });
                } catch (final Throwable t) {
                    a.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            explicitRunning = false;
                            try {
                                pd.dismiss();
                            } catch (Throwable ignored) {
                            }
                            Busy.stop();
                            showError(a, "调用失败", t);
                        }
                    });
                }
            }
        }, "ai-explicit").start();
    }

    // ================= 当前章 / 位置 =================

    private static final class Info {
        Object book;
        Object chapter;
        int index;
        String bookName = "";
        String title = "";
        String content = "";
    }

    private static Info loadInfo() throws Exception {
        Class<?> k0 = Class.forName("si.k0");
        Object book = k0.getField("Y").get(null);
        Object tc = k0.getField("n0").get(null);
        if (book == null || tc == null) {
            return null;
        }
        Object chapter = Class.forName("io.legado.app.ui.book.read.page.entities.TextChapter")
                .getMethod("getChapter").invoke(tc);
        if (chapter == null) {
            return null;
        }
        Class<?> bookCls = Class.forName("io.legado.app.data.entities.Book");
        Class<?> chapCls = Class.forName("io.legado.app.data.entities.BookChapter");
        String content = (String) Class.forName("uh.d")
                .getMethod("i", bookCls, chapCls).invoke(null, book, chapter);
        if (content == null || content.length() == 0) {
            return null;
        }
        Info in = new Info();
        in.book = book;
        in.chapter = chapter;
        in.index = ((Integer) chapCls.getMethod("getIndex").invoke(chapter)).intValue();
        in.title = str(chapCls.getMethod("getTitle").invoke(chapter));
        in.bookName = str(bookCls.getMethod("getName").invoke(book));
        in.content = content;
        return in;
    }

    private static void writeContent(Info info, String content) throws Exception {
        Class<?> bookCls = Class.forName("io.legado.app.data.entities.Book");
        Class<?> chapCls = Class.forName("io.legado.app.data.entities.BookChapter");
        Class.forName("uh.d").getMethod("r", bookCls, chapCls, String.class)
                .invoke(null, info.book, info.chapter, content);
    }

    private static String readContent(Info info) throws Exception {
        Class<?> bookCls = Class.forName("io.legado.app.data.entities.Book");
        Class<?> chapCls = Class.forName("io.legado.app.data.entities.BookChapter");
        return (String) Class.forName("uh.d")
                .getMethod("i", bookCls, chapCls).invoke(null, info.book, info.chapter);
    }

    private static int getJ0() {
        try {
            return Class.forName("si.k0").getField("j0").getInt(null);
        } catch (Throwable t) {
            return -1;
        }
    }

    private static void setJ0(int v) {
        try {
            Class.forName("si.k0").getField("j0").setInt(null, v);
        } catch (Throwable ignored) {
        }
    }

    /** 写回正文，并按插入点修正当前字符位置，避免阅读点漂移。 */
    private static void writeWithPosition(Info info, Result r) throws Exception {
        int old = getJ0();
        int delta = 0;
        if (old > 0) {
            for (int i = 0; i < r.inserts.size(); i++) {
                int[] p = r.inserts.get(i);
                if (p[0] <= old) {
                    delta += p[1];
                }
            }
        }
        writeContent(info, r.content);
        if (old > 0 && delta != 0) {
            setJ0(old + delta);
        }
    }

    private static void reloadChapter(int index) throws Exception {
        Class<?> k0 = Class.forName("si.k0");
        try {
            k0.getField("n0").set(null, null);
        } catch (Throwable ignored) {
        }
        Object inst = k0.getField("X").get(null);
        Class<?> w = Class.forName("mk.w");
        Method m = k0.getMethod("m", k0, int.class, boolean.class, boolean.class, w, int.class);
        m.invoke(null, inst, Integer.valueOf(index), Boolean.FALSE, Boolean.FALSE, null, Integer.valueOf(10));
    }

    // ================= 配置：多套 API =================

    private static final class Profile {
        String name = "";
        String baseUrl = DEF_BASE;
        String apiKey = "";
        String model = DEF_MODEL;
        double temperature = 0.7;
        int maxTokens = 4000;
        int timeoutSec = 180;
        JSONObject extraBody;

        boolean isDeepSeek() {
            return baseUrl != null && baseUrl.toLowerCase(Locale.US).contains("deepseek");
        }
    }

    private static final class AutoCfg {
        boolean promptEnabled = false;
        int prefetch = 3;
        int concurrency = 1;
        boolean autoCache = true;
        boolean failHint = true;
        int retries = 2;
        int retryDelay = 20;
        String mode = "chapters";
        int chapterLimit = 20000;
        int chunkSize = 2500;
        int aheadChunks = 1;
    }

    private static final class Cfg {
        String activeProfile = "";
        String activePreset = PRESET_ADV;
        final List<Profile> profiles = new ArrayList<Profile>();
        AutoCfg auto = new AutoCfg();
        int charsPerImage = 600;

        Profile activeProfile() {
            for (int i = 0; i < profiles.size(); i++) {
                if (profiles.get(i).name.equals(activeProfile)) {
                    return profiles.get(i);
                }
            }
            return profiles.isEmpty() ? null : profiles.get(0);
        }
    }

    private static JSONObject profileToJson(Profile p) throws Exception {
        JSONObject o = new JSONObject();
        o.put("name", p.name);
        o.put("base_url", p.baseUrl);
        o.put("api_key", p.apiKey);
        o.put("model", p.model);
        o.put("temperature", p.temperature);
        o.put("max_tokens", p.maxTokens);
        o.put("timeout_sec", p.timeoutSec);
        if (p.extraBody != null && p.extraBody.length() > 0) {
            o.put("extra_body", p.extraBody);
        }
        return o;
    }

    private static Profile profileFromJson(JSONObject o) {
        Profile p = new Profile();
        p.name = o.optString("name", "配置");
        p.baseUrl = o.optString("base_url", DEF_BASE);
        p.apiKey = o.optString("api_key", "");
        p.model = o.optString("model", DEF_MODEL);
        p.temperature = o.optDouble("temperature", 0.7);
        p.maxTokens = o.optInt("max_tokens", 4000);
        p.timeoutSec = Math.max(30, o.optInt("timeout_sec", 180));
        p.extraBody = o.optJSONObject("extra_body");
        return p;
    }

    private static Profile newProfile(String name) {
        Profile p = new Profile();
        p.name = name;
        JSONObject eb = new JSONObject();
        try {
            JSONObject th = new JSONObject();
            th.put("type", "disabled");
            eb.put("thinking", th);
            p.extraBody = eb;
        } catch (Throwable ignored) {
        }
        return p;
    }

    private static JSONObject defaultConfigJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("active_profile", "DeepSeek");
            JSONArray arr = new JSONArray();
            JSONObject p = new JSONObject();
            p.put("name", "DeepSeek");
            p.put("base_url", DEF_BASE);
            p.put("api_key", "");
            p.put("model", DEF_MODEL);
            p.put("temperature", 0.7);
            p.put("max_tokens", 4000);
            p.put("timeout_sec", 180);
            JSONObject th = new JSONObject();
            th.put("type", "disabled");
            JSONObject eb = new JSONObject();
            eb.put("thinking", th);
            p.put("extra_body", eb);
            arr.put(p);
            o.put("profiles", arr);
            o.put("active_preset", PRESET_ADV);
            JSONObject au = new JSONObject();
            au.put("prompt_enabled", false);
            au.put("prefetch", 3);
            au.put("concurrency", 1);
            au.put("auto_cache", true);
            au.put("fail_hint", true);
            au.put("retries", 2);
            au.put("retry_delay", 20);
            o.put("auto", au);
            return o;
        } catch (Throwable t) {
            return new JSONObject();
        }
    }

    private static Cfg loadConfig(Activity a) {
        Cfg c = new Cfg();
        try {
            File f = new File(base(a), "ai_config.json");
            JSONObject o = f.exists() ? new JSONObject(readText(f)) : defaultConfigJson();
            JSONArray arr = o.optJSONArray("profiles");
            if (arr == null || arr.length() == 0) {
                Profile p = new Profile();
                String baseUrl = o.optString("base_url", DEF_BASE);
                p.name = baseUrl.toLowerCase(Locale.US).contains("deepseek") ? "DeepSeek" : "默认";
                p.baseUrl = baseUrl;
                p.apiKey = o.optString("api_key", "");
                p.model = o.optString("model", DEF_MODEL);
                p.temperature = o.optDouble("temperature", 0.7);
                p.maxTokens = o.optInt("max_tokens", 4000);
                p.timeoutSec = Math.max(30, o.optInt("timeout_sec", 180));
                if (p.isDeepSeek()) {
                    JSONObject th = new JSONObject();
                    th.put("type", "disabled");
                    JSONObject eb = new JSONObject();
                    eb.put("thinking", th);
                    p.extraBody = eb;
                }
                c.profiles.add(p);
                c.activeProfile = p.name;
                c.activePreset = o.optString("active_preset", PRESET_ADV);
                saveConfig(a, c);
                return c;
            }
            for (int i = 0; i < arr.length(); i++) {
                JSONObject po = arr.optJSONObject(i);
                if (po != null) {
                    c.profiles.add(profileFromJson(po));
                }
            }
            c.activeProfile = o.optString("active_profile", c.profiles.get(0).name);
            c.activePreset = o.optString("active_preset", PRESET_ADV);
            c.charsPerImage = clamp(o.optInt("chars_per_image", 600), 100, 5000);
            JSONObject au = o.optJSONObject("auto");
            if (au != null) {
                c.auto.promptEnabled = au.optBoolean("prompt_enabled", false);
                c.auto.prefetch = clamp(au.optInt("prefetch", 3), 1, 10);
                c.auto.concurrency = clamp(au.optInt("concurrency", 1), 1, 4);
                c.auto.autoCache = au.optBoolean("auto_cache", true);
                c.auto.failHint = au.optBoolean("fail_hint", true);
                c.auto.retries = clamp(au.optInt("retries", 2), 0, 5);
                c.auto.retryDelay = clamp(au.optInt("retry_delay", 20), 5, 300);
                c.auto.mode = au.optString("mode", "chapters");
                c.auto.chapterLimit = clamp(au.optInt("chapter_limit", 20000), 5000, 100000);
                c.auto.chunkSize = clamp(au.optInt("chunk_size", 2500), 1000, 5000);
                c.auto.aheadChunks = clamp(au.optInt("ahead_chunks", 1), 1, 7);
            }
            if (c.activeProfile() == null || c.activeProfile == null || c.activeProfile.length() == 0) {
                c.activeProfile = c.profiles.get(0).name;
            }
        } catch (Throwable t) {
            log(a, "loadConfig: " + t);
            Profile p = new Profile();
            p.name = "DeepSeek";
            c.profiles.add(p);
            c.activeProfile = p.name;
        }
        return c;
    }

    private static void saveConfig(Activity a, Cfg c) throws Exception {
        JSONObject o = new JSONObject();
        o.put("active_profile", c.activeProfile);
        JSONArray arr = new JSONArray();
        for (int i = 0; i < c.profiles.size(); i++) {
            arr.put(profileToJson(c.profiles.get(i)));
        }
        o.put("profiles", arr);
        o.put("active_preset", c.activePreset);
        o.put("chars_per_image", c.charsPerImage);
        JSONObject au = new JSONObject();
        au.put("prompt_enabled", c.auto.promptEnabled);
        au.put("prefetch", c.auto.prefetch);
        au.put("concurrency", c.auto.concurrency);
        au.put("auto_cache", c.auto.autoCache);
        au.put("fail_hint", c.auto.failHint);
        au.put("retries", c.auto.retries);
        au.put("retry_delay", c.auto.retryDelay);
        au.put("mode", c.auto.mode);
        au.put("chapter_limit", c.auto.chapterLimit);
        au.put("chunk_size", c.auto.chunkSize);
        au.put("ahead_chunks", c.auto.aheadChunks);
        o.put("auto", au);
        writeText(new File(base(a), "ai_config.json"), o.toString(2));
    }

    private static void manageProfiles(final Activity a, final boolean readMode) {
        post(a, new Runnable() {
            @Override
            public void run() {
                manageProfilesNow(a, readMode);
            }
        });
    }

    private static void manageProfilesNow(final Activity a, final boolean readMode) {
        dismissActiveSheet();
        final Cfg c = loadConfig(a);
        Sheet sh = new Sheet(a, "API 配置管理", "当前：" + c.activeProfile, true, readMode);
        sh.kind = "profiles";
        for (int i = 0; i < c.profiles.size(); i++) {
            final Profile p = c.profiles.get(i);
            final boolean active = p.name.equals(c.activeProfile);
            sh.row("◈", p.name, (active ? "当前 · " : "") + p.model, false,
                    new Runnable() {
                        @Override
                        public void run() {
                            profileActions(a, c, p, readMode);
                        }
                    });
        }
        sh.row("＋", "新建 API 配置", "简单填空 / 纯 JSON", true, new Runnable() {
            @Override
            public void run() {
                newProfileFlow(a, c, readMode);
            }
        });
        sh.show();
    }

    private static void profileActions(final Activity a, final Cfg c, final Profile p,
                                       final boolean readMode) {
        String[] acts = new String[]{"设为当前", "简单编辑", "JSON 编辑", "重命名", "删除"};
        new AlertDialog.Builder(a)
                .setTitle(p.name)
                .setItems(acts, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        if (which == 0) {
                            c.activeProfile = p.name;
                            try {
                                saveConfig(a, c);
                            } catch (Throwable t) {
                                showError(a, "保存失败", t);
                            }
                            toast(a, "已切换到：" + p.name);
                            manageProfiles(a, readMode);
                        } else if (which == 1) {
                            simpleProfileFlow(a, c, readMode, p);
                        } else if (which == 2) {
                            editProfileFlow(a, c, p, readMode);
                        } else if (which == 3) {
                            renameProfile(a, c, p, readMode);
                        } else if (which == 4) {
                            deleteProfile(a, c, p, readMode);
                        }
                    }
                })
                .show();
    }

    private static void renameProfile(final Activity a, final Cfg c, final Profile p,
                                      final boolean readMode) {
        final EditText et = new EditText(a);
        et.setSingleLine(true);
        et.setText(p.name);
        new AlertDialog.Builder(a)
                .setTitle("重命名 API 配置")
                .setView(et)
                .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        String n = et.getText().toString().trim();
                        if (n.length() == 0) {
                            toast(a, "名称不能为空");
                            return;
                        }
                        boolean wasActive = p.name.equals(c.activeProfile);
                        p.name = n;
                        if (wasActive) {
                            c.activeProfile = n;
                        }
                        try {
                            saveConfig(a, c);
                        } catch (Throwable t) {
                            showError(a, "保存失败", t);
                        }
                        manageProfiles(a, readMode);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static void deleteProfile(final Activity a, final Cfg c, final Profile p,
                                      final boolean readMode) {
        if (c.profiles.size() <= 1) {
            toast(a, "至少保留一个 API 配置");
            return;
        }
        new AlertDialog.Builder(a)
                .setTitle("删除 API 配置")
                .setMessage("确定删除「" + p.name + "」？")
                .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        c.profiles.remove(p);
                        if (p.name.equals(c.activeProfile)) {
                            c.activeProfile = c.profiles.get(0).name;
                        }
                        try {
                            saveConfig(a, c);
                        } catch (Throwable t) {
                            showError(a, "保存失败", t);
                        }
                        manageProfiles(a, readMode);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static void newProfileFlow(final Activity a, final Cfg c, final boolean readMode) {
        final String[] types = new String[]{ic("简单版本（填空）"), ic("纯 JSON 版本")};
        new AlertDialog.Builder(a)
                .setTitle("新建 API 配置")
                .setItems(types, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        if (which == 0) {
                            simpleProfileFlow(a, c, readMode);
                        } else {
                            String name = "配置" + (c.profiles.size() + 1);
                            Profile p = newProfile(name);
                            p.name = name;
                            editProfileFlow(a, c, p, readMode, true);
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static void simpleProfileFlow(final Activity a, final Cfg c, final boolean readMode) {
        simpleProfileFlow(a, c, readMode, null);
    }

    private static void simpleProfileFlow(final Activity a, final Cfg c, final boolean readMode,
                                          final Profile existing) {
        final float dp = a.getResources().getDisplayMetrics().density;
        LinearLayout ll = new LinearLayout(a);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setPadding((int) (16 * dp), (int) (8 * dp), (int) (16 * dp), (int) (8 * dp));

        final EditText etName = new EditText(a);
        etName.setSingleLine(true);
        etName.setText(existing == null ? ("配置" + (c.profiles.size() + 1)) : existing.name);
        ll.addView(label(a, "名称"));
        ll.addView(etName);

        final EditText etBase = new EditText(a);
        etBase.setSingleLine(true);
        etBase.setText(existing == null ? DEF_BASE : existing.baseUrl);
        ll.addView(label(a, "接口地址（Base URL，通常以 /v1 结尾）"));
        ll.addView(etBase);

        final EditText etKey = new EditText(a);
        etKey.setSingleLine(true);
        etKey.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        if (existing != null) {
            etKey.setText(existing.apiKey);
        }
        ll.addView(label(a, "API Key"));
        ll.addView(etKey);

        final EditText etModel = new EditText(a);
        etModel.setSingleLine(true);
        etModel.setText(existing == null ? DEF_MODEL : existing.model);
        android.widget.Button btnPull = new android.widget.Button(a);
        btnPull.setText("拉取模型");
        btnPull.setAllCaps(false);
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(etModel, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(btnPull);
        ll.addView(label(a, "模型"));
        ll.addView(row);
        btnPull.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                fetchModels(a, etBase.getText().toString(), etKey.getText().toString(), etModel);
            }
        });

        final EditText etTemp = new EditText(a);
        etTemp.setSingleLine(true);
        etTemp.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        etTemp.setText(existing == null ? "0.7" : String.valueOf(existing.temperature));
        ll.addView(label(a, "温度（0~2）"));
        ll.addView(etTemp);

        final EditText etMax = new EditText(a);
        etMax.setSingleLine(true);
        etMax.setInputType(InputType.TYPE_CLASS_NUMBER);
        etMax.setText(existing == null ? "4000" : String.valueOf(existing.maxTokens));
        ll.addView(label(a, "最大 tokens"));
        ll.addView(etMax);

        final EditText etTimeout = new EditText(a);
        etTimeout.setSingleLine(true);
        etTimeout.setInputType(InputType.TYPE_CLASS_NUMBER);
        etTimeout.setText(existing == null ? "180" : String.valueOf(existing.timeoutSec));
        ll.addView(label(a, "超时（秒）"));
        ll.addView(etTimeout);

        final EditText etExtra = new EditText(a);
        etExtra.setSingleLine(false);
        etExtra.setMinLines(4);
        etExtra.setGravity(Gravity.TOP | Gravity.START);
        etExtra.setTypeface(Typeface.MONOSPACE);
        etExtra.setTextSize(12);
        if (existing != null && existing.extraBody != null) {
            etExtra.setText(existing.extraBody.toString());
        } else {
            etExtra.setText("{\n  \"reasoning_effort\": \"low\"\n}");
        }
        ll.addView(label(a, "附加 JSON（可空，用于思考强度/思维链等）"));
        ll.addView(etExtra);

        ScrollView sv = new ScrollView(a);
        sv.addView(ll);
        new AlertDialog.Builder(a)
                .setTitle(existing == null ? "新建 API 配置（简单版本）" : "编辑 API 配置（简单版本）")
                .setView(sv)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        try {
                            String name = etName.getText().toString().trim();
                            String base = etBase.getText().toString().trim();
                            String model = etModel.getText().toString().trim();
                            if (name.length() == 0) {
                                toast(a, "名称不能为空");
                                return;
                            }
                            if (base.length() == 0) {
                                toast(a, "接口地址不能为空");
                                return;
                            }
                            if (model.length() == 0) {
                                toast(a, "模型不能为空");
                                return;
                            }
                            Profile np = new Profile();
                            np.name = name;
                            np.baseUrl = base;
                            np.apiKey = etKey.getText().toString().trim();
                            np.model = model;
                            try {
                                np.temperature = Double.parseDouble(etTemp.getText().toString().trim());
                            } catch (Throwable t) {
                                np.temperature = 0.7;
                            }
                            try {
                                np.maxTokens = Integer.parseInt(etMax.getText().toString().trim());
                            } catch (Throwable t) {
                                np.maxTokens = 4000;
                            }
                            try {
                                np.timeoutSec = Math.max(30, Integer.parseInt(etTimeout.getText().toString().trim()));
                            } catch (Throwable t) {
                                np.timeoutSec = 180;
                            }
                            String ex = etExtra.getText().toString().trim();
                            if (ex.length() > 0) {
                                np.extraBody = new JSONObject(ex);
                            }
                            if (existing == null) {
                                c.profiles.add(np);
                            } else {
                                existing.name = np.name;
                                existing.baseUrl = np.baseUrl;
                                existing.apiKey = np.apiKey;
                                existing.model = np.model;
                                existing.temperature = np.temperature;
                                existing.maxTokens = np.maxTokens;
                                existing.timeoutSec = np.timeoutSec;
                                existing.extraBody = np.extraBody;
                            }
                            c.activeProfile = np.name;
                            saveConfig(a, c);
                            toast(a, "已保存：" + np.name);
                        } catch (Throwable t) {
                            showError(a, "保存失败", t);
                        }
                        manageProfiles(a, readMode);
                    }
                })
                .setNegativeButton("取消", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        manageProfiles(a, readMode);
                    }
                })
                .show();
    }

    private static TextView label(Activity a, String text) {
        TextView tv = new TextView(a);
        tv.setText(text);
        tv.setTextSize(12);
        tv.setPadding(0, (int) (8 * a.getResources().getDisplayMetrics().density), 0, 0);
        return tv;
    }

    private static void fetchModels(final Activity a, final String baseUrl, final String apiKey,
                                    final EditText target) {
        final ProgressDialog pd = ProgressDialog.show(a, "", "拉取模型中…", true, false);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String u = baseUrl.trim();
                    while (u.endsWith("/")) {
                        u = u.substring(0, u.length() - 1);
                    }
                    if (!u.endsWith("/models")) {
                        u = u + "/models";
                    }
                    HttpURLConnection conn = (HttpURLConnection) new URL(u).openConnection();
                    conn.setConnectTimeout(15000);
                    conn.setReadTimeout(30000);
                    conn.setRequestMethod("GET");
                    if (apiKey.trim().length() > 0) {
                        conn.setRequestProperty("Authorization", "Bearer " + apiKey.trim());
                    }
                    conn.setRequestProperty("Accept", "application/json");
                    int code = conn.getResponseCode();
                    InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
                    String resp = readAll(is);
                    if (code < 200 || code >= 300) {
                        throw new Exception("HTTP " + code + "\n" + briefLong(resp, 500));
                    }
                    JSONObject o = new JSONObject(resp);
                    JSONArray arr = o.optJSONArray("data");
                    final java.util.ArrayList<String> ids = new java.util.ArrayList<String>();
                    if (arr != null) {
                        for (int i = 0; i < arr.length(); i++) {
                            JSONObject m = arr.optJSONObject(i);
                            if (m != null) {
                                String id = m.optString("id", "");
                                if (id.length() > 0) {
                                    ids.add(id);
                                }
                            }
                        }
                    }
                    a.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            pd.dismiss();
                            if (ids.isEmpty()) {
                                toast(a, "没有拉到模型，检查地址/Key");
                                return;
                            }
                            String[] items = ids.toArray(new String[0]);
                            new AlertDialog.Builder(a)
                                    .setTitle("选择模型")
                                    .setItems(items, new DialogInterface.OnClickListener() {
                                        @Override
                                        public void onClick(DialogInterface d, int which) {
                                            target.setText(ids.get(which));
                                        }
                                    })
                                    .show();
                        }
                    });
                } catch (final Throwable t) {
                    a.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            pd.dismiss();
                            showError(a, "拉取模型失败", t);
                        }
                    });
                }
            }
        }, "ai-models").start();
    }

    private static void editProfileFlow(Activity a, Cfg c, Profile p, boolean readMode) {
        editProfileFlow(a, c, p, readMode, false);
    }

    private static void editProfileFlow(final Activity a, final Cfg c, final Profile p,
                                        final boolean readMode, final boolean isNew) {
        String initial;
        try {
            initial = profileToJson(p).toString(2);
        } catch (Throwable t) {
            initial = "{}";
        }
        final EditText et = new EditText(a);
        et.setText(initial);
        et.setSingleLine(false);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        et.setMinLines(10);
        et.setHorizontallyScrolling(false);
        et.setGravity(Gravity.TOP | Gravity.START);
        et.setTypeface(Typeface.MONOSPACE);
        et.setTextSize(12);
        ScrollView sv = new ScrollView(a);
        int h = (int) (a.getResources().getDisplayMetrics().density * 380);
        sv.addView(et, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h));
        AlertDialog.Builder b = new AlertDialog.Builder(a)
                .setTitle(isNew ? "新建 API 配置" : "编辑 API 配置")
                .setView(sv)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dlg, int which) {
                        try {
                            JSONObject o = new JSONObject(et.getText().toString());
                            Profile np = profileFromJson(o);
                            if (np.name.trim().length() == 0) {
                                throw new Exception("name 不能为空");
                            }
                            if (isNew) {
                                c.profiles.add(np);
                            } else {
                                p.name = np.name;
                                p.baseUrl = np.baseUrl;
                                p.apiKey = np.apiKey;
                                p.model = np.model;
                                p.temperature = np.temperature;
                                p.maxTokens = np.maxTokens;
                                p.timeoutSec = np.timeoutSec;
                                p.extraBody = np.extraBody;
                            }
                            c.activeProfile = np.name;
                            saveConfig(a, c);
                            toast(a, "已保存：" + np.name);
                        } catch (Throwable t) {
                            showError(a, "保存失败", t);
                        }
                        manageProfiles(a, readMode);
                    }
                })
                .setNegativeButton("取消", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dlg, int which) {
                        manageProfiles(a, readMode);
                    }
                });
        if (!isNew && c.profiles.size() > 1) {
            b.setNeutralButton("删除", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface dlg, int which) {
                    try {
                        c.profiles.remove(p);
                        if (p.name.equals(c.activeProfile)) {
                            c.activeProfile = c.profiles.get(0).name;
                        }
                        saveConfig(a, c);
                        toast(a, "已删除");
                    } catch (Throwable t) {
                        showError(a, "删除失败", t);
                    }
                    reopen(a, readMode);
                }
            });
        }
        b.show();
    }

    // ================= 预设 =================

    private static final class Preset {
        String name = "";
        String type = "advanced";
        String body = "";
        String system = "";
        String user = "";
        File file;
    }

    private static void ensureDefaults(Activity a) throws Exception {
        File pd = presetsDir(a);
        File adv = new File(pd, PRESET_ADV);
        if (!adv.exists()) {
            writeText(adv, defaultAdvanced());
        }
        File simple = new File(pd, PRESET_SIMPLE);
        if (!simple.exists()) {
            writeText(simple, defaultSimple());
        } else {
            try {
                String cur = readText(simple).trim();
                if (cur.equals(oldDefaultSimple().trim())) {
                    writeText(simple, defaultSimple());
                }
            } catch (Throwable ignored) {
            }
        }
        File cfg = new File(base(a), "ai_config.json");
        if (!cfg.exists()) {
            writeText(cfg, defaultConfigJson().toString(2));
        }
    }

    private static String defaultAdvanced() {
        try {
            String sys = "你是小说配图助手。用户会给你一段小说正文。\n"
                    + "请找出 1~3 个最适合配图的位置，只输出下面这种格式，不要输出任何解释、编号或多余文字：\n"
                    + "<local_img>\n锚点 | 生图提示词\n</local_img>\n"
                    + "锚点：必须从原文中逐字复制、紧挨在插图位置之前的一段连续文字，长度 30~50 个汉字，并且在全章中只出现一次。\n"
                    + "生图提示词：英文 danbooru 风格 tag，用英文逗号分隔，包含人物外貌、服装、动作、场景、光线、构图。";
            return buildPresetJson(sys);
        } catch (Throwable t) {
            return "[]";
        }
    }

    private static String buildPresetJson(String sys) {
        try {
            JSONArray arr = new JSONArray();
            JSONObject s = new JSONObject();
            s.put("role", "system");
            s.put("content", sys);
            JSONObject u = new JSONObject();
            u.put("role", "user");
            u.put("content", "$1");
            arr.put(s);
            arr.put(u);
            return arr.toString(2);
        } catch (Throwable t) {
            return "[]";
        }
    }

    private static String defaultSimple() {
        return "---SYSTEM---\n"
                + "你是小说配图助手。只输出 <local_img>锚点 | 生图提示词</local_img> 格式；"
                + "锚点必须是从原文里逐字复制、长度 30~50 个字且全章唯一的连续文字；"
                + "每章 1~3 处；不要输出任何解释和思考内容。\n"
                + "$2\n"
                + "输出示例：\n"
                + "<local_img>\n"
                + "原文位置锚点文本 | 生图提示词\n"
                + "</local_img>\n\n"
                + "---USER---\n"
                + "为下面的小说正文选择 1~3 个适合配插图的位置，并给出英文生图提示词。\n\n"
                + "小说章节开始：";
    }

    private static String oldDefaultSimple() {
        return "---SYSTEM---\n"
                + "你是小说配图助手。只输出 <local_img>锚点 | 生图提示词</local_img> 格式；"
                + "锚点必须是从原文里逐字复制、紧挨在插图位置之前、长度 30~50 个汉字且全章唯一的连续文字；"
                + "每章 1~3 处；不要输出任何解释。\n"
                + "---USER---\n"
                + "为下面的小说正文选择 1~3 个适合配插图的位置，并给出英文生图提示词。\n";
    }

    private static List<File> listPresets(Activity a) {
        List<File> out = new ArrayList<File>();
        File[] fs = presetsDir(a).listFiles();
        if (fs == null) {
            return out;
        }
        for (int i = 0; i < fs.length; i++) {
            String n = fs[i].getName();
            if (fs[i].isFile() && (n.endsWith(".txt") || n.endsWith(".simple"))) {
                out.add(fs[i]);
            }
        }
        Collections.sort(out, new Comparator<File>() {
            @Override
            public int compare(File x, File y) {
                return x.getName().compareTo(y.getName());
            }
        });
        return out;
    }

    private static Preset loadActivePreset(Activity a, Cfg cfg) throws Exception {
        ensureDefaults(a);
        File f = new File(presetsDir(a), cfg.activePreset);
        if (!f.exists()) {
            List<File> all = listPresets(a);
            if (all.isEmpty()) {
                throw new Exception("没有预设文件");
            }
            f = all.get(0);
        }
        Preset p = new Preset();
        p.file = f;
        p.name = f.getName();
        if (f.getName().endsWith(".simple")) {
            p.type = "simple";
            String s = readText(f);
            int i1 = s.indexOf("---SYSTEM---");
            int i2 = s.indexOf("---USER---");
            if (i1 >= 0 && i2 > i1) {
                p.system = s.substring(i1 + 12, i2).trim();
                p.user = s.substring(i2 + 10).trim();
            } else {
                p.system = "";
                p.user = s.trim();
            }
        } else {
            p.type = "advanced";
            p.body = readText(f);
        }
        return p;
    }

    private static void managePresets(final Activity a, final boolean readMode) {
        final Cfg c = loadConfig(a);
        final List<File> files = listPresets(a);
        String[] items = new String[files.size() + 2];
        for (int i = 0; i < files.size(); i++) {
            String n = files.get(i).getName();
            items[i] = (n.equals(c.activePreset) ? "● " : "○ ") + n;
        }
        items[items.length - 2] = "＋ 新建预设";
        items[items.length - 1] = "配图数量设定：每 " + c.charsPerImage + " 字一张";
        AlertDialog d = new AlertDialog.Builder(a)
                .setTitle("预设")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dlg, int which) {
                        try {
                            if (which == files.size()) {
                                new AlertDialog.Builder(a)
                                        .setTitle("新建预设")
                                        .setItems(new String[]{"高级预设（JSON messages）",
                                                "简单预设（SYSTEM + USER）"},
                                                new DialogInterface.OnClickListener() {
                                                    @Override
                                                    public void onClick(DialogInterface dd, int w) {
                                                        try {
                                                            newPreset(a, c, readMode, w == 0);
                                                        } catch (Throwable t) {
                                                            showError(a, "新建失败", t);
                                                        }
                                                    }
                                                })
                                        .setNegativeButton("取消", null)
                                        .show();
                                return;
                            }
                            if (which == files.size() + 1) {
                                presetCharsDialog(a, c, readMode);
                                return;
                            }
                            File f = files.get(which);
                            editPresetFile(a, c, f, readMode);
                        } catch (Throwable t) {
                            showError(a, "操作失败", t);
                        }
                    }
                })
                .setNegativeButton("返回", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dlg, int which) {
                        reopen(a, readMode);
                    }
                })
                .show();
        d.getListView().setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> parent, View view, int position, long id) {
                if (position < files.size()) {
                    presetActions(a, c, files.get(position), readMode);
                    return true;
                }
                return false;
            }
        });
    }

    private static void presetCharsDialog(final Activity a, final Cfg c, final boolean readMode) {
        final EditText et = new EditText(a);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setText(String.valueOf(c.charsPerImage));
        et.setSelection(et.getText().length());
        new AlertDialog.Builder(a)
                .setTitle("配图数量设定")
                .setMessage("$WC：本次发送的章节/块字数（自动）\n"
                        + "$amount：配图数量 = $WC ÷ 每张图字数，向下取整，最少 1\n\n"
                        + "每张图字数（100~5000，默认 600）：")
                .setView(et)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        try {
                            int v = Integer.parseInt(et.getText().toString().trim());
                            c.charsPerImage = clamp(v, 100, 5000);
                            saveConfig(a, c);
                            toast(a, "已保存：每 " + c.charsPerImage + " 字一张图");
                        } catch (Throwable t) {
                            toast(a, "请输入数字");
                        }
                        managePresets(a, readMode);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static void newPreset(Activity a, Cfg c, boolean readMode, boolean advanced) throws Exception {
        String base = advanced ? "新预设" : "新简单预设";
        File f = new File(presetsDir(a), base + "-" + System.currentTimeMillis() % 100000 + (advanced ? ".txt" : ".simple"));
        int n = 1;
        while (f.exists()) {
            f = new File(presetsDir(a), base + "-" + (n++) + (advanced ? ".txt" : ".simple"));
        }
        writeText(f, advanced ? defaultAdvanced() : defaultSimple());
        c.activePreset = f.getName();
        saveConfig(a, c);
        editPresetFile(a, c, f, readMode);
    }

    private static void presetActions(final Activity a, final Cfg c, final File f, final boolean readMode) {
        String[] acts = new String[]{"设为当前", "编辑", "重命名", "复制", "删除"};
        new AlertDialog.Builder(a)
                .setTitle(f.getName())
                .setItems(acts, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dlg, int which) {
                        try {
                            switch (which) {
                                case 0:
                                    c.activePreset = f.getName();
                                    saveConfig(a, c);
                                    toast(a, "已选择：" + f.getName());
                                    reopen(a, readMode);
                                    break;
                                case 1:
                                    editPresetFile(a, c, f, readMode);
                                    break;
                                case 2:
                                    renamePreset(a, c, f, readMode);
                                    break;
                                case 3:
                                    copyPreset(a, c, f, readMode);
                                    break;
                                case 4:
                                    deletePreset(a, c, f, readMode);
                                    break;
                                default:
                                    break;
                            }
                        } catch (Throwable t) {
                            showError(a, "操作失败", t);
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static void editPresetFile(final Activity a, final Cfg c, final File f, final boolean readMode) {
        String text;
        try {
            text = readText(f);
        } catch (Throwable t) {
            showError(a, "读取失败", t);
            return;
        }
        editDialog(a, "编辑：" + f.getName(), text, readMode, new TextCallback() {
            @Override
            public void onText(String s) {
                try {
                    writeText(f, s);
                    toast(a, "已保存：" + f.getName());
                } catch (Throwable t) {
                    showError(a, "保存失败", t);
                }
            }
        });
    }

    private static void renamePreset(final Activity a, final Cfg c, final File f, final boolean readMode) {
        String name = f.getName();
        int dot = name.lastIndexOf('.');
        String baseName = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : ".txt";
        final EditText et = new EditText(a);
        et.setSingleLine(true);
        et.setText(baseName);
        new AlertDialog.Builder(a)
                .setTitle("重命名")
                .setView(et)
                .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dlg, int which) {
                        try {
                            String nn = et.getText().toString().trim();
                            if (nn.length() == 0) {
                                toast(a, "名字不能为空");
                                return;
                            }
                            File nf = new File(f.getParentFile(), nn + ext);
                            if (nf.exists()) {
                                toast(a, "同名文件已存在");
                                return;
                            }
                            if (!f.renameTo(nf)) {
                                throw new Exception("重命名失败");
                            }
                            if (c.activePreset.equals(f.getName())) {
                                c.activePreset = nf.getName();
                                saveConfig(a, c);
                            }
                            toast(a, "已重命名");
                        } catch (Throwable t) {
                            showError(a, "重命名失败", t);
                        }
                        reopen(a, readMode);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static void copyPreset(Activity a, Cfg c, File f, boolean readMode) {
        try {
            String name = f.getName();
            int dot = name.lastIndexOf('.');
            String baseName = dot > 0 ? name.substring(0, dot) : name;
            String ext = dot > 0 ? name.substring(dot) : ".txt";
            File nf = new File(f.getParentFile(), baseName + "-副本" + ext);
            int n = 2;
            while (nf.exists()) {
                nf = new File(f.getParentFile(), baseName + "-副本" + (n++) + ext);
            }
            writeText(nf, readText(f));
            toast(a, "已复制：" + nf.getName());
        } catch (Throwable t) {
            showError(a, "复制失败", t);
        }
        reopen(a, readMode);
    }

    private static void deletePreset(final Activity a, final Cfg c, final File f, final boolean readMode) {
        if (listPresets(a).size() <= 1) {
            toast(a, "至少保留一个预设");
            reopen(a, readMode);
            return;
        }
        new AlertDialog.Builder(a)
                .setTitle("删除预设")
                .setMessage("确定删除「" + f.getName() + "」？")
                .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dlg, int which) {
                        try {
                            String n = f.getName();
                            f.delete();
                            if (c.activePreset.equals(n)) {
                                List<File> all = listPresets(a);
                                c.activePreset = all.isEmpty() ? PRESET_ADV : all.get(0).getName();
                                saveConfig(a, c);
                            }
                            toast(a, "已删除");
                        } catch (Throwable t) {
                            showError(a, "删除失败", t);
                        }
                        reopen(a, readMode);
                    }
                })
                .setNegativeButton("取消", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dlg, int which) {
                        reopen(a, readMode);
                    }
                })
                .show();
    }

    // ================= 消息组装 =================

    private static String presetVars(String text, int wc, int divisor) {
        if (text == null || text.length() == 0) {
            return text;
        }
        if (text.indexOf("$WC") < 0 && text.indexOf("$amount") < 0) {
            return text;
        }
        int d = Math.max(1, divisor);
        int amount = Math.max(1, wc / d);
        text = text.replace("$WC", String.valueOf(wc));
        text = text.replace("$amount", String.valueOf(amount));
        return text;
    }

    private static JSONArray buildMessages(Preset p, String source, Map<String, String> binds,
                                           int charsPerImage) throws Exception {
        int wc = source == null ? 0 : source.length();
        JSONArray out = new JSONArray();
        if ("simple".equals(p.type)) {
            Expanded es = expand(presetVars(p.system, wc, charsPerImage), source, binds);
            if (es.text.trim().length() > 0) {
                JSONObject m = new JSONObject();
                m.put("role", "system");
                m.put("content", es.text);
                out.put(m);
            }
            Expanded eu = expand(presetVars(p.user, wc, charsPerImage), source, binds);
            String u = eu.text;
            if (!eu.used1) {
                u = u + "\n\n" + source;
            }
            JSONObject m = new JSONObject();
            m.put("role", "user");
            m.put("content", u);
            out.put(m);
            return out;
        }
        JSONArray arr = new JSONArray(p.body);
        boolean used = false;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject raw = arr.optJSONObject(i);
            if (raw == null) {
                throw new Exception("高级预设第 " + (i + 1) + " 条不是对象");
            }
            String role = raw.optString("role", "").trim();
            if (!"system".equals(role) && !"user".equals(role) && !"assistant".equals(role)) {
                throw new Exception("高级预设第 " + (i + 1) + " 条 role 非法：「" + role + "」");
            }
            if (!raw.has("content")) {
                throw new Exception("高级预设第 " + (i + 1) + " 条缺少 content");
            }
            Expanded e = expand(presetVars(raw.optString("content", ""), wc, charsPerImage), source, binds);
            used |= e.used1;
            JSONObject m = new JSONObject();
            m.put("role", role);
            m.put("content", e.text);
            out.put(m);
        }
        if (!used) {
            int idx = -1;
            for (int i = out.length() - 1; i >= 0; i--) {
                if ("user".equals(out.optJSONObject(i).optString("role"))) {
                    idx = i;
                    break;
                }
            }
            if (idx < 0) {
                throw new Exception("高级预设里没有 user 消息，$1 也没出现");
            }
            JSONObject m = out.getJSONObject(idx);
            m.put("content", m.optString("content", "") + "\n\n" + source);
        }
        return out;
    }

    private static final class Expanded {
        String text = "";
        boolean used1;
    }

    /** 一次扫描替换 $1=正文、$N=本书设定；替换结果不会被再次扫描。 */
    private static Expanded expand(String template, String source, Map<String, String> binds) {
        Expanded e = new Expanded();
        if (template == null) {
            return e;
        }
        Matcher m = P_VAR.matcher(template);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String k = m.group(1);
            if ("1".equals(k)) {
                m.appendReplacement(sb, Matcher.quoteReplacement(source));
                e.used1 = true;
            } else {
                String v = binds == null ? null : binds.get(k);
                m.appendReplacement(sb, Matcher.quoteReplacement(v != null ? v : m.group(0)));
            }
        }
        m.appendTail(sb);
        e.text = sb.toString();
        return e;
    }

    private static Map<String, String> loadBindings(Activity a, Object book) {
        Map<String, String> m = new LinkedHashMap<String, String>();
        try {
            File f = bindingsFile(a, book);
            if (f.exists()) {
                return parseBindings(readText(f));
            }
        } catch (Throwable t) {
            log(a, "loadBindings: " + t);
        }
        return m;
    }

    private static Map<String, String> parseBindings(String text) {
        Map<String, String> m = new LinkedHashMap<String, String>();
        if (text == null) {
            return m;
        }
        Matcher mt = Pattern.compile("\\$(\\d+)\\s*=\\s*\\{([\\s\\S]*?)\\}").matcher(text);
        while (mt.find()) {
            String k = mt.group(1);
            if ("1".equals(k)) {
                continue;
            }
            m.put(k, mt.group(2).trim());
        }
        return m;
    }

    private static File bindingsFile(Activity a, Object book) throws Exception {
        String folder = (String) book.getClass().getMethod("getFolderName").invoke(book);
        File base = (File) Class.forName("uh.d").getField("b").get(null);
        File dir = new File(new File(base, "book_cache"), folder);
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return new File(dir, "ai_bindings.txt");
    }

    private static void manageBindings(final Activity a, final boolean readMode) {
        try {
            final Info info = loadInfo();
            if (info == null) {
                toast(a, "请先打开一章");
                reopen(a, readMode);
                return;
            }
            final File f = bindingsFile(a, info.book);
            String text = f.exists() ? readText(f) : "";
            editDialog(a, "本书设定：$2={…}，值可多行；$1 保留给正文", text, readMode,
                    new TextCallback() {
                        @Override
                        public void onText(String s) {
                            try {
                                if (s.contains("$1")) {
                                    toast(a, "$1 保留给正文，含 $1 的行会被忽略");
                                }
                                writeText(f, s);
                                toast(a, "已保存本书设定");
                            } catch (Throwable t) {
                                showError(a, "保存失败", t);
                            }
                        }
                    });
        } catch (Throwable t) {
            showError(a, "打开本书设定失败", t);
        }
    }

    private static String buildBody(Profile pf, JSONArray messages) throws Exception {
        JSONObject o = new JSONObject();
        o.put("model", pf.model);
        o.put("messages", messages);
        o.put("temperature", pf.temperature);
        if (pf.maxTokens > 0) {
            o.put("max_tokens", pf.maxTokens);
        }
        o.put("stream", false);
        if (pf.extraBody != null) {
            Iterator<String> it = pf.extraBody.keys();
            while (it.hasNext()) {
                String k = it.next();
                o.put(k, pf.extraBody.get(k));
            }
        }
        return o.toString();
    }

    private static String readableMessages(JSONArray messages) throws Exception {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < messages.length(); i++) {
            JSONObject m = messages.getJSONObject(i);
            sb.append("===== [").append(i).append("] ").append(m.optString("role")).append(" =====\n");
            sb.append(m.optString("content")).append("\n\n");
        }
        return sb.toString();
    }

    // ================= HTTP =================

    private static String post(Profile pf, String body) throws Exception {
        String url = pf.baseUrl.trim();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        if (!url.endsWith("/chat/completions")) {
            url = url + "/chat/completions";
        }
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(30000);
        conn.setReadTimeout(Math.max(30, pf.timeoutSec) * 1000);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        conn.setRequestProperty("Accept", "application/json");
        conn.setRequestProperty("Authorization", "Bearer " + pf.apiKey);
        byte[] bytes = body.getBytes("UTF-8");
        conn.setFixedLengthStreamingMode(bytes.length);
        OutputStream os = conn.getOutputStream();
        try {
            os.write(bytes);
        } finally {
            os.close();
        }
        int code = conn.getResponseCode();
        InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
        String resp = readAll(is);
        if (code < 200 || code >= 300) {
            throw new Exception("HTTP " + code + "\n" + briefLong(resp, 1500));
        }
        return resp;
    }

    private static String extractContent(String resp) throws Exception {
        JSONObject o = new JSONObject(resp);
        if (o.has("error") && !o.isNull("error")) {
            throw new Exception("接口返回错误：" + o.opt("error"));
        }
        JSONArray choices = o.optJSONArray("choices");
        if (choices == null || choices.length() == 0) {
            throw new Exception("返回里没有 choices：\n" + briefLong(resp, 800));
        }
        JSONObject choice = choices.optJSONObject(0);
        if (choice == null) {
            throw new Exception("choices[0] 不是对象：\n" + briefLong(resp, 800));
        }
        JSONObject msg = choice.optJSONObject("message");
        if (msg == null) {
            String t = choice.optString("text", "");
            if (t.length() > 0) {
                return t;
            }
            throw new Exception("返回里没有 message/text：\n" + briefLong(resp, 1000));
        }
        String c = msg.optString("content", "");
        if (c.length() == 0) {
            Object raw = msg.opt("content");
            if (raw instanceof JSONArray) {
                StringBuilder sb = new StringBuilder();
                JSONArray arr = (JSONArray) raw;
                for (int i = 0; i < arr.length(); i++) {
                    Object part = arr.opt(i);
                    if (part instanceof JSONObject) {
                        sb.append(((JSONObject) part).optString("text", ""));
                    }
                }
                c = sb.toString();
            }
        }
        if (c.length() == 0) {
            String reason = msg.optString("reasoning_content", "");
            if (reason.length() > 0) {
                throw new Exception("模型只返回了 reasoning_content（思考过程），最终 content 为空。\n"
                        + "建议换成非推理模型，或在 API 配置的 extra_body 里关闭 thinking。\n\nreasoning 片段：\n"
                        + briefLong(reason, 600));
            }
            throw new Exception("模型返回的 content 为空。\n原始返回：\n" + briefLong(resp, 1500));
        }
        return c;
    }

    private static String readAll(InputStream is) throws Exception {
        if (is == null) {
            return "";
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        try {
            while ((n = is.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
        } finally {
            is.close();
        }
        return new String(bos.toByteArray(), "UTF-8");
    }

    // ================= 生图（HexAnima 8081） =================

    private static long lastCardClick = 0L;
    private static String lastImageTapSrc = "";
    private static long lastImageTapAt = 0L;

    private static final class ImageCfg {
        String provider = "hex";
        String base = "http://127.0.0.1:8081";
        String token = "";
        String loraBase = "http://127.0.0.1:8082";
        String mode = "minimal";
        String negative = "worst quality, low quality, bad anatomy";
        int steps = 6;
        double cfg = 1.0;
        int width = 1024;
        int height = 640;
        String sampler = "euler";
        String scheduler = "sgm_uniform";
        String loras = "";
        String loraNames = "";
        String aspect = "";
        int timeoutSec = 80;
        String remoteConfig = "";
        int displayMode = 1;
        boolean autoEnabled = false;
        String autoScope = "images";
        int autoAhead = 3;
        int intervalMs = 5000;
        boolean cleanEnabled = true;
        int cleanLimit = 500;
    }

    private static String providerKey(String p) {
        if ("localdream".equals(p)) {
            return "localdream";
        }
        if ("nightmare".equals(p)) {
            return "nightmare";
        }
        if ("turnipdream".equals(p)) {
            return "turnipdream";
        }
        if ("remote".equals(p) || "custom".equals(p)) {
            return "remote";
        }
        return "hex";
    }

    private static void fillProvider(ImageCfg c, JSONObject sec) {
        if (sec == null) {
            return;
        }
        c.base = sec.optString("base_url", c.base);
        c.token = sec.optString("token", c.token);
        c.loraBase = sec.optString("lora_base", c.loraBase);
        c.loras = sec.optString("loras", c.loras);
        c.loraNames = sec.optString("lora_names", c.loraNames);
        c.mode = sec.optString("mode", c.mode);
        c.negative = sec.optString("negative", c.negative);
        c.steps = sec.optInt("steps", c.steps);
        c.cfg = sec.optDouble("cfg", c.cfg);
        c.width = sec.optInt("width", c.width);
        c.height = sec.optInt("height", c.height);
        c.sampler = sec.optString("sampler", c.sampler);
        c.scheduler = sec.optString("scheduler", c.scheduler);
        c.aspect = sec.optString("aspect", c.aspect);
        c.timeoutSec = sec.optInt("timeout_sec", c.timeoutSec);
        c.remoteConfig = sec.optString("config", c.remoteConfig);
    }

    private static ImageCfg loadImageCfg(Activity a) {
        ImageCfg c = new ImageCfg();
        try {
            File f = new File(base(a), "ai_image.json");
            if (!f.exists()) {
                saveImageCfg(a, c);
                return c;
            }
            JSONObject o = new JSONObject(readText(f));
            c.provider = o.optString("provider", "hex");
            String key = providerKey(c.provider);
            JSONObject sec = o.optJSONObject(key);
            if (sec == null && "hex".equals(key)) {
                sec = o.optJSONObject("hex");
            }
            fillProvider(c, sec);
            if ("turnipdream".equals(key) && sec == null) {
                c.base = "http://127.0.0.1:8081";
                c.loraBase = "http://127.0.0.1:8082";
                c.steps = 20;
                c.cfg = 7.5;
                c.scheduler = "dpm";
                c.negative = "lowres, bad anatomy, worst quality, low quality";
                c.width = 1024;
                c.height = 1024;
                c.loraNames = "";
            } else if ("nightmare".equals(key) && sec == null) {
                c.base = "http://127.0.0.1:8820";
                c.token = "";
                c.steps = 20;
                c.cfg = 7.5;
                c.sampler = "DPM++ 2M";
                c.negative = "lowres, bad anatomy, worst quality, low quality";
                c.width = 1024;
                c.height = 1024;
            } else if ("localdream".equals(key) && sec == null) {
                c.steps = 20;
                c.cfg = 7.5;
                c.scheduler = "dpm";
                c.sampler = "dpm";
                c.aspect = "";
            } else if ("localdream".equals(key)
                    && ("sgm_uniform".equals(c.scheduler) || c.scheduler.length() == 0)) {
                c.scheduler = "dpm";
                if (c.steps < 10 && c.cfg <= 1.5) {
                    c.steps = 20;
                    c.cfg = 7.5;
                }
            }
            JSONObject au = o.optJSONObject("auto");
            if (au != null) {
                c.autoEnabled = au.optBoolean("enabled", false);
                c.autoScope = au.optString("scope", "images");
                c.autoAhead = au.optInt("ahead", 3);
                c.intervalMs = au.optInt("interval_ms", 5000);
            }
            JSONObject cl = o.optJSONObject("cleanup");
            if (cl != null) {
                c.cleanEnabled = cl.optBoolean("enabled", true);
                c.cleanLimit = clamp(cl.optInt("limit", 500), 20, 5000);
            }
            JSONObject dp = o.optJSONObject("display");
            if (dp != null) {
                c.displayMode = dp.optInt("mode", 1);
            } else if (sec != null) {
                c.displayMode = sec.optInt("display_mode", 1);
            }
        } catch (Throwable t) {
            log(a, "loadImageCfg: " + t);
        }
        return c;
    }

    private static void saveImageCfg(Activity a, ImageCfg c) throws Exception {
        File f = new File(base(a), "ai_image.json");
        JSONObject o = f.exists() ? new JSONObject(readText(f)) : new JSONObject();
        o.put("provider", c.provider);
        JSONObject sec = new JSONObject();
        sec.put("base_url", c.base);
        sec.put("token", c.token);
        sec.put("lora_base", c.loraBase);
        sec.put("loras", c.loras);
        sec.put("lora_names", c.loraNames);
        sec.put("mode", c.mode);
        sec.put("negative", c.negative);
        sec.put("steps", c.steps);
        sec.put("cfg", c.cfg);
        sec.put("width", c.width);
        sec.put("height", c.height);
        sec.put("sampler", c.sampler);
        sec.put("scheduler", c.scheduler);
        sec.put("aspect", c.aspect);
        sec.put("timeout_sec", c.timeoutSec);
        sec.put("config", c.remoteConfig);
        o.put(providerKey(c.provider), sec);
        JSONObject au = new JSONObject();
        au.put("enabled", c.autoEnabled);
        au.put("scope", c.autoScope);
        au.put("ahead", c.autoAhead);
        au.put("interval_ms", c.intervalMs);
        o.put("auto", au);
        JSONObject dp = new JSONObject();
        dp.put("mode", c.displayMode);
        o.put("display", dp);
        JSONObject cl = new JSONObject();
        cl.put("enabled", c.cleanEnabled);
        cl.put("limit", c.cleanLimit);
        o.put("cleanup", cl);
        writeText(f, o.toString(2));
    }

    private static JSONObject turnipApplyLora(ImageCfg c) throws Exception {
        String base = c.loraBase == null ? "" : c.loraBase.trim();
        if (base.length() == 0) {
            base = "http://127.0.0.1:8082";
        }
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        JSONObject body = new JSONObject();
        JSONArray arr = new JSONArray();
        String[] parts = c.loraNames.split(",");
        for (int i = 0; i < parts.length; i++) {
            String n = parts[i].trim();
            if (n.length() == 0) {
                continue;
            }
            String name = n;
            double strength = 1.0;
            int at = n.lastIndexOf('@');
            if (at > 0) {
                try {
                    strength = Double.parseDouble(n.substring(at + 1).trim());
                    name = n.substring(0, at).trim();
                } catch (Throwable ignored) {
                }
            }
            if (name.length() > 0) {
                JSONObject o = new JSONObject();
                o.put("name", name);
                o.put("strength", strength);
                arr.put(o);
            }
        }
        body.put("loras", arr);
        JSONObject resp = turnipPostJson(base + "/lora", body, c.timeoutSec);
        return resp;
    }

    private static JSONObject turnipPostJson(String url, JSONObject body, int timeoutSec) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(Math.max(60, timeoutSec) * 1000);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        byte[] b = body.toString().getBytes("UTF-8");
        conn.setFixedLengthStreamingMode(b.length);
        OutputStream os = conn.getOutputStream();
        try {
            os.write(b);
        } finally {
            os.close();
        }
        int code = conn.getResponseCode();
        InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
        String resp = readAll(is);
        if (code < 200 || code >= 300) {
            throw new Exception("TurnipDream LoRA HTTP " + code + "\n" + briefLong(resp, 600));
        }
        return new JSONObject(resp);
    }

    private static ImgResult nightmareGenerate(Activity a, ImageCfg c, String prompt) throws Exception {
        String base = c.base == null ? "" : c.base.trim();
        if (base.length() == 0) {
            throw new Exception("Nightmare 地址为空");
        }
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        String url = base + "/sdapi/v1/txt2img";
        JSONObject body = new JSONObject();
        body.put("prompt", prompt);
        body.put("negative_prompt", c.negative == null ? "" : c.negative);
        body.put("steps", c.steps);
        body.put("cfg_scale", c.cfg);
        body.put("width", c.width);
        body.put("height", c.height);
        body.put("sampler_name", c.sampler);
        body.put("batch_size", 1);
        if (c.loras != null && c.loras.trim().length() > 0) {
            return nightmareRun(c, base, prompt);
        }
        if (c.scheduler != null && c.scheduler.length() > 0) {
            body.put("scheduler", c.scheduler);
        }
        String resp = null;
        String auth = c.token == null ? "" : c.token.trim();
        if (auth.length() > 0) {
            resp = nightmarePost(url, body, "Bearer " + auth, c.timeoutSec);
        }
        if (resp == null) {
            resp = nightmarePost(url, body, null, c.timeoutSec);
        }
        JSONObject o = new JSONObject(resp);
        JSONArray arr = o.optJSONArray("images");
        if (arr == null || arr.length() == 0) {
            throw new Exception("Nightmare 没有返回图片");
        }
        byte[] raw = Base64.decode(arr.optString(0), Base64.DEFAULT);
        ImgResult r = new ImgResult();
        r.png = raw;
        r.width = c.width;
        r.height = c.height;
        return r;
    }

    private static ImgResult nightmareRun(ImageCfg c, String base, String prompt) throws Exception {
        JSONObject body = new JSONObject();
        body.put("flow", "txt2img");
        body.put("prompt", prompt);
        body.put("negative", c.negative == null ? "" : c.negative);
        body.put("steps", c.steps);
        body.put("cfg", c.cfg);
        body.put("width", c.width);
        body.put("height", c.height);
        body.put("scheduler", nightmareSchedulerValue(c));
        if (c.loras != null && c.loras.trim().length() > 0) {
            body.put("loras", c.loras.trim());
        }
        String token = c.token == null ? "" : c.token.trim();
        String auth = token.length() == 0 ? null : ("Bearer " + token);
        String resp;
        try {
            resp = nightmarePost(base + "/run", body, auth, c.timeoutSec);
        } catch (Exception e) {
            String msg = shortMsg(e);
            if (msg.contains("scheduler") && body.has("scheduler")) {
                body.remove("scheduler");
                resp = nightmarePost(base + "/run", body, auth, c.timeoutSec);
            } else {
                throw e;
            }
        }
        JSONObject o = new JSONObject(resp);
        JSONArray results = o.optJSONArray("results");
        if (results == null || results.length() == 0) {
            throw new Exception("Nightmare /run 没有返回结果");
        }
        JSONObject r0 = results.optJSONObject(0);
        String path = r0 == null ? "" : r0.optString("url", "");
        if (path.length() == 0) {
            throw new Exception("Nightmare /run 结果没有 url");
        }
        if (path.startsWith("/")) {
            path = base + path;
        }
        byte[] png = nightmareGetBytes(path, auth, c.timeoutSec);
        ImgResult r = new ImgResult();
        r.png = png;
        r.width = c.width;
        r.height = c.height;
        return r;
    }

    private static String nightmareSamplerBase(String s) {
        if (s == null) {
            return "euler";
        }
        String v = s.trim();
        if ("Euler".equalsIgnoreCase(v)) return "euler";
        if ("Euler A".equalsIgnoreCase(v)) return "euler_a";
        if (v.startsWith("Heun")) return "heun";
        if ("DPM++ 2M".equalsIgnoreCase(v)) return "dpm++2m";
        if ("DPM++ 2M SDE".equalsIgnoreCase(v)) return "dpm++2m_sde";
        if ("ER-SDE".equalsIgnoreCase(v)) return "er_sde";
        if ("Res Multistep".equalsIgnoreCase(v)) return "res_multistep";
        if ("iPNDM".equalsIgnoreCase(v)) return "ipndm";
        if ("LCM".equalsIgnoreCase(v)) return "lcm";
        return "euler";
    }

    private static String nightmareScheduleSuffix(String s) {
        if (s == null) return "";
        String v = s.trim();
        if ("Karras".equalsIgnoreCase(v)) return "_karras";
        if ("Exponential".equalsIgnoreCase(v)) return "_exponential";
        if ("SGM Uniform".equalsIgnoreCase(v)) return "_sgm_uniform";
        if ("Bong Tangent".equalsIgnoreCase(v)) return "_bong_tangent";
        if ("Simple".equalsIgnoreCase(v) || "简单".equals(v)) return "_simple";
        if ("Beta".equalsIgnoreCase(v)) return "_beta";
        if ("Linear Quadratic".equalsIgnoreCase(v) || "线性二次".equals(v)) return "_linear_quadratic";
        if ("Beta57".equalsIgnoreCase(v)) return "_beta57";
        if ("Radiance Shift".equalsIgnoreCase(v)) return "_radiance_shift";
        return "";
    }

    private static String nightmareSchedulerValue(ImageCfg c) {
        String base = nightmareSamplerBase(c.sampler);
        String suffix = nightmareScheduleSuffix(c.scheduler);
        if ("lcm".equals(base)) {
            suffix = "";
        }
        return base + suffix;
    }

    private static byte[] nightmareGetBytes(String url, String auth, int timeoutSec) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(Math.max(60, timeoutSec) * 1000);
        conn.setRequestMethod("GET");
        if (auth != null) {
            conn.setRequestProperty("Authorization", auth);
        }
        int code = conn.getResponseCode();
        InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
        if (code < 200 || code >= 300) {
            throw new Exception("下载结果失败 HTTP " + code + "\n" + briefLong(readAll(is), 400));
        }
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) {
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    private static String nightmarePost(String url, JSONObject body, String auth, int timeoutSec) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(Math.max(60, timeoutSec) * 1000);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        if (auth != null) {
            conn.setRequestProperty("Authorization", auth);
        }
        byte[] b = body.toString().getBytes("UTF-8");
        conn.setFixedLengthStreamingMode(b.length);
        OutputStream os = conn.getOutputStream();
        try {
            os.write(b);
        } finally {
            os.close();
        }
        int code = conn.getResponseCode();
        InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
        String resp = readAll(is);
        if (code == 401 || code == 403) {
            if (auth != null && auth.startsWith("Bearer ")) {
                String basic = "Basic " + Base64.encodeToString(
                        ("user:" + auth.substring(7)).getBytes("UTF-8"), Base64.NO_WRAP);
                return nightmarePost(url, body, basic, timeoutSec);
            }
            throw new Exception("Nightmare 鉴权失败（HTTP " + code + "）");
        }
        if (code < 200 || code >= 300) {
            throw new Exception("Nightmare HTTP " + code + "\n" + briefLong(resp, 500));
        }
        return resp;
    }

    private static ImgResult remoteGenerate(Activity a, ImageCfg c, String prompt) throws Exception {
        String cfg = c.remoteConfig == null ? "" : c.remoteConfig.trim();
        if (cfg.length() == 0) {
            throw new Exception("远程接口配置为空");
        }
        JSONObject conf = new JSONObject(cfg);
        String url = conf.optString("url", "").trim();
        if (url.length() == 0) {
            throw new Exception("远程配置缺少 url");
        }
        String method = conf.optString("method", "POST");
        JSONObject headers = conf.optJSONObject("headers");
        JSONObject body = conf.optJSONObject("body");
        if (body == null) {
            body = new JSONObject();
            body.put("prompt", "{{prompt}}");
            body.put("width", "{{width}}");
            body.put("height", "{{height}}");
        }
        JSONObject filled = fillRemoteBody(body, prompt, c.width, c.height);
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(Math.max(60, c.timeoutSec) * 1000);
        conn.setRequestMethod(method);
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        if (headers != null) {
            Iterator<String> it = headers.keys();
            while (it.hasNext()) {
                String k = it.next();
                conn.setRequestProperty(k, headers.optString(k));
            }
        }
        if (!"GET".equalsIgnoreCase(method)) {
            conn.setDoOutput(true);
            byte[] b = filled.toString().getBytes("UTF-8");
            conn.setFixedLengthStreamingMode(b.length);
            OutputStream os = conn.getOutputStream();
            try {
                os.write(b);
            } finally {
                os.close();
            }
        }
        int code = conn.getResponseCode();
        InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
        String resp = readAll(is);
        if (code < 200 || code >= 300) {
            throw new Exception("HTTP " + code + "\n" + briefLong(resp, 800));
        }
        JSONObject o;
        if (resp.indexOf("data:") >= 0) {
            JSONObject complete = null;
            String[] lines = resp.split("\n");
            for (int i = 0; i < lines.length; i++) {
                String line = lines[i].trim();
                if (!line.startsWith("data:")) {
                    continue;
                }
                String js = line.substring(5).trim();
                if (js.length() == 0) {
                    continue;
                }
                JSONObject ev = new JSONObject(js);
                String type = ev.optString("type", "");
                if ("error".equals(type)) {
                    throw new Exception(ev.optString("message", "生图失败"));
                }
                if ("complete".equals(type)) {
                    complete = ev;
                    break;
                }
            }
            if (complete == null) {
                throw new Exception("SSE 响应里没有 complete 事件");
            }
            o = complete;
        } else {
            o = new JSONObject(resp);
        }
        String imagePath = conf.optString("image_path", "image");
        Object imageVal = jsonPath(o, imagePath);
        String b64 = imageVal == null ? "" : String.valueOf(imageVal);
        if (b64.length() == 0) {
            throw new Exception("响应里没有 image_path=" + imagePath);
        }
        String format = conf.optString("format", "rgb").toLowerCase();
        int w = c.width;
        int h = c.height;
        Object wv = jsonPath(o, conf.optString("width_path", "width"));
        Object hv = jsonPath(o, conf.optString("height_path", "height"));
        if (wv != null) {
            w = Integer.parseInt(String.valueOf(wv));
        }
        if (hv != null) {
            h = Integer.parseInt(String.valueOf(hv));
        }
        ImgResult r = new ImgResult();
        byte[] raw = Base64.decode(b64, Base64.DEFAULT);
        if ("rgb".equals(format)) {
            if (w <= 0 || h <= 0 || raw.length < w * h * 3) {
                throw new Exception("RGB 数据不完整");
            }
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            int[] px = new int[w * h];
            int p = 0;
            for (int i = 0; i < px.length; i++) {
                int rr = raw[p++] & 0xff;
                int gg = raw[p++] & 0xff;
                int bb = raw[p++] & 0xff;
                px[i] = 0xFF000000 | (rr << 16) | (gg << 8) | bb;
            }
            bmp.setPixels(px, 0, w, 0, 0, w, h);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.PNG, 100, bos);
            bmp.recycle();
            r.png = bos.toByteArray();
        } else {
            r.png = raw;
        }
        r.width = w;
        r.height = h;
        return r;
    }

    private static JSONObject fillRemoteBody(JSONObject body, String prompt, int w, int h) throws Exception {
        JSONObject out = new JSONObject();
        Iterator<String> it = body.keys();
        while (it.hasNext()) {
            String k = it.next();
            Object v = body.opt(k);
            if (v instanceof String) {
                String sv = (String) v;
                if ("{{prompt}}".equals(sv)) {
                    out.put(k, prompt);
                } else if ("{{width}}".equals(sv)) {
                    out.put(k, w);
                } else if ("{{height}}".equals(sv)) {
                    out.put(k, h);
                } else {
                    out.put(k, sv.replace("{{prompt}}", prompt)
                            .replace("{{width}}", String.valueOf(w))
                            .replace("{{height}}", String.valueOf(h)));
                }
            } else if (v instanceof JSONObject) {
                out.put(k, fillRemoteBody((JSONObject) v, prompt, w, h));
            } else {
                out.put(k, v);
            }
        }
        return out;
    }

    private static Object jsonPath(JSONObject o, String path) {
        try {
            Object cur = o;
            String[] parts = path.split("\\.");
            for (String p : parts) {
                if (!(cur instanceof JSONObject)) {
                    return null;
                }
                cur = ((JSONObject) cur).opt(p);
            }
            return cur;
        } catch (Throwable t) {
            return null;
        }
    }

    private static final class ImgResult {
        byte[] png;
        int width;
        int height;
        long seed;
        long ms;
    }

    private interface ProgressCb {
        void onProgress(int percent);
    }

    private static String engineBase(ImageCfg c) {
        return c.base;
    }

    private static String providerName(String p) {
        if ("localdream".equals(p)) {
            return "LocalDream / TurnipDream";
        }
        if ("nightmare".equals(p)) {
            return "🐴 Nightmare";
        }
        if ("turnipdream".equals(p)) {
            return "🥕 TurnipDream";
        }
        if ("remote".equals(p) || "custom".equals(p)) {
            return "远程 / 自定义端口";
        }
        return "Hex";
    }

    private static ImgResult hexGenerate(Activity a, ImageCfg c, String prompt, ProgressCb cb) throws Exception {
        if ("nightmare".equals(providerKey(c.provider))) {
            return nightmareGenerate(a, c, prompt);
        }
        if ("remote".equals(providerKey(c.provider))) {
            return remoteGenerate(a, c, prompt);
        }
        String url = engineBase(c);
        if (url == null || url.trim().length() == 0) {
            throw new Exception("未设置生图地址");
        }
        url = url.trim();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        if (!url.endsWith("/generate")) {
            url = url + "/generate";
        }
        JSONObject body = new JSONObject();
        body.put("prompt", prompt);
        if ("turnipdream".equals(providerKey(c.provider))
                && c.loraNames != null && c.loraNames.trim().length() > 0) {
            JSONObject lr = turnipApplyLora(c);
            String dir = lr.optString("lora_dir", "");
            if (dir.length() > 0) {
                body.put("lora_dir", dir);
                body.put("lora_strength", lr.optDouble("lora_strength", 1.0));
            }
        }
        try {
            File dd = new File(base(a), "ai_debug");
            if (!dd.exists()) {
                dd.mkdirs();
            }
            writeText(new File(dd, "last_image_request.json"), body.toString(2));
        } catch (Throwable ignored) {
        }
        boolean normal = "normal".equals(c.mode)
                || "localdream".equals(providerKey(c.provider))
                || "turnipdream".equals(providerKey(c.provider));
        if (normal) {
            body.put("width", c.width);
            body.put("height", c.height);
            if (c.negative != null && c.negative.length() > 0) {
                body.put("negative_prompt", c.negative);
            }
            body.put("steps", c.steps);
            body.put("cfg", c.cfg);
            if ("localdream".equals(providerKey(c.provider))) {
                if (c.scheduler != null && c.scheduler.length() > 0) {
                    body.put("scheduler", c.scheduler);
                }
            } else {
                if (c.sampler != null && c.sampler.length() > 0) {
                    body.put("sampler", c.sampler);
                }
                if (c.scheduler != null && c.scheduler.length() > 0) {
                    body.put("scheduler", c.scheduler);
                }
            }
            if ("localdream".equals(providerKey(c.provider))
                    && c.aspect != null && c.aspect.length() > 0) {
                body.put("aspect_ratio", c.aspect);
            }
        }
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(Math.max(60, c.timeoutSec) * 1000);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        conn.setRequestProperty("Accept", "text/event-stream");
        byte[] b = body.toString().getBytes("UTF-8");
        conn.setFixedLengthStreamingMode(b.length);
        OutputStream os = conn.getOutputStream();
        try {
            os.write(b);
        } finally {
            os.close();
        }
        int code = conn.getResponseCode();
        InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
        if (code < 200 || code >= 300) {
            throw new Exception("HTTP " + code + "\n" + briefLong(readAll(is), 800));
        }
        BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"));
        try {
            String line;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (!line.startsWith("data:")) {
                    continue;
                }
                String js = line.substring(5).trim();
                if (js.length() == 0) {
                    continue;
                }
                JSONObject ev = new JSONObject(js);
                String t = ev.optString("type");
                if ("progress".equals(t)) {
                    if (cb != null) {
                        cb.onProgress(ev.optInt("percent", 0));
                    }
                } else if ("complete".equals(t)) {
                    String b64 = ev.optString("image", "");
                    int w = ev.optInt("width");
                    int h = ev.optInt("height");
                    byte[] rgb = Base64.decode(b64, Base64.DEFAULT);
                    if (w <= 0 || h <= 0 || rgb.length < w * h * 3) {
                        throw new Exception("图片数据不完整");
                    }
                    Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                    int[] px = new int[w * h];
                    int p = 0;
                    for (int i = 0; i < px.length; i++) {
                        int r = rgb[p++] & 0xff;
                        int g = rgb[p++] & 0xff;
                        int bl = rgb[p++] & 0xff;
                        px[i] = 0xFF000000 | (r << 16) | (g << 8) | bl;
                    }
                    bmp.setPixels(px, 0, w, 0, 0, w, h);
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, bos);
                    bmp.recycle();
                    ImgResult r = new ImgResult();
                    r.png = bos.toByteArray();
                    r.width = w;
                    r.height = h;
                    r.seed = ev.optLong("seed");
                    r.ms = ev.optLong("generation_time_ms");
                    return r;
                } else if ("error".equals(t)) {
                    throw new Exception(ev.optString("message", "生图失败"));
                }
            }
        } finally {
            br.close();
        }
        throw new Exception("没有收到 complete 事件");
    }

    private static int imgDisplayMode = 1;
    private static int imgDisplayWidth = 1024;
    private static int imgScreenWidth = 1080;

    private static void persistBook(Object book) {
        try {
            Class<?> bookCls = Class.forName("io.legado.app.data.entities.Book");
            Object db = Class.forName("nh.b").getMethod("a").invoke(null);
            Object dao = db.getClass().getMethod("q").invoke(db);
            Object arr = java.lang.reflect.Array.newInstance(bookCls, 1);
            java.lang.reflect.Array.set(arr, 0, book);
            Class<?> arrCls = Class.forName("[Lio.legado.app.data.entities.Book;");
            dao.getClass().getMethod("l", arrCls).invoke(dao, arr);
        } catch (Throwable ignored) {
        }
    }

    private static void refreshImageDisplay(Activity a) {
        try {
            ImageCfg c = loadImageCfg(a);
            imgDisplayMode = c.displayMode;
            imgDisplayWidth = c.width;
            imgScreenWidth = a.getResources().getDisplayMetrics().widthPixels;
        } catch (Throwable ignored) {
        }
    }

    /** 排版时强制使用我们设置的图片样式，避免被书/全局配置重置。 */
    public static String imageStyleFor(String def) {
        if (imgDisplayMode == 0 || imgDisplayMode == 2) {
            return "FULL";
        }
        return def;
    }

    /** 阅读排版时给图片用的宽度：铺满屏幕 / 阅读默认 / 自定义最大宽度。 */
    public static float imageLayoutWidth(float defWidth) {
        // 不再从排版宽度下手（会造成空白），改为设置阅读自带的 imageStyle
        return defWidth;
    }

    private static void applyBookImageStyle(Activity a, String style) {
        try {
            Object book = currentBook();
            if (book != null) {
                book.getClass().getMethod("setImageStyle", String.class).invoke(book, style);
                persistBook(book);
            }
        } catch (Throwable t) {
            log(a, "applyBookImageStyle book: " + t);
        }
        // 只设书对象的话，重载/重绘时会被全局 durConfig 重置，这里同时改全局并保存
        try {
            Class<?> rc = Class.forName("io.legado.app.help.config.ReadBookConfig");
            Object inst = rc.getField("INSTANCE").get(null);
            Object cfg = rc.getMethod("getDurConfig").invoke(inst);
            cfg.getClass().getMethod("setImageStyle", String.class).invoke(cfg, style);
            Class<?> cfgCls = Class.forName("io.legado.app.help.config.ReadBookConfig$Config");
            rc.getMethod("setDurConfig", cfgCls).invoke(inst, cfg);
            rc.getMethod("save").invoke(inst);
        } catch (Throwable t) {
            log(a, "applyBookImageStyle global: " + t);
        }
        try {
            int idx = currentIndex();
            if (idx >= 0) {
                reloadChapter(idx);
            }
        } catch (Throwable t) {
            log(a, "applyBookImageStyle reload: " + t);
        }
    }

    private static File imageFileFor(Object book, String src) throws Exception {
        Class<?> bookCls = Class.forName("io.legado.app.data.entities.Book");
        return (File) Class.forName("uh.d")
                .getMethod("k", bookCls, String.class).invoke(null, book, src);
    }

    private static Activity currentReadActivity() {
        try {
            Object o = Class.forName("si.k0").getField("Z").get(null);
            if (o instanceof Activity) {
                return (Activity) o;
            }
        } catch (Throwable ignored) {
        }
        return autoAct;
    }

    /** ContentTextView/阅读页点击到提示词卡片时调用。 */
    public static void onPromptCardClicked(String src) {
        try {
            if (src == null || !src.startsWith("ai://prompt/")) {
                return;
            }
            long now = System.currentTimeMillis();
            if (now - lastCardClick < 600L) {
                return;
            }
            lastCardClick = now;
            final Activity a = currentReadActivity();
            if (a == null || a.isFinishing()) {
                return;
            }
            final Info info = loadInfo();
            if (info == null) {
                return;
            }
            final String prompt = findPrompt(a, info.book, src);
            if (prompt == null) {
                try {
                    removeTagFromChapter(info.book, info.chapter, info.index, src, a);
                } catch (Throwable ignored) {
                }
                toast(a, "提示词已失效，已从正文移除");
                return;
            }
            new AlertDialog.Builder(a)
                    .setTitle("AI 插图")
                    .setMessage(prompt)
                    .setPositiveButton("生成这张", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int which) {
                            enqueuePrompt(a, info, src, prompt, true);
                        }
                    })
                    .setNeutralButton("复制提示词", new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int which) {
                            try {
                                ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
                                cm.setPrimaryClip(ClipData.newPlainText("prompt", prompt));
                                toast(a, "已复制");
                            } catch (Throwable t) {
                                toast(a, "复制失败");
                            }
                        }
                    })
                    .setNegativeButton("关闭", null)
                    .show();
        } catch (Throwable t) {
            log(currentReadActivity(), "onPromptCardClicked: " + t);
        }
    }

    private static String findPrompt(Activity a, Object book, String src) {
        try {
            File f = new File(imageFileFor(book, src).getParentFile().getParentFile(), "ai_images.json");
            if (!f.exists()) {
                return null;
            }
            JSONObject o = new JSONObject(readText(f)).optJSONObject(src);
            return o == null ? null : o.optString("prompt", null);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object currentBook() {
        try {
            return Class.forName("si.k0").getField("Y").get(null);
        } catch (Throwable t) {
            return null;
        }
    }

    private static JSONObject findImageMeta(Object book, String src) {
        try {
            File f = new File(imageFileFor(book, src).getParentFile().getParentFile(), "ai_images.json");
            if (!f.exists()) {
                return null;
            }
            JSONObject root = new JSONObject(readText(f));
            if (root.has(src)) {
                return root.optJSONObject(src);
            }
            Iterator<String> it = root.keys();
            while (it.hasNext()) {
                String k = it.next();
                JSONObject o = root.optJSONObject(k);
                if (o != null && src.equals(o.optString("image_src", ""))) {
                    return o;
                }
            }
        } catch (Throwable t) {
        }
        return null;
    }

    public static void onImageTapped(String src) {
        try {
            if (src == null || !src.startsWith("ai://img/")) {
                return;
            }
            Activity a = currentReadActivity();
            Object book = currentBook();
            if (a == null || book == null) {
                return;
            }
            // 单击不再预览（双击会与阅读器"呼出菜单"冲突），预览放到长按菜单
            lastImageTapSrc = src;
            lastImageTapAt = System.currentTimeMillis();
        } catch (Throwable t) {
            log(currentReadActivity(), "onImageTapped: " + t);
        }
    }

    public static void onImageLongPressed(final String src) {
        try {
            if (src == null) {
                return;
            }
            final Activity a = currentReadActivity();
            final Object book = currentBook();
            if (a == null || book == null) {
                return;
            }
            final String prompt = findPromptByImage(book, src);
            final String[] items = new String[]{
                    ic("放大预览"),
                    ic("重绘这张"),
                    ic("复制提示词"),
                    ic("保存到相册")
            };
            new AlertDialog.Builder(a)
                    .setTitle("图片")
                    .setItems(items, new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int which) {
                            try {
                                if (which == 0) {
                                    File f = imageFileFor(book, src);
                                    if (!f.exists()) {
                                        toast(a, "图片文件不存在");
                                        return;
                                    }
                                    showFullImage(a, f);
                                } else if (which == 1) {
                                    if (prompt == null) {
                                        toast(a, "这张图没有关联提示词");
                                        return;
                                    }
                                    editAndRedraw(a, src, prompt);
                                } else if (which == 2) {
                                    if (prompt == null) {
                                        toast(a, "没有提示词");
                                        return;
                                    }
                                    ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
                                    cm.setPrimaryClip(ClipData.newPlainText("prompt", prompt));
                                    toast(a, "已复制");
                                } else if (which == 3) {
                                    saveImageToGallery(a, book, src);
                                }
                            } catch (Throwable t) {
                                showError(a, "操作失败", t);
                            }
                        }
                    })
                    .setNegativeButton("关闭", null)
                    .show();
        } catch (Throwable t) {
            log(currentReadActivity(), "onImageLongPressed: " + t);
        }
    }

    private static String findPromptByImage(Object book, String src) {
        JSONObject o = findImageMeta(book, src);
        return o == null ? null : o.optString("prompt", null);
    }

    private static void showFullImage(Activity a, File f) {
        try {
            Bitmap bmp = android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath());
            if (bmp == null) {
                toast(a, "图片解码失败");
                return;
            }
            final Dialog d = new Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
            ImageView iv = new ImageView(a);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setImageBitmap(bmp);
            iv.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    d.dismiss();
                }
            });
            d.setContentView(iv);
            d.show();
        } catch (Throwable t) {
            showError(a, "预览失败", t);
        }
    }

    private static void saveImageToGallery(Activity a, Object book, String src) {
        try {
            File f = imageFileFor(book, src);
            if (!f.exists()) {
                toast(a, "图片文件不存在");
                return;
            }
            ContentValues v = new ContentValues();
            v.put(MediaStore.Images.Media.DISPLAY_NAME, "ai_" + System.currentTimeMillis() + ".png");
            v.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
            v.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/阅读AI");
            Uri uri = a.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
            if (uri == null) {
                throw new Exception("无法创建相册条目");
            }
            InputStream in = new FileInputStream(f);
            OutputStream out = a.getContentResolver().openOutputStream(uri);
            try {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
            } finally {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
                try {
                    out.close();
                } catch (Throwable ignored) {
                }
            }
            toast(a, "已保存到相册 Pictures/阅读AI");
        } catch (Throwable t) {
            showError(a, "保存到相册失败", t);
        }
    }

    private static void regenerateImage(final Activity a, final Info info,
                                        final String oldSrc, final String prompt) {
        final ImageCfg cfg = loadImageCfg(a);
        Busy.start(a, "重绘中", true);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    ImgResult r = hexGenerate(a, cfg, prompt, new ProgressCb() {
                        @Override
                        public void onProgress(final int percent) {
                            a.runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    Busy.setLabel("重绘中 " + percent + "%");
                                }
                            });
                        }
                    });
                    a.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                replaceImageSrc(info, oldSrc, prompt, r);
                                Busy.stop();
                                toast(a, "重绘完成");
                            } catch (Throwable t) {
                                Busy.stop();
                                Busy.flash(a, "重绘保存失败：" + shortMsg(t), 3000);
                            }
                        }
                    });
                } catch (final Throwable t) {
                    a.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            Busy.stop();
                            Busy.flash(a, "重绘失败：" + shortMsg(t), 3000);
                        }
                    });
                }
            }
        }, "ai-image-redraw").start();
    }

    private static void replaceImageSrc(Info info, String oldSrc, String prompt, ImgResult r) throws Exception {
        String newSrc = "ai://img/" + System.currentTimeMillis() + ".png";
        File f = imageFileFor(info.book, newSrc);
        File dir = f.getParentFile();
        if (dir != null && !dir.exists()) {
            dir.mkdirs();
        }
        FileOutputStream fos = new FileOutputStream(f, false);
        try {
            fos.write(r.png);
        } finally {
            fos.close();
        }
        JSONObject meta = findImageMeta(info.book, oldSrc);
        String key = null;
        try {
            File mf = new File(f.getParentFile().getParentFile(), "ai_images.json");
            JSONObject root = mf.exists() ? new JSONObject(readText(mf)) : new JSONObject();
            Iterator<String> it = root.keys();
            while (it.hasNext()) {
                String k = it.next();
                JSONObject o = root.optJSONObject(k);
                if (o != null && oldSrc.equals(o.optString("image_src", ""))) {
                    key = k;
                    o.put("image_src", newSrc);
                    o.put("seed", r.seed);
                    o.put("width", r.width);
                    o.put("height", r.height);
                    o.put("status", "done");
                    o.put("ts", System.currentTimeMillis());
                    break;
                }
            }
            if (key != null) {
                writeText(mf, root.toString(2));
            }
        } catch (Throwable ignored) {
        }
        String fresh = readContent(info);
        if (fresh == null) {
            fresh = info.content;
        }
        String oldTag = null;
        String[] qs = new String[]{"\"", "'"};
        for (int i = 0; i < qs.length; i++) {
            String t = "<img src=" + qs[i] + oldSrc + qs[i] + ">";
            if (fresh.contains(t)) {
                oldTag = t;
                break;
            }
        }
        if (oldTag == null) {
            throw new Exception("正文里找不到原图标签");
        }
        String newTag = "<img src=\"" + newSrc + "\">";
        int pos = fresh.indexOf(oldTag);
        String content = fresh.replace(oldTag, newTag);
        int oldJ = getJ0();
        int delta = 0;
        if (oldJ > 0 && pos >= 0 && pos < oldJ) {
            delta = newTag.length() - oldTag.length();
        }
        writeContent(info, content);
        if (info.index == currentIndex()) {
            if (delta != 0) {
                setJ0(oldJ + delta);
            }
            reloadChapter(info.index);
        }
    }

    // ================= 生图队列 =================

    private static final Pattern IMG_TAG_P =
            Pattern.compile("<img src=[\"'](ai://prompt/[^\"']+)[\"']");
    private static final ArrayDeque<ImageTask> imgPending = new ArrayDeque<ImageTask>();
    private static final java.util.HashSet<String> imgQueued = new java.util.HashSet<String>();
    private static boolean imgRunning = false;
    private static boolean imageStopRequested = false;
    private static String imgRunningKey = "";
    private static final java.util.HashSet<String> imgMissing = new java.util.HashSet<String>();
    private static final java.util.HashSet<String> dirtyChapters = new java.util.HashSet<String>();
    private static boolean imageQueueDirty = true;
    private static long lastQueueRebuild = 0L;
    private static long lastImgStart = 0L;
    private static long imgTaskStartAt = 0L;
    private static long lastAutoImageCheck = 0L;
    private static Handler imgHandler;
    private static final java.util.HashMap<String, Long> imgFailedUntil = new java.util.HashMap<String, Long>();

    private static final class ImageTask {
        int type; // 0=提示词卡 1=重绘
        String key;
        String promptSrc;
        String oldSrc;
        String prompt;
        Object book;
        Object chapter;
        int index;
        int attempts;
        boolean manual;
    }

    private static void enqueuePrompt(Activity a, Info info, String src, String prompt, boolean front) {
        try {
            String fresh = readContentObj(info.book, info.chapter);
            String tag = "<img src=\"" + src + "\">";
            if (fresh == null || !fresh.contains(tag)) {
                toast(a, "这张提示词卡已失效（正文里找不到）");
                return;
            }
        } catch (Throwable ignored) {
        }
        String key = "p:" + src;
        imgMissing.remove(key);
        imgFailedUntil.remove(key);
        ImageTask t = new ImageTask();
        t.type = 0;
        t.key = "p:" + src;
        t.promptSrc = src;
        t.prompt = prompt;
        t.book = info.book;
        t.chapter = info.chapter;
        t.index = info.index;
        t.manual = true;
        enqueueImage(a, t, front);
    }

    private static void enqueueRedraw(Activity a, String src, String prompt, boolean front) {
        Info info;
        try {
            info = loadInfo();
        } catch (Throwable t) {
            info = null;
        }
        if (info == null) {
            toast(a, "请先打开一章");
            return;
        }
        ImageTask t = new ImageTask();
        t.type = 1;
        t.key = "i:" + src;
        t.oldSrc = src;
        t.prompt = prompt;
        t.book = info.book;
        t.chapter = info.chapter;
        t.index = info.index;
        t.manual = true;
        enqueueImage(a, t, front);
    }

    private static boolean enqueueImage(Activity a, ImageTask t, boolean front) {
        boolean added = enqueueQuiet(t, front);
        imgDispatch(a);
        return added;
    }

    private static boolean enqueueQuiet(ImageTask t, boolean front) {
        if (t == null || t.key == null) {
            return false;
        }
        if (imgQueued.contains(t.key)) {
            if (front) {
                moveToFrontByKey(t.key);
            }
            return false;
        }
        if (imgMissing.contains(t.key)) {
            return false;
        }
        Long until = imgFailedUntil.get(t.key);
        if (until != null && until.longValue() > System.currentTimeMillis()) {
            return false;
        }
        imgQueued.add(t.key);
        imageStopRequested = false;
        if (front) {
            imgPending.addFirst(t);
        } else {
            imgPending.addLast(t);
        }
        return true;
    }

    private static void moveToFrontByKey(String key) {
        Iterator<ImageTask> it = imgPending.iterator();
        while (it.hasNext()) {
            ImageTask x = it.next();
            if (x.key.equals(key)) {
                it.remove();
                imgPending.addFirst(x);
                return;
            }
        }
    }

    private static void promoteCurrentPage(Info info, int pos) {
        try {
            java.util.ArrayList<String> keys = new java.util.ArrayList<String>();
            Matcher m = IMG_TAG_P.matcher(info.content);
            while (m.find()) {
                if (m.start() < pos) {
                    continue;
                }
                String key = "p:" + m.group(1);
                if (imgQueued.contains(key)) {
                    keys.add(key);
                }
            }
            for (int i = keys.size() - 1; i >= 0; i--) {
                moveToFrontByKey(keys.get(i));
            }
        } catch (Throwable ignored) {
        }
    }

    private static void stopImageQueue(Activity a) {
        imageStopRequested = true;
        imgPending.clear();
        imgQueued.clear();
        if (imgRunningKey != null && imgRunningKey.length() > 0) {
            imgQueued.add(imgRunningKey);
        }
        FooterStatus.set(a, "生图已停止");
        toast(a, "已停止：待办队列已清空，当前这张完成后不再继续");
    }

    private static void refreshPage(Activity a) {
        try {
            Info info = loadInfo();
            if (info == null) {
                toast(a, "请先打开一章");
                return;
            }
            dirtyChapters.remove(bookUrlOf(info.book) + "#" + info.index);
            reloadChapter(info.index);
            refreshReaderView(a);
        } catch (Throwable t) {
            showError(a, "刷新失败", t);
        }
    }

    private static void rebuildImageQueue(final Activity a) {
        if (a == null || a.isFinishing()) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastQueueRebuild < 400L) {
            return;
        }
        lastQueueRebuild = now;
        java.util.ArrayList<ImageTask> manual = new java.util.ArrayList<ImageTask>();
        Iterator<ImageTask> it = imgPending.iterator();
        while (it.hasNext()) {
            ImageTask t = it.next();
            if (t.manual) {
                manual.add(t);
                it.remove();
            }
        }
        imgPending.clear();
        imgQueued.clear();
        if (imgRunningKey != null && imgRunningKey.length() > 0) {
            imgQueued.add(imgRunningKey);
        }
        for (int i = 0; i < manual.size(); i++) {
            imgQueued.add(manual.get(i).key);
        }
        ImageCfg cfg = loadImageCfg(a);
        if (cfg.autoEnabled) {
            collectImageTasks(a, true, false);
        }
        for (int i = manual.size() - 1; i >= 0; i--) {
            enqueueQuiet(manual.get(i), true);
        }
        imgDispatch(a);
        imageQueueDirty = false;
    }

    private static void imgDispatch(final Activity a) {
        if (a == null || a.isFinishing()) {
            return;
        }
        if (imageStopRequested) {
            return;
        }
        if (imgRunning) {
            return;
        }
        if (imgPending.isEmpty()) {
            Busy.stop();
            return;
        }
        final ImageCfg cfg = loadImageCfg(a);
        long gap = Math.max(500L, cfg.intervalMs);
        long now = System.currentTimeMillis();
        long wait = gap - (now - lastImgStart);
        if (wait > 0) {
            scheduleImgDispatch(a, wait);
            return;
        }
        final ImageTask t = imgPending.poll();
        if (t == null) {
            return;
        }
        imgRunning = true;
        imgRunningKey = t.key;
        lastImgStart = System.currentTimeMillis();
        imgTaskStartAt = lastImgStart;
        Busy.start(a, "生图中", true);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final ImgResult r = hexGenerate(a, cfg, t.prompt, new ProgressCb() {
                        @Override
                        public void onProgress(final int percent) {
                            a.runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    Busy.setLabel("生图中 " + percent + "%");
                                }
                            });
                        }
                    });
                    a.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (imageStopRequested) {
                                imgRunning = false;
                                if (imgRunningKey.equals(t.key)) {
                                    imgRunningKey = "";
                                }
                                Busy.stop();
                                toast(a, "已停止生图");
                                return;
                            }
                            try {
                                applyImageTask(a, t, r);
                                refreshReaderView(a);
                                if (imgPending.isEmpty()) {
                                    toast(a, "生图完成");
                                }
                            } catch (Throwable e) {
                                boolean missing = shortMsg(e).contains("找不到");
                                if (missing) {
                                    imgMissing.add(t.key);
                                    imgFailedUntil.put(t.key, Long.valueOf(Long.MAX_VALUE));
                                    try {
                                        removeTagFromChapter(t.book, t.chapter, t.index,
                                                t.type == 0 ? t.promptSrc : t.oldSrc, a);
                                    } catch (Throwable ignored) {
                                    }
                                    if (t.type == 0) {
                                        removePromptMeta(t.book, t.promptSrc);
                                    }
                                } else {
                                    imgFailedUntil.put(t.key, Long.valueOf(
                                            System.currentTimeMillis() + 10 * 60 * 1000L));
                                }
                                toast(a, "生图保存失败：" + shortMsg(e));
                                log(a, "applyImageTask: " + e);
                            }
                            finishImgTask(a, t, true);
                        }
                    });
                } catch (final Throwable e) {
                    a.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            log(a, "img task: " + e);
                            if (t.attempts < 1) {
                                t.attempts++;
                                imgPending.addFirst(t);
                                imgRunning = false;
                                Busy.setLabel("生图重试中");
                                scheduleImgDispatch(a, 5000);
                            } else {
                                imgFailedUntil.put(t.key, System.currentTimeMillis() + 10 * 60 * 1000L);
                                toast(a, "生图失败：" + shortMsg(e));
                                finishImgTask(a, t, true);
                            }
                        }
                    });
                }
            }
        }, "ai-image-queue").start();
    }

    private static void scheduleImgDispatch(final Activity a, long delayMs) {
        if (imgHandler == null) {
            imgHandler = new Handler(a.getMainLooper());
        }
        imgHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                imgDispatch(a);
            }
        }, Math.max(100L, delayMs));
    }

    private static void finishImgTask(Activity a, ImageTask t, boolean removeKey) {
        imgRunning = false;
        if (imgRunningKey.equals(t.key)) {
            imgRunningKey = "";
        }
        if (removeKey) {
            imgQueued.remove(t.key);
        }
        if (imgPending.isEmpty()) {
            Busy.stop();
        } else {
            imgDispatch(a);
        }
    }

    private static void applyImageTask(Activity a, ImageTask t, ImgResult r) throws Exception {
        String newSrc = "ai://img/" + System.currentTimeMillis() + ".png";
        File f = imageFileFor(t.book, newSrc);
        File dir = f.getParentFile();
        if (dir != null && !dir.exists()) {
            dir.mkdirs();
        }
        FileOutputStream fos = new FileOutputStream(f, false);
        try {
            fos.write(r.png);
        } finally {
            fos.close();
        }
        String oldSrc = t.type == 0 ? t.promptSrc : t.oldSrc;
        if (t.type == 0) {
            updateImageMeta(t.book, t.promptSrc, newSrc, t.prompt, r);
        } else {
            updateImageMetaBySrc(t.book, t.oldSrc, newSrc, r);
            try {
                File old = imageFileFor(t.book, t.oldSrc);
                if (old.exists()) {
                    old.delete();
                }
            } catch (Throwable ignored) {
            }
        }
        String fresh = readContentObj(t.book, t.chapter);
        if (fresh == null) {
            throw new Exception("读不到章节正文");
        }
        String oldTag = findImgTag(fresh, oldSrc);
        if (oldTag == null) {
            throw new Exception("正文里找不到图片标签");
        }
        String newTag = "<img src=\"" + newSrc + "\">";
        int pos = fresh.indexOf(oldTag);
        String content = fresh.replace(oldTag, newTag);
        int oldJ = getJ0();
        int delta = 0;
        if (t.index == currentIndex() && oldJ > 0 && pos >= 0 && pos < oldJ) {
            delta = newTag.length() - oldTag.length();
        }
        writeContentObj(t.book, t.chapter, content);
        int cur = currentIndex();
        if (t.index == cur) {
            if (delta != 0) {
                setJ0(oldJ + delta);
            }
            if (getJ0() > 0) {
                syncBookPos(t.book, t.index, getJ0());
            }
            scheduleReload(a, t.index);
        } else {
            markDirty(t.book, t.index);
            if (t.index == cur + 1) {
                clearChapterField("o0");
            } else if (t.index == cur - 1) {
                clearChapterField("m0");
            }
        }
    }

    private static void clearChapterField(String name) {
        try {
            Class.forName("si.k0").getField(name).set(null, null);
        } catch (Throwable ignored) {
        }
    }

    private static boolean reloadScheduled = false;
    private static int reloadIndex = -1;
    private static Activity reloadAct;

    private static void scheduleReload(final Activity a, int index) {
        reloadAct = a;
        reloadIndex = index;
        if (reloadScheduled) {
            return;
        }
        reloadScheduled = true;
        if (imgHandler == null) {
            imgHandler = new Handler(a.getMainLooper());
        }
        imgHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                reloadScheduled = false;
                Activity act = reloadAct;
                int idx = reloadIndex;
                if (act == null || act.isFinishing() || idx < 0) {
                    return;
                }
                try {
                    if (idx == currentIndex()) {
                        reloadChapter(idx);
                        refreshReaderView(act);
                    }
                } catch (Throwable ignored) {
                }
            }
        }, 350);
    }

    private static void syncBookPos(Object book, int index, int pos) {
        try {
            Class<?> cls = book.getClass();
            cls.getMethod("setDurChapterIndex", int.class).invoke(book, Integer.valueOf(index));
            cls.getMethod("setDurChapterPos", int.class).invoke(book, Integer.valueOf(pos));
        } catch (Throwable ignored) {
        }
    }

    private static void refreshReaderView(Activity a) {
        try {
            View v = a.getWindow().getDecorView();
            v.postInvalidateOnAnimation();
        } catch (Throwable ignored) {
        }
    }

    private static String findImgTag(String content, String src) {
        String[] qs = new String[]{"\"", "'"};
        for (int i = 0; i < qs.length; i++) {
            String t = "<img src=" + qs[i] + src + qs[i] + ">";
            if (content.contains(t)) {
                return t;
            }
        }
        return null;
    }

    private static void removeTagFromChapter(Object book, Object chapter, int index,
                                             String src, Activity a) throws Exception {
        String content = readContentObj(book, chapter);
        if (content == null) {
            return;
        }
        String nc = content;
        String[] qs = new String[]{"\"", "'"};
        for (int i = 0; i < qs.length; i++) {
            String tag = "<img src=" + qs[i] + src + qs[i] + ">";
            int p = nc.indexOf(tag);
            if (p >= 0) {
                int oldJ = getJ0();
                nc = nc.replace(tag, "");
                if (index == currentIndex() && oldJ > p) {
                    setJ0(oldJ - tag.length());
                }
                break;
            }
        }
        if (!nc.equals(content)) {
            writeContentObj(book, chapter, nc);
            markDirty(book, index);
            if (index == currentIndex()) {
                scheduleReload(a, index);
            }
        }
    }

    private static void removePromptMeta(Object book, String promptSrc) {
        try {
            File dir = imageFileFor(book, promptSrc).getParentFile().getParentFile();
            File mf = new File(dir, "ai_images.json");
            if (!mf.exists()) {
                return;
            }
            synchronized (META_LOCK) {
                JSONObject root = new JSONObject(readText(mf));
                root.remove(promptSrc);
                writeText(mf, root.toString(2));
            }
        } catch (Throwable ignored) {
        }
    }

    private static void updateImageMetaBySrc(Object book, String oldSrc, String newSrc, ImgResult r) {
        try {
            File dir = imageFileFor(book, newSrc).getParentFile().getParentFile();
            File mf = new File(dir, "ai_images.json");
            synchronized (META_LOCK) {
                JSONObject root = mf.exists() ? new JSONObject(readText(mf)) : new JSONObject();
                Iterator<String> it = root.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    JSONObject o = root.optJSONObject(k);
                    if (o != null && oldSrc.equals(o.optString("image_src", ""))) {
                        o.put("image_src", newSrc);
                        o.put("seed", r.seed);
                        o.put("width", r.width);
                        o.put("height", r.height);
                        o.put("status", "done");
                        o.put("ts", System.currentTimeMillis());
                        writeText(mf, root.toString(2));
                        return;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static final Pattern IMG_DONE_P =
            Pattern.compile("<img src=[\"']ai://img/[^\"']+[\"']");

    private static int countAheadUnits(Info info, String bookUrl, int pos) {
        int n = 0;
        try {
            Matcher pm = IMG_TAG_P.matcher(info.content);
            while (pm.find()) {
                if (pm.start() >= pos && imgQueued.contains("p:" + pm.group(1))) {
                    n++;
                }
            }
        } catch (Throwable ignored) {
        }
        for (int i = info.index + 1; i <= info.index + 1; i++) {
            try {
                Object ch = findChapter(bookUrl, i);
                if (ch == null) {
                    break;
                }
                String content = readContentObj(info.book, ch);
                if (content == null) {
                    continue;
                }
                Matcher pm = IMG_TAG_P.matcher(content);
                while (pm.find()) {
                    if (imgQueued.contains("p:" + pm.group(1))) {
                        n++;
                    }
                }
            } catch (Throwable t) {
                break;
            }
        }
        return n;
    }

    private static void imageFromCurrentPage(final Activity a) {
        collectImageTasks(a, false, true);
    }

    private static int collectImageTasks(final Activity a, final boolean quiet, final boolean dispatch) {
        Info info;
        try {
            info = loadInfo();
        } catch (Throwable t) {
            info = null;
        }
        if (info == null) {
            if (!quiet) {
                toast(a, "请先打开一章");
            }
            return 0;
        }
        try {
            String fresh = readContentObj(info.book, info.chapter);
            if (fresh != null) {
                info.content = fresh;
            }
        } catch (Throwable ignored) {
        }
        ImageCfg cfg = loadImageCfg(a);
        boolean byChapters = "chapters".equals(cfg.autoScope);
        int pos = getJ0();
        if (pos < 0) {
            pos = 0;
        }
        int limit = Math.max(1, cfg.autoAhead);
        String bu = "";
        try {
            bu = str(info.book.getClass().getMethod("getBookUrl").invoke(info.book));
        } catch (Throwable ignored) {
        }
        if (!byChapters) {
            int existing = countAheadUnits(info, bu, pos);
            limit = Math.max(0, limit - existing);
        }
        // 先做“当前页已有队列任务提前”，不受提前量限制
        promoteCurrentPage(info, pos);
        if (!byChapters && limit == 0) {
            return 0;
        }
        java.util.ArrayList<ImageTask> newCur = new java.util.ArrayList<ImageTask>();
        int added = 0;
        Matcher m = IMG_TAG_P.matcher(info.content);
        while (m.find()) {
            if (m.start() < pos) {
                continue;
            }
            String src = m.group(1);
            String key = "p:" + src;
            if (imgQueued.contains(key)) {
                continue;
            }
            if (!byChapters && added >= limit) {
                break;
            }
            String prompt = findPrompt(a, info.book, src);
            if (prompt == null) {
                continue;
            }
            ImageTask t = new ImageTask();
            t.type = 0;
            t.key = key;
            t.promptSrc = src;
            t.prompt = prompt;
            t.book = info.book;
            t.chapter = info.chapter;
            t.index = info.index;
            newCur.add(t);
            added++;
        }
        for (int i = newCur.size() - 1; i >= 0; i--) {
            enqueueQuiet(newCur.get(i), true);
        }
        // 后续章节：按章数或补足张数
        if (byChapters || added < limit) {
            int chaptersDone = 0;
            int last = info.index + (byChapters ? limit : 1);
            for (int i = info.index + 1; i <= last; i++) {
                if (!byChapters && added >= limit) {
                    break;
                }
                Object ch = null;
                String content = null;
                try {
                    ch = findChapter(bu, i);
                    if (ch == null) {
                        break;
                    }
                    content = readContentObj(info.book, ch);
                } catch (Throwable t) {
                    continue;
                }
                if (content == null || content.length() == 0) {
                    continue;
                }
                int chapterAdded = 0;
                Matcher m2 = IMG_TAG_P.matcher(content);
                while (m2.find()) {
                    String src = m2.group(1);
                    String key = "p:" + src;
                    if (imgQueued.contains(key)) {
                        continue;
                    }
                    if (!byChapters && added >= limit) {
                        break;
                    }
                    String prompt = findPrompt(a, info.book, src);
                    if (prompt == null) {
                        continue;
                    }
                    ImageTask t = new ImageTask();
                    t.type = 0;
                    t.key = key;
                    t.promptSrc = src;
                    t.prompt = prompt;
                    t.book = info.book;
                    t.chapter = ch;
                    t.index = i;
                    if (enqueueQuiet(t, false)) {
                        added++;
                        chapterAdded++;
                    }
                }
                if (byChapters && chapterAdded > 0) {
                    chaptersDone++;
                    if (chaptersDone >= limit) {
                        break;
                    }
                }
            }
        }
        if (dispatch) {
            imgDispatch(a);
        }
        if (!quiet) {
            if (added == 0) {
                toast(a, "当前页之后没有待生成的卡片");
            } else {
                toast(a, "已加入队列 " + added + " 张");
            }
        }
        return added;
    }

    private static void autoImageTick(Activity a) {
        if (imageStopRequested) {
            return;
        }
        ImageCfg cfg = loadImageCfg(a);
        if (imageQueueDirty) {
            rebuildImageQueue(a);
            return;
        }
        if (!cfg.autoEnabled) {
            return;
        }
        long now = System.currentTimeMillis();
        // 看门狗：任务卡死时强制复位，避免队列再也不动
        if (imgRunning && now - imgTaskStartAt > 180000L) {
            imgRunning = false;
            Busy.stop();
        }
        if (now - lastAutoImageCheck < 3000L) {
            return;
        }
        lastAutoImageCheck = now;
        if (!a.hasWindowFocus()) {
            return;
        }
        collectImageTasks(a, true, true);
    }

    private static void runSingleImage(final Activity a, final Info info,
                                       final String promptSrc, final String prompt) {
        final ImageCfg cfg = loadImageCfg(a);
        if (!"hex".equals(cfg.provider)) {
            toast(a, "当前只支持 Hex");
            return;
        }
        Busy.start(a, "生图中", true);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    ImgResult r = hexGenerate(a, cfg, prompt, new ProgressCb() {
                        @Override
                        public void onProgress(final int percent) {
                            a.runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    Busy.setLabel("生图中 " + percent + "%");
                                }
                            });
                        }
                    });
                    a.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                replacePromptImage(a, info, promptSrc, prompt, r);
                                Busy.stop();
                                toast(a, "生图完成 " + r.width + "×" + r.height);
                            } catch (Throwable t) {
                                Busy.stop();
                                Busy.flash(a, "保存失败：" + shortMsg(t), 3000);
                                log(a, "replacePromptImage: " + t);
                            }
                        }
                    });
                } catch (final Throwable t) {
                    a.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            Busy.stop();
                            Busy.flash(a, "生图失败：" + shortMsg(t), 3000);
                        }
                    });
                    log(a, "hexGenerate: " + t);
                }
            }
        }, "ai-image").start();
    }

    private static void replacePromptImage(Activity a, Info info, String promptSrc,
                                           String prompt, ImgResult r) throws Exception {
        String imgSrc = "ai://img/" + System.currentTimeMillis() + ".png";
        File f = imageFileFor(info.book, imgSrc);
        File dir = f.getParentFile();
        if (dir != null && !dir.exists()) {
            dir.mkdirs();
        }
        FileOutputStream fos = new FileOutputStream(f, false);
        try {
            fos.write(r.png);
        } finally {
            fos.close();
        }
        updateImageMeta(info.book, promptSrc, imgSrc, prompt, r);
        String fresh = readContent(info);
        if (fresh == null) {
            fresh = info.content;
        }
        String oldTag = null;
        String[] qs = new String[]{"\"", "'"};
        for (int i = 0; i < qs.length; i++) {
            String t = "<img src=" + qs[i] + promptSrc + qs[i] + ">";
            if (fresh.contains(t)) {
                oldTag = t;
                break;
            }
        }
        if (oldTag == null) {
            throw new Exception("正文里找不到卡片标签");
        }
        String newTag = "<img src=\"" + imgSrc + "\">";
        int pos = fresh.indexOf(oldTag);
        String content = fresh.replace(oldTag, newTag);
        int oldJ = getJ0();
        int delta = 0;
        if (oldJ > 0 && pos >= 0 && pos < oldJ) {
            delta = newTag.length() - oldTag.length();
        }
        writeContent(info, content);
        if (info.index == currentIndex()) {
            if (delta != 0) {
                setJ0(oldJ + delta);
            }
            reloadChapter(info.index);
        }
    }

    private static void updateImageMeta(Object book, String promptSrc, String imgSrc,
                                        String prompt, ImgResult r) {
        try {
            File dir = imageFileFor(book, promptSrc).getParentFile().getParentFile();
            File meta = new File(dir, "ai_images.json");
            synchronized (META_LOCK) {
                JSONObject root = meta.exists() ? new JSONObject(readText(meta)) : new JSONObject();
                JSONObject o = root.optJSONObject(promptSrc);
                if (o == null) {
                    o = new JSONObject();
                    root.put(promptSrc, o);
                }
                o.put("prompt", prompt);
                o.put("image_src", imgSrc);
                o.put("width", r.width);
                o.put("height", r.height);
                o.put("seed", r.seed);
                o.put("ms", r.ms);
                o.put("status", "done");
                o.put("ts", System.currentTimeMillis());
                writeText(meta, root.toString(2));
            }
        } catch (Throwable t) {
        }
    }

    private static void manageImage(final Activity a, final boolean readMode) {
        post(a, new Runnable() {
            @Override
            public void run() {
                manageImageNow(a, readMode);
            }
        });
    }

    private static void manageImageNow(final Activity a, final boolean readMode) {
        dismissActiveSheet();
        final ImageCfg c = loadImageCfg(a);
        final boolean ld = "localdream".equals(providerKey(c.provider));
        final boolean td = "turnipdream".equals(providerKey(c.provider));
        final boolean nm = "nightmare".equals(providerKey(c.provider));
        final boolean remote = "remote".equals(providerKey(c.provider));
        String status = providerName(c.provider)
                + (remote || nm || td ? "" : " · " + ("normal".equals(c.mode) || ld ? "正常" : "极简"))
                + (remote ? "" : " · " + c.width + "×" + c.height);
        Sheet sh = new Sheet(a, "生图设置", status, true, readMode);
        sh.kind = "image";
        sh.section("来源与参数");
        sh.row("◈", "来源", providerName(c.provider), false, new Runnable() {
            @Override
            public void run() {
                chooseProvider(a, c, readMode);
            }
        });
        if (nm) {
            sh.row("▦", "地址", c.base, false, new Runnable() {
                @Override
                public void run() {
                    editDialog(a, "Nightmare 地址（通常 http://127.0.0.1:8820）", c.base,
                            readMode, new TextCallback() {
                                @Override
                                public void onText(String v) {
                                    c.base = v.trim();
                                    try {
                                        saveImageCfg(a, c);
                                    } catch (Throwable t) {
                                        showError(a, "保存失败", t);
                                    }
                                    manageImage(a, readMode);
                                }
                            });
                }
            });
            sh.row("◇", "Token", c.token.length() == 0 ? "未填写" : "已填写", false, new Runnable() {
                @Override
                public void run() {
                    editDialog(a, "Nightmare Token", c.token, readMode, new TextCallback() {
                        @Override
                        public void onText(String v) {
                            c.token = v.trim();
                            try {
                                saveImageCfg(a, c);
                            } catch (Throwable t) {
                                showError(a, "保存失败", t);
                            }
                            manageImage(a, readMode);
                        }
                    });
                }
            });
        }
        if (remote) {
            sh.row("▦", "接口配置（JSON）", "url / body / image_path / format", false, new Runnable() {
                @Override
                public void run() {
                    editRemoteConfig(a, c, readMode);
                }
            });
        } else {
            if (!ld && !nm && !td) {
                sh.row("◉", "模式", "normal".equals(c.mode) ? "正常（发全部参数）" : "极简（只发 prompt）",
                        true, new Runnable() {
                    @Override
                    public void run() {
                        c.mode = "normal".equals(c.mode) ? "minimal" : "normal";
                        try {
                            saveImageCfg(a, c);
                        } catch (Throwable t) {
                            showError(a, "保存失败", t);
                        }
                        manageImage(a, readMode);
                    }
                });
            }
            sh.row("▣", "尺寸", c.width + "×" + c.height, false, new Runnable() {
                @Override
                public void run() {
                    if (ld || td) {
                        chooseSizeLd(a, c, readMode);
                    } else {
                        chooseSize(a, c, readMode);
                    }
                }
            });
            if (ld) {
                sh.row("◐", "宽高比", c.aspect.length() == 0 ? "不指定" : c.aspect, false, new Runnable() {
                    @Override
                    public void run() {
                        chooseAspect(a, c, readMode);
                    }
                });
                sh.row("◑", "调度器", c.scheduler, false, new Runnable() {
                    @Override
                    public void run() {
                        chooseSchedulerLd(a, c, readMode);
                    }
                });
            }
            if (td) {
                sh.row("▦", "生图地址", c.base, false, new Runnable() {
                    @Override
                    public void run() {
                        editDialog(a, "TurnipDream 生图地址（默认 8081）", c.base, readMode,
                                new TextCallback() {
                                    @Override
                                    public void onText(String v) {
                                        c.base = v.trim();
                                        try {
                                            saveImageCfg(a, c);
                                        } catch (Throwable t) {
                                            showError(a, "保存失败", t);
                                        }
                                    }
                                });
                    }
                });
                sh.row("◇", "LoRA 地址", c.loraBase, false, new Runnable() {
                    @Override
                    public void run() {
                        editDialog(a, "TurnipDream LoRA 地址（默认 8082）", c.loraBase, readMode,
                                new TextCallback() {
                                    @Override
                                    public void onText(String v) {
                                        c.loraBase = v.trim();
                                        try {
                                            saveImageCfg(a, c);
                                        } catch (Throwable t) {
                                            showError(a, "保存失败", t);
                                        }
                                    }
                                });
                    }
                });
                sh.row("◑", "调度器", c.scheduler, false, new Runnable() {
                    @Override
                    public void run() {
                        chooseSchedulerLd(a, c, readMode);
                    }
                });
                sh.row("◇", "LoRA", c.loraNames.length() == 0 ? "未选择" : c.loraNames,
                        false, new Runnable() {
                    @Override
                    public void run() {
                        turnipLoraDialog(a, c, readMode);
                    }
                });
            }
            if (nm) {
                sh.row("◑", "采样器", c.sampler, false, new Runnable() {
                    @Override
                    public void run() {
                        chooseNightmareSampler(a, c, readMode);
                    }
                });
                sh.row("◒", "调度器", c.scheduler, false, new Runnable() {
                    @Override
                    public void run() {
                        chooseNightmareScheduler(a, c, readMode);
                    }
                });
                sh.row("◇", "LoRA（可选）", c.loras.length() == 0 ? "未设置" : c.loras,
                        false, new Runnable() {
                    @Override
                    public void run() {
                        editLoraDialog(a, c, readMode);
                    }
                });
            }
            sh.row("▨", "负向词", brief(c.negative), false, new Runnable() {
                @Override
                public void run() {
                    editDialog(a, "负向词", c.negative, readMode, new TextCallback() {
                        @Override
                        public void onText(String v) {
                            c.negative = v;
                            try {
                                saveImageCfg(a, c);
                            } catch (Throwable t) {
                                showError(a, "保存失败", t);
                            }
                        }
                    });
                }
            });
            sh.row("◇", "步数", String.valueOf(c.steps), false, new Runnable() {
                @Override
                public void run() {
                    inputInt(a, "步数（1~60）", c.steps, 1, 60, new IntCallback() {
                        @Override
                        public void onInt(int v) {
                            c.steps = v;
                            try {
                                saveImageCfg(a, c);
                            } catch (Throwable t) {
                                showError(a, "保存失败", t);
                            }
                            manageImage(a, readMode);
                        }
                    });
                }
            });
            sh.row("◆", "CFG", String.valueOf(c.cfg), false, new Runnable() {
                @Override
                public void run() {
                    inputCfg(a, c, readMode);
                }
            });
            sh.row("◷", "超时", c.timeoutSec + " 秒", false, new Runnable() {
                @Override
                public void run() {
                    inputInt(a, "超时（60~3600 秒）", c.timeoutSec, 60, 3600, new IntCallback() {
                        @Override
                        public void onInt(int v) {
                            c.timeoutSec = v;
                            try {
                                saveImageCfg(a, c);
                            } catch (Throwable t) {
                                showError(a, "保存失败", t);
                            }
                            manageImage(a, readMode);
                        }
                    });
                }
            });
        }

        sh.section("队列与自动");
        sh.row("▶", "自动生图", c.autoEnabled ? "开" : "关", true, new Runnable() {
            @Override
            public void run() {
                c.autoEnabled = !c.autoEnabled;
                try {
                    saveImageCfg(a, c);
                } catch (Throwable t) {
                    showError(a, "保存失败", t);
                }
                toast(a, c.autoEnabled ? "自动生图已开" : "自动生图已关");
                manageImage(a, readMode);
            }
        });
        sh.row("◔", "生图间隔", (c.intervalMs / 1000.0) + " 秒", false, new Runnable() {
            @Override
            public void run() {
                inputInterval(a, c, readMode);
            }
        });
        sh.row("▷", "提前量", ("chapters".equals(c.autoScope) ? c.autoAhead + " 章" : c.autoAhead + " 张"),
                false, new Runnable() {
            @Override
            public void run() {
                chooseAhead(a, c, readMode);
            }
        });

        sh.section("显示");
        sh.row("▤", "图片显示", displayModeName(c.displayMode), false, new Runnable() {
            @Override
            public void run() {
                chooseDisplayMode(a, c, readMode);
            }
        });

        sh.section("测试与说明");
        sh.row("▷", "测试生图", "固定提示词出一张", true, new Runnable() {
            @Override
            public void run() {
                testImage(a);
            }
        });
        sh.row("◍", "生图设置说明", "来源/参数/队列", false, new Runnable() {
            @Override
            public void run() {
                showHelp(a, "生图设置说明",
                        "来源：Hex / LocalDream / 远程，参数互相独立。\n"
                        + "极简：只发 prompt；正常：发尺寸、步数、CFG 等。\n"
                        + "自动生图：阅读时按提前量自动补图。\n"
                        + "生图间隔：两张图之间至少隔多久。\n"
                        + "提前量：向前预生成几张（或几章）。");
            }
        });
        sh.show();
    }

    private static void manageAuto(final Activity a, final boolean readMode) {
        post(a, new Runnable() {
            @Override
            public void run() {
                manageAutoNow(a, readMode);
            }
        });
    }

    private static void manageAutoNow(final Activity a, final boolean readMode) {
        dismissActiveSheet();
        final Cfg c = loadConfig(a);
        final AutoCfg au = c.auto;
        String status = (au.promptEnabled ? "自动配词开" : "自动配词关")
                + " · " + ("words".equals(au.mode) ? "按块" : "按章节");
        Sheet sh = new Sheet(a, "自动模式", status, true, readMode);
        sh.kind = "auto";

        sh.section("总开关");
        sh.row("▶", "自动配词", au.promptEnabled ? "开" : "关", true, new Runnable() {
            @Override
            public void run() {
                au.promptEnabled = !au.promptEnabled;
                try {
                    saveConfig(a, c);
                } catch (Throwable t) {
                    showError(a, "保存失败", t);
                }
                manageAuto(a, readMode);
            }
        });
        if (readMode) {
            sh.row("↻", "立即检查一次", "按当前阅读位置", true, new Runnable() {
                @Override
                public void run() {
                    try {
                        autoTick(a, true);
                        toast(a, "已检查一次");
                    } catch (Throwable t) {
                        showError(a, "检查失败", t);
                    }
                }
            });
        }

        sh.section("章节模式");
        sh.row("▤", "预配章数", au.prefetch + " 章", false, new Runnable() {
            @Override
            public void run() {
                inputInt(a, "预配章数（1~10）", au.prefetch, 1, 10, new IntCallback() {
                    @Override
                    public void onInt(int v) {
                        au.prefetch = v;
                        try {
                            saveConfig(a, c);
                        } catch (Throwable t) {
                            showError(a, "保存失败", t);
                        }
                        manageAuto(a, readMode);
                    }
                });
            }
        });
        sh.row("◷", "单章上限", au.chapterLimit + " 字", false, new Runnable() {
            @Override
            public void run() {
                inputInt(a, "单章上限（5000~100000 字）", au.chapterLimit, 5000, 100000, new IntCallback() {
                    @Override
                    public void onInt(int v) {
                        au.chapterLimit = v;
                        try {
                            saveConfig(a, c);
                        } catch (Throwable t) {
                            showError(a, "保存失败", t);
                        }
                        manageAuto(a, readMode);
                    }
                });
            }
        });
        sh.row("◫", "最大并发", String.valueOf(au.concurrency), false, new Runnable() {
            @Override
            public void run() {
                inputInt(a, "最大并发（1~4）", au.concurrency, 1, 4, new IntCallback() {
                    @Override
                    public void onInt(int v) {
                        au.concurrency = v;
                        try {
                            saveConfig(a, c);
                        } catch (Throwable t) {
                            showError(a, "保存失败", t);
                        }
                        manageAuto(a, readMode);
                    }
                });
            }
        });
        sh.row("▣", "自动缓存", au.autoCache ? "开" : "关", true, new Runnable() {
            @Override
            public void run() {
                au.autoCache = !au.autoCache;
                try {
                    saveConfig(a, c);
                } catch (Throwable t) {
                    showError(a, "保存失败", t);
                }
                manageAuto(a, readMode);
            }
        });

        sh.section("块模式");
        sh.row("◈", "配词模式", "words".equals(au.mode) ? "按块" : "按章节", true, new Runnable() {
            @Override
            public void run() {
                au.mode = "words".equals(au.mode) ? "chapters" : "words";
                try {
                    saveConfig(a, c);
                } catch (Throwable t) {
                    showError(a, "保存失败", t);
                }
                manageAuto(a, readMode);
            }
        });
        sh.row("▦", "块大小", au.chunkSize + " 字", false, new Runnable() {
            @Override
            public void run() {
                inputInt(a, "块大小（1000~5000 字）", au.chunkSize, 1000, 5000, new IntCallback() {
                    @Override
                    public void onInt(int v) {
                        au.chunkSize = v;
                        try {
                            saveConfig(a, c);
                        } catch (Throwable t) {
                            showError(a, "保存失败", t);
                        }
                        manageAuto(a, readMode);
                    }
                });
            }
        });
        sh.row("▧", "前方块数", au.aheadChunks + " 块", false, new Runnable() {
            @Override
            public void run() {
                inputInt(a, "前方块数（1~7）", au.aheadChunks, 1, 7, new IntCallback() {
                    @Override
                    public void onInt(int v) {
                        au.aheadChunks = v;
                        try {
                            saveConfig(a, c);
                        } catch (Throwable t) {
                            showError(a, "保存失败", t);
                        }
                        manageAuto(a, readMode);
                    }
                });
            }
        });

        sh.section("重试与提示");
        sh.row("↻", "最大重试", au.retries + " 次", false, new Runnable() {
            @Override
            public void run() {
                inputInt(a, "最大重试次数（0~5）", au.retries, 0, 5, new IntCallback() {
                    @Override
                    public void onInt(int v) {
                        au.retries = v;
                        try {
                            saveConfig(a, c);
                        } catch (Throwable t) {
                            showError(a, "保存失败", t);
                        }
                        manageAuto(a, readMode);
                    }
                });
            }
        });
        sh.row("◷", "重试间隔", au.retryDelay + " 秒", false, new Runnable() {
            @Override
            public void run() {
                inputInt(a, "重试间隔（5~300 秒）", au.retryDelay, 5, 300, new IntCallback() {
                    @Override
                    public void onInt(int v) {
                        au.retryDelay = v;
                        try {
                            saveConfig(a, c);
                        } catch (Throwable t) {
                            showError(a, "保存失败", t);
                        }
                        manageAuto(a, readMode);
                    }
                });
            }
        });
        sh.row("◍", "失败提示", au.failHint ? "开" : "关", true, new Runnable() {
            @Override
            public void run() {
                au.failHint = !au.failHint;
                try {
                    saveConfig(a, c);
                } catch (Throwable t) {
                    showError(a, "保存失败", t);
                }
                manageAuto(a, readMode);
            }
        });
        sh.row("◍", "自动模式说明", "参数含义与推荐值", false, new Runnable() {
            @Override
            public void run() {
                showHelp(a, "自动模式说明",
                        "按章节：一章一次请求，适合普通章节。\n"
                        + "按块：按块发送，适合超长章节。\n"
                        + "单章上限：超过后自动切块。\n"
                        + "块大小/前方块数：块模式的切块与提前量。\n"
                        + "重试：失败后的次数与间隔。");
            }
        });
        sh.show();
    }

    private static void manageImageLegacy(final Activity a, final boolean readMode) {
        final ImageCfg c = loadImageCfg(a);
        String key = providerKey(c.provider);
        java.util.ArrayList<String> labels = new java.util.ArrayList<String>();
        java.util.ArrayList<Integer> acts = new java.util.ArrayList<Integer>();
        labels.add("❓ 生图设置说明");
        acts.add(Integer.valueOf(99));
        labels.add("生图来源：" + providerName(c.provider));
        acts.add(Integer.valueOf(0));
        if ("hex".equals(key)) {
            labels.add("模式：" + ("normal".equals(c.mode) ? "正常" : "极简"));
            acts.add(Integer.valueOf(1));
            if ("normal".equals(c.mode)) {
                labels.add("尺寸：" + c.width + "×" + c.height);
                acts.add(Integer.valueOf(2));
                labels.add("负向词：" + brief(c.negative));
                acts.add(Integer.valueOf(3));
                labels.add("步数：" + c.steps);
                acts.add(Integer.valueOf(4));
                labels.add("CFG：" + c.cfg);
                acts.add(Integer.valueOf(5));
            }
            labels.add("超时：" + c.timeoutSec + " 秒");
            acts.add(Integer.valueOf(6));
        } else if ("localdream".equals(key)) {
            labels.add("尺寸：" + c.width + "×" + c.height
                    + (c.aspect.length() == 0 ? "" : "（" + c.aspect + "）"));
            acts.add(Integer.valueOf(2));
            labels.add("宽高比（可选）：" + (c.aspect.length() == 0 ? "不指定" : c.aspect));
            acts.add(Integer.valueOf(10));
            labels.add("调度器：" + c.scheduler);
            acts.add(Integer.valueOf(11));
            labels.add("负向词：" + brief(c.negative));
            acts.add(Integer.valueOf(3));
            labels.add("步数：" + c.steps);
            acts.add(Integer.valueOf(4));
            labels.add("CFG：" + c.cfg);
            acts.add(Integer.valueOf(5));
            labels.add("超时：" + c.timeoutSec + " 秒");
            acts.add(Integer.valueOf(6));
        } else {
            labels.add("接口配置（JSON）");
            acts.add(Integer.valueOf(12));
        }
        labels.add("自动生图：" + (c.autoEnabled ? "开" : "关"));
        acts.add(Integer.valueOf(20));
        labels.add("生图间隔：" + (c.intervalMs / 1000.0) + " 秒");
        acts.add(Integer.valueOf(21));
        labels.add("提前量：" + ("chapters".equals(c.autoScope) ? c.autoAhead + " 章" : c.autoAhead + " 张"));
        acts.add(Integer.valueOf(22));
        labels.add("图片显示：" + displayModeName(c.displayMode));
        acts.add(Integer.valueOf(24));
        labels.add("测试生图");
        acts.add(Integer.valueOf(23));

        new AlertDialog.Builder(a)
                .setTitle("生图设置")
                .setItems(icons(labels), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        final int act = acts.get(which).intValue();
                        try {
                            switch (act) {
                                case 0:
                                    chooseProvider(a, c, readMode);
                                    break;
                                case 1:
                                    c.mode = "normal".equals(c.mode) ? "minimal" : "normal";
                                    saveImageCfg(a, c);
                                    manageImage(a, readMode);
                                    break;
                                case 2:
                                    if ("localdream".equals(providerKey(c.provider))) {
                                        chooseSizeLd(a, c, readMode);
                                    } else {
                                        chooseSize(a, c, readMode);
                                    }
                                    break;
                                case 3:
                                    editDialog(a, "负向词", c.negative, readMode, new TextCallback() {
                                        @Override
                                        public void onText(String v) {
                                            c.negative = v;
                                            try {
                                                saveImageCfg(a, c);
                                            } catch (Throwable t) {
                                                showError(a, "保存失败", t);
                                            }
                                        }
                                    });
                                    break;
                                case 4:
                                    inputInt(a, "步数（1~60）", c.steps, 1, 60, new IntCallback() {
                                        @Override
                                        public void onInt(int v) {
                                            c.steps = v;
                                            try {
                                                saveImageCfg(a, c);
                                                toast(a, "已保存：步数 " + v);
                                            } catch (Throwable t) {
                                                showError(a, "保存失败", t);
                                            }
                                            manageImage(a, readMode);
                                        }
                                    });
                                    break;
                                case 5:
                                    inputCfg(a, c, readMode);
                                    break;
                                case 6:
                                    inputInt(a, "超时（60~3600 秒）", c.timeoutSec, 60, 3600, new IntCallback() {
                                        @Override
                                        public void onInt(int v) {
                                            c.timeoutSec = v;
                                            try {
                                                saveImageCfg(a, c);
                                            } catch (Throwable t) {
                                                showError(a, "保存失败", t);
                                            }
                                            manageImage(a, readMode);
                                        }
                                    });
                                    break;
                                case 10:
                                    chooseAspect(a, c, readMode);
                                    break;
                                case 11:
                                    chooseSchedulerLd(a, c, readMode);
                                    break;
                                case 12:
                                    editRemoteConfig(a, c, readMode);
                                    break;
                                case 20:
                                    c.autoEnabled = !c.autoEnabled;
                                    saveImageCfg(a, c);
                                    if (c.autoEnabled) {
                                        toast(a, "自动生图已开启：从当前阅读位置往后补图");
                                    }
                                    manageImage(a, readMode);
                                    break;
                                case 21:
                                    inputInterval(a, c, readMode);
                                    break;
                                case 22:
                                    chooseAhead(a, c, readMode);
                                    break;
                                case 23:
                                    testImage(a);
                                    break;
                                case 99:
                                    showHelp(a, "生图设置说明",
                                            "【这个页面是干什么的】\n"
                                            + "把 AI 配好的文字提示词，交给本地/远程生图程序，变成书里的插图。\n\n"
                                            + "【生图来源】\n"
                                            + "· Hex：最常用，默认连本机 127.0.0.1:8081。\n"
                                            + "· LocalDream：手机本地生图，兼容 Hex 接口。\n"
                                            + "· 远程 / 自定义端口：自己填接口地址和参数。\n"
                                            + "三个来源的设置分开保存，切换不会互相覆盖。\n\n"
                                            + "【Hex / LocalDream 参数】\n"
                                            + "· 模式：极简只发提示词；正常会发步数、CFG、尺寸等。\n"
                                            + "· 尺寸：图片分辨率。LocalDream 可直接选比例（4:3、16:9…）。\n"
                                            + "· 负向词：不想出现的东西，如 low quality。\n"
                                            + "· 步数 / CFG：越大越细但越慢，默认 6 / 1.0 就够。\n"
                                            + "· 超时：单张图最多等多久。\n\n"
                                            + "【远程接口】\n"
                                            + "填一段 JSON，说明请求发到哪、参数怎么放、图片从哪个字段取。\n"
                                            + "body 里可用 {{prompt}}、{{width}}、{{height}} 占位。\n"
                                            + "format 支持 rgb（裸 RGB）、png、jpeg。\n\n"
                                            + "【自动/批量】\n"
                                            + "· 自动生图：阅读时自动把前面的提示词变成图。\n"
                                            + "· 生图间隔：两张图之间至少隔多久，防止设备过热。\n"
                                            + "· 提前量：向前预生成几张（或几章）。\n\n"
                                            + "【图片显示】\n"
                                            + "铺满正文宽度：图更大；阅读器默认：保持原样。");
                                    break;
                                case 24:
                                    chooseDisplayMode(a, c, readMode);
                                    break;
                                default:
                                    break;
                            }
                        } catch (Throwable t) {
                            showError(a, "操作失败", t);
                        }
                    }
                })
                .setNegativeButton("返回", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        reopen(a, readMode);
                    }
                })
                .show();
    }

    private static void chooseProvider(final Activity a, final ImageCfg c, final boolean readMode) {
        final String[] names = new String[]{ic("Hex（8081）"), ic("LocalDream（兼容 Hex）"),
                "🥕 TurnipDream（8081 生图 / 8082 LoRA）", "🐴 Nightmare（8820 / A1111）",
                ic("远程 / 自定义端口")};
        new AlertDialog.Builder(a)
                .setTitle("生图来源")
                .setItems(names, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        String p = which == 0 ? "hex" : (which == 1 ? "localdream"
                                : (which == 2 ? "turnipdream"
                                : (which == 3 ? "nightmare" : "remote")));
                        try {
                            // 只改根配置，各来源的参数各自保留
                            File f = new File(base(a), "ai_image.json");
                            JSONObject o = f.exists() ? new JSONObject(readText(f)) : new JSONObject();
                            o.put("provider", p);
                            writeText(f, o.toString(2));
                        } catch (Throwable t) {
                            showError(a, "保存失败", t);
                        }
                        manageImage(a, readMode);
                    }
                })
                .show();
    }

    private static void editLoraDialog(final Activity a, final ImageCfg c, final boolean readMode) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = dp(a, 16);
        box.setPadding(p, dp(a, 8), p, dp(a, 8));
        TextView tip = new TextView(a);
        tip.setText("示例：Turbo-ANIMA-v4.safetensors@0.8\n"
                + "多个用英文逗号分隔；@ 后是权重，可省略（默认 1.0）。");
        tip.setTextSize(12);
        tip.setPadding(0, 0, 0, dp(a, 8));
        box.addView(tip);
        final EditText et = new EditText(a);
        et.setText(c.loras);
        et.setSingleLine(false);
        et.setMinLines(3);
        et.setGravity(Gravity.TOP | Gravity.START);
        et.setTypeface(Typeface.MONOSPACE);
        et.setTextSize(12);
        box.addView(et);
        new AlertDialog.Builder(a)
                .setTitle("LoRA 文件名")
                .setView(box)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        c.loras = et.getText().toString().trim();
                        try {
                            saveImageCfg(a, c);
                        } catch (Throwable t) {
                            showError(a, "保存失败", t);
                        }
                        manageImage(a, readMode);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static void turnipLoraDialog(final Activity a, final ImageCfg c, final boolean readMode) {
        final ProgressDialog pd = ProgressDialog.show(a, "", "读取 LoRA 列表…", true, false);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String lb = c.loraBase == null ? "" : c.loraBase.trim();
                    if (lb.length() == 0) {
                        lb = "http://127.0.0.1:8082";
                    }
                    while (lb.endsWith("/")) {
                        lb = lb.substring(0, lb.length() - 1);
                    }
                    HttpURLConnection conn = (HttpURLConnection) new URL(lb + "/loras").openConnection();
                    conn.setConnectTimeout(15000);
                    conn.setReadTimeout(30000);
                    String resp = readAll(conn.getInputStream());
                    final JSONObject o = new JSONObject(resp);
                    final boolean supported = o.optBoolean("supported", false);
                    final JSONArray arr = o.optJSONArray("loras");
                    final java.util.ArrayList<String> names = new java.util.ArrayList<String>();
                    if (arr != null) {
                        for (int i = 0; i < arr.length(); i++) {
                            JSONObject x = arr.optJSONObject(i);
                            if (x != null) {
                                String n = x.optString("name", "");
                                if (n.length() > 0) {
                                    names.add(n);
                                }
                            }
                        }
                    }
                    a.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            pd.dismiss();
                            if (!supported) {
                                toast(a, "当前模型不支持 LoRA");
                                return;
                            }
                            if (names.isEmpty()) {
                                toast(a, "没有已导入的 LoRA");
                                return;
                            }
                            java.util.HashMap<String, Double> current = new java.util.HashMap<String, Double>();
                            String text = c.loraNames;
                            if (text == null || text.trim().length() == 0) {
                                text = o.optString("selection", "");
                            }
                            String[] parts = text == null ? new String[0] : text.split(",");
                            for (int i = 0; i < parts.length; i++) {
                                String p = parts[i].trim();
                                if (p.length() == 0) {
                                    continue;
                                }
                                int at = p.lastIndexOf('@');
                                String n = at > 0 ? p.substring(0, at).trim() : p;
                                double w = 1.0;
                                if (at > 0) {
                                    try {
                                        w = Double.parseDouble(p.substring(at + 1).trim());
                                    } catch (Throwable ignored) {
                                    }
                                }
                                current.put(n, Double.valueOf(w));
                            }

                            LinearLayout box = new LinearLayout(a);
                            box.setOrientation(LinearLayout.VERTICAL);
                            int pad = dp(a, 16);
                            box.setPadding(pad, dp(a, 6), pad, dp(a, 6));
                            final java.util.ArrayList<android.widget.CheckBox> checks =
                                    new java.util.ArrayList<android.widget.CheckBox>();
                            final java.util.ArrayList<EditText> weights = new java.util.ArrayList<EditText>();
                            for (int i = 0; i < names.size(); i++) {
                                final String n = names.get(i);
                                LinearLayout row = new LinearLayout(a);
                                row.setOrientation(LinearLayout.HORIZONTAL);
                                row.setGravity(Gravity.CENTER_VERTICAL);
                                row.setPadding(0, dp(a, 4), 0, dp(a, 4));
                                android.widget.CheckBox cb = new android.widget.CheckBox(a);
                                cb.setText(n);
                                cb.setTextSize(13);
                                cb.setChecked(current.containsKey(n));
                                cb.setLayoutParams(new LinearLayout.LayoutParams(0,
                                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                                final EditText w = new EditText(a);
                                w.setSingleLine(true);
                                w.setInputType(InputType.TYPE_CLASS_NUMBER
                                        | InputType.TYPE_NUMBER_FLAG_DECIMAL);
                                w.setTextSize(12);
                                w.setHint("1.0");
                                w.setText(String.valueOf(current.containsKey(n)
                                        ? current.get(n) : Double.valueOf(1.0)));
                                w.setEnabled(cb.isChecked());
                                LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(dp(a, 56),
                                        ViewGroup.LayoutParams.WRAP_CONTENT);
                                wlp.leftMargin = dp(a, 8);
                                w.setLayoutParams(wlp);
                                cb.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
                                    @Override
                                    public void onCheckedChanged(android.widget.CompoundButton b, boolean checked) {
                                        w.setEnabled(checked);
                                    }
                                });
                                row.addView(cb);
                                row.addView(w);
                                box.addView(row);
                                checks.add(cb);
                                weights.add(w);
                            }
                            ScrollView sv = new ScrollView(a);
                            sv.addView(box);
                            int h = (int) (a.getResources().getDisplayMetrics().heightPixels * 0.6f);
                            sv.setLayoutParams(new ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT, h));
                            new AlertDialog.Builder(a)
                                    .setTitle("选择 LoRA（勾选后可改权重）")
                                    .setView(sv)
                                    .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                                        @Override
                                        public void onClick(DialogInterface d, int which) {
                                            StringBuilder sb = new StringBuilder();
                                            for (int i = 0; i < names.size(); i++) {
                                                if (!checks.get(i).isChecked()) {
                                                    continue;
                                                }
                                                double w = 1.0;
                                                try {
                                                    w = Double.parseDouble(weights.get(i).getText().toString().trim());
                                                } catch (Throwable ignored) {
                                                }
                                                w = Math.max(0.0, Math.min(2.0, w));
                                                if (sb.length() > 0) {
                                                    sb.append(",");
                                                }
                                                sb.append(names.get(i));
                                                if (Math.abs(w - 1.0) > 0.001) {
                                                    sb.append("@").append(w);
                                                }
                                            }
                                            c.loraNames = sb.toString();
                                            try {
                                                saveImageCfg(a, c);
                                            } catch (Throwable t) {
                                                showError(a, "保存失败", t);
                                            }
                                            manageImage(a, readMode);
                                        }
                                    })
                                    .setNegativeButton("取消", null)
                                    .show();
                        }
                    });
                } catch (final Throwable t) {
                    a.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            pd.dismiss();
                            showError(a, "读取 LoRA 失败", t);
                        }
                    });
                }
            }
        }, "turnip-loras").start();
    }

    private static void chooseNightmareSampler(final Activity a, final ImageCfg c, final boolean readMode) {
        final String[] names = new String[]{
                "Euler", "Euler A", "Heun (2x slower)", "DPM++ 2M", "DPM++ 2M SDE",
                "ER-SDE", "Res Multistep", "iPNDM", "LCM"};
        final String[] values = new String[]{
                "Euler", "Euler A", "Heun", "DPM++ 2M", "DPM++ 2M SDE",
                "ER-SDE", "Res Multistep", "iPNDM", "LCM"};
        new AlertDialog.Builder(a)
                .setTitle("采样器（Nightmare）")
                .setItems(names, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        c.sampler = values[which];
                        try {
                            saveImageCfg(a, c);
                        } catch (Throwable t) {
                            showError(a, "保存失败", t);
                        }
                        manageImage(a, readMode);
                    }
                })
                .show();
    }

    private static void chooseNightmareScheduler(final Activity a, final ImageCfg c, final boolean readMode) {
        final String[] names = new String[]{
                "普通", "Karras", "Exponential", "SGM Uniform", "Bong Tangent",
                "简单", "Beta", "线性二次", "Beta57", "Radiance Shift"};
        final String[] values = new String[]{
                "Normal", "Karras", "Exponential", "SGM Uniform", "Bong Tangent",
                "Simple", "Beta", "Linear Quadratic", "Beta57", "Radiance Shift"};
        new AlertDialog.Builder(a)
                .setTitle("调度器（Nightmare）")
                .setItems(names, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        c.scheduler = values[which];
                        try {
                            saveImageCfg(a, c);
                        } catch (Throwable t) {
                            showError(a, "保存失败", t);
                        }
                        manageImage(a, readMode);
                    }
                })
                .show();
    }

    private static void chooseSchedulerLd(final Activity a, final ImageCfg c, final boolean readMode) {
        final String[] names = new String[]{
                "Euler A", "Euler", "LCM", "DPM++ 2M", "DPM++ 2M SDE"};
        final String[] values = new String[]{
                "euler_a", "euler", "lcm", "dpm", "dpm_sde"};
        new AlertDialog.Builder(a)
                .setTitle("调度器（LocalDream）")
                .setItems(names, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        c.scheduler = values[which];
                        c.sampler = values[which];
                        try {
                            saveImageCfg(a, c);
                        } catch (Throwable t) {
                            showError(a, "保存失败", t);
                        }
                        manageImage(a, readMode);
                    }
                })
                .show();
    }

    private static void chooseAspect(final Activity a, final ImageCfg c, final boolean readMode) {
        final String[] names = new String[]{"不指定", "1:1", "3:2", "2:3", "16:9", "9:16", "4:3", "3:4"};
        new AlertDialog.Builder(a)
                .setTitle("宽高比（可选）")
                .setItems(names, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        c.aspect = which == 0 ? "" : names[which];
                        try {
                            saveImageCfg(a, c);
                        } catch (Throwable t) {
                            showError(a, "保存失败", t);
                        }
                        manageImage(a, readMode);
                    }
                })
                .show();
    }

    private static final class ImgFile {
        File file;
        String src;
        Object book;
        String bookUrl;
    }

    private static java.util.List<Object> allBooks() {
        java.util.ArrayList<Object> out = new java.util.ArrayList<Object>();
        try {
            Object db = Class.forName("nh.b").getMethod("a").invoke(null);
            Object dao = db.getClass().getMethod("q").invoke(db);
            Object list = dao.getClass().getMethod("e").invoke(dao);
            if (list instanceof java.util.List) {
                java.util.List<?> l = (java.util.List<?>) list;
                for (int i = 0; i < l.size(); i++) {
                    out.add(l.get(i));
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static String bookUrlOf(Object book) {
        try {
            return str(book.getClass().getMethod("getBookUrl").invoke(book));
        } catch (Throwable t) {
            return "";
        }
    }

    private static java.util.ArrayList<ImgFile> collectAiFiles() {
        java.util.ArrayList<ImgFile> out = new java.util.ArrayList<ImgFile>();
        java.util.List<Object> books = allBooks();
        for (int b = 0; b < books.size(); b++) {
            Object book = books.get(b);
            try {
                File imgDir = imageFileFor(book, "ai://img/x.png").getParentFile();
                File metaFile = new File(imgDir.getParentFile(), "ai_images.json");
                if (!metaFile.exists()) {
                    continue;
                }
                JSONObject meta = new JSONObject(readText(metaFile));
                java.util.HashSet<String> srcs = new java.util.HashSet<String>();
                Iterator<String> keys = meta.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    JSONObject o = meta.optJSONObject(k);
                    if (o != null) {
                        String im = o.optString("image_src", "");
                        if (im.length() > 0) {
                            srcs.add(im);
                        }
                    }
                }
                for (String src : srcs) {
                    try {
                        File f = imageFileFor(book, src);
                        if (f.exists()) {
                            ImgFile imf = new ImgFile();
                            imf.file = f;
                            imf.src = src;
                            imf.book = book;
                            imf.bookUrl = bookUrlOf(book);
                            out.add(imf);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    private static int countAiImages(Activity a) {
        int n = 0;
        try {
            File root = new File(base(a), "book_cache");
            File[] dirs = root.listFiles();
            if (dirs == null) {
                return 0;
            }
            for (File dir : dirs) {
                if (!dir.isDirectory()) {
                    continue;
                }
                File metaFile = new File(dir, "ai_images.json");
                File imgDir = new File(dir, "images");
                if (!metaFile.exists() || !imgDir.exists()) {
                    continue;
                }
                JSONObject meta = new JSONObject(readText(metaFile));
                java.util.HashSet<String> srcs = new java.util.HashSet<String>();
                Iterator<String> keys = meta.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    JSONObject o = meta.optJSONObject(k);
                    if (o != null) {
                        String im = o.optString("image_src", "");
                        if (im.length() > 0) {
                            srcs.add(im);
                        }
                    }
                }
                for (String src : srcs) {
                    String ext = "png";
                    int dot = src.lastIndexOf('.');
                    if (dot >= 0 && dot < src.length() - 1) {
                        ext = src.substring(dot + 1);
                    }
                    if (new File(imgDir, md5(src) + "." + ext).exists()) {
                        n++;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return n;
    }

    private static int cachedCleanCount = -1;

    private static void manageCleanup(final Activity a, final boolean readMode) {
        if (cachedCleanCount >= 0) {
            showCleanupDialog(a, readMode, cachedCleanCount);
            return;
        }
        toast(a, "统计中…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                int n = 0;
                try {
                    n = collectAiFiles().size();
                } catch (Throwable ignored) {
                }
                final int nn = n;
                cachedCleanCount = nn;
                a.runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        showCleanupDialog(a, readMode, nn);
                    }
                });
            }
        }, "ai-clean-count").start();
    }

    private static void showCleanupDialog(final Activity a, final boolean readMode, final int count) {
        final ImageCfg c = loadImageCfg(a);
        final String[] items = new String[]{
                ic("❓ 图片清理说明"),
                ic("当前数量：" + count + " 张（点此刷新）"),
                ic("自动清理：" + (c.cleanEnabled ? "开" : "关")),
                ic("自动上限：" + c.cleanLimit + " 张"),
                ic("立即清理（保留最新 N 张）")
        };
        new AlertDialog.Builder(a)
                .setTitle("图片清理")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        if (which == 0) {
                            showHelp(a, "图片清理说明",
                                    "【作用】\n"
                                    + "全书架所有书的 AI 图片统一管理，防止无限堆积占空间。\n\n"
                                    + "【自动清理】\n"
                                    + "打开任意一本书时检查一次（每天最多一次）。\n"
                                    + "如果全书架 AI 图总数超过“自动上限”，\n"
                                    + "就从生成时间最早的开始删，直到回到上限以内。\n"
                                    + "不分哪本书，所有书一起排队比较时间。\n\n"
                                    + "【手动清理】\n"
                                    + "点“立即清理”，自己填一个数字 N，\n"
                                    + "表示全书架只保留最新 N 张，更早的全部删除。\n\n"
                                    + "【安全处理】\n"
                                    + "删图时会把正文里对应的图片标签一起移除，\n"
                                    + "不会留下破图；提示词和记录也一并清理。\n\n"
                                    + "【统计范围】\n"
                                    + "只统计 AI 生成的图（提示词卡 + 成图），\n"
                                    + "书里的普通插图不动。\n\n"
                                    + "【建议】\n"
                                    + "上限 300~800；手动清理填 200~500 比较合适。");
                            manageCleanup(a, readMode);
                            return;
                        }
                        if (which == 1) {
                            cachedCleanCount = -1;
                            manageCleanup(a, readMode);
                            return;
                        }
                        if (which == 2) {
                            c.cleanEnabled = !c.cleanEnabled;
                            try {
                                saveImageCfg(a, c);
                            } catch (Throwable t) {
                                showError(a, "保存失败", t);
                            }
                            manageCleanup(a, readMode);
                            return;
                        }
                        if (which == 3) {
                            inputInt(a, "自动上限（20~5000 张）", c.cleanLimit, 20, 5000, new IntCallback() {
                                @Override
                                public void onInt(int v) {
                                    c.cleanLimit = v;
                                    try {
                                        saveImageCfg(a, c);
                                    } catch (Throwable t) {
                                        showError(a, "保存失败", t);
                                    }
                                    manageCleanup(a, readMode);
                                }
                            });
                            return;
                        }
                        if (which == 4) {
                            inputInt(a, "保留最新多少张（0~100000）", Math.max(50, c.cleanLimit), 0, 100000, new IntCallback() {
                                @Override
                                public void onInt(int v) {
                                    toast(a, "开始清理，保留最新 " + v + " 张…");
                                    cleanAllBooks(a, v, true);
                                }
                            });
                        }
                    }
                })
                .setNegativeButton("返回", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        reopen(a, readMode);
                    }
                })
                .show();
    }

    private static void cleanAllBooks(final Activity a, final int keep, final boolean manual) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                int removed = 0;
                int total = 0;
                try {
                    java.util.ArrayList<ImgFile> all = collectAiFiles();
                    total = all.size();
                    if (total <= keep) {
                        if (manual) {
                            final int tn = total;
                            a.runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    toast(a, "全书架共 " + tn + " 张，无需清理");
                                }
                            });
                        }
                        return;
                    }
                    java.util.Collections.sort(all, new java.util.Comparator<ImgFile>() {
                        @Override
                        public int compare(ImgFile x, ImgFile y) {
                            return Long.compare(x.file.lastModified(), y.file.lastModified());
                        }
                    });
                    int need = total - keep;
                    java.util.HashMap<Object, java.util.HashSet<String>> byBook =
                            new java.util.HashMap<Object, java.util.HashSet<String>>();
                    for (int i = 0; i < all.size() && removed < need; i++) {
                        ImgFile imf = all.get(i);
                        if (imf.file.delete()) {
                            removed++;
                            java.util.HashSet<String> set = byBook.get(imf.book);
                            if (set == null) {
                                set = new java.util.HashSet<String>();
                                byBook.put(imf.book, set);
                            }
                            set.add(imf.src);
                        }
                    }
                    Object curBook = currentBook();
                    for (Object book : byBook.keySet()) {
                        java.util.HashSet<String> srcs = byBook.get(book);
                        removeTagsForBook(a, book, srcs, book == curBook);
                    }
                } catch (Throwable t) {
                    log(a, "clean: " + t);
                }
                cachedCleanCount = -1;
                final int r = removed;
                final int tn = total;
                if (manual) {
                    a.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            toast(a, "清理完成：删除 " + r + " 张（原有 " + tn + " 张）");
                        }
                    });
                }
            }
        }, "ai-clean").start();
    }

    private static String restoreImageTag(Activity a, Object book, String content, String src) {
        String tag = "<img src=\"" + src + "\">";
        if (!content.contains(tag)) {
            tag = "<img src='" + src + "'>";
            if (!content.contains(tag)) {
                return content;
            }
        }
        String card = cardForImage(a, book, src);
        return content.replace(tag, card);
    }

    private static void removeTagsForBook(Activity a, Object book, java.util.HashSet<String> srcs,
                                          boolean isCurrent) {
        String bookUrl = bookUrlOf(book);
        int curIdx = isCurrent ? currentIndex() : -1;
        int last = Math.min(lastChapterOf(book), 3000);
        for (int i = 0; i <= last; i++) {
            try {
                Object ch = findChapter(bookUrl, i);
                if (ch == null) {
                    continue;
                }
                String content = readContentObj(book, ch);
                if (content == null || !content.contains("ai://")) {
                    continue;
                }
                String nc = content;
                for (String src : srcs) {
                    nc = restoreImageTag(a, book, nc, src);
                }
                if (nc.equals(content)) {
                    continue;
                }
                if (i == curIdx) {
                    int oldJ = getJ0();
                    int delta = 0;
                    for (String src : srcs) {
                        String tag = "<img src=\"" + src + "\">";
                        int p = content.indexOf(tag);
                        if (p >= 0 && oldJ > 0 && p < oldJ) {
                            delta -= tag.length();
                        }
                        tag = "<img src='" + src + "'>";
                        p = content.indexOf(tag);
                        if (p >= 0 && oldJ > 0 && p < oldJ) {
                            delta -= tag.length();
                        }
                    }
                    writeContentObj(book, ch, nc);
                    if (delta != 0) {
                        setJ0(oldJ + delta);
                    }
                    markDirty(book, i);
                    scheduleReload(a, i);
                } else {
                    writeContentObj(book, ch, nc);
                    markDirty(book, i);
                }
            } catch (Throwable ignored) {
            }
        }
        // 清理元数据
        try {
            File imgDir = imageFileFor(book, "ai://img/x.png").getParentFile();
            File metaFile = new File(imgDir.getParentFile(), "ai_images.json");
            if (!metaFile.exists()) {
                return;
            }
            JSONObject meta = new JSONObject(readText(metaFile));
            java.util.ArrayList<String> del = new java.util.ArrayList<String>();
            for (String src : srcs) {
                del.add(src);
                Iterator<String> it = meta.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    JSONObject o = meta.optJSONObject(k);
                    if (o != null && src.equals(o.optString("image_src", ""))) {
                        del.add(k);
                        break;
                    }
                }
            }
            for (String k : del) {
                meta.remove(k);
            }
            writeText(metaFile, meta.toString(2));
        } catch (Throwable ignored) {
        }
    }

    private static void maybeAutoClean(final Activity a) {
        try {
            final ImageCfg c = loadImageCfg(a);
            if (!c.cleanEnabled) {
                return;
            }
            File last = new File(base(a), "ai_clean_last");
            long now = System.currentTimeMillis();
            if (last.exists() && now - last.lastModified() < 24L * 60 * 60 * 1000) {
                return;
            }
            writeText(last, String.valueOf(now));
            cleanAllBooks(a, c.cleanLimit, false);
        } catch (Throwable ignored) {
        }
    }

    private static void editRemoteConfig(final Activity a, final ImageCfg c, final boolean readMode) {
        String def = c.remoteConfig;
        if (def.trim().length() == 0) {
            def = "{\n  \"url\": \"http://127.0.0.1:8081/generate\",\n"
                    + "  \"method\": \"POST\",\n"
                    + "  \"headers\": {},\n"
                    + "  \"body\": {\"prompt\": \"{{prompt}}\", \"width\": \"{{width}}\", \"height\": \"{{height}}\"},\n"
                    + "  \"image_path\": \"image\",\n"
                    + "  \"format\": \"rgb\",\n"
                    + "  \"width_path\": \"width\",\n"
                    + "  \"height_path\": \"height\"\n}";
        }
        editDialog(a, "远程接口 JSON（url/body/image_path/format）", def, readMode, new TextCallback() {
            @Override
            public void onText(String v) {
                c.remoteConfig = v.trim();
                try {
                    saveImageCfg(a, c);
                } catch (Throwable t) {
                    showError(a, "保存失败", t);
                }
            }
        });
    }

    private static String displayModeName(int m) {
        if (m == 0) {
            return "铺满正文宽度";
        }
        return "阅读器默认";
    }

    private static void chooseDisplayMode(final Activity a, final ImageCfg c, final boolean readMode) {
        final String[] names = new String[]{"铺满正文宽度（FULL）", "阅读器默认（DEFAULT）"};
        new AlertDialog.Builder(a)
                .setTitle("图片显示")
                .setItems(names, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        c.displayMode = which == 0 ? 0 : 1;
                        try {
                            saveImageCfg(a, c);
                            refreshImageDisplay(a);
                            applyBookImageStyle(a, which == 0 ? "FULL" : "DEFAULT");
                        } catch (Throwable t) {
                            showError(a, "保存失败", t);
                        }
                        manageImage(a, readMode);
                    }
                })
                .show();
    }

    private static void showHelp(Activity a, String title, String text) {
        TextView tv = new TextView(a);
        tv.setTextSize(13);
        tv.setPadding(24, 12, 24, 12);
        tv.setTextIsSelectable(true);
        tv.setText(text);
        ScrollView sv = new ScrollView(a);
        sv.addView(tv);
        new AlertDialog.Builder(a).setTitle(title).setView(sv)
                .setPositiveButton("知道了", null).show();
    }

    private static String[] previewSource(Activity a, Cfg cfg, Info info) throws Exception {
        String bookUrl = bookUrlOf(info.book);
        boolean word = "words".equals(cfg.auto.mode)
                || (info.content.length() > cfg.auto.chapterLimit);
        if (word) {
            int need = (cfg.auto.aheadChunks + 2) * cfg.auto.chunkSize;
            java.util.ArrayList<Chunk> chunks = buildChunks(info.book, bookUrl,
                    info.index, need, cfg.auto.chunkSize);
            if (!chunks.isEmpty()) {
                int pos = getJ0();
                if (pos < 0) {
                    pos = 0;
                }
                int sp;
                try {
                    sp = stripBlocks(info.content.substring(0,
                            Math.min(pos, info.content.length()))).length();
                } catch (Throwable t) {
                    sp = 0;
                }
                int cursor = 0;
                int acc = 0;
                for (int i = 0; i < chunks.size(); i++) {
                    int len = chunks.get(i).text.length();
                    if (sp < acc + len) {
                        cursor = i;
                        break;
                    }
                    acc += len;
                    cursor = i;
                }
                JSONObject state = loadState(a, bookUrl);
                int pick = cursor;
                for (int i = cursor; i < chunks.size(); i++) {
                    String st = chunkStatus(state, chunks.get(i).key);
                    if (!"done".equals(st) && !"empty".equals(st) && !"failed".equals(st)) {
                        pick = i;
                        break;
                    }
                }
                Chunk ck = chunks.get(pick);
                int startCh = info.index;
                for (int i = 0; i < ck.segs.size(); i++) {
                    if (ck.segs.get(i).end > ck.segs.get(i).start) {
                        startCh = ck.segs.get(i).chapter;
                        break;
                    }
                }
                return new String[]{ck.text, "第" + (startCh + 1) + "章第" + (pick + 1) + "块（块模式）"};
            }
        }
        JSONObject state = loadState(a, bookUrl);
        String st = status(state, info.index);
        String content = info.content;
        int idx = info.index;
        if (("done".equals(st) || "empty".equals(st))
                && (content.contains("ai://prompt/") || content.contains("ai://img/")
                || content.contains("<local_img>"))) {
            for (int i = info.index + 1; i <= info.index + Math.max(1, cfg.auto.prefetch); i++) {
                try {
                    Object ch = findChapter(bookUrl, i);
                    if (ch == null) {
                        break;
                    }
                    String c2 = readContentObj(info.book, ch);
                    if (c2 != null && c2.length() > 0) {
                        content = c2;
                        idx = i;
                        break;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return new String[]{content, "第" + (idx + 1) + "章（章节模式）"};
    }

    private static void previewMessages(final Activity a) {
        try {
            Info info = loadInfo();
            if (info == null) {
                toast(a, "请先打开一章");
                return;
            }
            Cfg cfg = loadConfig(a);
            Preset preset = loadActivePreset(a, cfg);
            Map<String, String> binds = loadBindings(a, info.book);
            String[] ps = previewSource(a, cfg, info);
            JSONArray msgs = buildMessages(preset, ps[0], binds, cfg.charsPerImage);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < msgs.length(); i++) {
                JSONObject m = msgs.optJSONObject(i);
                if (m == null) {
                    continue;
                }
                sb.append("【").append(m.optString("role")).append("】\n")
                        .append(m.optString("content")).append("\n\n");
            }
            String presetText = "simple".equals(preset.type)
                    ? (preset.system + "\n" + preset.user) : preset.body;
            java.util.TreeSet<Integer> refs = new java.util.TreeSet<Integer>();
            Matcher mm = Pattern.compile("\\$(\\d+)").matcher(presetText);
            while (mm.find()) {
                int n = Integer.parseInt(mm.group(1));
                if (n > 1) {
                    refs.add(n);
                }
            }
            StringBuilder warn = new StringBuilder();
            for (Integer n : refs) {
                if (!binds.containsKey("$" + n)) {
                    warn.append("缺少 $").append(n).append(" 的绑定；");
                }
            }
            TextView tv = new TextView(a);
            tv.setTextSize(12);
            tv.setTextIsSelectable(true);
            tv.setPadding(24, 12, 24, 12);
            String header = warn.length() == 0 ? "OK" : ("注意：" + warn);
            tv.setText("预览对象：" + ps[1] + "，实际字数 " + ps[0].length()
                    + "\n" + header + "\n\n" + sb);
            ScrollView sv = new ScrollView(a);
            sv.addView(tv);
            new AlertDialog.Builder(a)
                    .setTitle("发送内容预览（" + preset.name + "）")
                    .setView(sv)
                    .setPositiveButton("关闭", null)
                    .show();
        } catch (Throwable t) {
            showError(a, "预览失败", t);
        }
    }

    private static void editAndRedraw(final Activity a, final String src, String prompt) {
        final EditText et = new EditText(a);
        et.setText(prompt == null ? "" : prompt);
        et.setMinLines(4);
        et.setGravity(android.view.Gravity.TOP | android.view.Gravity.START);
        new AlertDialog.Builder(a)
                .setTitle("编辑提示词后重绘")
                .setView(et)
                .setPositiveButton("重绘", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        String np = et.getText().toString().trim();
                        if (np.length() == 0) {
                            toast(a, "提示词不能为空");
                            return;
                        }
                        updatePromptForImage(currentBook(), src, np);
                        enqueueRedraw(a, src, np, true);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static void updatePromptForImage(Object book, String src, String prompt) {
        try {
            File dir = imageFileFor(book, src).getParentFile().getParentFile();
            File mf = new File(dir, "ai_images.json");
            if (!mf.exists()) {
                return;
            }
            synchronized (META_LOCK) {
                JSONObject root = new JSONObject(readText(mf));
                Iterator<String> it = root.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    JSONObject o = root.optJSONObject(k);
                    if (o != null && src.equals(o.optString("image_src", ""))) {
                        o.put("prompt", prompt);
                        writeText(mf, root.toString(2));
                        return;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void cleanupOldState(Activity a) {
        try {
            File dir = new File(base(a), "ai_state");
            if (!dir.exists()) {
                return;
            }
            long cut = System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000;
            File[] fs = dir.listFiles();
            if (fs == null) {
                return;
            }
            for (File f : fs) {
                if (f.isFile() && f.lastModified() < cut) {
                    f.delete();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void inputInterval(final Activity a, final ImageCfg c, final boolean readMode) {
        final EditText et = new EditText(a);
        et.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        et.setText(String.valueOf(c.intervalMs / 1000.0));
        new AlertDialog.Builder(a)
                .setTitle("生图间隔（0.5~120 秒）")
                .setView(et)
                .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        try {
                            double v = Double.parseDouble(et.getText().toString().trim());
                            if (v < 0.5) {
                                v = 0.5;
                            }
                            if (v > 120) {
                                v = 120;
                            }
                            c.intervalMs = (int) Math.round(v * 1000);
                            saveImageCfg(a, c);
                        } catch (Throwable t) {
                            toast(a, "请输入数字");
                        }
                        manageImage(a, readMode);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static void chooseAhead(final Activity a, final ImageCfg c, final boolean readMode) {
        new AlertDialog.Builder(a)
                .setTitle("提前量按什么算")
                .setItems(new String[]{"按图片张数", "按章节数"}, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        final String scope = which == 0 ? "images" : "chapters";
                        inputInt(a, which == 0 ? "提前张数（1~50）" : "提前章节数（1~20）",
                                c.autoAhead, 1, which == 0 ? 50 : 20, new IntCallback() {
                                    @Override
                                    public void onInt(int v) {
                                        c.autoScope = scope;
                                        c.autoAhead = v;
                                        try {
                                            saveImageCfg(a, c);
                                        } catch (Throwable t) {
                                            showError(a, "保存失败", t);
                                        }
                                        manageImage(a, readMode);
                                    }
                                });
                    }
                })
                .show();
    }

    private static void inputCustomSize(final Activity a, final ImageCfg c, final boolean readMode) {
        final LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(a, 16);
        box.setPadding(pad, dp(a, 8), pad, dp(a, 8));

        final TextView wLabel = new TextView(a);
        wLabel.setTextSize(14);
        box.addView(wLabel);
        final android.widget.SeekBar wBar = new android.widget.SeekBar(a);
        wBar.setMax(31);
        int wp = Math.max(0, Math.min(31, c.width / 64 - 1));
        wBar.setProgress(wp);
        wLabel.setText("宽度：" + ((wp + 1) * 64));
        box.addView(wBar);

        final TextView hLabel = new TextView(a);
        hLabel.setTextSize(14);
        hLabel.setPadding(0, dp(a, 12), 0, 0);
        box.addView(hLabel);
        final android.widget.SeekBar hBar = new android.widget.SeekBar(a);
        hBar.setMax(31);
        int hp = Math.max(0, Math.min(31, c.height / 64 - 1));
        hBar.setProgress(hp);
        hLabel.setText("高度：" + ((hp + 1) * 64));
        box.addView(hBar);

        wBar.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(android.widget.SeekBar sb, int progress, boolean fromUser) {
                wLabel.setText("宽度：" + ((progress + 1) * 64));
            }
            @Override public void onStartTrackingTouch(android.widget.SeekBar sb) {}
            @Override public void onStopTrackingTouch(android.widget.SeekBar sb) {}
        });
        hBar.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(android.widget.SeekBar sb, int progress, boolean fromUser) {
                hLabel.setText("高度：" + ((progress + 1) * 64));
            }
            @Override public void onStartTrackingTouch(android.widget.SeekBar sb) {}
            @Override public void onStopTrackingTouch(android.widget.SeekBar sb) {}
        });

        new AlertDialog.Builder(a)
                .setTitle("自定义尺寸（64~2048，步进 64）")
                .setView(box)
                .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        c.width = (wBar.getProgress() + 1) * 64;
                        c.height = (hBar.getProgress() + 1) * 64;
                        try {
                            saveImageCfg(a, c);
                        } catch (Throwable t) {
                            showError(a, "保存失败", t);
                        }
                        manageImage(a, readMode);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static void chooseSizeLd(final Activity a, final ImageCfg c, final boolean readMode) {
        final String[] names = new String[]{
                "512×512", "640×640", "768×768", "832×832", "1024×1024",
                "768×512", "1024×768", "1280×832", "832×1216",
                "1024×1536", "1536×1024", "1024×1792", "自定义尺寸"};
        final int[][] sizes = new int[][]{
                {512, 512}, {640, 640}, {768, 768}, {832, 832}, {1024, 1024},
                {768, 512}, {1024, 768}, {1280, 832}, {832, 1216},
                {1024, 1536}, {1536, 1024}, {1024, 1792}, {0, 0}};
        final String[] aspects = new String[]{
                "1:1", "1:1", "1:1", "1:1", "1:1",
                "3:2", "4:3", "", "",
                "2:3", "3:2", "", ""};
        new AlertDialog.Builder(a)
                .setTitle("尺寸 / 比例")
                .setItems(names, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        if (sizes[which][0] == 0) {
                            inputCustomSize(a, c, readMode);
                            return;
                        }
                        c.width = sizes[which][0];
                        c.height = sizes[which][1];
                        c.aspect = aspects[which];
                        try {
                            saveImageCfg(a, c);
                        } catch (Throwable t) {
                            showError(a, "保存失败", t);
                        }
                        manageImage(a, readMode);
                    }
                })
                .show();
    }

    private static void chooseSize(final Activity a, final ImageCfg c, final boolean readMode) {
        final String[] names = new String[]{
                "512×512", "640×640", "768×768", "832×832", "1024×1024",
                "768×512", "1024×768", "1280×832", "832×1216",
                "1024×1536", "1536×1024", "1024×1792", "自定义尺寸"};
        final int[][] sizes = new int[][]{
                {512, 512}, {640, 640}, {768, 768}, {832, 832}, {1024, 1024},
                {768, 512}, {1024, 768}, {1280, 832}, {832, 1216},
                {1024, 1536}, {1536, 1024}, {1024, 1792}, {0, 0}};
        new AlertDialog.Builder(a)
                .setTitle("尺寸")
                .setItems(names, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        if (sizes[which][0] == 0) {
                            inputCustomSize(a, c, readMode);
                            return;
                        }
                        c.width = sizes[which][0];
                        c.height = sizes[which][1];
                        try {
                            saveImageCfg(a, c);
                        } catch (Throwable t) {
                            showError(a, "保存失败", t);
                        }
                        manageImage(a, readMode);
                    }
                })
                .show();
    }

    private static void inputCfg(final Activity a, final ImageCfg c, final boolean readMode) {
        final EditText et = new EditText(a);
        et.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        et.setText(String.valueOf(c.cfg));
        new AlertDialog.Builder(a)
                .setTitle("CFG（0.1~20）")
                .setView(et)
                .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        try {
                            double v = Double.parseDouble(et.getText().toString().trim());
                            if (v < 0.1) {
                                v = 0.1;
                            }
                            if (v > 20) {
                                v = 20;
                            }
                            c.cfg = v;
                            saveImageCfg(a, c);
                        } catch (Throwable t) {
                            toast(a, "请输入数字");
                        }
                        manageImage(a, readMode);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static void testImage(final Activity a) {
        final ImageCfg cfg = loadImageCfg(a);
        Busy.start(a, "测试生图中", true);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final ImgResult r = hexGenerate(a, cfg, "1girl, solo, cherry blossoms", new ProgressCb() {
                        @Override
                        public void onProgress(final int percent) {
                            a.runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    Busy.setLabel("测试生图中 " + percent + "%");
                                }
                            });
                        }
                    });
                    a.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            Busy.stop();
                            showImageDialog(a, r);
                        }
                    });
                } catch (final Throwable t) {
                    a.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            Busy.stop();
                            showError(a, "测试生图失败", t);
                        }
                    });
                }
            }
        }, "ai-image-test").start();
    }

    private static void showImageDialog(Activity a, ImgResult r) {
        try {
            Bitmap bmp = Bitmap.createBitmap(r.width, r.height, Bitmap.Config.ARGB_8888);
            byte[] img = r.png;
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            Bitmap decoded = android.graphics.BitmapFactory.decodeByteArray(img, 0, img.length);
            if (decoded != null) {
                bmp.recycle();
                bmp = decoded;
            }
            ImageView iv = new ImageView(a);
            iv.setImageBitmap(bmp);
            iv.setAdjustViewBounds(true);
            iv.setLayoutParams(new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            new AlertDialog.Builder(a)
                    .setTitle("测试生图 " + r.width + "×" + r.height + "  seed=" + r.seed)
                    .setView(iv)
                    .setPositiveButton("关闭", null)
                    .show();
        } catch (Throwable t) {
            showError(a, "显示失败", t);
        }
    }

    // ================= 提示词卡片图 =================

    private static final Object META_LOCK = new Object();
    private static int cardSeq = 0;

    private static final class CardStyle {
        int width = 720;
        int pad = 24;
        int radius = 20;
        int textSize = 36;
        int cardBg = 0x14000000;
        int textColor = 0xFF1F1F1F;
        int subColor = 0x991F1F1F;

        static CardStyle from(Activity a) {
            CardStyle st = new CardStyle();
            try {
                float d = a.getResources().getDisplayMetrics().density;
                int w = 0;
                int bg = 0;
                int id = resId(a, "read_view", "id");
                View rv = id == 0 ? null : a.findViewById(id);
                if (rv != null) {
                    w = rv.getWidth();
                    Drawable dr = rv.getBackground();
                    if (dr instanceof ColorDrawable) {
                        bg = ((ColorDrawable) dr).getColor();
                    }
                }
                if (w <= 0) {
                    w = a.getResources().getDisplayMetrics().widthPixels;
                }
                st.width = Math.max(320, w);
                st.pad = (int) (12 * d);
                st.radius = (int) (10 * d);
                st.textSize = (int) (15 * d);
                boolean dark;
                if (bg != 0) {
                    dark = luminance(bg) < 0.5f;
                } else {
                    dark = (a.getResources().getConfiguration().uiMode
                            & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
                }
                if (dark) {
                    st.cardBg = 0x22FFFFFF;
                    st.textColor = 0xFFE8E8E8;
                    st.subColor = 0x99E8E8E8;
                } else {
                    st.cardBg = 0x12000000;
                    st.textColor = 0xFF1F1F1F;
                    st.subColor = 0x991F1F1F;
                }
            } catch (Throwable ignored) {
            }
            return st;
        }
    }

    private static float luminance(int color) {
        float r = ((color >> 16) & 0xff) / 255f;
        float g = ((color >> 8) & 0xff) / 255f;
        float b = (color & 0xff) / 255f;
        return 0.299f * r + 0.587f * g + 0.114f * b;
    }

    private static BlockRenderer cardRenderer(final Activity a, final CardStyle style, final Object book) {
        return new BlockRenderer() {
            @Override
            public String render(String prompt, String anchor) throws Exception {
                return PromptCard.render(a, style, book, prompt, anchor);
            }
        };
    }

    private static final class PromptCard {
        static String render(Activity a, CardStyle st, Object book, String prompt, String anchor) throws Exception {
            Bitmap bmp = draw(st, prompt);
            String src = "ai://prompt/" + System.currentTimeMillis() + "_" + (cardSeq++) + ".png";
            try {
                File f = imageFile(book, src);
                File dir = f.getParentFile();
                if (dir != null && !dir.exists()) {
                    dir.mkdirs();
                }
                FileOutputStream fos = new FileOutputStream(f, false);
                try {
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
                } finally {
                    fos.close();
                }
                saveMeta(f, src, prompt, anchor);
            } finally {
                bmp.recycle();
            }
            return "<img src=\"" + src + "\">";
        }

        private static Bitmap draw(CardStyle st, String prompt) {
            TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
            tp.setColor(st.textColor);
            tp.setTextSize(st.textSize);
            int textW = Math.max(100, st.width - st.pad * 2);
            StaticLayout layout = StaticLayout.Builder
                    .obtain(prompt, 0, prompt.length(), tp, textW)
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                    .setIncludePad(false)
                    .build();
            TextPaint titlePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
            titlePaint.setColor(st.subColor);
            titlePaint.setTextSize(st.textSize * 0.8f);
            int titleH = (int) Math.ceil(-titlePaint.ascent() + titlePaint.descent());
            int gap = st.pad / 2;
            int h = st.pad + titleH + gap + layout.getHeight() + st.pad;
            if (h > 4096) {
                h = 4096;
            }
            Bitmap bmp = Bitmap.createBitmap(st.width, h, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
            bg.setColor(st.cardBg);
            c.drawRoundRect(new RectF(0, 0, st.width, h), st.radius, st.radius, bg);
            c.drawText("AI 插图提示词", st.pad, st.pad - titlePaint.ascent(), titlePaint);
            c.save();
            c.translate(st.pad, st.pad + titleH + gap);
            c.clipRect(0, 0, textW, Math.max(0, h - st.pad - titleH - gap - st.pad));
            layout.draw(c);
            c.restore();
            return bmp;
        }

        private static File imageFile(Object book, String src) throws Exception {
            return imageFileFor(book, src);
        }

        private static void saveMeta(File imageFile, String src, String prompt, String anchor) {
            File dir = imageFile.getParentFile();
            if (dir == null) {
                return;
            }
            File bookDir = dir.getParentFile();
            if (bookDir == null) {
                return;
            }
            File meta = new File(bookDir, "ai_images.json");
            synchronized (META_LOCK) {
                try {
                    JSONObject root = meta.exists() ? new JSONObject(readText(meta)) : new JSONObject();
                    JSONObject o = new JSONObject();
                    o.put("prompt", prompt);
                    o.put("anchor", anchor);
                    o.put("ts", System.currentTimeMillis());
                    root.put(src, o);
                    writeText(meta, root.toString(2));
                } catch (Throwable ignored) {
                }
            }
        }
    }

    // ================= 插入解析 =================

    private static final class Result {
        String content = "";
        int blocks;
        int inserted;
        final List<String> skipped = new ArrayList<String>();
        final List<int[]> inserts = new ArrayList<int[]>();
    }

    private static final class Item {
        final int pos;
        final String block;

        Item(int pos, String block) {
            this.pos = pos;
            this.block = block;
        }
    }

    private interface BlockRenderer {
        String render(String prompt, String anchor) throws Exception;
    }

    private static Result applyInserts(String content, String aiText) {
        return applyInserts(content, aiText, null);
    }

    private static Result applyInserts(String content, String aiText, BlockRenderer renderer) {
        Result r = new Result();
        r.content = content;
        String body = aiText.replace('\uFF1C', '<').replace('\uFF1E', '>').replace('\uFF5C', '|');
        Matcher m = P_BLOCK.matcher(body);
        List<Item> items = new ArrayList<Item>();
        while (m.find()) {
            r.blocks++;
            String inner = m.group(1);
            if (inner == null) {
                continue;
            }
            int bar = inner.indexOf('|');
            if (bar < 0) {
                r.skipped.add("缺少分隔符 |：" + brief(inner));
                continue;
            }
            String anchor = inner.substring(0, bar).trim();
            String prompt = inner.substring(bar + 1).trim();
            if (anchor.length() == 0) {
                r.skipped.add("锚点为空");
                continue;
            }
            if (prompt.length() == 0) {
                r.skipped.add("提示词为空：" + brief(anchor));
                continue;
            }
            String block = null;
            if (renderer != null) {
                try {
                    block = renderer.render(prompt, anchor);
                } catch (Throwable t) {
                    block = null;
                }
            }
            if (block == null || block.length() == 0) {
                block = "<local_img>" + prompt + "</local_img>";
            }
            if (content.contains(block)) {
                r.skipped.add("已存在：" + brief(prompt));
                continue;
            }
            int end = findAnchorEnd(content, anchor);
            if (end == -2) {
                r.skipped.add("锚点不唯一：" + brief(anchor));
                continue;
            }
            if (end == -3) {
                r.skipped.add("锚点里没有中文：" + brief(anchor));
                continue;
            }
            if (end < 0) {
                r.skipped.add("锚点未找到：" + brief(anchor));
                continue;
            }
            boolean dup = false;
            for (int i = 0; i < items.size(); i++) {
                if (items.get(i).pos == end) {
                    dup = true;
                    break;
                }
            }
            if (dup) {
                r.skipped.add("同一位置重复：" + brief(anchor));
                continue;
            }
            items.add(new Item(end, block));
        }
        Collections.sort(items, new Comparator<Item>() {
            @Override
            public int compare(Item x, Item y) {
                return y.pos - x.pos;
            }
        });
        StringBuilder sb = new StringBuilder(content);
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            String ins = "\n" + it.block + "\n";
            sb.insert(it.pos, ins);
            r.inserts.add(new int[]{it.pos, ins.length()});
        }
        r.content = sb.toString();
        r.inserted = items.size();
        return r;
    }

    private static int findAnchorEnd(String content, String anchor) {
        int n = content.length();
        StringBuilder sb = new StringBuilder(n);
        int[] map = new int[n + 1];
        for (int i = 0; i < n; i++) {
            char c = content.charAt(i);
            if (!isCjk(c)) {
                continue;
            }
            map[sb.length()] = i;
            sb.append(c);
        }
        map[sb.length()] = n;
        String na = cjkOnly(anchor);
        if (na.length() == 0) {
            return -3;
        }
        int p = sb.indexOf(na);
        if (p >= 0) {
            if (sb.indexOf(na, p + 1) >= 0) {
                return -2;
            }
            int k = p + na.length();
            if (k > sb.length()) {
                return -1;
            }
            return map[k];
        }
        // 宽松匹配：LLM 复制锚点时少量缺字/错字也接受（>=90%）
        int bestEnd = looseAnchorEnd(sb, map, na);
        return bestEnd;
    }

    private static int looseAnchorEnd(StringBuilder sb, int[] map, String na) {
        int len = na.length();
        if (len < 8) {
            return -1;
        }
        int maxDelta = Math.max(2, len / 10);
        int seedLen = Math.min(6, Math.max(3, len / 5));
        int[] offsets = new int[]{0, len / 4, len / 2, len * 3 / 4, Math.max(0, len - seedLen)};
        double best = 0;
        int bestStart = -1;
        int bestLen = 0;
        java.util.HashSet<Integer> seen = new java.util.HashSet<Integer>();
        for (int oi = 0; oi < offsets.length; oi++) {
            int off = offsets[oi];
            if (off < 0 || off + seedLen > len) {
                continue;
            }
            String seed = na.substring(off, off + seedLen);
            int from = 0;
            int hits = 0;
            while (hits < 80) {
                int q = sb.indexOf(seed, from);
                if (q < 0) {
                    break;
                }
                hits++;
                from = q + 1;
                int ws = q - off;
                for (int d = -maxDelta; d <= maxDelta; d++) {
                    int wlen = len + d;
                    if (wlen < 4) {
                        continue;
                    }
                    int st = ws;
                    if (st < 0 || st + wlen > sb.length()) {
                        continue;
                    }
                    int key = st * 131 + wlen;
                    if (!seen.add(Integer.valueOf(key))) {
                        continue;
                    }
                    String win = sb.substring(st, st + wlen);
                    int dist = levenshtein(na, win);
                    double ratio = 1.0 - (double) dist / Math.max(na.length(), win.length());
                    if (ratio > best) {
                        best = ratio;
                        bestStart = st;
                        bestLen = wlen;
                    }
                }
            }
        }
        if (best < 0.90 || bestStart < 0) {
            return -1;
        }
        int k = Math.min(map.length - 1, bestStart + bestLen);
        return map[k];
    }

    private static int levenshtein(String a, String b) {
        int n = a.length();
        int m = b.length();
        if (n == 0) {
            return m;
        }
        if (m == 0) {
            return n;
        }
        int[] prev = new int[m + 1];
        int[] cur = new int[m + 1];
        for (int j = 0; j <= m; j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= n; i++) {
            cur[0] = i;
            char ca = a.charAt(i - 1);
            for (int j = 1; j <= m; j++) {
                int cost = ca == b.charAt(j - 1) ? 0 : 1;
                int v = Math.min(prev[j] + 1, cur[j - 1] + 1);
                v = Math.min(v, prev[j - 1] + cost);
                cur[j] = v;
            }
            int[] t = prev;
            prev = cur;
            cur = t;
        }
        return prev[m];
    }

    private static boolean isCjk(char c) {
        return (c >= '\u4E00' && c <= '\u9FFF')
                || (c >= '\u3400' && c <= '\u4DBF')
                || (c >= '\uF900' && c <= '\uFAFF');
    }

    private static String cjkOnly(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (isCjk(c)) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String stripBlocks(String s) {
        String t = P_BLOCK.matcher(s).replaceAll("");
        return P_AI_IMG.matcher(t).replaceAll("");
    }

    private static String ic(String s) {
        if (s == null) {
            return "";
        }
        if (s.startsWith("❓")) return s;
        if (s.startsWith("自动生图") || s.startsWith("自动配词") || s.startsWith("自动模式")) return "🤖 " + s;
        if (s.startsWith("生图来源")) return "🎨 " + s;
        if (s.startsWith("模式")) return "⚙️ " + s;
        if (s.startsWith("尺寸")) return "📐 " + s;
        if (s.startsWith("宽高比")) return "🖼️ " + s;
        if (s.startsWith("采样器")) return "🎛️ " + s;
        if (s.startsWith("负向词")) return "🚫 " + s;
        if (s.startsWith("步数")) return "👣 " + s;
        if (s.startsWith("CFG")) return "🎚️ " + s;
        if (s.startsWith("超时")) return "⏱️ " + s;
        if (s.startsWith("生图间隔")) return "⏳ " + s;
        if (s.startsWith("提前量")) return "⏩ " + s;
        if (s.startsWith("图片显示")) return "🖥️ " + s;
        if (s.startsWith("测试生图")) return "🧪 " + s;
        if (s.startsWith("接口配置")) return "🌐 " + s;
        if (s.startsWith("立即检查")) return "🔄 " + s;
        if (s.startsWith("配词模式")) return "🔤 " + s;
        if (s.startsWith("单章上限") || s.startsWith("块大小") || s.startsWith("前方块数")) return "📦 " + s;
        if (s.startsWith("预配章数")) return "📚 " + s;
        if (s.startsWith("最大并发")) return "⚡ " + s;
        if (s.startsWith("自动缓存")) return "💾 " + s;
        if (s.startsWith("失败提示")) return "⚠️ " + s;
        if (s.startsWith("最大重试")) return "🔁 " + s;
        if (s.startsWith("重试间隔")) return "⏲️ " + s;
        if (s.startsWith("图片清理")) return "🧹 " + s;
        if (s.startsWith("自动清理")) return "🗑️ " + s;
        if (s.startsWith("上限")) return "📦 " + s;
        if (s.startsWith("立即清理")) return "🧹 " + s;
        if (s.startsWith("清除")) return "🧹 " + s;
        if (s.startsWith("预览")) return "👁️ " + s;
        if (s.startsWith("放大预览")) return "🔍 " + s;
        if (s.startsWith("重绘")) return "🖌️ " + s;
        if (s.startsWith("复制")) return "📋 " + s;
        if (s.startsWith("保存")) return "💾 " + s;
        if (s.startsWith("API")) return "🔑 " + s;
        if (s.startsWith("预设")) return "📄 " + s;
        if (s.startsWith("本书设定")) return "📌 " + s;
        if (s.startsWith("显式测试") || s.startsWith("静默配词")) return "🧪 " + s;
        if (s.startsWith("生图（")) return "🖼️ " + s;
        if (s.startsWith("Hex")) return "🟢 " + s;
        if (s.startsWith("LocalDream")) return "🟣 " + s;
        if (s.startsWith("远程")) return "🌐 " + s;
        if (s.startsWith("铺满")) return "🖥️ " + s;
        if (s.startsWith("阅读器默认")) return "📖 " + s;
        return s;
    }

    private static String[] icons(java.util.List<String> labels) {
        String[] out = new String[labels.size()];
        for (int i = 0; i < labels.size(); i++) {
            out[i] = ic(labels.get(i));
        }
        return out;
    }

    private static String brief(String s) {
        String t = s.replace('\n', ' ').trim();
        return t.length() > 24 ? t.substring(0, 24) + "…" : t;
    }

    // ================= 自动配词（B 包） =================

    private static final ArrayDeque<Task> autoPending = new ArrayDeque<Task>();
    private static final Set<String> autoQueued = new HashSet<String>();
    private static int autoRunning = 0;
    private static boolean autoBusyShown = false;
    private static Activity autoAct;
    private static Handler autoHandler;
    private static String cacheBookUrl = "";
    private static long cacheAt = 0L;

    private static final class Seg {
        int chapter;
        int start;
        int end;
        Seg(int c, int s, int e) {
            chapter = c;
            start = s;
            end = e;
        }
    }

    private static final class Chunk {
        String text = "";
        String key = "";
        java.util.ArrayList<Seg> segs = new java.util.ArrayList<Seg>();
    }

    private static final class Task {
        String key = "";
        String bookUrl = "";
        Object book;
        Object chapter;
        int index;
        String content = "";
        boolean chunk;
        String chunkKey;
        String chunkText;
        int chunkNo;
        boolean manual;
        java.util.ArrayList<Seg> segs;
    }

    private static final Runnable autoTickRunnable = new Runnable() {
        @Override
        public void run() {
            Activity a = autoAct;
            if (a == null || a.isFinishing()) {
                return;
            }
            try {
                autoTick(a, false);
            } catch (Throwable t) {
                log(a, "autoTick: " + t);
            }
            if (autoHandler != null) {
                autoHandler.postDelayed(this, 2000);
            }
        }
    };

    private static long lastPageTick = 0L;
    private static final long EMPTY_RETRY_MS = 60 * 1000L;
    private static final java.util.HashSet<String> forceRetried = new java.util.HashSet<String>();

    private static boolean autoTickScheduled = false;

    /** ReadBookActivity.onLayoutPageCompleted 调用：翻页/换章时排一次检查（不在布局里同步跑）。 */
    public static void onPageChanged(final Activity a) {
        try {
            if (a == null || a.isFinishing()) {
                return;
            }
            long now = System.currentTimeMillis();
            if (now - lastPageTick < 800L || autoTickScheduled) {
                return;
            }
            lastPageTick = now;
            autoTickScheduled = true;
            imageQueueDirty = true;
            if (autoHandler == null) {
                autoHandler = new Handler(Looper.getMainLooper());
            }
            autoHandler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    autoTickScheduled = false;
                    try {
                        refreshDirtyChapter(a);
                        autoTick(a, false);
                    } catch (Throwable t) {
                        log(a, "onPageChanged tick: " + t);
                    }
                }
            }, 250);
        } catch (Throwable t) {
            log(a, "onPageChanged: " + t);
        }
    }

    private static void markDirty(Object book, int index) {
        try {
            String bu = bookUrlOf(book);
            if (bu.length() > 0) {
                dirtyChapters.add(bu + "#" + index);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void refreshDirtyChapter(Activity a) {
        try {
            Info info = loadInfo();
            if (info == null) {
                return;
            }
            String key = bookUrlOf(info.book) + "#" + info.index;
            if (dirtyChapters.remove(key)) {
                reloadChapter(info.index);
                refreshReaderView(a);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void startAutoPoll(Activity a) {
        autoAct = a;
        FooterStatus.reset();
        imageQueueDirty = true;
        // 活动重建后清理可能卡死的队列键
        autoQueued.clear();
        autoPending.clear();
        forceRetried.clear();
        autoRunning = 0;
        autoBusyShown = false;
        cleanupOldState(a);
        if (autoHandler == null) {
            autoHandler = new Handler(Looper.getMainLooper());
        }
        autoHandler.removeCallbacks(autoTickRunnable);
        autoHandler.postDelayed(autoTickRunnable, 1500);
    }

    private static void autoTick(Activity a, boolean force) {
        autoImageTick(a);
        Cfg cfg = loadConfig(a);
        if (!cfg.auto.promptEnabled) {
            FooterStatus.set(a, "自动配词未开启");
            return;
        }
        if (!force && !a.hasWindowFocus()) {
            return;
        }
        Info info;
        try {
            info = loadInfo();
        } catch (Throwable t) {
            return;
        }
        if (info == null) {
            return;
        }
        String bookUrl;
        try {
            bookUrl = str(info.book.getClass().getMethod("getBookUrl").invoke(info.book));
        } catch (Throwable t) {
            return;
        }
        if (bookUrl.length() == 0) {
            return;
        }
        JSONObject state = loadState(a, bookUrl);
        String before = state.toString();
        int cur = info.index;
        int last = cur + cfg.auto.prefetch;
        try {
            Object v = info.book.getClass().getMethod("getLastChapterIndex").invoke(info.book);
            if (v instanceof Integer) {
                last = Math.min(last, ((Integer) v).intValue());
            }
        } catch (Throwable ignored) {
        }
        boolean wordMode = "words".equals(cfg.auto.mode)
                || (info.content.length() > cfg.auto.chapterLimit);
        if (wordMode) {
            queueChunks(a, cfg, state, info.book, bookUrl, info, cur);
            if (!before.equals(state.toString())) {
                saveState(a, bookUrl, state);
            }
            autoDispatch(a, cfg);
            return;
        }
        queueChapter(a, cfg, state, info.book, info.chapter, cur, info.content, bookUrl, true);
        for (int i = cur + 1; i <= last; i++) {
            try {
                Object ch = findChapter(bookUrl, i);
                if (ch == null) {
                    continue;
                }
                String content = readContentObj(info.book, ch);
                if (content == null || content.length() == 0) {
                    if (cfg.auto.autoCache) {
                        ensureCache(a, bookUrl, cur + 1, last);
                    }
                    continue;
                }
                queueChapter(a, cfg, state, info.book, ch, i, content, bookUrl, false);
            } catch (Throwable t) {
                log(a, "autoTick chapter " + i + ": " + t);
            }
        }
        if (!before.equals(state.toString())) {
            saveState(a, bookUrl, state);
        }
        autoDispatch(a, cfg);
        refreshIdleStatus(a, cfg, info);
    }

    private static int lastChapterOf(Object book) {
        try {
            Object v = book.getClass().getMethod("getLastChapterIndex").invoke(book);
            if (v instanceof Integer) {
                return ((Integer) v).intValue();
            }
        } catch (Throwable ignored) {
        }
        return Integer.MAX_VALUE;
    }

    private static String chunkStatus(JSONObject state, String key) {
        try {
            JSONObject chunks = state.optJSONObject("chunks");
            JSONObject o = chunks == null ? null : chunks.optJSONObject(key);
            return o == null ? "" : o.optString("status", "");
        } catch (Throwable t) {
            return "";
        }
    }

    private static void setChunkStatus(JSONObject state, String key, String status) {
        try {
            JSONObject chunks = state.optJSONObject("chunks");
            if (chunks == null) {
                chunks = new JSONObject();
                state.put("chunks", chunks);
            }
            JSONObject o = chunks.optJSONObject(key);
            if (o == null) {
                o = new JSONObject();
                chunks.put(key, o);
            }
            o.put("status", status);
            o.put("ts", System.currentTimeMillis());
        } catch (Throwable ignored) {
        }
    }

    private static java.util.ArrayList<Chunk> buildChunks(Object book, String bookUrl, int from,
                                                          int need, int chunkSize) {
        java.util.ArrayList<Chunk> out = new java.util.ArrayList<Chunk>();
        StringBuilder flat = new StringBuilder();
        java.util.ArrayList<Seg> segs = new java.util.ArrayList<Seg>();
        int last = lastChapterOf(book);
        int i = from;
        int guard = 0;
        while (i <= last && guard < 15 && (flat.length() < need || out.isEmpty())) {
            guard++;
            try {
                Object ch = findChapter(bookUrl, i);
                if (ch == null) {
                    break;
                }
                String raw = readContentObj(book, ch);
                if (raw == null || raw.length() == 0) {
                    i++;
                    continue;
                }
                String st = stripBlocks(raw);
                if (st.length() == 0) {
                    i++;
                    continue;
                }
                int cs = flat.length();
                flat.append(st);
                segs.add(new Seg(i, cs, flat.length()));
                i++;
            } catch (Throwable t) {
                break;
            }
        }
        String all = flat.toString();
        int pos = 0;
        while (pos < all.length()) {
            int target = Math.min(all.length(), pos + chunkSize);
            int cut = target;
            if (target < all.length()) {
                int nl = all.lastIndexOf('\n', target);
                if (nl > pos + chunkSize / 2) {
                    cut = nl + 1;
                }
            }
            Chunk ck = new Chunk();
            ck.text = all.substring(pos, cut);
            ck.key = md5(ck.text);
            for (int k = 0; k < segs.size(); k++) {
                Seg sg = segs.get(k);
                if (sg.end > pos && sg.start < cut) {
                    ck.segs.add(new Seg(sg.chapter,
                            Math.max(sg.start, pos) - sg.start,
                            Math.min(sg.end, cut) - sg.start));
                }
            }
            out.add(ck);
            pos = cut;
        }
        return out;
    }

    private static void queueChunks(Activity a, Cfg cfg, JSONObject state, Object book,
                                    String bookUrl, Info info, int cur) {
        int need = (cfg.auto.aheadChunks + 2) * cfg.auto.chunkSize;
        java.util.ArrayList<Chunk> chunks = buildChunks(book, bookUrl, cur, need, cfg.auto.chunkSize);
        if (chunks.isEmpty()) {
            return;
        }
        int pos = getJ0();
        if (pos < 0) {
            pos = 0;
        }
        int strippedPos;
        try {
            String pre = info.content.substring(0, Math.min(pos, info.content.length()));
            strippedPos = stripBlocks(pre).length();
        } catch (Throwable t) {
            strippedPos = 0;
        }
        int cursor = 0;
        int acc = 0;
        for (int i = 0; i < chunks.size(); i++) {
            int len = chunks.get(i).text.length();
            if (strippedPos < acc + len) {
                cursor = i;
                break;
            }
            acc += len;
            cursor = i;
        }
        int ahead = clamp(cfg.auto.aheadChunks, 1, 7);
        for (int i = cursor; i < chunks.size() && i < cursor + ahead; i++) {
            Chunk ck = chunks.get(i);
            String key = "c:" + ck.key;
            if (autoQueued.contains(key)) {
                continue;
            }
            String st = chunkStatus(state, ck.key);
            if ("done".equals(st) || "empty".equals(st) || "failed".equals(st)) {
                continue;
            }
            Task t = new Task();
            t.chunk = true;
            t.key = key;
            t.chunkKey = ck.key;
            t.chunkText = ck.text;
            t.chunkNo = i + 1;
            t.segs = ck.segs;
            t.book = book;
            t.bookUrl = bookUrl;
            t.index = cur;
            t.content = ck.text;
            autoQueued.add(key);
            autoPending.add(t);
        }
    }

    private static java.util.ArrayList<String[]> parseBlocks(String ai) {
        java.util.ArrayList<String[]> out = new java.util.ArrayList<String[]>();
        try {
            Matcher m = Pattern.compile("<local_img>([\\s\\S]*?)</local_img>").matcher(ai);
            while (m.find()) {
                String inner = m.group(1);
                int p = inner.indexOf('|');
                String anchor = p < 0 ? "" : inner.substring(0, p).trim();
                String prompt = p < 0 ? "" : inner.substring(p + 1).trim();
                if (anchor.length() > 0 && prompt.length() > 0) {
                    out.add(new String[]{anchor, prompt});
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static int applyChunk(Activity a, Task t, String aiText, CardStyle style) throws Exception {
        java.util.ArrayList<String[]> blocks = parseBlocks(aiText);
        if (blocks.isEmpty()) {
            return 0;
        }
        java.util.HashSet<Integer> chapters = new java.util.HashSet<Integer>();
        for (int i = 0; i < t.segs.size(); i++) {
            chapters.add(Integer.valueOf(t.segs.get(i).chapter));
        }
        int total = 0;
        for (Integer ci : chapters) {
            int chIdx = ci.intValue();
            Object ch = findChapter(t.bookUrl, chIdx);
            if (ch == null) {
                continue;
            }
            String raw = readContentObj(t.book, ch);
            if (raw == null) {
                continue;
            }
            StringBuilder sub = new StringBuilder();
            for (int k = 0; k < blocks.size(); k++) {
                String[] b = blocks.get(k);
                if (raw.contains(b[0])) {
                    sub.append("<local_img>").append(b[0]).append(" | ").append(b[1])
                            .append("</local_img>\n");
                }
            }
            if (sub.length() == 0) {
                continue;
            }
            Result rr = applyInserts(raw, sub.toString(), cardRenderer(a, style, t.book));
            if (rr.inserted <= 0) {
                continue;
            }
            if (chIdx == currentIndex()) {
                int old = getJ0();
                int delta = 0;
                for (int k = 0; k < rr.inserts.size(); k++) {
                    int[] p = rr.inserts.get(k);
                    if (old > 0 && p[0] <= old) {
                        delta += p[1];
                    }
                }
                writeContentObj(t.book, ch, rr.content);
                if (delta != 0) {
                    setJ0(old + delta);
                }
                if (getJ0() > 0) {
                    syncBookPos(t.book, chIdx, getJ0());
                }
                scheduleReload(a, chIdx);
            } else {
                writeContentObj(t.book, ch, rr.content);
                markDirty(t.book, chIdx);
                if (chIdx == currentIndex() + 1) {
                    clearChapterField("o0");
                } else if (chIdx == currentIndex() - 1) {
                    clearChapterField("m0");
                }
            }
            total += rr.inserted;
        }
        return total;
    }

    private static void startChunkTask(final Activity a, final Cfg cfg, final Task t,
                                       final CardStyle style) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Profile pf = cfg.activeProfile();
                    if (pf == null) {
                        throw new Exception("没有 API 配置");
                    }
                    Preset preset = loadActivePreset(a, cfg);
                    JSONArray msgs = buildMessages(preset, t.chunkText, loadBindings(a, t.book), cfg.charsPerImage);
                    String body = buildBody(pf, msgs);
                    String ts = tsNow() + "_ch" + t.index + "_b" + t.chunkNo;
                    saveRequestCopy(a, ts, body, t.chunkText, t.chunkText, msgs);
                    String resp = post(pf, body);
                    final String aiText = extractContent(resp);
                    writeText(new File(debugDir(a), "last_ai_text.txt"), aiText);
                    final int inserted = applyChunk(a, t, aiText, style);
                    a.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                JSONObject st = loadState(a, t.bookUrl);
                                setChunkStatus(st, t.chunkKey, inserted > 0 ? "done" : "empty");
                                saveState(a, t.bookUrl, st);
                                FooterStatus.set(a, taskLabel(t) + (inserted > 0 ? "配词完毕" : "未配到"));
                                finishAutoTask(a, cfg, t);
                            } catch (Throwable e) {
                                finishAutoTask(a, cfg, t);
                            }
                        }
                    });
                } catch (final Throwable e) {
                    a.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                JSONObject st = loadState(a, t.bookUrl);
                                setChunkStatus(st, t.chunkKey, "failed");
                                saveState(a, t.bookUrl, st);
                            } catch (Throwable ignored) {
                            }
                            if (cfg.auto.failHint) {
                                Busy.flash(a, "块 " + shortMsg(e), 2500);
                            }
                            finishAutoTask(a, cfg, t);
                        }
                    });
                }
            }
        }, "ai-auto-chunk").start();
    }

    private static void queueChapter(Activity a, Cfg cfg, JSONObject state, Object book,
                                     Object chapter, int index, String content, String bookUrl,
                                     boolean force) {
        String key = bookUrl + "#" + index;
        if (autoQueued.contains(key)) {
            return;
        }
        if (content.contains("<local_img>") || content.contains("ai://prompt/")
                || content.contains("ai://img/")) {
            setStatus(state, index, "done");
            return;
        }
        String st = status(state, index);
        long now = System.currentTimeMillis();
        if ("done".equals(st)) {
            // 成图后正文里只有 ai://img，没有提示词卡，这不算丢失
            if (content.contains("ai://img/")) {
                return;
            }
            // 状态说完成但正文没有任何标记：缓存被重建过，回退重做
            setStatus(state, index, "");
            st = "";
        }
        if ("failed".equals(st)) {
            if (!force) {
                return;
            }
            if (!forceRetried.add(key)) {
                return;
            }
            setStatus(state, index, "");
            st = "";
        }
        if ("empty".equals(st)) {
            long ts = statusTs(state, index);
            if (!force && now - ts < EMPTY_RETRY_MS) {
                return;
            }
            if (force && !forceRetried.add(key)) {
                return;
            }
            setStatus(state, index, "");
            st = "";
        }
        if ("retry".equals(st)) {
            long next = statusNextTs(state, index);
            if (now < next) {
                return;
            }
        }
        Task t = new Task();
        t.key = key;
        t.bookUrl = bookUrl;
        t.book = book;
        t.chapter = chapter;
        t.index = index;
        t.content = content;
        autoPending.add(t);
        autoQueued.add(key);
    }

    private static void autoDispatch(final Activity a, final Cfg cfg) {
        int max = clamp(cfg.auto.concurrency, 1, 4);
        while (autoRunning < max && !autoPending.isEmpty()) {
            final Task t = autoPending.poll();
            autoRunning++;
            if (!autoBusyShown) {
                autoBusyShown = true;
                Busy.start(a, "llm配图中", true);
            }
            startAutoTask(a, cfg, t);
        }
    }

    private static void startAutoTask(final Activity a, final Cfg cfg, final Task t) {
        FooterStatus.set(a, taskLabel(t) + "配词中…");
        final CardStyle style = CardStyle.from(a);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (t.chunk) {
                        startChunkTask(a, cfg, t, style);
                        return;
                    }
                    Profile pf = cfg.activeProfile();
                    if (pf == null) {
                        throw new Exception("没有 API 配置");
                    }
                    Preset preset = loadActivePreset(a, cfg);
                    String source = stripBlocks(t.content);
                    JSONArray msgs = buildMessages(preset, source, loadBindings(a, t.book), cfg.charsPerImage);
                    String body = buildBody(pf, msgs);
                    String ts = tsNow() + "_ch" + t.index;
                    saveRequestCopy(a, ts, body, t.content, source, msgs);
                    String resp = post(pf, body);
                    writeText(new File(debugDir(a), "auto_" + t.index + "_response.json"), resp);
                    final String aiText = extractContent(resp);
                    writeText(new File(debugDir(a), "last_ai_text.txt"), aiText);
                    final Result r = applyInserts(t.content, aiText, cardRenderer(a, style, t.book));
                    a.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                if (r.inserted > 0) {
                                    if (t.index == currentIndex()) {
                                        writeTaskWithPosition(t, r);
                                        if (getJ0() > 0) {
                                            syncBookPos(t.book, t.index, getJ0());
                                        }
                                        scheduleReload(a, t.index);
                                    } else {
                                        writeContentObj(t.book, t.chapter, r.content);
                                        markDirty(t.book, t.index);
                                    }
                                }
                                JSONObject st = loadState(a, t.bookUrl);
                                if (r.inserted > 0) {
                                    setStatus(st, t.index, "done");
                                } else {
                                    int att = attempts(st, t.index) + 1;
                                    if (att <= cfg.auto.retries) {
                                        setRetry(st, t.index, att, cfg.auto.retryDelay, "empty");
                                        if (cfg.auto.failHint) {
                                            Busy.flash(a, "第" + (t.index + 1) + "章没配到，"
                                                    + cfg.auto.retryDelay + " 秒后重试(" + att + "/" + cfg.auto.retries + ")", 2500);
                                        }
                                    } else {
                                        setStatus(st, t.index, "empty");
                                        if (cfg.auto.failHint) {
                                            Busy.flash(a, "第" + (t.index + 1) + "章重试 " + cfg.auto.retries + " 次仍没配到", 2500);
                                        }
                                    }
                                }
                                saveState(a, t.bookUrl, st);
                                FooterStatus.set(a, taskLabel(t) + "配词完毕");
                                finishAutoTask(a, cfg, t);
                            } catch (Throwable e) {
                                markFailed(a, cfg, t, e);
                            }
                        }
                    });
                } catch (final Throwable e) {
                    a.runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            markFailed(a, cfg, t, e);
                        }
                    });
                }
            }
        }, "ai-auto").start();
    }

    private static void markFailed(Activity a, Cfg cfg, Task t, Throwable e) {
        int att = 1;
        boolean retried = false;
        try {
            JSONObject st = loadState(a, t.bookUrl);
            att = attempts(st, t.index) + 1;
            if (att <= cfg.auto.retries) {
                setRetry(st, t.index, att, cfg.auto.retryDelay, shortMsg(e));
                retried = true;
            } else {
                setStatus(st, t.index, "failed");
            }
            saveState(a, t.bookUrl, st);
        } catch (Throwable ignored) {
        }
        FooterStatus.set(a, taskLabel(t) + (retried ? "配词失败，等待重试" : "配词失败"));
        log(a, "autoTask #" + t.index + (retried ? " (retry " + att + ")" : "") + ": " + e);
        if (cfg.auto.failHint) {
            Busy.flash(a, retried
                    ? ("第" + (t.index + 1) + "章失败，" + cfg.auto.retryDelay + " 秒后重试(" + att + "/" + cfg.auto.retries + ")")
                    : ("第" + (t.index + 1) + "章重试 " + cfg.auto.retries + " 次仍失败"), 2500);
        }
        finishAutoTask(a, cfg, t);
    }

    private static void finishAutoTask(Activity a, Cfg cfg, Task t) {
        if (autoRunning > 0) {
            autoRunning--;
        }
        autoQueued.remove(t.key);
        if (autoRunning <= 0 && autoPending.isEmpty() && autoBusyShown) {
            autoBusyShown = false;
            Busy.stop();
        }
        if (autoRunning < clamp(cfg.auto.concurrency, 1, 4) && !autoPending.isEmpty()) {
            autoDispatch(a, cfg);
        }
        // 任务结束后立刻按当前阅读位置再检查一次，不等轮询
        try {
            autoTick(a, true);
        } catch (Throwable ignored) {
        }
    }

    private static int currentIndex() {
        try {
            return Class.forName("si.k0").getField("i0").getInt(null);
        } catch (Throwable t) {
            return -1;
        }
    }

    private static Object findChapter(String bookUrl, int index) throws Exception {
        Object db = Class.forName("nh.b").getMethod("a").invoke(null);
        Object dao = db.getClass().getMethod("p").invoke(db);
        return dao.getClass().getMethod("o", int.class, String.class)
                .invoke(dao, Integer.valueOf(index), bookUrl);
    }

    private static String readContentObj(Object book, Object chapter) throws Exception {
        Class<?> bookCls = Class.forName("io.legado.app.data.entities.Book");
        Class<?> chapCls = Class.forName("io.legado.app.data.entities.BookChapter");
        return (String) Class.forName("uh.d")
                .getMethod("i", bookCls, chapCls).invoke(null, book, chapter);
    }

    private static void writeContentObj(Object book, Object chapter, String content) throws Exception {
        Class<?> bookCls = Class.forName("io.legado.app.data.entities.Book");
        Class<?> chapCls = Class.forName("io.legado.app.data.entities.BookChapter");
        Class.forName("uh.d").getMethod("r", bookCls, chapCls, String.class)
                .invoke(null, book, chapter, content);
    }

    private static void writeTaskWithPosition(Task t, Result r) throws Exception {
        int old = getJ0();
        int delta = 0;
        if (old > 0) {
            for (int i = 0; i < r.inserts.size(); i++) {
                int[] p = r.inserts.get(i);
                if (p[0] <= old) {
                    delta += p[1];
                }
            }
        }
        writeContentObj(t.book, t.chapter, r.content);
        if (old > 0 && delta != 0) {
            setJ0(old + delta);
        }
    }

    private static void ensureCache(Activity a, String bookUrl, int start, int end) {
        long now = System.currentTimeMillis();
        if (bookUrl.equals(cacheBookUrl) && now - cacheAt < 30000L) {
            return;
        }
        cacheBookUrl = bookUrl;
        cacheAt = now;
        try {
            Intent i = new Intent();
            i.setClassName(a.getPackageName(), "io.legado.app.service.CacheBookService");
            i.setAction("start");
            i.putExtra("bookUrl", bookUrl);
            i.putExtra("start", Math.max(0, start));
            i.putExtra("end", Math.max(start, end));
            a.startService(i);
        } catch (Throwable t) {
            log(a, "ensureCache: " + t);
        }
    }

    private static JSONObject loadState(Activity a, String bookUrl) {
        try {
            File f = stateFile(a, bookUrl);
            if (f.exists()) {
                return new JSONObject(readText(f));
            }
        } catch (Throwable t) {
            log(a, "loadState: " + t);
        }
        JSONObject o = new JSONObject();
        try {
            o.put("bookUrl", bookUrl);
            o.put("chapters", new JSONObject());
        } catch (Throwable ignored) {
        }
        return o;
    }

    private static void saveState(Activity a, String bookUrl, JSONObject state) {
        try {
            writeText(stateFile(a, bookUrl), state.toString(2));
        } catch (Throwable t) {
            log(a, "saveState: " + t);
        }
    }

    private static File stateFile(Activity a, String bookUrl) {
        File d = new File(base(a), "ai_state");
        if (!d.exists()) {
            d.mkdirs();
        }
        return new File(d, md5(bookUrl) + ".json");
    }

    private static String status(JSONObject state, int index) {
        JSONObject ch = state.optJSONObject("chapters");
        if (ch == null) {
            return "";
        }
        JSONObject o = ch.optJSONObject(String.valueOf(index));
        return o == null ? "" : o.optString("status", "");
    }

    private static long statusTs(JSONObject state, int index) {
        try {
            JSONObject ch = state.optJSONObject("chapters");
            JSONObject o = ch == null ? null : ch.optJSONObject(String.valueOf(index));
            return o == null ? 0L : o.optLong("ts", 0L);
        } catch (Throwable t) {
            return 0L;
        }
    }

    private static long statusNextTs(JSONObject state, int index) {
        try {
            JSONObject ch = state.optJSONObject("chapters");
            JSONObject o = ch == null ? null : ch.optJSONObject(String.valueOf(index));
            return o == null ? 0L : o.optLong("next_ts", 0L);
        } catch (Throwable t) {
            return 0L;
        }
    }

    private static int attempts(JSONObject state, int index) {
        try {
            JSONObject ch = state.optJSONObject("chapters");
            JSONObject o = ch == null ? null : ch.optJSONObject(String.valueOf(index));
            return o == null ? 0 : o.optInt("attempts", 0);
        } catch (Throwable t) {
            return 0;
        }
    }

    private static void setRetry(JSONObject state, int index, int att, int delaySec, String reason) {
        try {
            JSONObject ch = state.optJSONObject("chapters");
            if (ch == null) {
                ch = new JSONObject();
                state.put("chapters", ch);
            }
            JSONObject o = new JSONObject();
            o.put("status", "retry");
            o.put("attempts", att);
            o.put("next_ts", System.currentTimeMillis() + (long) delaySec * 1000L);
            o.put("reason", reason == null ? "" : reason);
            o.put("ts", System.currentTimeMillis());
            ch.put(String.valueOf(index), o);
        } catch (Throwable ignored) {
        }
    }

    private static void setStatus(JSONObject state, int index, String status) {
        try {
            JSONObject ch = state.optJSONObject("chapters");
            if (ch == null) {
                ch = new JSONObject();
                state.put("chapters", ch);
            }
            JSONObject o = new JSONObject();
            o.put("status", status);
            o.put("ts", System.currentTimeMillis());
            ch.put(String.valueOf(index), o);
        } catch (Throwable ignored) {
        }
    }

    private static String md5(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] bs = md.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < bs.length; i++) {
                sb.append(String.format("%02x", bs[i] & 0xff));
            }
            return sb.toString();
        } catch (Throwable t) {
            return String.valueOf(s.hashCode());
        }
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static void manageAutoLegacy(final Activity a, final boolean readMode) {
        final Cfg c = loadConfig(a);
        final AutoCfg au = c.auto;
        List<String> il = new ArrayList<String>();
        il.add("自动配词：" + (au.promptEnabled ? "开" : "关"));
        il.add("预配章数：" + au.prefetch + " 章");
        il.add("最大并发：" + au.concurrency);
        il.add("自动缓存：" + (au.autoCache ? "开" : "关"));
        il.add("失败提示：" + (au.failHint ? "开" : "关"));
        il.add("最大重试：" + au.retries + " 次");
        il.add("重试间隔：" + au.retryDelay + " 秒");
        il.add("配词模式：" + ("words".equals(au.mode) ? "按块" : "按章节"));
        il.add("单章上限：" + au.chapterLimit + " 字");
        il.add("块大小：" + au.chunkSize + " 字");
        il.add("前方块数：" + au.aheadChunks);
        if (readMode) {
            il.add("立即检查一次");
        }
        il.add("❓ 自动模式说明");
        String[] items = icons(il);
        new AlertDialog.Builder(a)
                .setTitle("自动模式")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        if (which == il.size() - 1) {
                            showHelp(a, "自动模式说明",
                                    "【这个页面是干什么的】\n"
                                    + "让 AI 自动给还没配图的地方生成提示词卡片，省得手点。\n\n"
                                    + "【配词模式】\n"
                                    + "· 按章节：一章发一次请求。适合普通长度章节，上下文完整。\n"
                                    + "· 按块：把正文切成小块，一块发一次请求。适合超长章节。\n\n"
                                    + "【单章上限】\n"
                                    + "选“按章节”时，如果一章超过这个字数（默认 20000），\n"
                                    + "这一章会自动改用块模式，避免一次发太多。\n\n"
                                    + "【块大小】\n"
                                    + "块模式下一块大约多少字（默认 2500）。按段落切，\n"
                                    + "允许一块跨两章，不会从句子中间切开。\n\n"
                                    + "【前方块数】\n"
                                    + "当前读到第 X 块时，最多提前生成后面几块（1~7）。\n"
                                    + "每次请求仍然只发一块；调大更顺畅，但更早消耗额度。\n\n"
                                    + "【预配章数】\n"
                                    + "章节模式下，向前预配几章。\n\n"
                                    + "【自动缓存】\n"
                                    + "下一章还没缓存时，自动触发缓存，方便配词。\n\n"
                                    + "【建议】\n"
                                    + "普通书：按章节、预配 3 章、并发 1。\n"
                                    + "超大章/长篇：按块、块 2500、前方 1~2 块。");
                            return;
                        }
                        try {
                            switch (which) {
                                case 0:
                                    au.promptEnabled = !au.promptEnabled;
                                    saveConfig(a, c);
                                    toast(a, au.promptEnabled ? "自动配词已开启" : "自动配词已关闭");
                                    manageAuto(a, readMode);
                                    break;
                                case 1:
                                    inputInt(a, "预配章数（1~10）", au.prefetch, 1, 10, new IntCallback() {
                                        @Override
                                        public void onInt(int v) {
                                            au.prefetch = v;
                                            try {
                                                saveConfig(a, c);
                                            } catch (Throwable t) {
                                                showError(a, "保存失败", t);
                                            }
                                            manageAuto(a, readMode);
                                        }
                                    });
                                    break;
                                case 2:
                                    inputInt(a, "最大并发（1~4）", au.concurrency, 1, 4, new IntCallback() {
                                        @Override
                                        public void onInt(int v) {
                                            au.concurrency = v;
                                            try {
                                                saveConfig(a, c);
                                            } catch (Throwable t) {
                                                showError(a, "保存失败", t);
                                            }
                                            manageAuto(a, readMode);
                                        }
                                    });
                                    break;
                                case 3:
                                    au.autoCache = !au.autoCache;
                                    saveConfig(a, c);
                                    manageAuto(a, readMode);
                                    break;
                                case 4:
                                    au.failHint = !au.failHint;
                                    saveConfig(a, c);
                                    manageAuto(a, readMode);
                                    break;
                                case 5:
                                    inputInt(a, "最大重试次数（0~5）", au.retries, 0, 5, new IntCallback() {
                                        @Override
                                        public void onInt(int v) {
                                            au.retries = v;
                                            try {
                                                saveConfig(a, c);
                                            } catch (Throwable t) {
                                                showError(a, "保存失败", t);
                                            }
                                            manageAuto(a, readMode);
                                        }
                                    });
                                    break;
                                case 6:
                                    inputInt(a, "重试间隔（5~300 秒）", au.retryDelay, 5, 300, new IntCallback() {
                                        @Override
                                        public void onInt(int v) {
                                            au.retryDelay = v;
                                            try {
                                                saveConfig(a, c);
                                            } catch (Throwable t) {
                                                showError(a, "保存失败", t);
                                            }
                                            manageAuto(a, readMode);
                                        }
                                    });
                                    break;
                                case 7:
                                    au.mode = "words".equals(au.mode) ? "chapters" : "words";
                                    saveConfig(a, c);
                                    manageAuto(a, readMode);
                                    break;
                                case 8:
                                    inputInt(a, "单章上限（5000~100000 字）", au.chapterLimit, 5000, 100000, new IntCallback() {
                                        @Override
                                        public void onInt(int v) {
                                            au.chapterLimit = v;
                                            try {
                                                saveConfig(a, c);
                                            } catch (Throwable t) {
                                                showError(a, "保存失败", t);
                                            }
                                            manageAuto(a, readMode);
                                        }
                                    });
                                    break;
                                case 9:
                                    inputInt(a, "块大小（1000~5000 字）", au.chunkSize, 1000, 5000, new IntCallback() {
                                        @Override
                                        public void onInt(int v) {
                                            au.chunkSize = v;
                                            try {
                                                saveConfig(a, c);
                                            } catch (Throwable t) {
                                                showError(a, "保存失败", t);
                                            }
                                            manageAuto(a, readMode);
                                        }
                                    });
                                    break;
                                case 10:
                                    inputInt(a, "前方块数（1~7）", au.aheadChunks, 1, 7, new IntCallback() {
                                        @Override
                                        public void onInt(int v) {
                                            au.aheadChunks = v;
                                            try {
                                                saveConfig(a, c);
                                            } catch (Throwable t) {
                                                showError(a, "保存失败", t);
                                            }
                                            manageAuto(a, readMode);
                                        }
                                    });
                                    break;
                                case 11:
                                    try {
                                        autoTick(a, true);
                                        toast(a, "已检查一次");
                                    } catch (Throwable t) {
                                        showError(a, "检查失败", t);
                                    }
                                    manageAuto(a, readMode);
                                    break;
                                default:
                                    break;
                            }
                        } catch (Throwable t) {
                            showError(a, "操作失败", t);
                        }
                    }
                })
                .setNegativeButton("返回", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        reopen(a, readMode);
                    }
                })
                .show();
    }

    private interface IntCallback {
        void onInt(int v);
    }

    private static void inputInt(Activity a, String title, int cur, final int lo, final int hi,
                                 final IntCallback cb) {
        final EditText et = new EditText(a);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setText(String.valueOf(cur));
        et.setSelection(et.getText().length());
        new AlertDialog.Builder(a)
                .setTitle(title)
                .setView(et)
                .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        try {
                            int v = Integer.parseInt(et.getText().toString().trim());
                            cb.onInt(clamp(v, lo, hi));
                        } catch (Throwable t) {
                            toast(a, "请输入数字");
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static final class FooterStatus {
        private static TextView view;

        static void reset() {
            view = null;
        }

        private static void install(Activity a) {
            if (view != null && view.getContext() == a) {
                return;
            }
            try {
                View f = a.findViewById(resId(a, "ll_footer", "id"));
                if (!(f instanceof ConstraintLayout)) {
                    return;
                }
                ConstraintLayout cl = (ConstraintLayout) f;
                View mid = cl.findViewById(resId(a, "tv_footer_middle", "id"));
                View left = cl.findViewById(resId(a, "tv_footer_left", "id"));
                if (mid == null) {
                    return;
                }
                TextView tv = new TextView(a);
                tv.setTextSize(12);
                tv.setSingleLine(true);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                int id = View.generateViewId();
                tv.setId(id);
                ConstraintLayout.LayoutParams lp = new ConstraintLayout.LayoutParams(
                        ConstraintLayout.LayoutParams.WRAP_CONTENT,
                        ConstraintLayout.LayoutParams.WRAP_CONTENT);
                lp.topToTopOf = -1;
                lp.bottomToBottomOf = -1;
                lp.rightToLeftOf = mid.getId();
                if (left != null) {
                    lp.leftToRightOf = left.getId();
                    ConstraintLayout.LayoutParams llp =
                            (ConstraintLayout.LayoutParams) left.getLayoutParams();
                    llp.rightToLeftOf = id;
                    left.setLayoutParams(llp);
                } else {
                    lp.leftToLeftOf = -1;
                }
                cl.addView(tv, lp);
                view = tv;
            } catch (Throwable ignored) {
            }
        }

        static void set(Activity a, String s) {
            try {
                if (a == null || a.isFinishing()) {
                    return;
                }
                install(a);
                if (view != null) {
                    view.setText(s == null ? "" : s);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static String taskLabel(Task t) {
        if (t == null) {
            return "";
        }
        if (t.chunk) {
            return "第" + (t.index + 1) + "章第" + Math.max(1, t.chunkNo) + "块";
        }
        return "第" + (t.index + 1) + "章";
    }

    private static void refreshIdleStatus(Activity a, Cfg cfg, Info info) {
        try {
            if (!cfg.auto.promptEnabled) {
                FooterStatus.set(a, "自动配词未开启");
                return;
            }
            if (autoRunning > 0 || !autoPending.isEmpty()) {
                return;
            }
            if (info == null) {
                return;
            }
            String bookUrl = bookUrlOf(info.book);
            boolean word = "words".equals(cfg.auto.mode)
                    || (info.content.length() > cfg.auto.chapterLimit);
            if (word) {
                try {
                    java.util.ArrayList<Chunk> chunks = buildChunks(info.book, bookUrl,
                            info.index, (cfg.auto.aheadChunks + 2) * cfg.auto.chunkSize,
                            cfg.auto.chunkSize);
                    if (!chunks.isEmpty()) {
                        int pos = getJ0();
                        if (pos < 0) {
                            pos = 0;
                        }
                        int sp = stripBlocks(info.content.substring(0,
                                Math.min(pos, info.content.length()))).length();
                        int cursor = 0;
                        int acc = 0;
                        for (int i = 0; i < chunks.size(); i++) {
                            int len = chunks.get(i).text.length();
                            if (sp < acc + len) {
                                cursor = i;
                                break;
                            }
                            acc += len;
                            cursor = i;
                        }
                        String st = chunkStatus(loadState(a, bookUrl), chunks.get(cursor).key);
                        if ("done".equals(st)) {
                            FooterStatus.set(a, "第" + (info.index + 1) + "章第" + (cursor + 1) + "块已配词");
                        } else {
                            FooterStatus.set(a, "第" + (info.index + 1) + "章第" + (cursor + 1) + "块未触发配词");
                        }
                        return;
                    }
                } catch (Throwable ignored) {
                }
            }
            String st = status(loadState(a, bookUrl), info.index);
            if (info.content.contains("ai://prompt/") || info.content.contains("ai://img/")
                    || info.content.contains("<local_img>") || "done".equals(st)) {
                FooterStatus.set(a, "第" + (info.index + 1) + "章已配词");
            } else {
                FooterStatus.set(a, "第" + (info.index + 1) + "章未触发配词");
            }
        } catch (Throwable ignored) {
        }
    }

    // ================= 页脚忙碌指示 =================

    private static final class Busy {
        private static final Handler H = new Handler(Looper.getMainLooper());
        private static final String[] FRAMES = {"|", "/", "-", "\\"};
        private static Activity act;
        private static String label;
        private static boolean spin;
        private static int frame;
        private static Runnable ticker;
        private static int midId = -1;
        private static final HashMap<View, String> oldText = new HashMap<View, String>();
        private static final HashMap<View, Integer> oldVis = new HashMap<View, Integer>();

        static void start(Activity a, String text, boolean spinner) {
            if (a == null || a.isFinishing()) {
                return;
            }
            act = a;
            label = text;
            spin = spinner;
            frame = 0;
            if (midId <= 0) {
                midId = resId(a, "tv_footer_middle", "id");
            }
            stopTicker();
            ticker = new Runnable() {
                @Override
                public void run() {
                    render();
                    H.postDelayed(this, 160);
                }
            };
            H.post(ticker);
        }

        static void stop() {
            stopTicker();
            if (Looper.myLooper() == Looper.getMainLooper()) {
                restore();
            } else {
                H.post(new Runnable() {
                    @Override
                    public void run() {
                        restore();
                    }
                });
            }
        }

        static void setLabel(String s) {
            label = s;
        }

        static void flash(Activity a, String text, long ms) {
            start(a, text, false);
            H.postDelayed(new Runnable() {
                @Override
                public void run() {
                    stop();
                }
            }, ms);
        }

        private static void stopTicker() {
            if (ticker != null) {
                H.removeCallbacks(ticker);
                ticker = null;
            }
        }

        private static void render() {
            try {
                if (act == null || act.isFinishing() || midId <= 0) {
                    return;
                }
                View rv = act.findViewById(resId(act, "read_view", "id"));
                if (!(rv instanceof ViewGroup)) {
                    return;
                }
                String t = spin ? (FRAMES[frame % FRAMES.length] + " " + label) : label;
                frame++;
                ViewGroup g = (ViewGroup) rv;
                for (int i = 0; i < g.getChildCount(); i++) {
                    View mid = g.getChildAt(i).findViewById(midId);
                    if (mid instanceof TextView) {
                        if (!oldText.containsKey(mid)) {
                            oldText.put(mid, ((TextView) mid).getText().toString());
                            oldVis.put(mid, mid.getVisibility());
                        }
                        ((TextView) mid).setText(t);
                        if (mid.getVisibility() != View.VISIBLE) {
                            mid.setVisibility(View.VISIBLE);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        private static void restore() {
            try {
                Iterator<View> it = oldText.keySet().iterator();
                while (it.hasNext()) {
                    View v = it.next();
                    if (v instanceof TextView) {
                        ((TextView) v).setText(oldText.get(v));
                    }
                    Integer vis = oldVis.get(v);
                    if (vis != null) {
                        v.setVisibility(vis.intValue());
                    }
                }
            } catch (Throwable ignored) {
            }
            oldText.clear();
            oldVis.clear();
            act = null;
        }
    }

    // ================= 文件与工具 =================

    private static File base(Activity a) {
        File f = a.getExternalFilesDir(null);
        if (f == null) {
            f = a.getFilesDir();
        }
        return f;
    }

    private static File debugDir(Activity a) {
        File d = new File(base(a), "ai_debug");
        if (!d.exists()) {
            d.mkdirs();
        }
        return d;
    }

    private static File presetsDir(Activity a) {
        File d = new File(base(a), "ai_presets");
        if (!d.exists()) {
            d.mkdirs();
        }
        return d;
    }

    private static int resId(Activity a, String name, String type) {
        try {
            return a.getResources().getIdentifier(name, type, a.getPackageName());
        } catch (Throwable t) {
            return 0;
        }
    }

    private static int dp(Activity a, int v) {
        return (int) (a.getResources().getDisplayMetrics().density * v + 0.5f);
    }

    private static void saveRequestCopy(Activity a, String ts, String body, String original,
                                        String source, JSONArray messages) {
        try {
            File d = debugDir(a);
            writeText(new File(d, ts + "_request.json"), body);
            writeText(new File(d, ts + "_source.txt"), original);
            writeText(new File(d, ts + "_input.txt"), source);
            String readable = readableMessages(messages);
            writeText(new File(d, ts + "_messages.txt"), readable);
            writeText(new File(d, "last_request.json"), body);
            writeText(new File(d, "last_source.txt"), original);
            writeText(new File(d, "last_messages.txt"), readable);
        } catch (Throwable t) {
            log(a, "saveRequestCopy: " + t);
        }
    }

    private static String tsNow() {
        return new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
    }

    private static void log(Activity a, String msg) {
        try {
            File f = new File(debugDir(a), "log.txt");
            FileOutputStream fos = new FileOutputStream(f, true);
            try {
                String line = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date())
                        + "  " + msg + "\n";
                fos.write(line.getBytes("UTF-8"));
            } finally {
                fos.close();
            }
        } catch (Throwable ignored) {
        }
    }

    private static String readText(File f) throws Exception {
        FileInputStream fis = new FileInputStream(f);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), "UTF-8");
        } finally {
            fis.close();
        }
    }

    private static void writeText(File f, String s) throws Exception {
        File p = f.getParentFile();
        if (p != null && !p.exists()) {
            p.mkdirs();
        }
        FileOutputStream fos = new FileOutputStream(f, false);
        try {
            fos.write(s.getBytes("UTF-8"));
        } finally {
            fos.close();
        }
    }

    // ================= 查看/清除 =================

    private static void showLast(Activity a) {
        File f = new File(debugDir(a), "last_messages.txt");
        if (!f.exists()) {
            toast(a, "还没有发送过。目录：" + f.getAbsolutePath());
            return;
        }
        try {
            showTextReopen(a, "上次发送（含原文）", readText(f), true);
        } catch (Throwable t) {
            showError(a, "读取失败", t);
        }
    }

    private static void showAiResponse(Activity a) {
        File f = new File(debugDir(a), "last_ai_text.txt");
        if (!f.exists()) {
            toast(a, "还没有模型返回。目录：" + f.getAbsolutePath());
            return;
        }
        try {
            showTextReopen(a, "AI 原始返回", readText(f), true);
        } catch (Throwable t) {
            showError(a, "读取失败", t);
        }
    }

    private static void clearBookMenu(final Activity a, final boolean readMode) {
        final boolean[] checked = new boolean[]{false, false, true, true};
        final String[] items = new String[]{
                ic("清除本页之后的所有配图"),
                ic("清除本页之前的所有配图"),
                ic("清除图（生成图）"),
                ic("清除词（提示词卡）")
        };
        new AlertDialog.Builder(a)
                .setTitle("清除本书 AI 配图")
                .setMultiChoiceItems(items, checked, new DialogInterface.OnMultiChoiceClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which, boolean isChecked) {
                        checked[which] = isChecked;
                    }
                })
                .setPositiveButton("下一步", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        if (!checked[0] && !checked[1]) {
                            toast(a, "请至少选择一个清除范围");
                            clearBookMenu(a, readMode);
                            return;
                        }
                        if (!checked[2] && !checked[3]) {
                            toast(a, "请至少选择“图”或“词”");
                            clearBookMenu(a, readMode);
                            return;
                        }
                        StringBuilder sb = new StringBuilder("将清除：\n");
                        sb.append("· 范围：");
                        if (checked[0]) {
                            sb.append("本页之后 ");
                        }
                        if (checked[1]) {
                            sb.append("本页之前 ");
                        }
                        sb.append("\n· 内容：");
                        if (checked[2]) {
                            sb.append("生成图 ");
                        }
                        if (checked[3]) {
                            sb.append("提示词卡 ");
                        }
                        sb.append("\n\n此操作不可撤销，确定继续？");
                        new AlertDialog.Builder(a)
                                .setTitle("二次确认")
                                .setMessage(sb.toString())
                                .setPositiveButton("确定清除", new DialogInterface.OnClickListener() {
                                    @Override
                                    public void onClick(DialogInterface d2, int w2) {
                                        doClearBook(a, checked);
                                        reopen(a, readMode);
                                    }
                                })
                                .setNegativeButton("取消", new DialogInterface.OnClickListener() {
                                    @Override
                                    public void onClick(DialogInterface d2, int w2) {
                                        clearBookMenu(a, readMode);
                                    }
                                })
                                .show();
                    }
                })
                .setNegativeButton("取消", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        reopen(a, readMode);
                    }
                })
                .show();
    }

    private static final Pattern P_IMG_TAG = Pattern.compile("<img[^>]*src=['\"]ai://img/[^'\"]*['\"][^>]*>");
    private static final Pattern P_PROMPT_TAG = Pattern.compile("<img[^>]*src=['\"]ai://prompt/[^'\"]*['\"][^>]*>");

    private static String clearSelected(String s, boolean img, boolean word) {
        if (img) {
            s = P_IMG_TAG.matcher(s).replaceAll("");
        }
        if (word) {
            s = P_PROMPT_TAG.matcher(s).replaceAll("");
            s = P_BLOCK.matcher(s).replaceAll("");
        }
        return s;
    }

    private static void doClearBook(final Activity a, final boolean[] opt) {
        final boolean after = opt[0];
        final boolean before = opt[1];
        final boolean img = opt[2];
        final boolean word = opt[3];
        new Thread(new Runnable() {
            @Override
            public void run() {
                int removedTags = 0;
                int changedChapters = 0;
                try {
                    Info info = loadInfo();
                    if (info == null) {
                        return;
                    }
                    Object book = info.book;
                    String bookUrl = bookUrlOf(book);
                    int cur = currentIndex();
                    int last = Math.min(lastChapterOf(book), 3000);
                    int oldJ = getJ0();
                    int newJ = oldJ;
                    java.util.HashSet<String> removedSrcs = new java.util.HashSet<String>();
                    for (int idx = 0; idx <= last; idx++) {
                        boolean inRange;
                        if (idx < cur) {
                            inRange = before;
                        } else if (idx > cur) {
                            inRange = after;
                        } else {
                            inRange = after || before;
                        }
                        if (!inRange) {
                            continue;
                        }
                        Object ch;
                        String content;
                        try {
                            ch = findChapter(bookUrl, idx);
                            if (ch == null) {
                                continue;
                            }
                            content = readContentObj(book, ch);
                        } catch (Throwable t) {
                            continue;
                        }
                        if (content == null || (!content.contains("ai://") && !content.contains("<local_img>"))) {
                            continue;
                        }
                        String nc;
                        if (idx == cur) {
                            int j = oldJ;
                            if (j < 0) {
                                j = 0;
                            }
                            if (j > content.length()) {
                                j = content.length();
                            }
                            String pre = content.substring(0, j);
                            String post = content.substring(j);
                            String newPre = before ? clearSelected(a, book, pre, img, word) : pre;
                            String newPost = after ? clearSelected(a, book, post, img, word) : post;
                            nc = newPre + newPost;
                            if (before) {
                                newJ = oldJ + (newPre.length() - pre.length());
                            }
                        } else {
                            nc = clearSelected(a, book, content, img, word);
                        }
                        if (nc.equals(content)) {
                            continue;
                        }
                        java.util.HashSet<String> srcs = new java.util.HashSet<String>();
                        Matcher mi = P_IMG_TAG.matcher(content);
                        while (mi.find()) {
                            srcs.add(mi.group());
                        }
                        Matcher mp = P_PROMPT_TAG.matcher(content);
                        while (mp.find()) {
                            srcs.add(mp.group());
                        }
                        removedTags += (content.length() - nc.length());
                        changedChapters++;
                        writeContentObj(book, ch, nc);
                        markDirty(book, idx);
                        if (idx == cur) {
                            scheduleReload(a, cur);
                        } else if (idx == cur + 1) {
                            clearChapterField("o0");
                        } else if (idx == cur - 1) {
                            clearChapterField("m0");
                        }
                    }
                    if (oldJ >= 0) {
                        setJ0(Math.max(0, newJ));
                    }
                    if (changedChapters > 0) {
                        if (getJ0() > 0) {
                            syncBookPos(info.book, cur, getJ0());
                        }
                        scheduleReload(a, cur);
                    }
                } catch (Throwable t) {
                    log(a, "clearBook: " + t);
                }
                final int n = changedChapters;
                a.runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        toast(a, n > 0 ? ("已清除 " + n + " 章的配图") : "没有可清除的配图");
                    }
                });
            }
        }, "ai-clear-book").start();
    }

    private static void clearInsertsMenu(final Activity a, final boolean readMode) {
        final String[] items = new String[]{ic("清除本章提示词卡"), ic("清除本章生成图"), ic("全部清除")};
        new AlertDialog.Builder(a)
                .setTitle("清除本章插图")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        clearInChapter(a, which);
                        reopen(a, readMode);
                    }
                })
                .setNegativeButton("取消", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        reopen(a, readMode);
                    }
                })
                .show();
    }

    private static String extractImgSrc(String tag) {
        try {
            Matcher m = Pattern.compile("src=['\"]([^'\"]+)['\"]").matcher(tag);
            if (m.find()) {
                return m.group(1);
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static String cardForImage(Activity a, Object book, String imgSrc) {
        try {
            File dir = imageFileFor(book, "ai://img/x.png").getParentFile().getParentFile();
            File mf = new File(dir, "ai_images.json");
            if (!mf.exists()) {
                return "";
            }
            synchronized (META_LOCK) {
                JSONObject root = new JSONObject(readText(mf));
                Iterator<String> keys = root.keys();
                String promptKey = null;
                JSONObject entry = null;
                while (keys.hasNext()) {
                    String k = keys.next();
                    JSONObject o = root.optJSONObject(k);
                    if (o != null && imgSrc.equals(o.optString("image_src", ""))) {
                        promptKey = k;
                        entry = o;
                        break;
                    }
                }
                if (entry == null || promptKey == null) {
                    return "";
                }
                String prompt = entry.optString("prompt", "");
                String anchor = entry.optString("anchor", "");
                String cardSrc = promptKey;
                try {
                    File cf = imageFileFor(book, cardSrc);
                    if (!cf.exists() && prompt.length() > 0) {
                        String tag = PromptCard.render(a, CardStyle.from(a), book, prompt, anchor);
                        String ns = extractImgSrc(tag);
                        if (ns.length() > 0) {
                            root.remove(promptKey);
                            cardSrc = ns;
                            entry.put("anchor", anchor);
                            entry.put("prompt", prompt);
                            root.put(cardSrc, entry);
                        }
                    }
                } catch (Throwable ignored) {
                }
                entry.remove("image_src");
                entry.put("status", "prompt");
                writeText(mf, root.toString(2));
                return "<img src=\"" + cardSrc + "\">";
            }
        } catch (Throwable t) {
            return "";
        }
    }

    private static String restoreCards(Activity a, Object book, String content) {
        try {
            Matcher m = P_IMG_TAG.matcher(content);
            StringBuilder sb = new StringBuilder();
            int last = 0;
            while (m.find()) {
                String tag = m.group();
                String src = extractImgSrc(tag);
                String card = src.length() == 0 ? "" : cardForImage(a, book, src);
                sb.append(content, last, m.start());
                sb.append(card);
                last = m.end();
            }
            sb.append(content, last, content.length());
            return sb.toString();
        } catch (Throwable t) {
            return content;
        }
    }

    private static String clearSelected(Activity a, Object book, String s, boolean img, boolean word) {
        if (img && !word) {
            s = restoreCards(a, book, s);
        }
        if (img) {
            s = P_IMG_TAG.matcher(s).replaceAll("");
        }
        if (word) {
            s = P_PROMPT_TAG.matcher(s).replaceAll("");
            s = P_BLOCK.matcher(s).replaceAll("");
        }
        return s;
    }

    private static void clearInChapter(final Activity a, int which) {
        try {
            final Info info = loadInfo();
            if (info == null) {
                toast(a, "请先打开一章");
                return;
            }
            String c = info.content;
            if (which == 1) {
                c = restoreCards(a, info.book, c);
            }
            if (which == 0 || which == 2) {
                c = Pattern.compile("<img[^>]*src=['\"]ai://prompt/[^'\"]*['\"][^>]*>")
                        .matcher(c).replaceAll("");
                c = P_BLOCK.matcher(c).replaceAll("");
            }
            if (which == 1 || which == 2) {
                c = Pattern.compile("<img[^>]*src=['\"]ai://img/[^'\"]*['\"][^>]*>")
                        .matcher(c).replaceAll("");
            }
            if (c.equals(info.content)) {
                toast(a, "没有可清除的内容");
                return;
            }
            writeContent(info, c);
            reloadChapter(info.index);
            refreshReaderView(a);
            toast(a, "已清除并重载");
        } catch (Throwable t) {
            showError(a, "清除失败", t);
        }
    }

    private static void clearInserts(final Activity a) {
        try {
            final Info info = loadInfo();
            if (info == null) {
                toast(a, "请先打开一章");
                return;
            }
            String cleaned = stripBlocks(info.content);
            if (cleaned.equals(info.content)) {
                toast(a, "本章没有 AI 插图标记");
                return;
            }
            writeContent(info, cleaned);
            reloadChapter(info.index);
            toast(a, "已清除本章 AI 插图标记并重载");
        } catch (Throwable t) {
            showError(a, "清除失败", t);
        }
    }

    // ================= UI 小工具 =================

    private interface TextCallback {
        void onText(String s);
    }

    private static void editDialog(final Activity a, String title, String initial,
                                   final boolean readMode, final TextCallback cb) {
        final EditText et = new EditText(a);
        et.setText(initial);
        et.setSingleLine(false);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        et.setMinLines(10);
        et.setHorizontallyScrolling(false);
        et.setGravity(Gravity.TOP | Gravity.START);
        et.setTypeface(Typeface.MONOSPACE);
        et.setTextSize(12);
        ScrollView sv = new ScrollView(a);
        int h = (int) (a.getResources().getDisplayMetrics().density * 380);
        sv.addView(et, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h));
        AlertDialog d = new AlertDialog.Builder(a)
                .setTitle(title)
                .setView(sv)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dlg, int which) {
                        cb.onText(et.getText().toString());
                    }
                })
                .setNegativeButton("取消", null)
                .show();

    }

    private static void showText(Activity a, String title, String text) {
        TextView tv = new TextView(a);
        tv.setText(text);
        tv.setTextIsSelectable(true);
        tv.setTextSize(12);
        tv.setTypeface(Typeface.MONOSPACE);
        int pad = (int) (a.getResources().getDisplayMetrics().density * 12);
        tv.setPadding(pad, pad, pad, pad);
        ScrollView sv = new ScrollView(a);
        sv.addView(tv);
        new AlertDialog.Builder(a)
                .setTitle(title)
                .setView(sv)
                .setPositiveButton("关闭", null)
                .show();
    }

    private static void showTextReopen(final Activity a, String title, String text, final boolean readMode) {
        TextView tv = new TextView(a);
        tv.setText(text);
        tv.setTextIsSelectable(true);
        tv.setTextSize(12);
        tv.setTypeface(Typeface.MONOSPACE);
        int pad = (int) (a.getResources().getDisplayMetrics().density * 12);
        tv.setPadding(pad, pad, pad, pad);
        ScrollView sv = new ScrollView(a);
        sv.addView(tv);
        AlertDialog d = new AlertDialog.Builder(a)
                .setTitle(title)
                .setView(sv)
                .setPositiveButton("关闭", null)
                .show();

    }

    private static void toast(Activity a, String s) {
        Toast.makeText(a, s, Toast.LENGTH_LONG).show();
    }

    private static void showError(Activity a, String title, Throwable t) {
        StringWriter sw = new StringWriter();
        t.printStackTrace(new PrintWriter(sw));
        String stack = sw.toString();
        try {
            log(a, title + ": " + stack);
        } catch (Throwable ignored) {
        }
        showText(a, title, briefLong(stack, 3000));
    }

    private static String briefLong(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() > max ? s.substring(0, max) + "\n…" : s;
    }

    private static String shortMsg(Throwable t) {
        String m = t.getMessage();
        if (m == null || m.length() == 0) {
            m = t.getClass().getSimpleName();
        }
        m = m.replace('\n', ' ');
        return m.length() > 60 ? m.substring(0, 60) + "…" : m;
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }
}
