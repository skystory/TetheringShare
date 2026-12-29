package com.skystory.tetheringshare;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.skystory.tetheringshare.settings.ShareSettings;
import com.skystory.tetheringshare.settings.ShareSettings.LabelProblem;

import org.junit.Test;

/** Wi-Fi 이름 규칙 검사를 확인한다. */
public class NetworkLabelTest {

    @Test
    public void firstTwoCharactersMustBeLettersOrDigits() {
        assertEquals(LabelProblem.BAD_START, ShareSettings.findProblemWhileTyping("집"));
        assertEquals(LabelProblem.BAD_START, ShareSettings.findProblemWhileTyping("A집"));
        assertEquals(LabelProblem.BAD_START, ShareSettings.findProblemWhileTyping("a-b"));
        assertEquals(LabelProblem.NONE, ShareSettings.findProblemWhileTyping("01우리집"));
    }

    @Test
    public void incompleteNameCanBeTypedButNotSaved() {
        for (String incompleteLabel : new String[]{"", "A"}) {
            assertEquals(LabelProblem.NONE, ShareSettings.findProblemWhileTyping(incompleteLabel));
            assertFalse(ShareSettings.isValidNetworkLabel(incompleteLabel));
        }
    }

    @Test
    public void nameLengthIsLimitedTo32Bytes() {
        assertTrue(ShareSettings.isValidNetworkLabel("1234567890123456789012345"));
        assertEquals(LabelProblem.TOO_LONG, ShareSettings.findProblemWhileTyping("12345678901234567890123456"));
        assertTrue(ShareSettings.isValidNetworkLabel("01가나다라마바사"));
        assertEquals(LabelProblem.TOO_LONG, ShareSettings.findProblemWhileTyping("01가나다라마바사아"));
    }
}
