package se.folkidentitet.tjipp;

import android.app.AlertDialog;
import android.content.DialogInterface;
import android.widget.EditText;
import org.robolectric.shadows.ShadowAlertDialog;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={28,31,35,36})
public class WalletFlowTest {
    private static TextView find(View v, String prefix) {
        return find(v,prefix,false);
    }

    private static TextView find(View v, String prefix, boolean clickable) {
        if ((!clickable || v.isClickable()) && v instanceof TextView && ((TextView)v).getText().toString().startsWith(prefix))
            return (TextView)v;
        if (v instanceof ViewGroup) {
            ViewGroup group=(ViewGroup)v;
            for (int i=0;i<group.getChildCount();i++) {
                TextView match=find(group.getChildAt(i),prefix,clickable);
                if (match!=null) return match;
            }
        }
        return null;
    }

    private static void tap(View root,String prefix) {
        TextView view=find(root,prefix,true);
        assertNotNull(prefix,view);
        assertTrue(prefix,view.performClick());
    }

    @Test public void demoRequestsAndBackgroundLock() {
        try (ActivityController<Wallet> controller=Robolectric.buildActivity(Wallet.class).setup()) {
            View root=controller.get().getWindow().getDecorView();
            assertNull(find(root,"ALEX LIND"));
            tap(root,"Öppna Tjipp");
            tap(root,"Legitimera mig");
            assertNotNull(find(root,"Exempelkommun"));
            tap(root,"Avvisa");
            assertNotNull(find(root,"Exempelkommun · Avvisad"));
            tap(root,"Inställningar");
            assertNotNull(find(root,"Kontrollera telefonen"));
            assertNotNull(find(root,"Testa NFC"));
            controller.pause().stop().restart().start().resume();
            assertNotNull(find(root,"Öppna Tjipp"));
            assertNull(find(root,"ALEX LIND"));
        }
    }

    @Test public void revocationSurvivesRecreationAndClosesSettings() {
        try (ActivityController<Wallet> controller=Robolectric.buildActivity(Wallet.class).setup()) {
            View root=controller.get().getWindow().getDecorView();
            tap(root,"Öppna Tjipp");
            tap(root,"Inställningar");
            tap(root,"Spärra demo-ID");
            AlertDialog confirm=ShadowAlertDialog.getLatestAlertDialog();
            confirm.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
            org.robolectric.shadows.ShadowLooper.idleMainLooper();
            assertNotNull(find(root,"Spärrat"));
            tap(root,"Inställningar");
            tap(root,"Färgtema");
            AlertDialog colors=ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(colors.isShowing());
            controller.recreate();
            assertFalse(colors.isShowing());
            root=controller.get().getWindow().getDecorView();
            tap(root,"Öppna Tjipp");
            assertNotNull(find(root,"Spärrat"));
            assertNull(find(root,"Legitimera mig"));
            tap(root,"Aktivitet");
            assertNotNull(find(root,"Demo-ID spärrat"));
        }
    }

    private static EditText input(View view) {
        if (view instanceof EditText) return (EditText)view;
        if (view instanceof ViewGroup group) {
            for (int i=0;i<group.getChildCount();i++) {
                EditText field=input(group.getChildAt(i));
                if (field!=null) return field;
            }
        }
        return null;
    }

    @Test public void rotationPreservesRequestButDropsCode() {
        try (ActivityController<Wallet> controller=Robolectric.buildActivity(Wallet.class).setup()) {
            View root=controller.get().getWindow().getDecorView();
            tap(root,"Öppna Tjipp");
            tap(root,"Legitimera mig");
            tap(root,"Logga in");
            tap(root,"Legitimera");
            input(root).setText("123456");
            tap(root,"Skriv under med säkerhetskod");
            assertNotNull(input(root).getError());
            controller.recreate();
            root=controller.get().getWindow().getDecorView();
            assertNull(input(root));
            tap(root,"Öppna Tjipp");
            tap(root,"Legitimera mig");
            assertEquals("",input(root).getText().toString());
            input(root).setText("628419");
            tap(root,"Skriv under med säkerhetskod");
            assertNotNull(find(root,"Exempelbostäder · Godkänd"));
            assertNotNull(find(root,"Exempelkommun · Godkänd"));
            tap(root,"Legitimera");
            assertNotNull(find(root,"Inga väntande"));
        }
    }
}
