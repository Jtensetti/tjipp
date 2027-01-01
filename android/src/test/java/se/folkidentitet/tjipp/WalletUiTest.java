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
import org.robolectric.util.ReflectionHelpers;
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
        assertEquals("16 maj 2030",WalletCard.validThrough(Instant.parse("2030-05-16T22:00:00Z").getEpochSecond()));
        assertEquals("31 december 2030",WalletCard.validThrough(Instant.parse("2030-12-31T23:00:00Z").getEpochSecond()));
        assertEquals("29 mars 2026",WalletCard.validThrough(Instant.parse("2026-03-29T22:00:00Z").getEpochSecond()));
        assertEquals("25 oktober 2026",WalletCard.validThrough(Instant.parse("2026-10-25T23:00:00Z").getEpochSecond()));
    }

    @Test public void newPhoneHasRecoveryWithoutSharingARevocationCodeWithTheBrowser() {
        if (!Api.publicService() || BuildConfig.REVOCATION_URL.isEmpty()) return;
        try (var ctl=Robolectric.buildActivity(Main.class).setup()) {
            Main main=ctl.get();
            find(main.frame,"Inställningar").performClick();
            find(main.frame,"Jag har förlorat min telefon").performClick();
            assertNotNull(find(main.frame,"Ny telefon"));
            find(main.frame,"Öppna spärrsidan").performClick();
            var launched=org.robolectric.Shadows.shadowOf(main).getNextStartedActivity();
            assertEquals(android.content.Intent.ACTION_VIEW,launched.getAction());
            assertEquals(BuildConfig.REVOCATION_URL,launched.getDataString());
            assertNull(launched.getExtras());
        }
    }

    @Test public void scannerLivesUnderLegitimeraAndRefreshUnderSettings() {
        if (!Api.configured()) return;
        try (var ctl=Robolectric.buildActivity(Main.class).setup()) {
            Main main=ctl.get();
            Page.saved(main).edit().putString("credential","a".repeat(64)).putString("pairing","b".repeat(43)).apply();
            var active=new Holder.Snapshot("ACTIVE",Instant.parse("2099-12-31T23:00:00Z").getEpochSecond(),
                null,java.util.List.of(),java.util.List.of(),null,true,false,4,true,null,true);
            ReflectionHelpers.setField(main,"snapshot",active);
            ReflectionHelpers.callInstanceMethod(main,"home");
            assertNotNull(find(main.frame,"Giltigt till och med 31 december 2099"));
            assertNull(find(main.frame,"Låst"));
            assertNotNull(find(main.frame,"Vänd kortet för id-kontroll på plats"));
            assertNull(find(main.frame,"Skanna QR-kod"));
            assertNull(find(main.frame,"Hämta ID-status"));
            assertNull(find(main.frame,"Så fungerar Tjipp"));
            find(main.frame,"Legitimera").performClick();
            assertNotNull(find(main.frame,"Skanna QR-kod"));
            find(main.frame,"Aktivitet").performClick();
            assertNotNull(find(main.frame,"Hämta senaste aktivitet"));
            find(main.frame,"Inställningar").performClick();
            assertNotNull(find(main.frame,"4 försök kvar innan koden spärras."));
            find(main.frame,"Hämta ID-status").performClick();
            find(main.frame,"Avbryt hämtningen").performClick();
            assertNotNull(find(main.frame,"Hämta ID-status"));
            assertNotNull(find(main.frame,"Hämtningen avbröts. Ingen ny status har hämtats."));
        }
    }
}
