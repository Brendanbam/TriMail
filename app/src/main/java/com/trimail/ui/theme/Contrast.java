package com.trimail.ui.theme;

/** sRGB contrast helpers. Inputs are opaque colors; composite translucent backgrounds first. */
public final class Contrast {
    private Contrast() {}

    public static double ratio(int foreground, int background) {
        double a = luminance(foreground), b = luminance(background);
        return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
    }

    public static int ink(int background) {
        return ratio(0xff000000, background) >= ratio(0xffffffff, background) ? 0xff000000 : 0xffffffff;
    }

    /** Keep the brand hue if possible, otherwise blend just enough toward dark or light ink. */
    public static int readable(int accent, int background) {
        accent |= 0xff000000;
        if (ratio(accent, background) >= 4.5) return accent;
        int target = ink(background);
        int low = 1, high = 100;
        while (low < high) {
            int step = (low + high) / 2;
            if (ratio(mix(accent, target, step / 100.0), background) >= 4.5) high = step;
            else low = step + 1;
        }
        return mix(accent, target, low / 100.0);
    }

    private static int mix(int a, int b, double fraction) {
        int result = 0xff000000;
        for (int shift : new int[]{16, 8, 0}) {
            int av = (a >>> shift) & 255, bv = (b >>> shift) & 255;
            result |= ((int) Math.round(av + (bv - av) * fraction)) << shift;
        }
        return result;
    }

    private static double luminance(int color) {
        return .2126 * linear((color >>> 16) & 255) + .7152 * linear((color >>> 8) & 255) + .0722 * linear(color & 255);
    }

    private static double linear(int value) {
        double c = value / 255.0;
        return c <= .04045 ? c / 12.92 : Math.pow((c + .055) / 1.055, 2.4);
    }
}
