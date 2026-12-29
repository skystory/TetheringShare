package com.skystory.tetheringshare;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.format.Formatter;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.View;

import com.skystory.tetheringshare.stats.UsageStatsStore.DeviceUsage;

import java.util.Collections;
import java.util.List;

/** 기기별 사용량을 가로 막대로 그리는 간단한 그래프. */
public final class UsageBarChartView extends View {

    private static final int MAX_BARS = 8;

    private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint valuePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final float rowHeightPx = dp(52);
    private final float barHeightPx = dp(10);
    private final float barRadiusPx = dp(5);
    private final float textGapPx = dp(6);

    private List<DeviceUsage> devices = Collections.emptyList();
    private long maxTotalBytes = 1;

    public UsageBarChartView(Context context, AttributeSet attrs) {
        super(context, attrs);
        barPaint.setColor(color(R.color.brand));
        trackPaint.setColor(color(R.color.widget_toggle_off));
        labelPaint.setColor(color(R.color.text_primary));
        labelPaint.setTextSize(sp(14));
        valuePaint.setColor(color(R.color.text_secondary));
        valuePaint.setTextSize(sp(13));
        valuePaint.setTextAlign(Paint.Align.RIGHT);
    }

    public void setDevices(List<DeviceUsage> allDevices) {
        devices = allDevices.size() > MAX_BARS ? allDevices.subList(0, MAX_BARS) : allDevices;
        maxTotalBytes = 1;
        for (DeviceUsage device : devices) {
            maxTotalBytes = Math.max(maxTotalBytes, device.getTotalBytes());
        }
        requestLayout();
        invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = resolveSize((int) dp(200), widthMeasureSpec);
        int height = (int) (devices.size() * rowHeightPx);
        setMeasuredDimension(width, resolveSize(height, heightMeasureSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float width = getWidth();
        for (int index = 0; index < devices.size(); index++) {
            DeviceUsage device = devices.get(index);
            float rowTop = index * rowHeightPx;

            float textBaseline = rowTop + sp(14);
            canvas.drawText(device.name, 0, textBaseline, labelPaint);
            canvas.drawText(Formatter.formatShortFileSize(getContext(), device.getTotalBytes()),
                    width, textBaseline, valuePaint);

            float barTop = textBaseline + textGapPx;
            canvas.drawRoundRect(new RectF(0, barTop, width, barTop + barHeightPx),
                    barRadiusPx, barRadiusPx, trackPaint);
            float barWidth = width * device.getTotalBytes() / (float) maxTotalBytes;
            canvas.drawRoundRect(new RectF(0, barTop, Math.max(barWidth, barRadiusPx * 2), barTop + barHeightPx),
                    barRadiusPx, barRadiusPx, barPaint);
        }
    }

    private int color(int colorResource) {
        return getContext().getColor(colorResource);
    }

    private float dp(float value) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
    }

    private float sp(float value) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, getResources().getDisplayMetrics());
    }
}
