package app.obsremote;

import android.content.Context;

record AppPalette(int background, int surface, int control, int text, int muted,
                  int accent, int red, int redControl, int greenControl, int amber,
                  int disabledMonitor, Appearance appearance) {
    record Appearance(int screenEnd, int screenGlow, int surfaceEnd, int outline,
                      int controlEnd, int heading) {}

    static AppPalette create(Context context, boolean light) {
        if (light) {
            var appearance = new Appearance(0xFFC9C6BF, 0x80FFFFFF, 0xFFEBE7DF,
                    0xFFCAC5BC, 0xFFD6D3CD, 0xFF2C2D2B);
            return new AppPalette(context.getColor(R.color.light_background), 0xFFFCFBF8,
                    context.getColor(R.color.light_control), context.getColor(R.color.light_text),
                    0xFF504F4B, context.getColor(R.color.light_accent), 0xFFA32231,
                    context.getColor(R.color.light_muted_control), 0xFFDCEEDB, 0xFF8A4A00,
                    0xFFA8ADB4, appearance);
        }
        var appearance = new Appearance(0xFF222321, 0x46A8A49B, 0xFF383935,
                0xFF6D6E66, 0xFF3C3D39, 0xFFEFEEE9);
        return new AppPalette(context.getColor(R.color.dark_background), 0xFF51524D,
                context.getColor(R.color.dark_control), context.getColor(R.color.dark_text),
                0xFFD0CFC9, context.getColor(R.color.dark_accent), 0xFFFFB8BE,
                context.getColor(R.color.dark_muted_control), 0xFF2B5B41, 0xFFFFC566,
                0xFF858A91, appearance);
    }
}
