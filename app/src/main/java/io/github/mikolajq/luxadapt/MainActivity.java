/*
 * LuxAdapt — learns the user's auto-brightness preferences.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.mikolajq.luxadapt;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.Switch;
import android.widget.TextView;

import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private TextView status, stats, log, command;
    private View permissionBox;
    private Switch enabled;
    private CurveView chart;
    private boolean binding;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_main);
        status = findViewById(R.id.status);
        stats = findViewById(R.id.stats);
        log = findViewById(R.id.log);
        command = findViewById(R.id.command);
        permissionBox = findViewById(R.id.permission_box);
        enabled = findViewById(R.id.enabled);
        chart = findViewById(R.id.chart);

        String pkg = getPackageName();
        String cmd = "adb shell pm grant " + pkg + " " + SystemBrightness.PERM_CONFIGURE
                + "\nadb shell pm grant " + pkg + " " + SystemBrightness.PERM_EVENTS;
        command.setText(cmd);
        Button copy = findViewById(R.id.copy);
        copy.setOnClickListener(v -> {
            ClipboardManager cm = getSystemService(ClipboardManager.class);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("adb", cmd.replace("\n", " && ")));
        });
        Button root = findViewById(R.id.root_grant);
        TextView rootResult = findViewById(R.id.root_result);
        root.setOnClickListener(v -> {
            root.setEnabled(false);
            rootResult.setVisibility(View.VISIBLE);
            rootResult.setText(R.string.root_waiting);
            worker.execute(() -> {
                boolean granted = RootGrant.run(getApplicationContext());
                main.post(() -> {
                    if (isDestroyed()) return;
                    root.setEnabled(true);
                    rootResult.setText(granted ? "" : getString(R.string.root_failed));
                    refresh("root", Engine.Mode.NORMAL);
                });
            });
        });
        enabled.setOnCheckedChangeListener((b, on) -> {
            if (binding) return;
            Engine.prefs(this).edit().putBoolean("enabled", on).apply();
            refresh(on ? "enabled" : "disabled", Engine.Mode.FORCE);
        });
        findViewById(R.id.learn).setOnClickListener(v -> refresh("learn now", Engine.Mode.FORCE));
        findViewById(R.id.factory).setOnClickListener(v -> {
            Engine.prefs(this).edit().putBoolean("enabled", false).apply();
            refresh("factory", Engine.Mode.FORCE);
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh("app", Engine.Mode.NORMAL);
    }

    @Override
    protected void onDestroy() {
        worker.shutdown();
        super.onDestroy();
    }

    private void refresh(String reason, Engine.Mode mode) {
        worker.execute(() -> {
            Engine.Status s = Engine.run(getApplicationContext(), reason, mode);
            String tail = DiagLog.tail(getApplicationContext(), 25);
            main.post(() -> show(s, tail));
        });
    }

    private void show(Engine.Status s, String tail) {
        if (isDestroyed()) return;
        binding = true;
        enabled.setChecked(s.enabled);
        binding = false;
        enabled.setEnabled(s.api && s.permitted);
        permissionBox.setVisibility(s.api && !s.permitted ? View.VISIBLE : View.GONE);
        log.setText(tail);

        if (!s.api) {
            status.setText(R.string.status_unsupported);
        } else if (!s.permitted) {
            status.setText(R.string.status_no_permission);
        } else if (s.error != null) {
            status.setText(getString(R.string.status_error, s.error));
        } else if (!s.enabled) {
            status.setText(R.string.status_disabled);
        } else if (s.model == null || s.model.used.size() < Engine.MIN_CORRECTIONS) {
            status.setText(getString(R.string.status_collecting, Engine.MIN_CORRECTIONS));
        } else {
            status.setText(getString(R.string.status_active, s.factory.nitsAt(50), s.shown.nitsAt(50)));
        }
        if (s.factory != null) chart.show(s.factory, s.shown, s.model, s.hour);

        StringBuilder b = new StringBuilder();
        if (s.model != null) {
            b.append(getString(R.string.stats_corrections, s.stored, s.model.used.size(), s.model.outliers()));
            if (!Double.isNaN(s.errorFactory)) {
                b.append('\n').append(getString(R.string.stats_error,
                        fmt(s.errorFactory), fmt(s.errorLearned)));
            }
        }
        if (s.nextRunMs > 0) {
            b.append('\n').append(getString(R.string.stats_next,
                    android.text.format.DateFormat.getTimeFormat(this).format(s.nextRunMs)));
        }
        if (s.permitted && s.api && !autoBrightnessOn()) {
            b.append('\n').append(getString(R.string.stats_auto_off));
        }
        stats.setText(b);
    }

    private static String fmt(double factor) {
        return String.format(Locale.getDefault(), "×%.1f", factor);
    }

    private boolean autoBrightnessOn() {
        return Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE, 0)
                == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC;
    }
}
