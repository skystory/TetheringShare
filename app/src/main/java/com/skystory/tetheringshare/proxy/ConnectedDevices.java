package com.skystory.tetheringshare.proxy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/** 공유를 시작한 뒤 접속한 기기들과 전체 데이터 사용량. */
public final class ConnectedDevices {

    private final ConcurrentMap<String, ConnectedDevice> devicesByIp = new ConcurrentHashMap<>();
    private final TrafficCounter totalTraffic = new TrafficCounter();
    private final long speedLimitBytesPerSecond;

    public ConnectedDevices(long speedLimitBytesPerSecond) {
        this.speedLimitBytesPerSecond = speedLimitBytesPerSecond;
    }

    ConnectedDevice findOrAdd(String ipAddress) {
        ConnectedDevice knownDevice = devicesByIp.get(ipAddress);
        if (knownDevice != null) {
            return knownDevice;
        }
        ConnectedDevice newDevice = new ConnectedDevice(ipAddress, totalTraffic, speedLimitBytesPerSecond);
        ConnectedDevice addedByOtherThread = devicesByIp.putIfAbsent(ipAddress, newDevice);
        return addedByOtherThread == null ? newDevice : addedByOtherThread;
    }

    /** 이번 공유에서 접속한 모든 기기. */
    public List<ConnectedDevice> listAll() {
        return new ArrayList<>(devicesByIp.values());
    }

    public TrafficCounter getTotalTraffic() {
        return totalTraffic;
    }

    /**
     * 안드로이드는 Wi-Fi에 붙은 기기의 IP를 알려주지 않으므로,
     * 현재 접속 수만큼 가장 최근에 사용한 기기를 연결된 기기로 본다.
     */
    public List<ConnectedDevice> listMostRecent(int connectedDeviceCount) {
        List<ConnectedDevice> recentDevices = new ArrayList<>(devicesByIp.values());
        Collections.sort(recentDevices, (firstDevice, secondDevice) ->
                Long.compare(secondDevice.getLastActiveAtMs(), firstDevice.getLastActiveAtMs()));
        return recentDevices.size() > connectedDeviceCount
                ? new ArrayList<>(recentDevices.subList(0, connectedDeviceCount))
                : recentDevices;
    }
}
