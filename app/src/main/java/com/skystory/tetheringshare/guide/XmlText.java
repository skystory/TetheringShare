package com.skystory.tetheringshare.guide;

/** HTML과 XML에 넣을 글자를 안전하게 바꾼다. */
final class XmlText {

    private XmlText() {
    }

    static String escape(String rawText) {
        return rawText
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }
}
