/*
 * LuxAdapt — learns the user's auto-brightness preferences.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.mikolajq.luxadapt;

import android.content.Context;
import android.content.res.TypedArray;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.View;

/**
 * Log–log plot: factory curve (dashed), learned curve for this hour, and the corrections
 * (filled = used, ring = ignored as a slip). Below it, the time-of-day offset as 24 bars.
 */
public final class CurveView extends View {

    private static final double U_MAX = 5.3;          // log10(lux + 1): up to 200 000 lx
    private static final double Y_MIN = 0, Y_MAX = 3; // log10(nits): 1 … 1000 nits
    private static final String[] LUX_LABELS = {"0", "10", "100", "1k", "10k", "100k"};

    private Learner.Curve factory, learned;
    private Learner.Model model;
    private int hour;

    private final Paint axis = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint factoryPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint learnedPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bar = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dp;

    public CurveView(Context context, AttributeSet attrs) {
        super(context, attrs);
        dp = getResources().getDisplayMetrics().density;
        TypedArray a = context.obtainStyledAttributes(new int[] {
                android.R.attr.colorAccent, android.R.attr.textColorSecondary});
        int accent = a.getColor(0, 0xff2e7d32);
        int secondary = a.getColor(1, 0xff808080);
        a.recycle();
        axis.setColor(secondary);
        axis.setAlpha(70);
        axis.setStrokeWidth(dp);
        text.setColor(secondary);
        text.setTextSize(11 * dp);
        factoryPaint.setColor(secondary);
        factoryPaint.setStyle(Paint.Style.STROKE);
        factoryPaint.setStrokeWidth(2 * dp);
        factoryPaint.setPathEffect(new DashPathEffect(new float[] {6 * dp, 4 * dp}, 0));
        learnedPaint.setColor(accent);
        learnedPaint.setStyle(Paint.Style.STROKE);
        learnedPaint.setStrokeWidth(3 * dp);
        dot.setColor(accent);
        ring.setColor(0xffd32f2f);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(1.5f * dp);
        bar.setColor(accent);
    }

    void show(Learner.Curve factory, Learner.Curve learned, Learner.Model model, int hour) {
        this.factory = factory;
        this.learned = learned;
        this.model = model;
        this.hour = hour;
        invalidate();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getSize(widthSpec);
        setMeasuredDimension(w, (int) (w * 0.75f + 70 * dp));
    }

    @Override
    protected void onDraw(Canvas c) {
        float left = 34 * dp, right = getWidth() - 8 * dp, top = 8 * dp;
        float plotBottom = getWidth() * 0.75f - 10 * dp;
        float barsTop = plotBottom + 30 * dp, barsBottom = getHeight() - 14 * dp;

        // grid + labels
        for (int i = 0; i < LUX_LABELS.length; i++) {
            double u = i == 0 ? 0 : Learner.u(Math.pow(10, i));
            float x = (float) (left + (right - left) * u / U_MAX);
            c.drawLine(x, top, x, plotBottom, axis);
            c.drawText(LUX_LABELS[i], x - 6 * dp, plotBottom + 13 * dp, text);
        }
        c.drawText("lx", right - 12 * dp, plotBottom + 13 * dp, text);
        for (int i = 0; i <= 3; i++) {
            float y = (float) (plotBottom - (plotBottom - top) * (i - Y_MIN) / (Y_MAX - Y_MIN));
            c.drawLine(left, y, right, y, axis);
            c.drawText(i == 3 ? "1000" : String.valueOf((int) Math.pow(10, i)), 2 * dp, y + 4 * dp, text);
        }
        c.drawText("nits", 2 * dp, top + 22 * dp, text);

        if (factory != null) c.drawPath(path(factory, left, right, top, plotBottom), factoryPaint);
        if (learned != null && learned != factory) c.drawPath(path(learned, left, right, top, plotBottom), learnedPaint);

        if (model != null) {
            long newest = 0;
            for (Learner.Correction k : model.used) newest = Math.max(newest, k.timeMs);
            for (int i = 0; i < model.used.size(); i++) {
                Learner.Correction k = model.used.get(i);
                float x = x(Learner.u(k.lux), left, right);
                float y = y(k.nits, top, plotBottom);
                if (model.weight[i] <= 0) {
                    c.drawCircle(x, y, 4 * dp, ring);
                } else {
                    double ageDays = (newest - k.timeMs) / 86_400_000.0;
                    dot.setAlpha((int) (60 + 195 * Math.pow(0.5, ageDays / 30)));
                    c.drawCircle(x, y, 3.5f * dp, dot);
                }
            }
            // time-of-day offset: bars down = dimmer than the light alone would say
            float mid = (barsTop + barsBottom) / 2, half = (barsBottom - barsTop) / 2;
            c.drawLine(left, mid, right, mid, axis);
            float bw = (right - left) / 24;
            for (int h = 0; h < 24; h++) {
                double off = Math.max(-1, Math.min(1, model.hourOffset[h]));
                bar.setAlpha(h == hour ? 255 : 110);
                float x0 = left + h * bw + bw * 0.15f, x1 = left + (h + 1) * bw - bw * 0.15f;
                float y1 = (float) (mid - off * half);
                c.drawRect(x0, Math.min(mid, y1), x1, Math.max(mid, y1), bar);
                if (h % 6 == 0) c.drawText(String.valueOf(h), x0, barsBottom + 12 * dp, text);
            }
            c.drawText(getContext().getString(R.string.chart_hours), left, barsTop - 6 * dp, text);
        }
    }

    private Path path(Learner.Curve curve, float left, float right, float top, float bottom) {
        Path p = new Path();
        int steps = 120;
        for (int s = 0; s <= steps; s++) {
            double u = U_MAX * s / steps;
            double lux = Math.pow(10, u) - 1;
            float x = x(u, left, right), y = y(curve.nitsAt(lux), top, bottom);
            if (s == 0) p.moveTo(x, y); else p.lineTo(x, y);
        }
        return p;
    }

    private static float x(double u, float left, float right) {
        return (float) (left + (right - left) * Math.min(u, U_MAX) / U_MAX);
    }

    private static float y(double nits, float top, float bottom) {
        double v = Math.log10(Math.max(nits, 1));
        v = Math.max(Y_MIN, Math.min(Y_MAX, v));
        return (float) (bottom - (bottom - top) * (v - Y_MIN) / (Y_MAX - Y_MIN));
    }
}
