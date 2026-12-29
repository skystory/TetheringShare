package com.skystory.tetheringshare.proxy;

/** 프록시 주소로 직접 접속했을 때 보여줄 앱 내부 웹사이트. */
public interface LocalSite {

    /**
     * @param requestPath          "/status" 같은 요청 경로
     * @param requestedThroughProxy 프록시 설정을 마친 기기의 요청이면 true
     */
    LocalResponse respond(String requestPath, boolean requestedThroughProxy);
}
