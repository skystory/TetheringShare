package com.skystory.tetheringshare;

import android.content.Context;
import android.text.format.DateUtils;
import android.text.format.Formatter;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.TextView;

import com.skystory.tetheringshare.proxy.ConnectedDevice;
import com.skystory.tetheringshare.settings.DeviceAccessStore;

import java.util.Collections;
import java.util.List;

/** 연결된 기기의 이름, 설정 여부, 사용량을 한 줄씩 보여준다. */
final class DeviceListAdapter extends BaseAdapter {

    private static final long ACTIVE_NOW_MS = 30_000L;

    private final Context context;
    private final DeviceAccessStore deviceAccessStore;
    private List<ConnectedDevice> shownDevices = Collections.emptyList();

    DeviceListAdapter(Context context, DeviceAccessStore deviceAccessStore) {
        this.context = context;
        this.deviceAccessStore = deviceAccessStore;
    }

    void showDevices(List<ConnectedDevice> connectedDevices) {
        shownDevices = connectedDevices;
        notifyDataSetChanged();
    }

    @Override
    public int getCount() {
        return shownDevices.size();
    }

    @Override
    public ConnectedDevice getItem(int position) {
        return shownDevices.get(position);
    }

    @Override
    public long getItemId(int position) {
        return position;
    }

    @Override
    public boolean isEnabled(int position) {
        return false;
    }

    @Override
    public View getView(int position, View reusableRow, ViewGroup listView) {
        View deviceRow = reusableRow != null
                ? reusableRow
                : LayoutInflater.from(context).inflate(R.layout.item_connected_device, listView, false);
        ConnectedDevice connectedDevice = getItem(position);

        setText(deviceRow, R.id.device_name_text, connectedDevice.getName());
        setText(deviceRow, R.id.device_state_text, context.getString(
                connectedDevice.isProxyConfigured() ? R.string.device_ready : R.string.device_not_configured));
        setText(deviceRow, R.id.device_detail_text, context.getString(R.string.device_detail,
                connectedDevice.ipAddress, describeLastActive(connectedDevice.getLastActiveAtMs())));
        setText(deviceRow, R.id.device_traffic_text, context.getString(R.string.device_traffic,
                Formatter.formatShortFileSize(context, connectedDevice.getDownloadedBytes()),
                Formatter.formatShortFileSize(context, connectedDevice.getUploadedBytes())));
        bindAccessButton(deviceRow, connectedDevice.getAccessKey());
        return deviceRow;
    }

    /** 화이트리스트가 켜져 있을 때만 허용/차단 버튼을 보여준다. */
    private void bindAccessButton(View deviceRow, String accessKey) {
        Button accessButton = deviceRow.findViewById(R.id.device_access_button);
        if (!deviceAccessStore.isWhitelistEnabled()) {
            accessButton.setVisibility(View.GONE);
            return;
        }
        boolean approved = deviceAccessStore.isApproved(accessKey);
        accessButton.setVisibility(View.VISIBLE);
        accessButton.setText(approved ? R.string.device_block : R.string.device_allow);
        accessButton.setOnClickListener(clickedView -> {
            deviceAccessStore.setApproved(accessKey, !approved);
            notifyDataSetChanged();
        });
    }

    private CharSequence describeLastActive(long lastActiveAtMs) {
        long nowMs = System.currentTimeMillis();
        if (nowMs - lastActiveAtMs < ACTIVE_NOW_MS) {
            return context.getString(R.string.device_active_now);
        }
        return DateUtils.getRelativeTimeSpanString(lastActiveAtMs, nowMs, DateUtils.MINUTE_IN_MILLIS);
    }

    private static void setText(View deviceRow, int textViewId, CharSequence newText) {
        TextView textView = deviceRow.findViewById(textViewId);
        textView.setText(newText);
    }
}
