package io.github.etapurge;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.Window;
import android.webkit.JavascriptInterface;
import android.webkit.JsResult;
import android.webkit.WebResourceRequest;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import org.json.JSONObject;

/** 内置 WebUI：状态显示、配置、更新与备份。 */
public class MainActivity extends Activity {
    private WebView webView;
    private BroadcastReceiver statusReceiver;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window window = getWindow();
        window.setStatusBarColor(Color.parseColor("#0f1218"));
        window.setNavigationBarColor(Color.parseColor("#0f1218"));

        FrameLayout root = new FrameLayout(this);
        webView = new WebView(this);
        webView.setBackgroundColor(Color.parseColor("#0f1218"));
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(false);
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setTextZoom(100);
        settings.setSupportZoom(false);
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri url = request.getUrl();
                if (url == null) return true;
                String s = url.toString();
                if (s.startsWith("file:///android_asset/")) return false;
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, url));
                } catch (Throwable ignored) {
                }
                return true;
            }
        });
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onJsAlert(WebView view, String url, String message, JsResult result) {
                new AlertDialog.Builder(MainActivity.this)
                        .setMessage(message)
                        .setPositiveButton("确定", (dialog, which) -> result.confirm())
                        .setOnCancelListener(dialog -> result.cancel())
                        .show();
                return true;
            }

            @Override
            public boolean onJsConfirm(WebView view, String url, String message, JsResult result) {
                new AlertDialog.Builder(MainActivity.this)
                        .setMessage(message)
                        .setPositiveButton("确定", (dialog, which) -> result.confirm())
                        .setNegativeButton("取消", (dialog, which) -> result.cancel())
                        .setOnCancelListener(dialog -> result.cancel())
                        .show();
                return true;
            }
        });
        webView.addJavascriptInterface(new Bridge(this), "EtaPurge");
        root.addView(webView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        // Android 15 强制 edge-to-edge：自行消费系统栏 insets，避免标题与状态栏/电池重叠。
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(
                    android.view.WindowInsets.Type.systemBars()
                            | android.view.WindowInsets.Type.displayCutout());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        setContentView(root);
        webView.loadUrl("file:///android_asset/webui/index.html");
        root.requestApplyInsets();

        statusReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null) return;
                String json = intent.getStringExtra(PurgeConfig.EXTRA_JSON);
                if (json == null) return;
                JSONObject parsed;
                try {
                    parsed = new JSONObject(json); // 校验 JSON 合法
                } catch (Throwable t) {
                    return;
                }
                SharedPreferences p = getSharedPreferences(PurgeConfig.PREFS_STATUS, Context.MODE_PRIVATE);
                SharedPreferences.Editor ed = p.edit();
                long now = System.currentTimeMillis();
                // 三个目标包各自上报一份状态，按包分键保存，避免 coexist / dev 覆盖 release。
                String pkg = parsed.optString("targetPackage", "");
                if (!pkg.isEmpty()) {
                    ed.putString("latest:" + pkg, json).putLong("latestAt:" + pkg, now);
                }
                // 兼容键：只在比已缓存的更新时覆盖，供老 WebUI 读取。
                long prevAt = p.getLong("latestAt", 0L);
                if (parsed.optLong("reportedAt", 0L) >= prevAt) {
                    ed.putString("latest", json).putLong("latestAt", now);
                }
                ed.apply();
                notifyWeb("onHookStatus");
            }
        };
    }

    private void notifyWeb(String fn) {
        if (webView == null) return;
        webView.post(new Runnable() {
            @Override
            public void run() {
                webView.evaluateJavascript(
                        "window." + fn + " && window." + fn + "()", null);
            }
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        try {
            PurgeApp app = PurgeApp.get();
            if (app != null) app.retryServiceBinding();
        } catch (Throwable ignored) {
        }
        try {
            IntentFilter filter = new IntentFilter(PurgeConfig.ACTION_STATUS);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(statusReceiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(statusReceiver, filter);
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        try {
            unregisterReceiver(statusReceiver);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        if (webView != null) {
            try {
                webView.removeJavascriptInterface("EtaPurge");
                webView.destroy();
            } catch (Throwable ignored) {
            }
            webView = null;
        }
        super.onDestroy();
    }
}
