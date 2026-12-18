package se.folkidentitet.tjipp;

import java.nio.ByteBuffer;
import java.util.List;

/** Server order and unmirrored camera pixels. Only the view mirrors the image. */
final class CaptureFrame {
    private CaptureFrame() {}

    static boolean validOrder(List<String> order) {
        return order != null && order.size() == 3 && order.contains("front")
            && order.contains("left") && order.contains("right");
    }

    static int rotation(int sensor, int screenQuarterTurns) {
        if (sensor < 0 || sensor > 270 || sensor % 90 != 0 ||
            screenQuarterTurns < 0 || screenQuarterTurns > 3) throw new IllegalArgumentException();
        return (sensor + 90 * screenQuarterTurns) % 360;
    }

    // The front camera supplies YUV_420_888 with separate, possibly interleaved Cb/Cr planes.
    static void convert(int[] pixels, int width, int height, int rotation, int sample,
                        ByteBuffer y, int yStride, ByteBuffer u, ByteBuffer v, int uvStride, int uvStep) {
        if (width <= 0 || height <= 0 || (long) width * height != pixels.length ||
            (sample != 1 && sample != 2) || yStride < width * sample ||
            uvStep < 1 || uvStride < 1) throw new IllegalArgumentException();
        int columnStep, rowStep, origin;
        switch (rotation) {
            case 0:   columnStep = 1;       rowStep = width;  origin = 0; break;
            case 90:  columnStep = height;  rowStep = -1;     origin = height - 1; break;
            case 180: columnStep = -1;      rowStep = -width; origin = pixels.length - 1; break;
            case 270: columnStep = -height; rowStep = 1;      origin = pixels.length - height; break;
            default: throw new IllegalArgumentException();
        }
        int u0 = u.position(), v0 = v.position();
        for (int row = 0; row < height; row++) {
            int luma = y.position() + row * sample * yStride;
            int chroma = row * sample / 2 * uvStride;
            int out = origin + row * rowStep;
            for (int col = 0; col < width; col++, out += columnStep) {
                int offset = chroma + col * sample / 2 * uvStep;
                int cb = (u.get(u0 + offset) & 255) - 128;
                int cr = (v.get(v0 + offset) & 255) - 128;
                int light = 298 * ((y.get(luma + col * sample) & 255) - 16) + 128;
                pixels[out] = 0xff000000 | clip(light + 409 * cr) << 16
                    | clip(light - 100 * cb - 208 * cr) << 8 | clip(light + 516 * cb);
            }
        }
    }

    private static int clip(int value) {
        return Math.max(0, Math.min(255, value >> 8));
    }
}
