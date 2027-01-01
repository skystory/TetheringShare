package com.skystory.tetheringshare.tunnel;

/** 공유하는 휴대폰과 받는 휴대폰이 함께 지키는 약속. 양쪽 앱이 같은 값을 써야 한다. */
public final class SharingProtocol {

    public static final int HTTP_PROXY_PORT = 8282;
    public static final int SOCKS_PROXY_PORT = 8283;

    /** 받는 휴대폰의 이름. 값은 URL 인코딩되어 있다. */
    public static final String DEVICE_NAME_HEADER = "X-Tethering-Device";

    /** 받는 앱이 설치될 때 만든 고유 번호. 이름이 같은 기기를 구분하는 데 쓴다. */
    public static final String DEVICE_ID_HEADER = "X-Tethering-Device-Id";

    private SharingProtocol() {
    }
}
