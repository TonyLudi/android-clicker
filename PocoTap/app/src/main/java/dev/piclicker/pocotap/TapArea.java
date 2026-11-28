package dev.piclicker.pocotap;

/** Inclusive physical display coordinates, also used for one-pixel selections. */
final class TapArea {
    final int left, top, right, bottom;

    TapArea(int left, int top, int right, int bottom) {
        this.left = left;
        this.top = top;
        this.right = right;
        this.bottom = bottom;
    }

    static TapArea continuePreset(int width, int height) {
        return new TapArea(Math.round(width * (80f / 720)), Math.round(height * (1435f / 1600)),
                Math.round(width * (640f / 720)), Math.round(height * (1490f / 1600)));
    }

    void validate(int width, int height) {
        if (left < 0 || top < 0 || right >= width || bottom >= height
                || right < left || bottom < top) {
            throw new IllegalArgumentException("Use ordered bounds within X 0–" + (width - 1)
                    + " and Y 0–" + (height - 1) + ".");
        }
    }

    int[] bounds() { return new int[]{left, top, right, bottom}; }
    static TapArea from(int[] b) { return new TapArea(b[0], b[1], b[2], b[3]); }

    static int screenPixel(float fraction, int pixels) {
        return Math.max(0, Math.min(pixels - 1, (int) Math.floor(fraction * pixels)));
    }
}
