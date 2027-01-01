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
    TjippTheme theme;
    LinearLayout frame;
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
        theme = new TjippTheme(this);
        frame = new LinearLayout(this);
        frame.setOrientation(LinearLayout.VERTICAL);
        frame.setBackgroundColor(theme.paper);
        ScrollView root=new ScrollView(this);
        frame.addView(root,new LinearLayout.LayoutParams(-1,0,1));
        frame.setOnApplyWindowInsetsListener((v,i)->{
            v.setPadding(i.getSystemWindowInsetLeft(),i.getSystemWindowInsetTop(),
                i.getSystemWindowInsetRight(),i.getSystemWindowInsetBottom());
            return i;
        });
        body=new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(24),dp(28),dp(24),dp(32));
        body.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        root.addView(body);
        LinearLayout brand = new LinearLayout(this);
        brand.setGravity(android.view.Gravity.CENTER_VERTICAL);
        brand.setPadding(0,0,0,dp(14));
        brand.addView(theme.symbol(this,theme.color),dp(38),dp(38));
        ImageView wordmark = new ImageView(this);
        wordmark.setImageResource(R.drawable.wordmark);
        wordmark.setContentDescription("Tjipp");
        // Preserve the artwork while mapping its light paper and ink to the current palette.
        int fg=theme.ink, bg=theme.paper;
        float r=(Color.red(bg)-Color.red(fg))/234f;
        float g=(Color.green(bg)-Color.green(fg))/234f;
        float b=(Color.blue(bg)-Color.blue(fg))/234f;
        wordmark.setColorFilter(new android.graphics.ColorMatrixColorFilter(new float[]{
            r,0,0,0,Color.red(fg)-16*r, g,0,0,0,Color.green(fg)-16*g,
            b,0,0,0,Color.blue(fg)-16*b, 0,0,0,1,0}));
        LinearLayout.LayoutParams mark = new LinearLayout.LayoutParams(dp(94),dp(41));
        mark.leftMargin=dp(10);
        brand.addView(wordmark,mark);
        body.addView(brand);
        TextView heading = label(title,34);
        heading.setTypeface(Typeface.SERIF);
        heading.setAccessibilityHeading(true);
        if (!message.isEmpty()) label(message,17);
        setContentView(frame);
    }

    TextView label(String value,int size) {
        TextView t=new TextView(this);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(size==15 ? theme.muted : theme.ink);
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
        b.setTextColor(primary ? theme.contrast : theme.accent);
        b.setGravity(android.view.Gravity.START | android.view.Gravity.CENTER_VERTICAL);
        if (primary) {
            var arrow = getDrawable(R.drawable.forward).mutate();
            arrow.setTint(theme.contrast);
            b.setCompoundDrawablesRelativeWithIntrinsicBounds(null,null,arrow,null);
            b.setCompoundDrawablePadding(dp(8));
        }
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setFilterTouchesWhenObscured(true);
        GradientDrawable bg=new GradientDrawable();
        bg.setColor(primary ? theme.action : theme.soft);
        if (!primary) bg.setStroke(dp(1),theme.line);
        bg.setCornerRadius(dp(17));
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
        input.setTextColor(theme.ink);
        input.setMinHeight(dp(54));
        input.setPadding(dp(16),dp(12),dp(16),dp(12));
        GradientDrawable rounded = new GradientDrawable();
        rounded.setColor(theme.surface);
        rounded.setStroke(dp(1),theme.line);
        rounded.setCornerRadius(dp(17));
        input.setBackground(rounded);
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
        b.setTextColor(theme.ink);
        b.setButtonTintList(android.content.res.ColorStateList.valueOf(theme.accent));
        b.setMinHeight(dp(60));
        b.setSaveEnabled(false);
        b.setFilterTouchesWhenObscured(true);
        body.addView(b);
        return b;
    }
}
