package se.folkidentitet.tjipp;

import android.app.*;
import android.content.res.Configuration;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.view.*;
import android.widget.*;

public final class Wallet extends Activity {
    private static final String[] TABS = {"Mitt ID","Legitimera","Aktivitet","Inställningar"};
    private static final String[] NAMES = {"Hav","Skog","Aprikos","Lera","Sol","Lavendel","Ros","Grafit"};
    private static final int[] COLORS = {0xff070e3d,0xff2b6a50,0xffc96f49,0xffaa5547,
        0xffc08b22,0xff79719d,0xffb37583,0xff5f6669};
    private Demo demo = new Demo();
    private int paper, surface, ink, accent, page;
    private LinearLayout body;
    private AlertDialog dialog;

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putBoolean("revoked",demo.revoked);
        out.putString("request",demo.pending==null ? null : demo.pending.name());
        out.putStringArrayList("history",new java.util.ArrayList<>(demo.history));
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        boolean night = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        paper = night ? 0xff141716 : 0xfffaf8f2;
        surface = night ? 0xff202623 : 0xfffffdf8;
        ink = night ? 0xfff5f4eb : 0xff10343b;
        accent = getPreferences(0).getInt("color", COLORS[0]);
        if (state!=null && state.containsKey("request")) {
            demo.revoked=state.getBoolean("revoked");
            String request=state.getString("request");
            demo.pending=request==null || demo.revoked ? null : Demo.Request.valueOf(request);
            demo.history.addAll(state.getStringArrayList("history"));
        }
        render(0);
    }

    private int dp(int n) { return Math.round(n*getResources().getDisplayMetrics().density); }
    private LinearLayout stack(boolean row) {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(row ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }
    private GradientDrawable box(int color, int radius) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(radius));
        return bg;
    }
    private TextView label(String text, int size) {
        TextView v = new TextView(this);
        v.setText(text);
        v.setTextSize(size);
        v.setTextColor(ink);
        if (size>=20) v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setPadding(0,dp(8),0,dp(8));
        return v;
    }
    private ImageView image(int id, int width) {
        ImageView v = new ImageView(this);
        v.setImageResource(id);
        v.setColorFilter(accent);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(width),dp(40)));
        return v;
    }
    private void action(String title, boolean primary, Runnable fn) {
        TextView v = label(title,16);
        v.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View view, android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(view,info);
                info.setClassName(Button.class.getName());
            }
        });
        v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setPadding(dp(18),dp(18),dp(18),dp(18));
        v.setBackground(box(primary ? accent : surface,18));
        if (primary) v.setTextColor(Color.luminance(accent)>0.179 ? Color.BLACK : Color.WHITE);
        v.setOnClickListener(x -> fn.run());
        v.setFocusable(true);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1,-2);
        params.topMargin=dp(12);
        body.addView(v,params);
    }
    private void render(int tab) {
        page = tab;
        LinearLayout root = stack(false);
        root.setBackgroundColor(paper);
        root.setOnApplyWindowInsetsListener((v,i)->{
            v.setPadding(i.getSystemWindowInsetLeft(),i.getSystemWindowInsetTop(),
                i.getSystemWindowInsetRight(),i.getSystemWindowInsetBottom());
            return i;
        });
        ScrollView scroll = new ScrollView(this);
        body = stack(false);
        body.setPadding(dp(24),dp(24),dp(24),dp(24));
        scroll.addView(body);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout header = stack(true);
        header.addView(image(R.drawable.symbol,40));
        header.addView(image(R.drawable.wordmark,84));
        header.addView(new View(this),new LinearLayout.LayoutParams(0,1,1));
        header.addView(label("DEMO",13));
        body.addView(header);
        body.addView(label(tab==0 && !demo.locked ? "Hej, Alex!" : TABS[tab],32));
        if (tab==0) card();
        if (demo.locked) {
            action("Öppna Tjipp   →",true,()->{ demo.locked=false; render(tab); });
        } else if (tab==0) {
            if (!demo.revoked) action("Legitimera mig   →",true,()->render(1));
            else action("Starta om demon",true,this::reset);
        } else if (tab==1) requests();
        else if (tab==2) {
            if (demo.history.isEmpty()) body.addView(label("Inga händelser ännu",16));
            for (String item : demo.history) body.addView(label(item,17));
        } else settings();
        if (tab==0) action("Så fungerar Tjipp   ↗",false,()->dialog=new AlertDialog.Builder(this)
            .setTitle("Så fungerar Tjipp")
            .setMessage("I demon kan du prova inloggning och underskrift med påhittade uppgifter. Inget skickas eller undertecknas. Ett riktigt ID kräver separat passkontroll och utfärdande.")
            .setPositiveButton("Stäng",null).show());
        LinearLayout bar = stack(true);
        bar.setBackgroundColor(surface);
        for (int i=0;i<TABS.length;i++) {
            int target=i;
            TextView t=label(TABS[i],12);
            t.setSelected(i==tab);
            t.setGravity(Gravity.CENTER);
            t.setMinHeight(dp(60));
            t.setFocusable(true);
            if (i==tab) { t.setTypeface(Typeface.DEFAULT_BOLD); t.setPaintFlags(t.getPaintFlags()|Paint.UNDERLINE_TEXT_FLAG); }
            t.setOnClickListener(v->render(target));
            bar.addView(t,new LinearLayout.LayoutParams(0,-2,1));
        }
        root.addView(bar);
        setContentView(root);
    }

    private void card() {
        LinearLayout card = new LinearLayout(this) {
            @Override protected void onDraw(Canvas c) {
                super.onDraw(c);
                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                p.setStyle(Paint.Style.STROKE);
                p.setColor(accent);
                p.setAlpha(29);
                float unit=getWidth()/342f;
                p.setStrokeWidth(unit);
                for (int ring=0;ring<18;ring++) {
                    Path line=new Path();
                    for (int i=0;i<=120;i++) {
                        double a=i*Math.PI/60;
                        double r=unit*(24+12*ring+3*Math.sin(3*a+.4)+1.5*Math.cos(5*a));
                        float x=(float)(getWidth()*.9+r*Math.cos(a));
                        float y=(float)(getHeight()*.3+.72*r*Math.sin(a));
                        if(i==0) line.moveTo(x,y); else line.lineTo(x,y);
                    }
                    c.drawPath(line,p);
                }
            }
        };
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(20),dp(20),dp(20),dp(20));
        card.setBackground(box(surface,26));
        card.setClipToOutline(true);
        card.setWillNotDraw(false);
        LinearLayout top=stack(true);
        top.addView(image(R.drawable.symbol,44));
        top.addView(new View(this),new LinearLayout.LayoutParams(0,1,1));
        top.addView(label(demo.locked ? "Låst" : demo.revoked ? "Spärrat" : "Aktivt · Demo",14));
        card.addView(top);
        card.addView(label(demo.locked ? "Låst" : "ALEX LIND",23));
        card.addView(label(demo.locked ? "Lås upp för att se status" : "Född enligt passet · 900101",14));
        card.addView(label("DEMO  ·  EJ GILTIG LEGITIMATION",12));
        body.addView(card);
    }

    private void requests() {
        Demo.Request r=demo.pending;
        if (r==null) { body.addView(label(demo.revoked ? "Ditt demo-ID är spärrat" : "Inga väntande förfrågningar",16)); return; }
        body.addView(label(r.party,22));
        body.addView(label(r.purpose,17));
        body.addView(label("Kontrollkod   "+r.code,20));
        EditText code=new EditText(this);
        if (r==Demo.Request.SIGN) {
            body.addView(label("Jag godkänner hyresavtalet för lägenhet 1204 på Storgatan 12 med inflyttning 1 februari 2027. (Demo)",16));
            code.setSaveEnabled(false);
            code.setHint("Använd demokoden 628419");
            code.setTextColor(ink);
            code.setHintTextColor(ink);
            code.setInputType(InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_VARIATION_PASSWORD);
            code.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
            body.addView(code);
        }
        action(r==Demo.Request.LOGIN ? "Logga in" : "Skriv under med säkerhetskod",true,()->{
            if (demo.decide(r,true,code.getText().toString())) render(2);
            else code.setError("Använd endast demokoden 628419");
        });
        action("Avvisa",false,()->{demo.decide(r,false,"");render(2);});
    }
    private void reset() { demo=new Demo(); render(0); }
    private DeviceCheck check;
    private NfcCheck nfc;

    private void testNfc() {
        if (check!=null || nfc!=null) return;
        nfc=new NfcCheck(this);
        nfc.start(report->{
            nfc=null;
            if (report!=null && !isDestroyed() && !isFinishing())
                dialog=new AlertDialog.Builder(this).setTitle("NFC").setMessage(report)
                    .setPositiveButton("Stäng",null).show();
        });
    }

    @Override protected void onPause() {
        if (nfc!=null) nfc.cancel();
        super.onPause();
    }


    private void testDevice() {
        dialog=new AlertDialog.Builder(this).setTitle("Din telefon")
            .setMessage(DeviceCheck.capabilities(this)
                + "\n\nProva en tillfällig nyckel med biometri. Testet kräver inget pass och ingen nätanslutning.")
            .setNegativeButton("Stäng",null)
            .setPositiveButton("Testa nyckelskydd",(dialog,which)->{
                if (demo.locked || check!=null) return;
                check = new DeviceCheck(this, (source,report)->{
                    if (check!=source || demo.locked || isFinishing() || isDestroyed()) return;
                    check=null;
                    this.dialog=new AlertDialog.Builder(this).setTitle("Lokalt test")
                        .setMessage(report).setPositiveButton("Stäng",null).show();
                });
                check.start();
            }).show();
    }

    private void lock() {
        if (dialog!=null) { dialog.dismiss(); dialog=null; }
        if (nfc!=null) nfc.cancel();
        if (check!=null) { check.cancel(); check=null; }
        demo.locked=true;
        render(0);
    }

    @Override protected void onStop() {
        lock();
        super.onStop();
    }

    private void settings() {
        action("Kontrollera telefonen",false,this::testDevice);
        action("Testa NFC",false,this::testNfc);
        action("Lås Tjipp",true,this::lock);
        action("Färgtema",false,()->dialog=new AlertDialog.Builder(this).setTitle("Färgtema")
            .setItems(NAMES,(dialog,i)->{
                if (demo.locked) return;
                accent=COLORS[i];
                getPreferences(0).edit().putInt("color",accent).apply();
                render(3);
            }).show());
        if (!demo.revoked) action("Spärra demo-ID",false,()->dialog=new AlertDialog.Builder(this)
            .setTitle("Spärra demo-ID?")
            .setPositiveButton("Spärra",(dialog,i)->{if (demo.locked) return; demo.revoke();render(0);})
            .setNegativeButton("Avbryt",null).show());
        action("Starta om demon",false,this::reset);
    }
    @Override public void onBackPressed() {
        if (page!=0) render(0); else super.onBackPressed();
    }
}
