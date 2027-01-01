package se.folkidentitet.tjipp;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.NotFoundException;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.multi.qrcode.QRCodeMultiReader;
import com.google.zxing.qrcode.QRCodeWriter;

/** Only scan inside the visible target. Never follow URLs from the camera. */
final class WalletQR {
    static final float TARGET = .78f;
    private WalletQR() {}

    // null means keep scanning. An empty value indicates a wrong or ambiguous code.
    static String read(int[] pixels, int width, int height) {
        int side = Math.round(Math.min(width, height) * TARGET);
        var source = new RGBLuminanceSource(width, height, pixels)
            .crop((width - side) / 2, (height - side) / 2, side, side);
        try {
            Result[] codes = new QRCodeMultiReader().decodeMultiple(new BinaryBitmap(new HybridBinarizer(source)));
            if (codes.length != 1) return "";
            String id = Holder.requestId(codes[0].getText());
            return id == null ? "" : id;
        } catch (NotFoundException noCode) {
            return null;
        }
    }

    static int[] render(String payload, int side) {
        try {
            BitMatrix qr = new QRCodeWriter().encode(payload, com.google.zxing.BarcodeFormat.QR_CODE, side, side);
            int[] pixels = new int[side * side];
            for (int y = 0; y < side; y++)
                for (int x = 0; x < side; x++) pixels[y*side+x] = qr.get(x,y) ? 0xff000000 : 0xffffffff;
            return pixels;
        } catch (com.google.zxing.WriterException error) {
            throw new IllegalArgumentException(error);
        }
    }
}
