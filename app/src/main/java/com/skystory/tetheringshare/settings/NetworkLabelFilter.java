package com.skystory.tetheringshare.settings;

import android.text.InputFilter;
import android.text.Spanned;

import com.skystory.tetheringshare.settings.ShareSettings.LabelProblem;

/** Wi-Fi 이름 규칙에 맞지 않는 글자는 입력되지 않게 막고, 이유를 알려준다. */
public final class NetworkLabelFilter implements InputFilter {

    public interface Listener {
        void onLabelChecked(LabelProblem labelProblem);
    }

    private final Listener listener;

    public NetworkLabelFilter(Listener listener) {
        this.listener = listener;
    }

    @Override
    public CharSequence filter(CharSequence insertedText, int insertedStart, int insertedEnd,
                               Spanned currentText, int replacedStart, int replacedEnd) {
        String resultingLabel = currentText.subSequence(0, replacedStart).toString()
                + insertedText.subSequence(insertedStart, insertedEnd)
                + currentText.subSequence(replacedEnd, currentText.length());
        LabelProblem labelProblem = ShareSettings.findProblemWhileTyping(resultingLabel);
        listener.onLabelChecked(labelProblem);

        // 지우는 동작까지 막으면 잘못된 이름을 고칠 수 없으므로, 새 글자가 있을 때만 막는다.
        boolean isDeleting = insertedStart == insertedEnd;
        if (labelProblem == LabelProblem.NONE || isDeleting) {
            return null;
        }
        return currentText.subSequence(replacedStart, replacedEnd);
    }
}
