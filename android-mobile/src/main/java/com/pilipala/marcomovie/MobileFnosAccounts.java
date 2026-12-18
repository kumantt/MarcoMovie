package com.pilipala.marcomovie;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Typeface;
import android.text.InputType;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

/** Native feiniu account management and source selection. */
final class MobileFnosAccounts {
    static final String PREFIX = FnosEngine.PREFIX;

    private MobileFnosAccounts() {
    }

    static JSONObject currentSite(MainActivity a) {
        try {
            FnosClient client = new FnosClient(a);
            JSONObject session = client.session();
            if (!session.optBoolean("loggedIn", false)) return null;
            String server = session.optString("serverUrl", "");
            String username = session.optString("username", "");
            return new JSONObject()
                    .put("key", "fnos")
                    .put("name", "飞牛影视"
                            + (username.isEmpty() ? "" : " · " + username))
                    .put("type", 1)
                    .put("group", "飞牛影视")
                    .put("api", PREFIX + "local")
                    .put("base", server)
                    .put("username", username)
                    .put("searchable", 1)
                    .put("quickSearch", 1);
        } catch (Exception ignored) {
            return null;
        }
    }

    static String statusSummary(Context context) {
        try {
            JSONObject session = new FnosClient(context).session();
            if (!session.optBoolean("loggedIn", false)) {
                return "连接自建飞牛影视（fnOS），原生读取媒体库与播放进度";
            }
            return "已连接「" + session.optString("serverUrl", "飞牛影视") + "」";
        } catch (Exception ignored) {
            return "连接自建飞牛影视（fnOS）";
        }
    }

    static void openManager(final MainActivity a) {
        if (a == null || a.isFinishing()) return;
        JSONObject site = currentSite(a);
        if (site == null) {
            connect(a);
            return;
        }
        final String[] labels = {"进入飞牛影视", "重新登录", "退出飞牛登录"};
        MobileBottomSheet.showPicker(
                a,
                "飞牛影视",
                site.optString("base", ""),
                labels,
                -1,
                which -> {
                    if (which == 0) enter(a);
                    else if (which == 1) connect(a);
                    else if (which == 2) {
                        new FnosClient(a).logout();
                        a.toast("已退出飞牛影视");
                        a.refresh();
                    }
                });
    }

    static void connect(final MainActivity a) {
        if (a == null || a.isFinishing()) return;
        final MobileTheme.Palette p = MobileTheme.of(a);
        final Dialog dialog = new Dialog(a);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(a.dp(20), a.dp(20), a.dp(20), a.dp(16));
        root.setBackground(MobileTheme.cardBg(a, 24));

        TextView title = a.text("连接飞牛影视", 22f, p.textPrimary);
        title.setTypeface(null, Typeface.BOLD);
        root.addView(title);
        TextView sub = a.text("同局域网 fnOS 服务器 · 账号密码只保存在本机",
                12.5f, p.textSecondary);
        sub.setPadding(0, a.dp(4), 0, a.dp(14));
        root.addView(sub);

        JSONObject saved = new FnosClient(a).session();
        EditText server = field(a, p, "服务器地址",
                saved.optString("serverUrl", "https://192.168.2.179:1235"), false);
        root.addView(wrap(a, server));
        EditText username = field(a, p, "账号", saved.optString("username", ""), false);
        root.addView(wrap(a, username));
        EditText password = field(a, p, "密码", "", true);
        root.addView(wrap(a, password));

        LinearLayout switchRow = new LinearLayout(a);
        switchRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView switchLabel = a.text("允许自签名证书（局域网 fnOS 常用）", 12.5f, p.textSecondary);
        switchRow.addView(switchLabel, new LinearLayout.LayoutParams(0, -2, 1f));
        final Switch allow = new Switch(a);
        allow.setChecked(saved.optBoolean("allowSelfSigned", true));
        switchRow.addView(allow);
        root.addView(switchRow);

        final TextView status = a.text("", 12f, p.danger);
        status.setPadding(0, a.dp(8), 0, a.dp(4));
        root.addView(status);

        LinearLayout actions = new LinearLayout(a);
        actions.setGravity(Gravity.END);
        TextView cancel = a.text("取消", 14f, p.textSecondary);
        cancel.setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10));
        cancel.setOnClickListener(v -> dialog.dismiss());
        actions.addView(cancel);
        TextView submit = a.text("连接", 14f, p.accentOnFill);
        submit.setGravity(Gravity.CENTER);
        submit.setBackground(MobileTheme.accentPillBg(a, 999));
        submit.setPadding(a.dp(22), a.dp(10), a.dp(22), a.dp(10));
        actions.addView(submit);
        root.addView(actions);

        dialog.setContentView(root);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawableResource(android.R.color.transparent);
            window.setLayout(WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.WRAP_CONTENT);
        }
        submit.setOnClickListener(v -> {
            String serverText = server.getText().toString().trim();
            String userText = username.getText().toString().trim();
            String passText = password.getText().toString();
            if (serverText.isEmpty() || userText.isEmpty() || passText.isEmpty()) {
                status.setText("请填写服务器、账号和密码");
                return;
            }
            submit.setEnabled(false);
            submit.setAlpha(0.55f);
            status.setTextColor(p.textSecondary);
            status.setText("正在连接飞牛影视…");
            final boolean selfSigned = allow.isChecked();
            new Thread(() -> {
                JSONObject result = new FnosClient(a).login(
                        serverText, userText, passText, selfSigned);
                a.runOnUiThread(() -> {
                    submit.setEnabled(true);
                    submit.setAlpha(1f);
                    if (!result.optBoolean("ok", false)) {
                        status.setTextColor(p.danger);
                        status.setText(result.optString("message", "登录失败"));
                        return;
                    }
                    dialog.dismiss();
                    a.toast("飞牛影视已连接");
                    enter(a);
                });
            }, "fnos-marco-login").start();
        });
        dialog.show();
    }

    private static LinearLayout wrap(MainActivity a, EditText input) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(input);
        return box;
    }

    private static EditText field(final MainActivity a, MobileTheme.Palette p,
                                  String hint, String value, boolean password) {
        EditText input = new EditText(a);
        input.setHint(hint);
        input.setText(value == null ? "" : value);
        input.setHintTextColor(p.textTertiary);
        input.setTextColor(p.textPrimary);
        input.setTextSize(14f);
        input.setSingleLine(true);
        input.setPadding(a.dp(12), 0, a.dp(12), 0);
        input.setBackground(MobileTheme.subtleBg(a, 12));
        input.setInputType(InputType.TYPE_CLASS_TEXT
                | (password ? InputType.TYPE_TEXT_VARIATION_PASSWORD : 0));
        input.setLayoutParams(new LinearLayout.LayoutParams(-1, a.dp(44)));
        return input;
    }

    static void enter(final MainActivity a) {
        JSONObject siteJson = currentSite(a);
        if (siteJson == null) {
            connect(a);
            return;
        }
        try {
            Cms.Config single = Cms.parseConfig(
                    new JSONObject().put("sites", new JSONArray().put(siteJson)).toString(),
                    "");
            SourceController.mergeOrSaveConfig(a, single, "", true);
            Cms.Site chosen = null;
            if (a.config != null && a.config.sites != null) {
                for (Cms.Site s : a.config.sites) {
                    if (s != null && s.api != null && s.api.startsWith(PREFIX)) {
                        chosen = s;
                        break;
                    }
                }
            }
            if (chosen != null) {
                a.prefs.edit().putString(Prefs.SELECTED_SITE, chosen.key).apply();
            }
            a.closeEngines();
            MobileRootShell.openTab(a, MobileRootShell.TAB_HOME);
            a.refresh();
        } catch (Exception error) {
            a.toast("飞牛影视挂载失败：" + a.message(error));
        }
    }
}
