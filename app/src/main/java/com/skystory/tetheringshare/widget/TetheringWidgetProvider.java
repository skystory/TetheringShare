package com.skystory.tetheringshare.widget;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.widget.RemoteViews;

import com.skystory.tetheringshare.MainActivity;
import com.skystory.tetheringshare.R;
import com.skystory.tetheringshare.SharePermissions;
import com.skystory.tetheringshare.StatusText;
import com.skystory.tetheringshare.TetheringShareService;
import com.skystory.tetheringshare.status.ShareStatus;
import com.skystory.tetheringshare.status.ShareStatusStore;

/** 홈 화면 위젯. 전원 버튼은 공유를 켜고 끄고, 글자 부분은 QR 코드가 있는 앱 화면을 연다. */
public final class TetheringWidgetProvider extends AppWidgetProvider {

    @Override
    public void onUpdate(Context context, AppWidgetManager widgetManager, int[] widgetIds) {
        widgetManager.updateAppWidget(widgetIds, buildWidgetView(context, ShareStatusStore.getStatus()));
    }

    public static void refreshAll(Context context, ShareStatus shareStatus) {
        ComponentName widgetProvider = new ComponentName(context, TetheringWidgetProvider.class);
        AppWidgetManager.getInstance(context).updateAppWidget(widgetProvider, buildWidgetView(context, shareStatus));
    }

    private static RemoteViews buildWidgetView(Context context, ShareStatus shareStatus) {
        boolean isActive = shareStatus.isActive();
        RemoteViews widgetView = new RemoteViews(context.getPackageName(), R.layout.widget_tethering);

        widgetView.setTextViewText(R.id.widget_status, StatusText.describe(context, shareStatus));
        widgetView.setInt(R.id.widget_toggle, "setBackgroundResource",
                isActive ? R.drawable.widget_toggle_on : R.drawable.widget_toggle_off);
        setIconColor(context, widgetView, isActive ? R.color.widget_icon_on : R.color.widget_icon_off);
        widgetView.setContentDescription(R.id.widget_toggle,
                context.getString(isActive ? R.string.action_stop : R.string.action_start));

        widgetView.setOnClickPendingIntent(R.id.widget_toggle, buildToggleIntent(context));
        widgetView.setOnClickPendingIntent(R.id.widget_text_area, buildOpenAppIntent(context));
        return widgetView;
    }

    /** 안드로이드 12부터는 색 번호를 넘겨, 밝게/어둡게가 바뀌어도 홈 화면이 알맞은 색으로 그리게 한다. */
    private static void setIconColor(Context context, RemoteViews widgetView, int iconColorResource) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            widgetView.setColor(R.id.widget_toggle, "setColorFilter", iconColorResource);
        } else {
            widgetView.setInt(R.id.widget_toggle, "setColorFilter", context.getColor(iconColorResource));
        }
    }

    /** 권한이 아직 없으면 서비스가 시작될 수 없으므로, 앱을 열어 먼저 권한을 받는다. */
    private static PendingIntent buildToggleIntent(Context context) {
        if (!SharePermissions.canCreateHotspot(context)) {
            return buildOpenAppIntent(context);
        }
        return PendingIntent.getForegroundService(
                context, 1, TetheringShareService.createToggleIntent(context), PendingIntent.FLAG_IMMUTABLE);
    }

    private static PendingIntent buildOpenAppIntent(Context context) {
        return PendingIntent.getActivity(
                context, 2, new Intent(context, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
    }
}
