package com.skystory.tetheringshare.tunnel;

import java.io.IOException;

/** IP 패킷을 한 개씩 주고받는 가상 네트워크 장치(VPN 터널). */
interface PacketDevice {

    /** @return 패킷 길이. 장치가 닫혔으면 -1 */
    int read(byte[] packetBuffer) throws IOException;

    /** 여러 스레드에서 불러도 된다. 닫힌 뒤에 부르면 무시한다. */
    void write(byte[] packet, int packetLength);

    /** 기다리는 {@link #read}를 끝낸다. */
    void stopReading();

    void close();
}
