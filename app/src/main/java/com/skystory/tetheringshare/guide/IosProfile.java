package com.skystory.tetheringshare.guide;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** 아이폰·아이패드에 Wi-Fi와 프록시 설정을 한 번에 넣는 구성 프로파일. */
final class IosProfile {

    private static final String PROFILE_IDENTIFIER = "com.skystory.tetheringshare.wifi";

    private IosProfile() {
    }

    static String build(String networkName, String passphrase, String proxyHost, int proxyPort) {
        // 같은 네트워크면 항상 같은 UUID를 써서, 다시 설치할 때 중복되지 않고 교체되게 한다.
        String profileUuid = stableUuid("profile:" + networkName);
        String wifiPayloadUuid = stableUuid("wifi:" + networkName);

        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\""
                + " \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n"
                + "<plist version=\"1.0\">\n<dict>\n"
                + "<key>PayloadContent</key>\n<array>\n<dict>\n"
                + stringEntry("PayloadType", "com.apple.wifi.managed")
                + integerEntry("PayloadVersion", 1)
                + stringEntry("PayloadIdentifier", PROFILE_IDENTIFIER + ".network")
                + stringEntry("PayloadUUID", wifiPayloadUuid)
                + stringEntry("PayloadDisplayName", "Wi-Fi (" + networkName + ")")
                + stringEntry("SSID_STR", networkName)
                + "<key>HIDDEN_NETWORK</key><false/>\n"
                + "<key>AutoJoin</key><true/>\n"
                + stringEntry("EncryptionType", "WPA2")
                + stringEntry("Password", passphrase)
                + stringEntry("ProxyType", "Manual")
                + stringEntry("ProxyServer", proxyHost)
                + integerEntry("ProxyServerPort", proxyPort)
                + "</dict>\n</array>\n"
                + stringEntry("PayloadDisplayName", "테더링쉐어 Wi-Fi 설정")
                + stringEntry("PayloadDescription", "이 Wi-Fi에 연결할 때만 프록시를 자동으로 사용합니다.")
                + stringEntry("PayloadIdentifier", PROFILE_IDENTIFIER)
                + stringEntry("PayloadType", "Configuration")
                + stringEntry("PayloadUUID", profileUuid)
                + integerEntry("PayloadVersion", 1)
                + "</dict>\n</plist>\n";
    }

    private static String stringEntry(String key, String value) {
        return "<key>" + key + "</key><string>" + XmlText.escape(value) + "</string>\n";
    }

    private static String integerEntry(String key, int value) {
        return "<key>" + key + "</key><integer>" + value + "</integer>\n";
    }

    private static String stableUuid(String seedText) {
        return UUID.nameUUIDFromBytes(seedText.getBytes(StandardCharsets.UTF_8)).toString().toUpperCase();
    }
}
