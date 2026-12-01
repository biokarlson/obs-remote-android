package app.obsremote;

import android.content.Context;

record AppPalette(int background, int surface, int control, int text, int muted,
                  int accent, int red, int redControl, int greenControl, int amber,
                  int disabledMonitor, Appearance appearance) {
    record Appearance(int screenEnd, int screenGlow, int surfaceEnd, int outline,
                      int controlEnd, int heading) {}

    static AppPalette create(Context context, boolean light) {
        if (light) {
            var appearance = new Appearance(0xFFDCEFFF, 0xFFBDEDFC, 0xCFEDF9FF,
                    0xB0FFFFFF, 0xFFE0F3FF, 0xFF124F87);
            return new AppPalette(context.getColor(R.color.light_background), 0xF5FFFFFF,
                    context.getColor(R.color.light_control), context.getColor(R.color.light_text),
                    0xFF415B70, context.getColor(R.color.light_accent), 0xFFA32231,
                    context.getColor(R.color.light_muted_control), 0xFFDCEEDB, 0xFF8A4A00,
                    0xFFA8ADB4, appearance);
        }
        var appearance = new Appearance(0xFF223876, 0xDB2A80C4, 0xBD142950,
                0x359CCAFD, 0xFF354D87, 0xFFD5F0FF);
        return new AppPalette(context.getColor(R.color.dark_background), 0xBF172E62,
                context.getColor(R.color.dark_control), context.getColor(R.color.dark_text),
                0xFFBECFE4, context.getColor(R.color.dark_accent), 0xFFFFB8BE,
                context.getColor(R.color.dark_muted_control), 0xFF2B5B41, 0xFFFFC566,
                0xFF858A91, appearance);
    }
}
