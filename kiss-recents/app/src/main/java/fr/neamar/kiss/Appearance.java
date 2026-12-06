package fr.neamar.kiss;

import static androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
import static androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO;
import static androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.TypedArray;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.ComposeShader;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.util.TypedValue;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;

import androidx.annotation.AttrRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.preference.PreferenceManager;

import java.lang.ref.WeakReference;

import fr.neamar.kiss.utils.DrawableUtils;
import fr.neamar.kiss.utils.WallpaperBlurCache;

/**
 * Applies the appearance preferences (theme, colors, shapes, sizes). They are imported from KISS,
 * see {@link fr.neamar.kiss.settings.AppearanceImport}.
 */
public final class Appearance {

    public static final int BLUR_WIPE_NONE = 0;
    public static final int BLUR_WIPE_SHOW = 1;
    public static final int BLUR_WIPE_HIDE = 2;

    public static final class BlurWipeState {
        public volatile int mode = BLUR_WIPE_NONE;
        public volatile float progress = 1f;

        public boolean set(int mode, float progress) {
            float clamped = Math.max(0f, Math.min(1f, progress));
            if (this.mode == mode && Math.abs(this.progress - clamped) <= 0.0005f) {
                return false;
            }
            this.mode = mode;
            this.progress = clamped;
            return true;
        }
    }

    /**
     * Renders the cached blurred wallpaper (and optional dim overlay) with a smooth PowerPoint-style
     * right-to-left gradient wipe for reveal/hide transitions, aligned in window coordinates.
     */
    public static final class BlurWipeRenderer {
        private static final int DARK_OVERLAY_COLOR = 0x4D000000;
        private static final float[] WIPE_POSITIONS = {0f, 0.16f, 0.33f, 0.50f, 0.67f, 0.84f, 1f};
        private static final int[] WIPE_MASK_COLORS = {
                0x00000000, 0x11FFFFFF, 0x41FFFFFF, 0x80FFFFFF, 0xBEFFFFFF, 0xEEFFFFFF, 0xFFFFFFFF
        };
        private static final int[] WIPE_DIM_COLORS = {
                0x00000000, 0x05000000, 0x13000000, 0x26000000, 0x3A000000, 0x48000000, 0x4D000000
        };

        private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
        private final Paint shaderPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
        private final Paint maskPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final LinearGradient maskGradient = new LinearGradient(
                0f, 0f, 1f, 0f, WIPE_MASK_COLORS, WIPE_POSITIONS, Shader.TileMode.CLAMP);
        private final LinearGradient dimGradient = new LinearGradient(
                0f, 0f, 1f, 0f, WIPE_DIM_COLORS, WIPE_POSITIONS, Shader.TileMode.CLAMP);
        private final Matrix bitmapMatrix = new Matrix();
        private final Matrix gradMatrix = new Matrix();
        private final Rect srcRect = new Rect();
        private final Rect dstRect = new Rect();
        @Nullable
        private Bitmap lastBitmap;
        @Nullable
        private BitmapShader bitmapShader;

        public BlurWipeRenderer() {
            maskPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
            maskPaint.setShader(maskGradient);
            dimPaint.setShader(dimGradient);
        }

        public void draw(@NonNull Canvas canvas, @Nullable Bitmap blurred, boolean dimOverlay,
                         int wipeMode, float wipeProgress,
                         int windowWidth, int windowHeight, float offsetX, float offsetY) {
            int canvasW = canvas.getWidth();
            int canvasH = canvas.getHeight();
            if (canvasW <= 0 || canvasH <= 0) {
                return;
            }
            int targetW = windowWidth > 0 ? windowWidth : canvasW;
            int targetH = windowHeight > 0 ? windowHeight : canvasH;
            boolean hasBlurBitmap = blurred != null && !blurred.isRecycled();

            boolean fullyVisible = wipeMode == BLUR_WIPE_NONE
                    || (wipeMode == BLUR_WIPE_SHOW && wipeProgress >= 0.999f)
                    || (wipeMode == BLUR_WIPE_HIDE && wipeProgress <= 0.001f);
            if (fullyVisible) {
                if (hasBlurBitmap) {
                    drawCenterCropAligned(canvas, blurred, bitmapPaint, srcRect, dstRect,
                            targetW, targetH, offsetX, offsetY);
                }
                if (dimOverlay) {
                    canvas.drawColor(DARK_OVERLAY_COLOR, PorterDuff.Mode.SRC_OVER);
                }
                return;
            }

            boolean fullyHidden = (wipeMode == BLUR_WIPE_SHOW && wipeProgress <= 0.001f)
                    || (wipeMode == BLUR_WIPE_HIDE && wipeProgress >= 0.999f);
            if (fullyHidden) {
                if (!hasBlurBitmap && dimOverlay) {
                    canvas.drawColor(DARK_OVERLAY_COLOR, PorterDuff.Mode.SRC_OVER);
                }
                return;
            }

            if (!hasBlurBitmap) {
                if (dimOverlay) {
                    canvas.drawColor(DARK_OVERLAY_COLOR, PorterDuff.Mode.SRC_OVER);
                }
                return;
            }

            float featherW = Math.max(targetW * 0.42f, 120f);
            float windowEdgeX = targetW - wipeProgress * (targetW + featherW);
            float localEdgeX = windowEdgeX - offsetX;
            if (wipeMode == BLUR_WIPE_SHOW) {
                gradMatrix.setScale(featherW, 1f);
                gradMatrix.postTranslate(localEdgeX, 0f);
            } else {
                gradMatrix.setScale(-featherW, 1f);
                gradMatrix.postTranslate(localEdgeX + featherW, 0f);
            }
            maskGradient.setLocalMatrix(gradMatrix);

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                if (lastBitmap != blurred || bitmapShader == null) {
                    lastBitmap = blurred;
                    bitmapShader = new BitmapShader(blurred, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                }
                int bmpW = blurred.getWidth();
                int bmpH = blurred.getHeight();
                if (bmpW > 0 && bmpH > 0) {
                    float scale = Math.max((float) targetW / bmpW, (float) targetH / bmpH);
                    float dx = (targetW - bmpW * scale) * 0.5f - offsetX;
                    float dy = (targetH - bmpH * scale) * 0.5f - offsetY;
                    bitmapMatrix.setScale(scale, scale);
                    bitmapMatrix.postTranslate(dx, dy);
                    bitmapShader.setLocalMatrix(bitmapMatrix);
                    shaderPaint.setShader(new ComposeShader(bitmapShader, maskGradient, PorterDuff.Mode.DST_IN));
                    canvas.drawRect(0f, 0f, canvasW, canvasH, shaderPaint);
                }
            } else {
                int saved = canvas.saveLayer(0f, 0f, canvasW, canvasH, null);
                drawCenterCropAligned(canvas, blurred, bitmapPaint, srcRect, dstRect,
                        targetW, targetH, offsetX, offsetY);
                canvas.drawRect(0f, 0f, canvasW, canvasH, maskPaint);
                canvas.restoreToCount(saved);
            }

            if (dimOverlay) {
                dimGradient.setLocalMatrix(gradMatrix);
                canvas.drawRect(0f, 0f, canvasW, canvasH, dimPaint);
            }
        }
    }

    /**
     * Preferences that make up the appearance. Only these are read from an import.
     */
    public static final String[] KEYS = {
            "theme", "night-mode",
            "primary-color", "theme-bar-color", "notification-bar-color", "black-notification-icons",
            "theme-result-color", "theme-shadow", "theme-separator", "theme-wallpaper",
            "pref-rounded-list", "pref-rounded-bars",
            "results-size",
            "icons-pack", "themed-icons", "adaptive-shape", "force-adaptive", "force-shape", "icons-hide"
    };

    private Appearance() {
    }

    /**
     * Must be called before super.onCreate() / setContentView().
     */
    public static void applyTheme(Activity act, SharedPreferences prefs) {
        switch (getTheme(prefs)) {
            case "transparent":
                act.setTheme(R.style.AppThemeTransparent);
                break;
            case "semi-transparent":
                act.setTheme(R.style.AppThemeSemiTransparent);
                break;
            case "amoled-dark":
                act.setTheme(R.style.AppThemeAmoledDark);
                break;
            case "opaque":
            default:
                act.setTheme(R.style.AppTheme);
        }

        UIColors.applyOverlay(act, prefs);

        switch (prefs.getString("results-size", "")) {
            case "smallest":
                act.getTheme().applyStyle(R.style.OverlayResultSizeSmallest, true);
                break;
            case "small":
                act.getTheme().applyStyle(R.style.OverlayResultSizeSmall, true);
                break;
            case "medium":
                act.getTheme().applyStyle(R.style.OverlayResultSizeMedium, true);
                break;
            case "large":
                act.getTheme().applyStyle(R.style.OverlayResultSizeLarge, true);
                break;
            case "largest":
                act.getTheme().applyStyle(R.style.OverlayResultSizeLargest, true);
                break;
            case "default":
            default:
                act.getTheme().applyStyle(R.style.OverlayResultSizeStandard, true);
                break;
        }

        if (prefs.getBoolean("icons-hide", false)) {
            act.getTheme().applyStyle(R.style.OverlayResultSizeNoIcons, true);
        }
    }

    public static boolean isWallpaperEnabled(SharedPreferences prefs) {
        String wallpaperStyle = prefs.getString("theme-wallpaper", "default");
        if ("enabled".equals(wallpaperStyle)) {
            return true;
        }
        if ("disabled".equals(wallpaperStyle) || "disabled-light".equals(wallpaperStyle)) {
            return false;
        }
        return !"amoled-dark".equals(getTheme(prefs));
    }

    public static boolean isBlurEnabled(SharedPreferences prefs) {
        return prefs.getBoolean("wallpaper-blur", false);
    }

    public static boolean isCrossWindowBlurSupported(@NonNull Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return false;
        }
        WindowManager wm = context.getSystemService(WindowManager.class);
        return wm != null && wm.isCrossWindowBlurEnabled();
    }

    /**
     * Explicitly synchronize wallpaper window flags, blur flags, pixel format, and window background
     * so wallpaper-enabled and opaque themes switch cleanly without transparent frame glitches.
     */
    public static void applyWindowWallpaper(Activity act, SharedPreferences prefs) {
        applyWindowWallpaper(act, prefs, null);
    }

    public static void applyWindowWallpaper(Activity act, SharedPreferences prefs, @Nullable final BlurWipeState wipeState) {
        Window window = act.getWindow();
        if (window == null) {
            return;
        }
        if (isWallpaperEnabled(prefs)) {
            final boolean dimOverlay = prefs.getBoolean("wallpaper-dim-overlay", false);
            final boolean blurEnabled = isBlurEnabled(prefs);
            final boolean hasCachedBlur = blurEnabled && WallpaperBlurCache.get(act) != null;
            final boolean nativeBlur = blurEnabled && !hasCachedBlur && isCrossWindowBlurSupported(act);

            window.setFormat(PixelFormat.TRANSLUCENT);
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER);
            applyWindowBlurState(act, window, nativeBlur);

            final WeakReference<Activity> actRef = new WeakReference<>(act);
            window.setBackgroundDrawable(new Drawable() {
                private final BlurWipeRenderer wipeRenderer = new BlurWipeRenderer();

                @Override
                public void draw(@NonNull Canvas canvas) {
                    canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);
                    Activity host = actRef.get();
                    Bitmap blurred = (blurEnabled && host != null) ? WallpaperBlurCache.get(host) : null;
                    int mode = wipeState != null ? wipeState.mode : BLUR_WIPE_NONE;
                    float progress = wipeState != null ? wipeState.progress : 1f;
                    wipeRenderer.draw(canvas, blurred, dimOverlay, mode, progress,
                            canvas.getWidth(), canvas.getHeight(), 0f, 0f);
                }

                @Override
                public void setAlpha(int alpha) {
                }

                @Override
                public void setColorFilter(@Nullable ColorFilter colorFilter) {
                }

                @Override
                public int getOpacity() {
                    return PixelFormat.TRANSLUCENT;
                }
            });
        } else {
            applyWindowBlurState(act, window, false);
            window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER);
            window.setFormat(PixelFormat.OPAQUE);
            try (TypedArray ta = act.obtainStyledAttributes(new int[]{android.R.attr.windowBackground})) {
                Drawable bg = ta.getDrawable(0);
                window.setBackgroundDrawable(bg != null ? bg : new ColorDrawable(Color.BLACK));
            }
        }
    }

    @SuppressWarnings("deprecation")
    private static void applyWindowBlurState(Activity act, Window window, boolean nativeBlur) {
        WindowManager.LayoutParams lp = window.getAttributes();
        if (nativeBlur) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                lp.setBlurBehindRadius(DrawableUtils.dpToPx(act, 26f));
            }
            lp.dimAmount = 0f;
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                lp.setBlurBehindRadius(0);
            }
        }
        window.setAttributes(lp);
    }

    public static void drawCenterCrop(
            @NonNull Canvas canvas,
            @NonNull Bitmap bitmap,
            @NonNull Paint paint,
            @NonNull Rect srcRect,
            @NonNull Rect dstRect) {
        drawCenterCropAligned(canvas, bitmap, paint, srcRect, dstRect,
                canvas.getWidth(), canvas.getHeight(), 0f, 0f);
    }

    public static void drawCenterCropAligned(
            @NonNull Canvas canvas,
            @NonNull Bitmap bitmap,
            @NonNull Paint paint,
            @NonNull Rect srcRect,
            @NonNull Rect dstRect,
            int targetW,
            int targetH,
            float offsetX,
            float offsetY) {
        int bmpW = bitmap.getWidth();
        int bmpH = bitmap.getHeight();
        if (targetW <= 0 || targetH <= 0 || bmpW <= 0 || bmpH <= 0) {
            return;
        }
        float canvasRatio = (float) targetW / targetH;
        float bmpRatio = (float) bmpW / bmpH;
        if (bmpRatio > canvasRatio) {
            int cropW = Math.max(1, Math.round(bmpH * canvasRatio));
            int left = (bmpW - cropW) / 2;
            srcRect.set(left, 0, left + cropW, bmpH);
        } else {
            int cropH = Math.max(1, Math.round(bmpW / canvasRatio));
            int top = (bmpH - cropH) / 2;
            srcRect.set(0, top, bmpW, top + cropH);
        }
        int dstLeft = Math.round(-offsetX);
        int dstTop = Math.round(-offsetY);
        dstRect.set(dstLeft, dstTop, dstLeft + targetW, dstTop + targetH);
        canvas.drawBitmap(bitmap, srcRect, dstRect, paint);
    }

    /**
     * Must be called before super.onCreate() / setContentView().
     */
    public static void applySettingsTheme(Activity act, SharedPreferences prefs) {
        if ("amoled-dark".equals(getTheme(prefs))) {
            act.setTheme(R.style.SettingThemeAmoledDark);
        } else {
            act.setTheme(R.style.SettingTheme);
        }
        UIColors.applyAccentColor(act);
        UIColors.updateThemePrimaryColor(act);
    }

    public static void setDefaultNightMode(@NonNull Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        if ("amoled-dark".equals(getTheme(prefs))) {
            AppCompatDelegate.setDefaultNightMode(MODE_NIGHT_YES);
            return;
        }

        switch (prefs.getString("night-mode", "follow-system")) {
            case "follow-system":
                AppCompatDelegate.setDefaultNightMode(MODE_NIGHT_FOLLOW_SYSTEM);
                break;
            case "yes":
                AppCompatDelegate.setDefaultNightMode(MODE_NIGHT_YES);
                break;
            case "no":
            default:
                AppCompatDelegate.setDefaultNightMode(MODE_NIGHT_NO);
                break;
        }
    }

    /**
     * Rounded bars and list, as in KISS, without casting shadow artifacts on transparent containers.
     */
    public static void applyRoundedCorners(SharedPreferences prefs, View searchBar, View resultLayout) {
        Context context = resultLayout.getContext();
        float opaqueElevation = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, 2f, context.getResources().getDisplayMetrics());

        int listBgColor = resolveAttrColor(context, R.attr.listBackgroundColor, Color.WHITE);

        if (searchBar != null) {
            if (prefs.getBoolean("hide-bar", false)) {
                searchBar.setBackground(null);
                searchBar.setElevation(0f);
                searchBar.setClipToOutline(false);
            } else {
                int searchBgColor = resolveAttrColor(context, R.attr.searchBackgroundColor, Color.WHITE);
                if (prefs.getBoolean("pref-rounded-bars", false)) {
                    searchBar.setBackgroundResource(R.drawable.rounded_search_bar);
                    searchBar.setClipToOutline(true);
                } else {
                    searchBar.setBackgroundColor(searchBgColor);
                    searchBar.setClipToOutline(false);
                }
                searchBar.setElevation(Color.alpha(searchBgColor) == 255 ? opaqueElevation : 0f);
            }
        }

        if (prefs.getBoolean("pref-rounded-list", false) && Color.alpha(listBgColor) > 0) {
            resultLayout.setBackgroundResource(R.drawable.rounded_result_layout);
            resultLayout.setClipToOutline(true);
        } else {
            resultLayout.setClipToOutline(false);
        }
        resultLayout.setElevation(Color.alpha(listBgColor) == 255 ? opaqueElevation : 0f);
    }

    private static int resolveAttrColor(Context context, @AttrRes int attr, int fallback) {
        try (TypedArray ta = context.obtainStyledAttributes(new int[]{attr})) {
            return ta.getColor(0, fallback);
        }
    }

    /**
     * A value that changes whenever one of the appearance preferences changes,
     * so that an open screen knows it has to be rebuilt.
     */
    public static String signature(SharedPreferences prefs) {
        StringBuilder signature = new StringBuilder();
        for (String key : KEYS) {
            signature.append(key).append('=').append(prefs.getAll().get(key)).append(';');
        }
        return signature.toString();
    }

    private static String getTheme(SharedPreferences prefs) {
        return prefs.getString("theme", "transparent");
    }
}
