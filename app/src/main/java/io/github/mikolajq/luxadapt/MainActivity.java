/*
 * LuxAdapt — learns the user's auto-brightness preferences.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.mikolajq.luxadapt;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ActivityNotFoundException;
import android.content.ClipboardManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {

    /** Steps of the indoor limit, nits; the last one is "no limit". */
    private static final int[] LIMITS = {20, 30, 40, 50, 60, 70, 80, 90, 100, 120, 130, 150, 200, 250, 300, 400, 0};

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private TextView status, stats, log, command;
    private TextView backgroundHelp, limitLabel, presetLabel;
    private SeekBar limit;
    private View permissionBox, backgroundBox, learn, factory, preset;
    private final Runnable limitChanged = () -> refresh("limit", Engine.Mode.FORCE);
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
        backgroundBox = findViewById(R.id.background_box);
        backgroundHelp = findViewById(R.id.background_help);
        limitLabel = findViewById(R.id.limit_label);
        limit = findViewById(R.id.limit);

        String pkg = getPackageName();
        String cmd = "adb shell pm grant " + pkg + " " + SystemBrightness.PERM_CONFIGURE
                + "\nadb shell pm grant " + pkg + " " + SystemBrightness.PERM_EVENTS;
        for (String c : Background.commands(pkg)) cmd += "\nadb shell " + c;
        String commands = cmd;
        command.setText(cmd);
        Button copy = findViewById(R.id.copy);
        copy.setOnClickListener(v -> {
            ClipboardManager cm = getSystemService(ClipboardManager.class);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("adb", commands.replace("\n", " && ")));
        });
        Button root = findViewById(R.id.root_grant);
        TextView rootResult = findViewById(R.id.root_result);
        root.setOnClickListener(v -> {
            root.setEnabled(false);
            root.setText(R.string.root_waiting);
            worker.execute(() -> {
                String failure = RootGrant.run(getApplicationContext());
                main.post(() -> {
                    if (isDestroyed()) return;
                    root.setEnabled(true);
                    root.setText(R.string.root_grant);
                    rootResult.setVisibility(failure != null ? View.VISIBLE : View.GONE);
                    if (failure != null) {
                        // the time tells one failed attempt from the next
                        String time = String.format(Locale.getDefault(), "%tT", System.currentTimeMillis());
                        rootResult.setText(RootGrant.NO_SU.equals(failure)
                                ? getString(R.string.root_no_su, time) : getString(R.string.root_refused, time, failure));
                    }
                    refresh("root", Engine.Mode.NORMAL);
                });
            });
        });
        enabled.setOnCheckedChangeListener((b, on) -> {
            if (binding) return;
            Engine.prefs(this).edit().putBoolean("enabled", on).apply();
            refresh(on ? "enabled" : "disabled", Engine.Mode.FORCE);
        });
        findViewById(R.id.background_allow).setOnClickListener(v -> {
            try {
                startActivity(Background.standbyExempt(this)
                        ? Background.hibernationSettings(this) : Background.standbyRequest(this));
            } catch (ActivityNotFoundException e) {
                backgroundHelp.setText(R.string.background_manual);
            }
        });
        presetLabel = findViewById(R.id.preset_label);
        preset = findViewById(R.id.preset);
        preset.setOnClickListener(v -> choosePreset());
        limit.setMax(LIMITS.length - 1);
        limit.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int step, boolean fromUser) {
                if (!fromUser) return;
                Engine.prefs(MainActivity.this).edit().putInt("limit_nits", LIMITS[step]).apply();
                showLimit(LIMITS[step]);
                // also covers keyboard and accessibility steps, which have no "stop tracking"
                main.removeCallbacks(limitChanged);
                main.postDelayed(limitChanged, 500);
            }

            @Override public void onStartTrackingTouch(SeekBar bar) {}

            @Override public void onStopTrackingTouch(SeekBar bar) {}
        });
        showLimit(Engine.limitNits(this));
        learn = findViewById(R.id.learn);
        learn.setOnClickListener(v -> refresh("learn now", Engine.Mode.FORCE));
        factory = findViewById(R.id.factory);
        factory.setOnClickListener(v -> {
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
        main.removeCallbacksAndMessages(null);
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

    private void choosePreset() {
        Preset current = Engine.preset(this);
        int now = current == null ? 0 : current.ordinal() + 1;
        int[] chosen = {now};
        new AlertDialog.Builder(this)
                .setTitle(R.string.preset_title)
                .setSingleChoiceItems(R.array.presets, now, (d, which) -> chosen[0] = which)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (d, which) -> {
                    if (chosen[0] == now) return;
                    Engine.choosePreset(this, chosen[0] == 0 ? null : Preset.values()[chosen[0] - 1]);
                    showLimit(Engine.limitNits(this));
                    refresh("preset", Engine.Mode.FORCE);
                })
                .show();
    }

    private String presetName(Preset p) {
        return getResources().getStringArray(R.array.presets)[p == null ? 0 : p.ordinal() + 1];
    }

    private void showLimit(int nits) {
        int step = LIMITS.length - 1;
        for (int i = 0; i < LIMITS.length; i++) if (LIMITS[i] == nits) step = i;
        limit.setProgress(step);
        limitLabel.setText(nits > 0 ? getString(R.string.limit_nits, nits) : getString(R.string.limit_none));
    }

    private void showBackground(boolean permitted) {
        boolean standby = Background.standbyExempt(this);
        boolean done = standby && Background.hibernationExempt(this);
        backgroundBox.setVisibility(permitted && !done ? View.VISIBLE : View.GONE);
        backgroundHelp.setText(standby ? R.string.background_hibernation : R.string.background_standby);
    }

    private void show(Engine.Status s, String tail) {
        if (isDestroyed()) return;
        binding = true;
        enabled.setChecked(s.enabled);
        binding = false;
        boolean works = s.api && s.permitted && !s.noNits;
        enabled.setEnabled(works);
        learn.setEnabled(works);
        factory.setEnabled(works);
        permissionBox.setVisibility(s.api && !s.permitted ? View.VISIBLE : View.GONE);
        log.setText(tail);
        limit.setEnabled(works && s.enabled);
        preset.setEnabled(works && s.enabled);
        presetLabel.setText(getString(R.string.preset_label, presetName(s.preset)));
        showBackground(works);

        if (!s.api) {
            status.setText(R.string.status_unsupported);
        } else if (!s.permitted) {
            status.setText(R.string.status_no_permission);
        } else if (s.noNits) {
            status.setText(R.string.status_no_nits);
        } else if (s.error != null) {
            status.setText(getString(R.string.status_error, s.error));
        } else if (!s.enabled) {
            status.setText(R.string.status_disabled);
        } else if (s.model == null || s.model.used.size() < Engine.MIN_CORRECTIONS) {
            status.setText(s.preset == null ? getString(R.string.status_collecting, Engine.MIN_CORRECTIONS)
                    : getString(R.string.status_preset, presetName(s.preset), s.factory.nitsAt(50),
                            s.shown.nitsAt(50), Engine.MIN_CORRECTIONS));
        } else {
            status.setText(getString(R.string.status_active, s.factory.nitsAt(50), s.shown.nitsAt(50)));
        }
        if (s.factory != null) chart.show(s.factory, s.shown, s.model, s.hour);

        StringBuilder b = new StringBuilder();
        if (s.model != null) {
            b.append(getString(R.string.stats_corrections, s.stored, s.model.used.size(), s.model.outliers()));
            if (s.preset != null) {
                b.append('\n').append(getString(R.string.stats_preset, android.text.format.DateUtils.formatDateTime(
                        this, s.presetSinceMs, android.text.format.DateUtils.FORMAT_SHOW_DATE
                                | android.text.format.DateUtils.FORMAT_SHOW_TIME)));
            }
            if (!Double.isNaN(s.errorFactory)) {
                b.append('\n').append(getString(R.string.stats_error,
                        fmt(s.errorFactory), fmt(s.errorLearned)));
            }
        }
        if (s.nextRunMs > 0) {
            b.append('\n').append(getString(R.string.stats_next,
                    android.text.format.DateFormat.getTimeFormat(this).format(s.nextRunMs)));
        }
        if (works && !autoBrightnessOn()) {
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
