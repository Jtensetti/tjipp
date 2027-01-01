package se.folkidentitet.tjipp;

import android.content.res.Configuration;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.widget.ImageView;

/** Shared RGB values, 4.5:1 contrast and card textures from TjippDesign.swift. */
final class TjippTheme {
    static final String[] COLORS = {"Hav","Skog","Aprikos","Lera","Sol","Lavendel","Ros","Grafit"};
    static final String[] PATTERNS = {"Papper","Ådring","Dyner","Ringar"};
    static final int[] RGB = {0xff070e3d,0xff2b6a50,0xffc96f49,0xffaa5547,
        0xffc08b22,0xff79719d,0xffb37583,0xff5f6669};
    final int paper, ink, surface, muted, line, soft, accent, action, contrast, color, pattern;
    final boolean dark;

    TjippTheme(Page page) {
        this((page.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES,
            Page.saved(page).getInt("color", 0), Page.saved(page).getInt("pattern", 0));
    }

    TjippTheme(boolean night, int index, int texture) {
        dark = night;
        color = index >= 0 && index < RGB.length ? index : 0;
        pattern = texture >= 0 && texture < PATTERNS.length ? texture : 0;
        ink = dark ? 0xfff5f4eb : 0xff10343b;
        paper = dark ? 0xff141716 : 0xfffaf8f2;
        surface = dark ? 0xff202623 : 0xfffffdf8;
        muted = dark ? 0xffafb9b2 : 0xff5e6c6b;
        line = dark ? 0xff48504a : 0xffd7dbd3;
        action = RGB[color];
        soft = mix(surface, action, dark ? .16f : .07f);
        int white = 0xfff8f9eb, black = 0xff101b1e;
        int choice = ratio(action,white) >= ratio(action,black) ? white : black;
        contrast = ratio(action,choice) >= 4.5 ? choice
            : ratio(action,Color.WHITE) >= ratio(action,Color.BLACK) ? Color.WHITE : Color.BLACK;
        int candidate = action;
        for (int step=1;step<=20 && (ratio(candidate,soft)<4.5 || ratio(candidate,paper)<4.5
            || ratio(candidate,surface)<4.5);step++) candidate = mix(action,dark ? white : black,step / 20f);
        accent = candidate;
    }

    static double ratio(int a, int b) {
        double x = Color.luminance(a), y = Color.luminance(b);
        return (Math.max(x,y)+.05)/(Math.min(x,y)+.05);
    }
    private static int mix(int a, int b, float weight) {
        return Color.rgb(Math.round(Color.red(a)*(1-weight)+Color.red(b)*weight),
            Math.round(Color.green(a)*(1-weight)+Color.green(b)*weight),
            Math.round(Color.blue(a)*(1-weight)+Color.blue(b)*weight));
    }

    ImageView symbol(Page host, int index) {
        ImageView symbol = new ImageView(host) {
            private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Path wave = new Path();
            @Override protected void onDraw(Canvas c) {
                c.save();
                c.scale(getWidth()/512f, getHeight()/512f);
                fill.setColor(RGB[index]);
                c.drawCircle(256,256,256,fill);
                wave.reset();
                wave.moveTo(129,478);
                wave.cubicTo(158,386,233,317,356,310);
                wave.cubicTo(395,233,446,202,502,184);
                wave.arcTo(0,0,512,512,-16.3f,136f,false);
                wave.close();
                fill.setColor(0xfff8f9eb);
                c.drawPath(wave,fill);
                c.restore();
            }
        };
        symbol.setImportantForAccessibility(ImageView.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return symbol;
    }

    GradientDrawable card(Page host) {
        float unit = host.getResources().getDisplayMetrics().density;
        GradientDrawable bg = new GradientDrawable() {
            private final Paint brush = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Path path = new Path();
            @Override public void draw(Canvas canvas) {
                super.draw(canvas);
                float w = getBounds().width()/unit, h = getBounds().height()/unit;
                if (w <= 0 || h <= 0) return;
                canvas.save();
                canvas.scale(unit,unit);
                path.reset();
                path.addRoundRect(0,0,w,h,24,24,Path.Direction.CW);
                canvas.clipPath(path);
                brush.setShader(new LinearGradient(0,0,w,0,ink & 0x00ffffff,
                        (ink & 0x00ffffff)|0x11000000,Shader.TileMode.CLAMP));
                brush.setStyle(pattern == 0 ? Paint.Style.FILL : Paint.Style.STROKE);
                if (pattern == 0) {
                    for (int i=0;i<260;i++) {
                        float x = ((i*73+19)%997)*w/997, y = ((i*139+53)%991)*h/991;
                        canvas.drawOval(x,y,x+1,y+1.6f,brush);
                    }
                } else if (pattern < 3) {
                    brush.setStrokeWidth(pattern == 1 ? .8f : 1.5f);
                    for (int y=-80;y<h+64;y+=16) {
                        path.reset();
                        path.moveTo(-20,y);
                        path.cubicTo(.28f*w,y+(pattern==1 ? -44 : 80),.63f*w,y+(pattern==1 ? 100 : -72),w+20,y+54);
                        canvas.drawPath(path,brush);
                    }
                } else {
                    brush.setStrokeWidth(1);
                    for (int i=0;i<18;i++) {
                        path.reset();
                        for (int s=0;s<=120;s++) {
                            double angle = s*Math.PI/60, r = 24+i*12+Math.sin(3*angle+.4)*3+Math.cos(5*angle)*1.5;
                            float x = (float)(w*.9+r*Math.cos(angle)), y = (float)(h*.3+r*.72*Math.sin(angle));
                            if (s==0) path.moveTo(x,y); else path.lineTo(x,y);
                        }
                        canvas.drawPath(path,brush);
                    }
                }
                canvas.restore();
            }
        };
        bg.setColor(soft);
        bg.setCornerRadius(host.dp(24));
        bg.setStroke(host.dp(1),line);
        return bg;
    }
}
