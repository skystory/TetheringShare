package com.skystory.tetheringshare.tile;

import android.app.PendingIntent;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

import com.skystory.tetheringshare.MainActivity;
import com.skystory.tetheringshare.R;
import com.skystory.tetheringshare.SharePermissions;
import com.skystory.tetheringshare.TetheringShareService;
import com.skystory.tetheringshare.status.ShareStatus;
import com.skystory.tetheringshare.status.ShareStatusStore;

/** 화면 위쪽을 내리면 나오는 빠른 설정 버튼. 눌러서 공유를 켜고 끈다. */
public final class ShareTileService extends TileService implements ShareStatusStore.Listener {

    @Override
    public void onStartListening() {
        super.onStartListening();
        ShareStatusStore.addListener(this);
    }

    @Override
    public void onStopListening() {
        ShareStatusStore.removeListener(this);
        super.onStopListening();
    }

    @Override
    public void onShareStatusChanged(ShareStatus shareStatus) {
        Tile shareTile = getQsTile();
        if (shareTile == null) {
            return;
        }
        shareTile.setState(shareStatus.isActive() ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        shareTile.setSubtitle(describeBriefly(shareStatus));
        shareTile.updateTile();
    }

    @Override
    public void onClick() {
        super.onClick();
        boolean isSharing = ShareStatusStore.getStatus().isActive();
        boolean canStart = SharePermissions.canCreateHotspot(this)
                && getSystemService(WifiManager.class).isWifiEnabled();
        if (!isSharing && !canStart) {
            openApp();
            return;
        }
        try {
            startForegroundService(isSharing
                    ? TetheringShareService.createStopIntent(this)
                    : TetheringShareService.createStartIntent(this));
        } catch (IllegalStateException backgroundStartBlocked) {
            openApp();
        }
    }

    /** 타일에는 짧은 문장만 들어간다. */
    private String describeBriefly(ShareStatus shareStatus) {
        switch (shareStatus.phase) {
            case RUNNING:
                return getString(R.string.tile_running, shareStatus.connectedDeviceCount);
            case STARTING:
                return getString(R.string.tile_starting);
            default:
                return getString(R.string.status_stopped);
        }
    }

    /** 권한이나 Wi-Fi가 필요하면 앱 화면에서 안내한다. */
    @SuppressWarnings("deprecation")
    private void openApp() {
        Intent openAppIntent = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        boolean needsPendingIntent = Build.VERSION.SDK_INT >= 34;
        if (needsPendingIntent) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 3, openAppIntent, PendingIntent.FLAG_IMMUTABLE));
        } else {
            startActivityAndCollapse(openAppIntent);
        }
    }
}
