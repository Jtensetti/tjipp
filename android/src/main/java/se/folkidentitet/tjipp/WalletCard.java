package se.folkidentitet.tjipp;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.widget.*;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

// This page-bound component is never inflated from XML.
@android.annotation.SuppressLint("ViewConstructor")
final class WalletCard extends LinearLayout {
    private final Page page;

    static String validThrough(long endExclusive) {
        return Holder.lastDocumentDay(endExclusive).format(
            DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.forLanguageTag("sv-SE")));
    }

    WalletCard(Page host, String status, Holder.Snapshot snapshot, String id, CardName name) {
        super(host);
        page = host;
        setOrientation(VERTICAL);
        setPadding(dp(22),dp(22),dp(22),dp(22));
        setBackground(page.theme.card(host));
        LinearLayout top = row();
        top.addView(page.theme.symbol(page,page.theme.color),dp(44),dp(44));
        TextView state = text(status,14);
        state.setGravity(Gravity.END);
        state.setTypeface(Typeface.DEFAULT_BOLD);
        top.addView(state,new LayoutParams(0,-2,1));
        LinearLayout person = row();
        person.setPadding(0,dp(22),0,dp(22));
        boolean stack = getResources().getConfiguration().fontScale > 1.3f;
        if (stack) person.setOrientation(VERTICAL);
        Holder.Identity identity = snapshot == null ? null : snapshot.identity();
        Bitmap portrait = identity == null ? null : decode(identity.portrait());
        ImageView photo = new ImageView(host);
        photo.setScaleType(ImageView.ScaleType.CENTER_CROP);
        if (portrait != null) {
            photo.setImageBitmap(portrait);
            photo.setContentDescription("Passfoto");
        } else {
            photo.setPadding(dp(16),dp(16),dp(16),dp(16));
            photo.setImageResource(R.drawable.person);
            photo.setColorFilter(page.theme.ink);
        }
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(page.theme.surface);
        circle.setStroke(dp(1),page.theme.line);
        photo.setBackground(circle);
        photo.setClipToOutline(true);
        person.addView(photo,dp(76),dp(76));
        LinearLayout info = new LinearLayout(host);
        info.setOrientation(VERTICAL);
        info.setPadding(stack?0:dp(16),stack?dp(12):0,0,0);
        person.addView(info,stack ? new LayoutParams(-1,-2) : new LayoutParams(0,-2,1));
        TextView title = text(name != null ? name.front() : id == null ? "Inget ID registrerat"
            : snapshot == null ? "Låst" : "Mitt ID",21);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        info.addView(title);
        if (snapshot == null) {
            info.addView(text(id == null ? "Pass eller nationellt id-kort" : "Lås upp för att se ditt ID",13));
        } else if (identity != null) {
            if (identity.portrait() == null) info.addView(text("Registrerat med nationellt id-kort",13));
            info.addView(text("Födelsedatum · "+identity.birthDateMrz(),13));
            if (identity.number() != null) info.addView(text("Identitetsnummer från chipet · "+identity.number(),13));
        }
        if (snapshot != null && snapshot.issued() && snapshot.active())
            info.addView(text("Giltigt till och med "+validThrough(snapshot.expiresAt()),13));
        LinearLayout footer = row();
        TextView bound = text("ENHETSBUNDET",10);
        bound.setLetterSpacing(.15f);
        footer.addView(bound,new LayoutParams(0,-2,1));
        TextView reference = text(snapshot == null || id == null ? "••••  ••••"
            : "ID · "+id.substring(id.length()-6).toUpperCase(Locale.ROOT),11);
        reference.setTypeface(Typeface.MONOSPACE);
        footer.addView(reference);
    }

    private int dp(int value) { return page.dp(value); }

    private LinearLayout row() {
        LinearLayout row = new LinearLayout(page);
        row.setGravity(Gravity.CENTER_VERTICAL);
        addView(row,new LayoutParams(-1,-2));
        return row;
    }
    private TextView text(String value, int size) {
        TextView label = new TextView(page);
        label.setText(value);
        label.setTextColor(page.theme.ink);
        label.setTextSize(size);
        label.setPadding(0, dp(3), 0, dp(3));
        return label;
    }

    private static Bitmap decode(byte[] jpeg) {
        if (jpeg == null) return null;
        BitmapFactory.Options size = new BitmapFactory.Options();
        size.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(jpeg,0,jpeg.length,size);
        if (size.outHeight <= 0 || size.outWidth <= 0 || Math.max(size.outHeight,size.outWidth)>2048) return null;
        return BitmapFactory.decodeByteArray(jpeg,0,jpeg.length);
    }
}
