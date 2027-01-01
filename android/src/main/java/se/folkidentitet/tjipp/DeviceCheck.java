package se.folkidentitet.tjipp;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.pm.PackageManager;
import android.nfc.NfcAdapter;
import android.os.Build;

final class DeviceCheck {
    private DeviceCheck() {}

    static String capabilities(Activity host) {
        PackageManager pm = host.getPackageManager();
        KeyguardManager km = host.getSystemService(KeyguardManager.class);
        String nfc;
        try {
            NfcAdapter adapter = NfcAdapter.getDefaultAdapter(host);
            nfc = adapter == null ? "saknas" : adapter.isEnabled() ? "på" : "av";
        } catch (RuntimeException unavailable) {
            nfc = "okänt";
        }
        return "Android " + Build.VERSION.RELEASE
            + "\nSkärmlås · " + (km != null && km.isDeviceSecure() ? "aktivt" : "saknas")
            + "\nNFC · " + nfc
            + "\nFrämre kamera · " + (pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_FRONT) ? "finns" : "saknas")
            + "\nKamera · " + (pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) ? "finns" : "saknas");
    }
}
