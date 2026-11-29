package app.obsremote;

import android.content.Context;

record AppPalette(int background, int surface, int control, int text, int muted,
                  int accent, int red, int redControl, int greenControl, int amber,
                  int disabledMonitor) {
    static AppPalette create(Context context, boolean light) {
        if (light) {
            return new AppPalette(context.getColor(R.color.light_background), 0xFFFFFFFF,
                    context.getColor(R.color.light_control), context.getColor(R.color.light_text),
                    0xFF485868, context.getColor(R.color.light_accent), 0xFFA32231,
                    context.getColor(R.color.light_muted_control), 0xFFDCEEDB, 0xFF8A4A00,
                    0xFF6A7179);
        }
        return new AppPalette(context.getColor(R.color.dark_background), 0xFF1B2028,
                context.getColor(R.color.dark_control), context.getColor(R.color.dark_text),
                0xFFA9B5C6, context.getColor(R.color.dark_accent), 0xFFFF9E9C,
                context.getColor(R.color.dark_muted_control), 0xFF2B5B41, 0xFFFFC566,
                0xFFCED3D9);
    }
}
