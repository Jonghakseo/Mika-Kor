// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.phone.a11y;

import android.app.Activity;
import android.os.Bundle;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Two list rows that can only be long-pressed: they have no text of their own, the text is on child nodes (as with all list rows that show a menu only when held). */
public class LongClickableRowActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        for (String text : new String[] {"第一行", "第二行"}) {
            LinearLayout row = new LinearLayout(this);
            row.setLongClickable(true);
            row.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 240));
            TextView label = new TextView(this);
            label.setText(text);
            label.setTextSize(36);
            row.addView(label);
            list.addView(row);
        }
        setContentView(list);
    }
}
