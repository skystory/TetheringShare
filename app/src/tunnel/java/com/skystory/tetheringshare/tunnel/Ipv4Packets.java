package com.skystory.tetheringshare.tunnel;

/** IPv4, TCP, UDP 헤더를 읽고 만드는 도구. 주소는 32비트 정수로 다룬다. */
final class Ipv4Packets {

    static final int IP_HEADER_BYTES = 20;
    static final int TCP_HEADER_BYTES = 20;
    static final int UDP_HEADER_BYTES = 8;

    static final int PROTOCOL_TCP = 6;
    static final int PROTOCOL_UDP = 17;

    static final int FLAG_FIN = 0x01;
    static final int FLAG_SYN = 0x02;
    static final int FLAG_RST = 0x04;
    static final int FLAG_PSH = 0x08;
    static final int FLAG_ACK = 0x10;

    private static final int TIME_TO_LIVE = 64;
    private static final int MORE_FRAGMENTS = 0x2000;
    private static final int DONT_FRAGMENT = 0x4000;

    private Ipv4Packets() {
    }

    static int readUint8(byte[] source, int offset) {
        return source[offset] & 0xFF;
    }

    static int readUint16(byte[] source, int offset) {
        return (source[offset] & 0xFF) << 8 | source[offset + 1] & 0xFF;
    }

    static int readInt32(byte[] source, int offset) {
        return readUint16(source, offset) << 16 | readUint16(source, offset + 2);
    }

    static void writeUint16(byte[] target, int offset, int value) {
        target[offset] = (byte) (value >> 8);
        target[offset + 1] = (byte) value;
    }

    static void writeInt32(byte[] target, int offset, int value) {
        writeUint16(target, offset, value >>> 16);
        writeUint16(target, offset + 2, value);
    }

    static byte[] toAddressBytes(int address) {
        byte[] addressBytes = new byte[4];
        writeInt32(addressBytes, 0, address);
        return addressBytes;
    }

    /** IP 헤더를 채우고 체크섬까지 계산한다. */
    static void writeIpHeader(byte[] packet, int packetLength, int protocol, int sourceAddress, int targetAddress) {
        writeIpHeader(packet, packetLength, protocol, sourceAddress, targetAddress, 0, DONT_FRAGMENT);
    }

    private static void writeIpHeader(byte[] packet, int packetLength, int protocol, int sourceAddress,
                                      int targetAddress, int identification, int fragmentField) {
        packet[0] = 0x45;
        packet[1] = 0;
        writeUint16(packet, 2, packetLength);
        writeUint16(packet, 4, identification);
        writeUint16(packet, 6, fragmentField);
        packet[8] = TIME_TO_LIVE;
        packet[9] = (byte) protocol;
        writeUint16(packet, 10, 0);
        writeInt32(packet, 12, sourceAddress);
        writeInt32(packet, 16, targetAddress);
        writeUint16(packet, 10, finishChecksum(sum(packet, 0, IP_HEADER_BYTES)));
    }

    /** TCP·UDP 체크섬을 계산해 적는다. 체크섬 자리는 미리 0이어야 한다. */
    static void writeTransportChecksum(byte[] packet, int packetLength, int protocol, int checksumOffset) {
        int segmentLength = packetLength - IP_HEADER_BYTES;
        long checksumTotal = sum(packet, 12, 8) + protocol + segmentLength
                + sum(packet, IP_HEADER_BYTES, segmentLength);
        int checksum = finishChecksum(checksumTotal);
        // UDP에서 0은 "체크섬 없음"이라는 뜻이라 같은 값인 0xFFFF로 보낸다.
        boolean mustAvoidZero = protocol == PROTOCOL_UDP && checksum == 0;
        writeUint16(packet, checksumOffset, mustAvoidZero ? 0xFFFF : checksum);
    }

    /** UDP 데이터그램 하나를 보낸다. 장치가 받을 수 있는 크기를 넘으면 IP 조각으로 나눈다. */
    static void sendUdp(PacketDevice packetDevice, int mtu, int identification,
                        int sourceAddress, int sourcePort, int targetAddress, int targetPort,
                        byte[] payload, int payloadOffset, int payloadLength) {
        int datagramLength = UDP_HEADER_BYTES + payloadLength;
        byte[] packet = new byte[IP_HEADER_BYTES + datagramLength];
        writeUint16(packet, IP_HEADER_BYTES, sourcePort);
        writeUint16(packet, IP_HEADER_BYTES + 2, targetPort);
        writeUint16(packet, IP_HEADER_BYTES + 4, datagramLength);
        System.arraycopy(payload, payloadOffset, packet, IP_HEADER_BYTES + UDP_HEADER_BYTES, payloadLength);
        writeIpHeader(packet, packet.length, PROTOCOL_UDP, sourceAddress, targetAddress);
        writeTransportChecksum(packet, packet.length, PROTOCOL_UDP, IP_HEADER_BYTES + 6);

        if (packet.length <= mtu) {
            packetDevice.write(packet, packet.length);
            return;
        }
        int fragmentCapacity = (mtu - IP_HEADER_BYTES) / 8 * 8;
        for (int fragmentOffset = 0; fragmentOffset < datagramLength; fragmentOffset += fragmentCapacity) {
            int fragmentLength = Math.min(fragmentCapacity, datagramLength - fragmentOffset);
            boolean isLast = fragmentOffset + fragmentLength == datagramLength;
            byte[] fragment = new byte[IP_HEADER_BYTES + fragmentLength];
            System.arraycopy(packet, IP_HEADER_BYTES + fragmentOffset, fragment, IP_HEADER_BYTES, fragmentLength);
            writeIpHeader(fragment, fragment.length, PROTOCOL_UDP, sourceAddress, targetAddress,
                    identification, fragmentOffset / 8 | (isLast ? 0 : MORE_FRAGMENTS));
            packetDevice.write(fragment, fragment.length);
        }
    }

    private static long sum(byte[] source, int offset, int length) {
        long total = 0;
        int endOffset = offset + length;
        int position = offset;
        for (; position + 1 < endOffset; position += 2) {
            total += (source[position] & 0xFF) << 8 | source[position + 1] & 0xFF;
        }
        if (position < endOffset) {
            total += (source[position] & 0xFF) << 8;
        }
        return total;
    }

    private static int finishChecksum(long total) {
        while (total >> 16 != 0) {
            total = (total & 0xFFFF) + (total >> 16);
        }
        return (int) ~total & 0xFFFF;
    }
}
