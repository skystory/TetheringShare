package com.skystory.tetheringshare.vpn;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;

import com.skystory.tetheringshare.tunnel.TunnelReceiveService;

/** 받기 전용 앱(테더링쉐어VPN)의 서비스. */
public final class VpnReceiveService extends TunnelReceiveService {

    public static Intent createStartIntent(Context context) {
        return new Intent(context, VpnReceiveService.class);
    }

    public static Intent createStopIntent(Context context) {
        return new Intent(context, VpnReceiveService.class).setAction(ACTION_STOP);
    }

    @Override
    protected String describe(Message message) {
        return getString(findTextId(message));
    }

    private static int findTextId(Message message) {
        switch (message) {
            case SEARCHING:
                return R.string.state_searching;
            case CONNECTED:
                return R.string.state_connected;
            case NO_INTERNET:
                return R.string.state_no_internet;
            case WAITING_APPROVAL:
                return R.string.state_waiting_approval;
            case RECONNECTING:
                return R.string.state_reconnecting;
            case NOT_FOUND:
                return R.string.state_not_found;
            case LOST:
                return R.string.state_wifi_lost;
            case VPN_REVOKED:
                return R.string.state_vpn_revoked;
            default:
                return R.string.state_vpn_failed;
        }
    }

    @Override
    protected Class<? extends Activity> getScreenClass() {
        return VpnClientActivity.class;
    }

    @Override
    protected String getAppName() {
        return getString(R.string.app_name);
    }

    @Override
    protected String getChannelName() {
        return getString(R.string.channel_name);
    }

    @Override
    protected String getStopLabel() {
        return getString(R.string.action_stop_receiving);
    }

    @Override
    protected int getNotificationIcon() {
        return R.drawable.ic_vpn;
    }
}
