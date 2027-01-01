package com.skystory.tetheringshare.receive;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;

import com.skystory.tetheringshare.R;
import com.skystory.tetheringshare.ReceiveActivity;
import com.skystory.tetheringshare.tunnel.TunnelReceiveService;

/** 테더링쉐어의 '다른 휴대폰의 인터넷 받기'. */
public final class InternetReceiveService extends TunnelReceiveService {

    public static Intent createStartIntent(Context context) {
        return new Intent(context, InternetReceiveService.class);
    }

    public static Intent createStopIntent(Context context) {
        return new Intent(context, InternetReceiveService.class).setAction(ACTION_STOP);
    }

    @Override
    protected String describe(Message message) {
        return getString(findTextId(message));
    }

    private static int findTextId(Message message) {
        switch (message) {
            case SEARCHING:
                return R.string.receive_searching;
            case CONNECTED:
                return R.string.receive_connected;
            case NO_INTERNET:
                return R.string.receive_no_internet;
            case WAITING_APPROVAL:
                return R.string.receive_waiting_approval;
            case RECONNECTING:
                return R.string.receive_reconnecting;
            case NOT_FOUND:
                return R.string.receive_wifi_not_found;
            case LOST:
                return R.string.receive_wifi_lost;
            case VPN_REVOKED:
                return R.string.receive_vpn_revoked;
            default:
                return R.string.receive_vpn_failed;
        }
    }

    @Override
    protected Class<? extends Activity> getScreenClass() {
        return ReceiveActivity.class;
    }

    @Override
    protected String getAppName() {
        return getString(R.string.app_name);
    }

    @Override
    protected String getChannelName() {
        return getString(R.string.receive_channel_name);
    }

    @Override
    protected String getStopLabel() {
        return getString(R.string.action_stop_receiving);
    }

    @Override
    protected int getNotificationIcon() {
        return R.drawable.ic_tethering;
    }
}
