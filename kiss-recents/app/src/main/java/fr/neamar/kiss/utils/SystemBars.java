package fr.neamar.kiss.utils;

import android.view.View;

import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

public final class SystemBars {
    private SystemBars() {
    }

    /**
     * Pad {@code view} for the system bars and display cutout, giving the top inset to {@code topView}.
     */
    public static void applyInsets(View view, View topView) {
        ViewCompat.setOnApplyWindowInsetsListener(view, (v, insets) -> {
            Insets systemBars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(systemBars.left, 0, systemBars.right, systemBars.bottom);
            topView.setPadding(topView.getPaddingLeft(), systemBars.top, topView.getPaddingRight(), topView.getPaddingBottom());
            return WindowInsetsCompat.CONSUMED;
        });
        if (view.isAttachedToWindow()) {
            ViewCompat.requestApplyInsets(view);
        }
    }
}
