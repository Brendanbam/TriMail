package com.trimail.ui.theme;

import org.junit.Test;
import static org.junit.Assert.*;

public class ContrastTest {
    @Test public void accountAndStatusAccentsRemainReadableInBothThemes() {
        int[] colors = {0xff3b82f6, 0xfff43f5e, 0xff8b5cf6, 0xff10b981, 0xfff59e0b, 0xff14b8a6, 0xffec4899, 0xff64748b};
        for (int color : colors) {
            for (int surface : new int[]{0xff121621, 0xfffffdf9, 0xffede8dd}) {
                int readable = Contrast.readable(color, surface);
                assertTrue(Contrast.ratio(readable, surface) >= 4.5);
            }
            assertTrue(Contrast.ratio(Contrast.ink(color), color) >= 4.5);
        }
    }
    @Test public void alreadyReadableColorIsUnchanged() {
        assertEquals(0xff000000, Contrast.readable(0xff000000, 0xffffffff));
        assertEquals(0xffffffff, Contrast.readable(0xffffffff, 0xff000000));
    }
}
