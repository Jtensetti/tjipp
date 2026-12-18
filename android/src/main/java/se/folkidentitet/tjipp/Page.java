package se.folkidentitet.tjipp;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputFilter;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.*;

/** Shared look and the holder's saved settings. Screens are rebuilt from code; nothing is restored by Android. */
abstract class Page extends Activity {
    static final int NAVY=0xff070e3d, INK=0xff10343b, PAPER=0xfffaf8f2;
    LinearLayout body;
    boolean stopped;

    /** Pairing code, current credential and its revocation code. App-private, never backed up. */
    static SharedPreferences saved(Context context) {
        return context.getSharedPreferences("holder-v1", Context.MODE_PRIVATE);
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }

    int dp(int value) { return Math.round(value*getResources().getDisplayMetrics().density); }

    void page(String title,String message) {
        ScrollView root=new ScrollView(this);
        root.setBackgroundColor(PAPER);
        root.setOnApplyWindowInsetsListener((v,i)->{
            v.setPadding(i.getSystemWindowInsetLeft(),i.getSystemWindowInsetTop(),
                i.getSystemWindowInsetRight(),i.getSystemWindowInsetBottom());
            return i;
        });
        body=new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(24),dp(28),dp(24),dp(32));
        body.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        root.addView(body);
        label("TJIPP",13);
        label(title,29).setAccessibilityHeading(true);
        if (!message.isEmpty()) label(message,17);
        setContentView(root);
    }

    TextView label(String value,int size) {
        TextView t=new TextView(this);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(size==17 || size==15 ? INK : NAVY);
        if (size!=17 && size!=15) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0,dp(8),0,dp(10));
        t.setLineSpacing(dp(2),1);
        body.addView(t);
        return t;
    }

    Button action(String title,boolean primary,Runnable run) {
        Button b=new Button(this);
        b.setAllCaps(false);
        b.setText(title);
        b.setTextSize(17);
        b.setMinHeight(dp(54));
        b.setPadding(dp(16),dp(12),dp(16),dp(12));
        b.setTextColor(primary ? Color.WHITE : NAVY);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setFilterTouchesWhenObscured(true);
        GradientDrawable bg=new GradientDrawable();
        bg.setColor(primary ? NAVY : 0xffeae8f5);
        bg.setCornerRadius(dp(18));
        b.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x407974a2),bg,null));
        LinearLayout owner=body;
        b.setOnClickListener(v->{ if (!stopped && owner==body && b.isEnabled()) run.run(); });
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);
        params.topMargin=dp(12);
        body.addView(b,params);
        return b;
    }

    EditText field(String name,int type,int limit) {
        TextView description=label(name,17);
        EditText input=new EditText(this);
        input.setId(View.generateViewId());
        description.setLabelFor(input.getId());
        input.setSaveEnabled(false);
        input.setSingleLine(true);
        input.setTextColor(INK);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setInputType(type);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(limit)});
        body.addView(input);
        return input;
    }

    CheckBox option(String title) {
        CheckBox b=new CheckBox(this);
        b.setText(title);
        b.setTextSize(16);
        b.setTextColor(INK);
        b.setMinHeight(dp(60));
        b.setSaveEnabled(false);
        b.setFilterTouchesWhenObscured(true);
        body.addView(b);
        return b;
    }
}
