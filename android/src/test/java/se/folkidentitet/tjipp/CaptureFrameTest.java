package se.folkidentitet.tjipp;

import java.nio.ByteBuffer;
import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;

public class CaptureFrameTest {
    @Test public void acceptsEachServerPoseOnce() {
        for (String[] order : new String[][] {
            {"front", "left", "right"}, {"front", "right", "left"},
            {"left", "front", "right"}, {"left", "right", "front"},
            {"right", "front", "left"}, {"right", "left", "front"}
        }) assertTrue(CaptureFrame.validOrder(Arrays.asList(order)));
        assertFalse(CaptureFrame.validOrder(null));
        assertFalse(CaptureFrame.validOrder(Arrays.asList("front", "right")));
        assertFalse(CaptureFrame.validOrder(Arrays.asList("left", "front", "left")));
        assertFalse(CaptureFrame.validOrder(Arrays.asList("left", "right", "up")));
        assertFalse(CaptureFrame.validOrder(Arrays.asList("left", "right", "front", "left")));
    }

    @Test public void frontRotationUsesDisplayAndSensor() {
        assertEquals(270, CaptureFrame.rotation(270, 0));
        assertEquals(0, CaptureFrame.rotation(270, 1));
        assertEquals(90, CaptureFrame.rotation(270, 2));
        assertEquals(180, CaptureFrame.rotation(270, 3));
        assertEquals(0, CaptureFrame.rotation(90, 3));
        assertThrows(IllegalArgumentException.class, () -> CaptureFrame.rotation(45, 0));
        assertThrows(IllegalArgumentException.class, () -> CaptureFrame.rotation(270, 4));
    }

    @Test public void preservesLeftRightAcrossUnmirroredPortraitAndLandscape() {
        int dark = 0xff000000, light = 0xffffffff;
        int[][] expected = {
            {dark, light, light, light, dark, dark, light, dark},
            {dark, dark, dark, light, light, light, dark, light},
            {dark, light, dark, dark, light, light, light, dark},
            {light, dark, light, light, light, dark, dark, dark}
        };
        // Padding after row one. No trailing row padding is guaranteed.
        ByteBuffer y = ByteBuffer.wrap(new byte[]{16,-21,-21,-21,0,0,16,16,-21,16});
        ByteBuffer c = ByteBuffer.wrap(new byte[]{-128,-128});
        for (int i=0;i<4;i++) {
            int[] pixels = new int[8];
            CaptureFrame.convert(pixels,4,2,i*90,1,y,6,c,c,2,1);
            assertArrayEquals(expected[i],pixels);
        }
    }

    @Test public void previewSamplesTheSameFieldOfView() {
        ByteBuffer y = ByteBuffer.wrap(new byte[]{16,0,-21,0,0,0,0,0,-21,0,16,0});
        ByteBuffer c = ByteBuffer.wrap(new byte[]{-128,-128,-128,-128});
        int[] pixels = new int[4];
        CaptureFrame.convert(pixels,2,2,90,2,y,4,c,c,2,1);
        assertArrayEquals(new int[]{0xffffffff,0xff000000,0xff000000,0xffffffff}, pixels);
    }

    @Test public void interleavedChromaWithBufferOffsets() {
        ByteBuffer y = ByteBuffer.wrap(new byte[]{0,82,82,41,41,82,82,41,41});
        y.position(1);
        byte[] vu = {(byte)240,90,110,(byte)240};
        ByteBuffer v = ByteBuffer.wrap(vu), u = ByteBuffer.wrap(vu);
        u.position(1);
        int[] pixels = new int[8];
        CaptureFrame.convert(pixels,4,2,0,1,y,4,u,v,4,2);
        int red = 0xffff0100, blue = 0xff0000ff;
        assertArrayEquals(new int[]{red,red,blue,blue,red,red,blue,blue}, pixels);
        assertEquals(1, y.position());
        assertEquals(1, u.position());
    }
}
