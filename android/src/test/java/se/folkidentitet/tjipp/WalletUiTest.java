package se.folkidentitet.tjipp;

import android.content.ComponentName;
import android.content.pm.PackageManager;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.TextView;
import java.time.Instant;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={28,35})
public class WalletUiTest {
    private static TextView find(View page,String text) {
        if (page instanceof TextView label && text.contentEquals(label.getText())) return label;
        if (page instanceof ViewGroup group) {
            for (int i=0;i<group.getChildCount();i++) {
                TextView child=find(group.getChildAt(i),text);
                if (child!=null) return child;
            }
        }
        return null;
    }

    @Test public void coldStartHasFourTabsAndAppearancePersists() {
        if (Api.configured() && !Api.publicService()) return;
        try (var ctl=Robolectric.buildActivity(Main.class).setup()) {
            Main main=ctl.get();
            for (String page:new String[]{"Mitt ID","Legitimera","Aktivitet","Inställningar"})
                assertNotNull(find(main.frame,page));
            if (Api.publicService()) assertNotNull(find(main.frame,"Registrera med pass eller nationellt id-kort"));
            assertNull(find(main.frame,"Kopplingskod"));
            find(main.frame,"Inställningar").performClick();
            find(main.frame,"Färg och mönster").performClick();
            ((View)find(main.frame,"Skog").getParent()).performClick();
            assertEquals(1,main.theme.color);
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED,main.getPackageManager()
                .getComponentEnabledSetting(new ComponentName(main,main.getPackageName()+".IconSkog")));
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED,main.getPackageManager()
                .getComponentEnabledSetting(new ComponentName(main,main.getPackageName()+".IconHav")));
            find(main.frame,"Ringar").performClick();
            assertEquals(3,main.theme.pattern);
            find(main.frame,"Klart").performClick();
            assertNotNull(find(main.frame,"Kontrollera telefonen"));
        }
    }

    @Test public void namesBindToChipAndCredential() {
        try (var ctl=Robolectric.buildActivity(Main.class).setup()) {
            var prefs=Page.saved(ctl.get());
            String full="ANNA EMMA VAN BERG";
            CardName initial=new CardName("a",full,prefs);
            assertEquals("Hej!",initial.greeting());
            initial.select(prefs,1,2);
            CardName selected=new CardName("a",full,prefs);
            assertEquals("Hej, Emma!",selected.greeting());
            assertEquals("Emma Van Berg",selected.front());
            assertEquals("Anna Emma Van Berg",new CardName("b",full,prefs).front());
            assertEquals("Anna Emilia Van Berg",new CardName("a","ANNA EMILIA VAN BERG",prefs).front());
            selected.reset(prefs);
            assertEquals("Anna Emma Van Berg",new CardName("a",full,prefs).front());
        }
    }

    @Test public void allColorsRemainReadableInBothSchemes() {
        for (boolean night:new boolean[]{false,true}) for (int i=0;i<TjippTheme.COLORS.length;i++) {
            var theme=new TjippTheme(night,i,0);
            assertTrue(TjippTheme.ratio(theme.action,theme.contrast)>=4.5);
            assertTrue(TjippTheme.ratio(theme.accent,theme.soft)>=4.5);
            assertTrue(TjippTheme.ratio(theme.accent,theme.surface)>=4.5);
        }
    }

    @Test public void swedishDocumentDaySurvivesSummerAndWinter() {
        assertEquals("2030-05-16",WalletCard.validThrough(Instant.parse("2030-05-16T22:00:00Z").getEpochSecond()));
        assertEquals("2030-12-31",WalletCard.validThrough(Instant.parse("2030-12-31T23:00:00Z").getEpochSecond()));
    }
}
