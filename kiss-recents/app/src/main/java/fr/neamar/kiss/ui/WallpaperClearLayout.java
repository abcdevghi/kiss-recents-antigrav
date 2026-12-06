package fr.neamar.kiss.ui;

import android.content.Context;
import android.util.AttributeSet;
import android.widget.RelativeLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Root layout container; window wallpaper rendering, clearing, and gradient wipes are handled
 * once on the DecorView window background to avoid duplicate full-screen overdraw.
 */
public class WallpaperClearLayout extends RelativeLayout {

    public WallpaperClearLayout(@NonNull Context context) {
        super(context);
        setWillNotDraw(true);
    }

    public WallpaperClearLayout(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        setWillNotDraw(true);
    }

    public WallpaperClearLayout(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        setWillNotDraw(true);
    }

    public void setClearTransparentViewport(boolean enabled) {
    }

    public void setDarkWallpaperOverlay(boolean enabled) {
    }

    public void setWallpaperBlurEnabled(boolean enabled) {
    }

    public void setBlurWipe(int mode, float progress) {
    }
}
