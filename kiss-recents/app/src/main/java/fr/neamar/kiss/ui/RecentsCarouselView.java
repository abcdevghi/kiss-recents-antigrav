package fr.neamar.kiss.ui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.TypedArray;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.util.SparseArray;
import android.util.SparseIntArray;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.Interpolator;
import android.view.animation.LinearInterpolator;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import fr.neamar.kiss.Appearance;
import fr.neamar.kiss.R;
import fr.neamar.kiss.adapter.RecordAdapter;
import fr.neamar.kiss.pojo.AppPojo;
import fr.neamar.kiss.result.AppResult;
import fr.neamar.kiss.result.Result;
import fr.neamar.kiss.searcher.HistorySearcher;
import fr.neamar.kiss.utils.DrawableUtils;
import fr.neamar.kiss.utils.RecentsBridgeClient;
import fr.neamar.kiss.utils.TaskSnapshotCache;

/**
 * Circular Expressive carousel for recent apps:
 * - Unfocused entries render in KISS style along a subtle circular arc.
 * - The selected entry expands into a live snapshot banner outlined by its dominant icon color.
 * - Swiping left or long-pressing triggers a right-side curved icon context menu.
 * - Swiping right dismisses a row.
 */
public class RecentsCarouselView extends FrameLayout {

    public interface Callback {
        boolean canDismiss(Result<?> result);

        boolean includeInClearAll(Result<?> result);

        void onDismissed(List<Result<?>> results);

        void onLaunchSelected(Result<?> result, @Nullable View sourceView);

        void onKeepAliveToggled();

        default void onExternalNavigation() {
        }

        default void onUserInteracted() {
        }

        default void onOpenSesameProgress(float progress) {
        }

        default void onLaunchTransitionChanged(float alphaFactor, float translationXPx) {
        }

        default void onWallpaperBlurWipeChanged(int mode, float progress) {
        }

        default void onLabelsReadyForDeferredWork() {
        }

        default void onContextMenuOpenChanged(boolean open) {
        }
    }

    private enum DragMode {
        NONE,
        SCROLL_VERTICAL,
        SWIPE_CONTEXT,
        SWIPE_DISMISS,
        SCROLLBAR_DRAG
    }

    private static final float GRAB_SCALE = 0.90f;
    private static final float DISMISS_THRESHOLD_RATIO = 0.35f;
    private static final long CLEAR_ALL_STAGGER_MS = 28L;
    private static final long CLEAR_ALL_SLIDE_DURATION_MS = 200L;
    private static final long THUMBNAIL_STABILIZE_DELAY_MS = 75L;
    private static final int REFLOW_DURATION_MS = 220;
    private static final long LAUNCH_ENTRANCE_DURATION_MS = 245L;
    private static final long LAUNCH_EXIT_DURATION_MS = 205L;
    private static final int MAX_RECYCLED_POOL_SIZE = 8;
    private static final int SESAME_SAT_STEPS = 24;
    private static final ColorMatrixColorFilter[] SESAME_SAT_FILTERS = new ColorMatrixColorFilter[SESAME_SAT_STEPS];

    static {
        ColorMatrix matrix = new ColorMatrix();
        for (int i = 1; i < SESAME_SAT_STEPS; i++) {
            matrix.setSaturation(i / (float) SESAME_SAT_STEPS);
            SESAME_SAT_FILTERS[i] = new ColorMatrixColorFilter(matrix);
        }
    }

    private static final Interpolator LINEAR = new LinearInterpolator();
    private static final Interpolator FAST_OUT_SLOW_IN = new PathInterpolator(0.4f, 0f, 0.2f, 1f);
    private static final Interpolator DECELERATE = new DecelerateInterpolator(1.6f);
    private static final Interpolator ENTRANCE_EASE_OUT = new PathInterpolator(0.16f, 1f, 0.3f, 1f);
    private static final Interpolator EXIT_EASE_IN = new PathInterpolator(0.35f, 0f, 0.85f, 0.65f);
    private static final Interpolator OVERSHOOT = new OvershootInterpolator(0.95f);
    private static final Interpolator ELASTIC_SNAP = new OvershootInterpolator(0.85f);
    private static final Interpolator ACCELERATE = new AccelerateInterpolator(1.4f);

    private final int touchSlop;
    private final int rawMinFlingVelocity;
    private final int minFlingVelocity;
    private final int maxFlingVelocity;
    private final int longPressTimeoutMs;
    private final int unfocusedHeightPx;
    private final int unfocusedBannerHeightPx;
    private final int compactBannerHeightPx;
    private final int calculatedFullBannerHeightPx;
    private final int bannerHeightPx;
    private final float bannerCornerRadiusPx;
    private final float unfocusedBannerCornerRadiusPx;
    private final int itemGapPx;
    private final int horizontalMarginPx;
    private final int bannerHorizontalMarginPx;
    private final int contextShiftPx;
    private final int contextMenuButtonSizePx;
    private final int contextMenuStepPx;
    private final int maxScrollSwayPx;
    private final int launchSlideDistancePx;
    private final int scrollbarHitWidthPx;
    private final int scrollbarPaddingVPx;
    private final float scrollbarOffsetXPx;
    private final float scrollbarIdleWidthPx;
    private final float scrollbarActiveWidthPx;
    private final float scrollbarMinThumbPx;
    private final int separatorGapPx;

    private final CarouselScrollController scrollController;
    private final SparseArray<View> boundUnfocusedViews = new SparseArray<>();
    private final List<View> recycledUnfocusedViews = new ArrayList<>();
    private final List<View> recycledUnfocusedBannerViews = new ArrayList<>();
    private final Set<String> inFlightSnapshots = new HashSet<>();
    private final Paint scrollbarTrackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint scrollbarThumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF scrollbarTrackRect = new RectF();
    private final RectF scrollbarThumbRect = new RectF();
    private final Paint separatorLinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint separatorPillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint separatorTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF separatorPillRect = new RectF();
    private int[] visualGroups = new int[0];
    private final List<Integer> sectionBoundaryVisuals = new ArrayList<>(2);
    private final String labelRam;
    private final String labelHistory;
    private final String labelDead;
    private final float separatorLineInsetPx;
    private final float separatorPillPadXPx;
    private final float separatorPillPadYPx;
    private final float separatorPillRadiusPx;
    private final float separatorTextHalfHeight;
    private final float separatorTextBaselineOffset;
    private final String[][] separatorLabels = new String[3][3];
    private final float[][] separatorTextWidths = new float[3][3];

    private View bannerView;
    private float lastBannerParallaxDy = 0f;
    private float lastBannerParallaxTx = 0f;
    private ContextMenuOverlay contextMenuLayer;
    private ImageButton btnInfo;
    private ImageButton btnUninstall;
    private ImageButton btnKeep;
    private ImageButton btnSplit;
    private ImageButton btnPopup;
    private ImageButton btnBack;
    private final List<ImageButton> visibleContextButtons = new ArrayList<>(6);

    private RecordAdapter adapter;
    private Callback callback;
    private boolean greyscaleSnapshots = false;
    private boolean thumbnailParallax = false;
    private boolean clearDeadThumbnails = false;
    private boolean selectedBanner = false;
    private boolean selectedBannerIcon = false;
    private boolean selectedBannerOutline = false;
    private boolean ramHistorySort = false;
    private boolean ramHistorySeparators = false;
    private boolean focusCurrentApp = false;
    private boolean reverseOrder = false;
    private boolean moreBanners = false;
    private boolean moreBannersAll = false;
    private boolean moreBannersCalculatedSize = false;
    private boolean carouselArc = false;
    private boolean carouselDepthEffects = false;
    private boolean tiltSwayOvershoot = false;
    private boolean tactileScrollSnapping = false;
    private boolean launchEntranceAnim = false;
    private boolean curvedContextMenu = false;
    private boolean showScrollbar = false;
    private boolean openSesame = false;

    private int selectedAdapterPos = -1;
    private int bannerBoundAdapterPos = -1;
    private String selectedPojoId;

    private float grabScale = 1f;
    private float horizontalSwipePx = 0f;
    private float contextMenuProgress = 0f;
    private boolean lastReportedContextMenuOpen = false;
    private boolean grabbed = false;
    private int grabbedVisualIndex = -1;
    private boolean inLayout = false;
    private float lastSelectedScreenCenterY = 0f;

    private int dismissingVisualIndex = -1;
    private float dismissingDx = 0f;
    private boolean dismissHapticFired = false;
    private boolean animatingClearAll = false;
    private boolean animatingSingleDismiss = false;

    private ValueAnimator grabAnimator;
    private ValueAnimator horizontalAnimator;
    private ValueAnimator dismissAnimator;
    private ValueAnimator clearAllAnimator;
    private ValueAnimator shrinkAnimator;
    private ValueAnimator scrollbarAnimator;
    private ValueAnimator scrollbarVisibilityAnimator;
    private ValueAnimator openSesameAnimator;
    private ValueAnimator launchEntranceAnimator;
    private ValueAnimator launchExitAnimator;

    private final SparseIntArray clearAllDismissRanks = new SparseIntArray();
    private float clearAllProgress = 0f;
    private long clearAllTotalDurationMs = 0L;

    private float launchEntranceProgress = 1f;
    private boolean pendingLaunchEntrance = false;
    private boolean launchExitActive = false;
    private float launchExitProgress = 0f;
    @Nullable
    private Runnable launchExitEndAction;
    private boolean pendingPlainListInitialScroll = false;

    private float scrollbarEngagement = 0f;
    private boolean scrollbarEngaged = false;
    private float scrollbarVisibility = 0f;
    private boolean scrollbarVisibilityTargetShown = false;
    private final Runnable hideScrollbarRunnable = this::fadeOutScrollbar;
    private static final long SCROLLBAR_HIDE_DELAY_MS = 850L;
    private boolean openSesameActive = false;
    private float openSesameProgress = 0f;
    private float sesameStartLeft = 0f;
    private float sesameStartTop = 0f;
    private float sesameStartWidth = 0f;
    private float sesameStartHeight = 0f;
    private float sesameTargetHeight = 0f;
    private int lastSesameSatBucket = -1;
    private float lastSesameOutlineRadius = -1f;
    private float sesameBannerBaseElevationPx = 0f;
    private boolean sesameUnfocusedHidden = false;

    private DragMode dragMode = DragMode.NONE;
    private float downX;
    private float downY;
    private float lastY;
    private int downVisualIndex = -1;
    private float swipeStartX = 0f;
    private float swipeStartOffsetPx = 0f;
    private boolean longPressTriggered = false;
    private VelocityTracker velocityTracker;
    private Runnable pendingNotTouchedAction;

    private int shrinkingAdapterPos = -1;
    private float shrinkProgress = 1f;

    private ValueAnimator reflowAnimator;

    private static final class ReflowStart {
        final float centerY;
        final float screenLeft;
        final float visualHeight;
        final float alpha;

        ReflowStart(float centerY, float screenLeft, float visualHeight, float alpha) {
            this.centerY = centerY;
            this.screenLeft = screenLeft;
            this.visualHeight = visualHeight;
            this.alpha = alpha;
        }
    }

    private final Map<String, ReflowStart> reflowStarts = new HashMap<>();
    private float reflowProgress = 1f;
    private boolean pendingReflowAfterDismiss = false;
    @Nullable
    private String pendingDismissReplacementPojoId;

    private boolean suppressContextMenuOnHorizontalSnap = false;
    private boolean thumbnailsSuppressed = false;
    private boolean bannerBoundLightweight = false;
    private boolean labelsFirstFramePending = true;
    private boolean deferHeavyVisuals = false;
    private boolean transparentViewport = false;

    private int frameSlotCount = 0;
    private float[] frameCenterY = new float[0];
    private int[] frameSlotHeight = new int[0];
    private float[] frameAdjFactor = new float[0];

    private final Runnable stabilizeThumbnailsRunnable = new Runnable() {
        @Override
        public void run() {
            onWheelStabilized();
        }
    };

    private final Runnable deferredVisualsRunnable = new Runnable() {
        @Override
        public void run() {
            deferHeavyVisuals = false;
            if (!isAttachedToWindow() || adapter == null || getItemCount() == 0) {
                if (callback != null && isAttachedToWindow()) {
                    callback.onLabelsReadyForDeferredWork();
                }
                return;
            }
            if (!launchExitActive && !animatingClearAll && !animatingSingleDismiss && !thumbnailsSuppressed) {
                if (bannerView != null && selectedBanner && !hasCalculatedBannerSize()
                        && selectedAdapterPos >= 0 && selectedAdapterPos < getItemCount()
                        && bannerBoundLightweight) {
                    rebindBanner();
                }
                int count = getItemCount();
                for (int i = 0; i < boundUnfocusedViews.size(); i++) {
                    int visualIdx = boundUnfocusedViews.keyAt(i);
                    View uv = boundUnfocusedViews.valueAt(i);
                    int aPos = visualToAdapterPos(visualIdx);
                    if (aPos < 0 || aPos >= count) {
                        continue;
                    }
                    Result<?> item = adapter.getItem(aPos);
                    if (isUnfocusedBannerView(uv) && item instanceof AppResult) {
                        AppResult appResult = (AppResult) item;
                        AppResult.BannerViewHolder holder = AppResult.obtainBannerHolder(uv, false);
                        if (!holder.boundValid || holder.boundLightweight) {
                            Bitmap cached = getResolvedUnfocusedSnapshot(appResult);
                            appResult.displayUnfocusedBanner(getContext(), uv, cached, greyscaleSnapshots, false);
                        }
                    } else if (uv != null && Boolean.TRUE.equals(uv.getTag(R.id.item_app_icon))
                            && item instanceof AppResult) {
                        ((AppResult) item).display(getContext(), uv, RecentsCarouselView.this, false);
                    }
                }
                requestSnapshotsAroundSelection(true);
            }
            if (callback != null) {
                callback.onLabelsReadyForDeferredWork();
            }
        }
    };

    private final Runnable longPressRunnable = new Runnable() {
        @Override
        public void run() {
            if (dragMode != DragMode.NONE || downVisualIndex < 0 || animatingClearAll) {
                return;
            }
            longPressTriggered = true;
            if (callback != null) {
                callback.onUserInteracted();
            }
            setGrabbedVisual(grabbedVisualIndex, false);
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            int targetAdapterPos = visualToAdapterPos(downVisualIndex);
            if (targetAdapterPos >= 0 && targetAdapterPos < getItemCount()) {
                if (!curvedContextMenu) {
                    View targetView = (selectedBanner && targetAdapterPos == selectedAdapterPos)
                            ? bannerView
                            : boundUnfocusedViews.get(downVisualIndex);
                    if (targetView != null && adapter != null) {
                        adapter.onLongClick(targetAdapterPos, targetView);
                    }
                    return;
                }
                if (targetAdapterPos != selectedAdapterPos) {
                    selectAdapterPosition(targetAdapterPos, true);
                }
                animateContextMenu(true);
            }
        }
    };

    public RecentsCarouselView(@NonNull Context context) {
        this(context, null);
    }

    public RecentsCarouselView(@NonNull Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public RecentsCarouselView(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        setClipChildren(false);
        setClipToPadding(false);

        ViewConfiguration vc = ViewConfiguration.get(context);
        touchSlop = vc.getScaledTouchSlop();
        rawMinFlingVelocity = vc.getScaledMinimumFlingVelocity();
        minFlingVelocity = Math.round(rawMinFlingVelocity * 2.0f);
        maxFlingVelocity = vc.getScaledMaximumFlingVelocity();
        longPressTimeoutMs = ViewConfiguration.getLongPressTimeout();

        unfocusedHeightPx = resolveUnfocusedRowHeight(context);
        unfocusedBannerHeightPx = getResources().getDimensionPixelSize(R.dimen.unfocused_banner_card_height);
        compactBannerHeightPx = getResources().getDimensionPixelSize(R.dimen.compact_banner_card_height);
        calculatedFullBannerHeightPx = getResources().getDimensionPixelSize(R.dimen.calculated_full_banner_card_height);
        bannerHeightPx = getResources().getDimensionPixelSize(R.dimen.banner_card_height);
        bannerCornerRadiusPx = getResources().getDimension(R.dimen.banner_card_corner_radius);
        unfocusedBannerCornerRadiusPx = getResources().getDimension(R.dimen.unfocused_banner_card_corner_radius);
        itemGapPx = DrawableUtils.dpToPx(context, 6f);
        horizontalMarginPx = DrawableUtils.dpToPx(context, 22f);
        bannerHorizontalMarginPx = DrawableUtils.dpToPx(context, 32f);
        contextShiftPx = DrawableUtils.dpToPx(context, 60f);
        contextMenuButtonSizePx = DrawableUtils.dpToPx(context, 44f);
        contextMenuStepPx = DrawableUtils.dpToPx(context, 52f);
        maxScrollSwayPx = DrawableUtils.dpToPx(context, 14f);
        launchSlideDistancePx = DrawableUtils.dpToPx(context, 44f);
        scrollbarHitWidthPx = DrawableUtils.dpToPx(context, 20f);
        scrollbarPaddingVPx = DrawableUtils.dpToPx(context, 18f);
        float density = context.getResources().getDisplayMetrics().density;
        scrollbarOffsetXPx = 4.5f * density;
        scrollbarIdleWidthPx = Math.max(2f, 1.75f * density);
        scrollbarActiveWidthPx = Math.max(3.5f, 3.25f * density);
        scrollbarMinThumbPx = 22f * density;
        separatorGapPx = DrawableUtils.dpToPx(context, 20f);

        scrollbarTrackPaint.setStyle(Paint.Style.FILL);
        scrollbarTrackPaint.setColor(0x14FFFFFF);
        scrollbarThumbPaint.setStyle(Paint.Style.FILL);
        scrollbarThumbPaint.setColor(0xFFFFFFFF);

        separatorLinePaint.setStyle(Paint.Style.STROKE);
        separatorLinePaint.setStrokeWidth(Math.max(1f, DrawableUtils.dpToPx(context, 1f)));
        separatorLinePaint.setColor(0x3DFFFFFF);

        separatorPillPaint.setStyle(Paint.Style.FILL);
        separatorPillPaint.setColor(0x9A181B22);

        separatorTextPaint.setStyle(Paint.Style.FILL);
        separatorTextPaint.setColor(0xCCFFFFFF);
        separatorTextPaint.setTextSize(DrawableUtils.dpToPx(context, 9.5f));
        separatorTextPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        separatorTextPaint.setLetterSpacing(0.06f);

        labelRam = context.getString(R.string.section_label_ram);
        labelHistory = context.getString(R.string.section_label_history);
        labelDead = context.getString(R.string.section_label_dead);
        separatorLineInsetPx = DrawableUtils.dpToPx(context, 6f);
        separatorPillPadXPx = DrawableUtils.dpToPx(context, 9f);
        separatorPillPadYPx = DrawableUtils.dpToPx(context, 3.5f);
        separatorPillRadiusPx = DrawableUtils.dpToPx(context, 10f);
        Paint.FontMetrics sepFm = separatorTextPaint.getFontMetrics();
        separatorTextHalfHeight = (sepFm.descent - sepFm.ascent) * 0.5f;
        separatorTextBaselineOffset = -(sepFm.ascent + sepFm.descent) * 0.5f;
        for (int g0 = 0; g0 < 3; g0++) {
            for (int g1 = 0; g1 < 3; g1++) {
                String label = "\u25B2 " + getGroupLabel(g0) + "  \u00B7  " + getGroupLabel(g1) + " \u25BC";
                separatorLabels[g0][g1] = label;
                separatorTextWidths[g0][g1] = separatorTextPaint.measureText(label);
            }
        }

        scrollController = new CarouselScrollController(this, new CarouselScrollController.Host() {
            @Override
            public float getMaxScrollItems() {
                return RecentsCarouselView.this.getMaxScrollItems();
            }

            @Override
            public float getSlotStepPx() {
                return RecentsCarouselView.this.getSlotStepPx();
            }

            @Override
            public boolean isSnapScrollEnabled() {
                return RecentsCarouselView.this.isSnapScrollEnabled();
            }

            @Override
            public boolean isTiltSwayOvershootEnabled() {
                return tiltSwayOvershoot;
            }

            @Override
            public void onScrollFrame(boolean movingFast, boolean playSnapHaptic, boolean updateAutoSelection) {
                thumbnailsSuppressed = movingFast;
                showScrollbarTemporarily(true);
                scheduleThumbnailStabilize();
                if (updateAutoSelection) {
                    updateAutoSelectionFromScroll(playSnapHaptic);
                }
                layoutCarousel();
            }

            @Override
            public void onScrollSettled(boolean updateAutoSelection) {
                if (updateAutoSelection) {
                    updateAutoSelectionFromScroll(false);
                }
                onWheelStabilized();
                layoutCarousel();
            }

            @Override
            public void onSwayFrame() {
                layoutCarousel();
            }
        }, maxScrollSwayPx);
        initContextMenuLayer(context);
    }

    private static int resolveUnfocusedRowHeight(Context context) {
        int fallback = context.getResources().getDimensionPixelSize(R.dimen.result_height);
        TypedArray ta = context.obtainStyledAttributes(new int[]{R.attr.resultHeight});
        try {
            return ta.getDimensionPixelSize(0, fallback);
        } finally {
            ta.recycle();
        }
    }

    private void initContextMenuLayer(Context context) {
        contextMenuLayer = new ContextMenuOverlay(context);
        contextMenuLayer.setElevation(DrawableUtils.dpToPx(context, 10f));
        contextMenuLayer.setVisibility(View.GONE);

        btnInfo = createArcButton(context, R.drawable.ic_action_info, R.string.menu_app_details, v -> {
            AppResult app = getSelectedAppResult();
            animateContextMenu(false);
            if (app != null) {
                if (callback != null) {
                    callback.onExternalNavigation();
                }
                app.openAppDetails(getContext());
            }
        });
        btnUninstall = createArcButton(context, R.drawable.ic_action_uninstall, R.string.menu_app_uninstall, v -> {
            AppResult app = getSelectedAppResult();
            animateContextMenu(false);
            if (app != null) {
                if (callback != null) {
                    callback.onExternalNavigation();
                }
                app.openUninstall(getContext());
            }
        });
        btnKeep = createArcButton(context, R.drawable.ic_action_keep_outline, R.string.menu_keep_alive, v -> {
            AppResult app = getSelectedAppResult();
            if (app != null) {
                boolean kept = app.toggleKeepAlive(getContext());
                updateKeepButtonVisual(kept);
                refreshAllBoundItems();
                if (callback != null) {
                    callback.onKeepAliveToggled();
                }
            }
        });
        btnSplit = createArcButton(context, R.drawable.ic_action_split, R.string.menu_split_screen, v -> {
            AppResult app = getSelectedAppResult();
            View anchor = getSelectedAnchorView();
            animateContextMenu(false);
            if (app != null) {
                if (callback != null) {
                    callback.onExternalNavigation();
                }
                app.openSplitScreen(getContext(), anchor);
            }
        });
        btnPopup = createArcButton(context, R.drawable.ic_action_popup, R.string.menu_popup_view, v -> {
            AppResult app = getSelectedAppResult();
            View anchor = getSelectedAnchorView();
            animateContextMenu(false);
            if (app != null) {
                if (callback != null) {
                    callback.onExternalNavigation();
                }
                app.openPopupView(getContext(), anchor);
            }
        });
        btnBack = createArcButton(context, R.drawable.ic_action_back, R.string.cd_exit_menu, v -> animateContextMenu(false));

        addView(contextMenuLayer, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    private ImageButton createArcButton(Context context, int iconRes, int contentDescRes, OnClickListener clickListener) {
        ImageButton btn = new ImageButton(context);
        btn.setBackgroundResource(R.drawable.context_arc_button_bg);
        btn.setImageResource(iconRes);
        btn.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int pad = DrawableUtils.dpToPx(context, 10f);
        btn.setPadding(pad, pad, pad, pad);
        btn.setContentDescription(context.getString(contentDescRes));
        btn.setOnClickListener(clickListener);
        contextMenuLayer.addView(btn, new LayoutParams(contextMenuButtonSizePx, contextMenuButtonSizePx));
        return btn;
    }

    public void setAdapter(@NonNull RecordAdapter adapter) {
        this.adapter = adapter;
        onDatasetChanged(true);
    }

    public void setCallback(@Nullable Callback callback) {
        this.callback = callback;
    }

    public void setGreyscaleSnapshots(boolean greyscale) {
        if (this.greyscaleSnapshots != greyscale) {
            this.greyscaleSnapshots = greyscale;
            refreshAllBoundItems();
        }
    }

    public void setThumbnailParallax(boolean thumbnailParallax) {
        if (this.thumbnailParallax != thumbnailParallax) {
            this.thumbnailParallax = thumbnailParallax;
            layoutCarousel();
        }
    }

    public void setClearDeadThumbnails(boolean clearDeadThumbnails) {
        if (this.clearDeadThumbnails != clearDeadThumbnails) {
            this.clearDeadThumbnails = clearDeadThumbnails;
            refreshAllBoundItems();
            if (!clearDeadThumbnails) {
                requestSnapshotsAroundSelection(true);
            }
        }
    }

    public void setSelectedBanner(boolean selectedBanner) {
        if (this.selectedBanner != selectedBanner) {
            this.selectedBanner = selectedBanner;
            clearAllItemViews();
            if (!selectedBanner && bannerView != null) {
                bannerView.setVisibility(View.GONE);
            }
            int count = getItemCount();
            if (count > 0) {
                if (selectedBanner && selectedAdapterPos < 0) {
                    selectedAdapterPos = resolveDefaultAdapterPos(count);
                    selectedPojoId = adapter.getItem(selectedAdapterPos).getPojoId();
                    scrollController.setImmediate(adapterToVisualPos(selectedAdapterPos));
                } else if (isPlainListMode()) {
                    scrollController.clampToBounds(getMaxScrollItems());
                }
                layoutCarousel();
                if (selectedBanner) {
                    requestSnapshotsAroundSelection(true);
                }
            }
        }
    }

    public void setSelectedBannerIcon(boolean selectedBannerIcon) {
        if (this.selectedBannerIcon != selectedBannerIcon) {
            this.selectedBannerIcon = selectedBannerIcon;
            rebindBanner();
        }
    }

    public void setSelectedBannerOutline(boolean selectedBannerOutline) {
        if (this.selectedBannerOutline != selectedBannerOutline) {
            this.selectedBannerOutline = selectedBannerOutline;
            rebindBanner();
        }
    }

    public void setRamHistorySort(boolean ramHistorySort, boolean ramHistorySeparators) {
        if (this.ramHistorySort != ramHistorySort || this.ramHistorySeparators != ramHistorySeparators) {
            this.ramHistorySort = ramHistorySort;
            this.ramHistorySeparators = ramHistorySort && ramHistorySeparators;
            rebuildSectionGroups();
            layoutCarousel();
        }
    }

    public void setTransparentViewport(boolean transparentViewport) {
        this.transparentViewport = transparentViewport;
    }

    public void setFocusCurrentApp(boolean focusCurrentApp) {
        this.focusCurrentApp = focusCurrentApp;
    }

    public void setReverseOrder(boolean reverseOrder) {
        if (this.reverseOrder != reverseOrder) {
            this.reverseOrder = reverseOrder;
            rebuildSectionGroups();
            int count = getItemCount();
            if (count > 0) {
                if (isPlainListMode()) {
                    scrollController.setImmediate(reverseOrder ? 0f : getPlainListMaxScrollItems(count, getHeight()));
                } else if (selectedAdapterPos >= 0) {
                    scrollController.setImmediate(adapterToVisualPos(selectedAdapterPos));
                }
                clearAllItemViews();
                layoutCarousel();
            }
        }
    }

    public void setMoreBanners(boolean enabled, boolean applyToAll, boolean calculatedSize) {
        boolean all = enabled && applyToAll;
        boolean calc = all && calculatedSize;
        if (this.moreBanners != enabled || this.moreBannersAll != all || this.moreBannersCalculatedSize != calc) {
            this.moreBanners = enabled;
            this.moreBannersAll = all;
            this.moreBannersCalculatedSize = calc;
            clearAllItemViews();
            if (getItemCount() > 0) {
                layoutCarousel();
                requestSnapshotsAroundSelection(true);
            }
        }
    }

    public void setCarouselArc(boolean carouselArc) {
        if (this.carouselArc != carouselArc) {
            this.carouselArc = carouselArc;
            clearAllItemViews();
            if (getItemCount() > 0) {
                layoutCarousel();
            }
        }
    }

    public void setCarouselDepthEffects(boolean carouselDepthEffects) {
        if (this.carouselDepthEffects != carouselDepthEffects) {
            this.carouselDepthEffects = carouselDepthEffects;
            if (!carouselDepthEffects) {
                cancelAnimator(grabAnimator);
                cancelAnimator(shrinkAnimator);
                grabbed = false;
                grabbedVisualIndex = -1;
                grabScale = 1f;
                shrinkingAdapterPos = -1;
                shrinkProgress = 1f;
            }
            layoutCarousel();
        }
    }

    public void setTiltSwayOvershoot(boolean tiltSwayOvershoot) {
        if (this.tiltSwayOvershoot != tiltSwayOvershoot) {
            this.tiltSwayOvershoot = tiltSwayOvershoot;
            if (!tiltSwayOvershoot) {
                scrollController.clampToBounds(getMaxScrollItems());
            }
            layoutCarousel();
        }
    }

    public void setTactileScrollSnapping(boolean tactileScrollSnapping) {
        this.tactileScrollSnapping = tactileScrollSnapping;
    }

    public void setLaunchEntranceAnim(boolean launchEntranceAnim) {
        if (this.launchEntranceAnim != launchEntranceAnim) {
            this.launchEntranceAnim = launchEntranceAnim;
            if (!launchEntranceAnim) {
                cancelAnimator(launchEntranceAnimator);
                pendingLaunchEntrance = false;
                launchEntranceProgress = 1f;
                notifyLaunchTransition();
                layoutCarousel();
            }
        }
    }

    public void setCurvedContextMenu(boolean curvedContextMenu) {
        if (this.curvedContextMenu != curvedContextMenu) {
            this.curvedContextMenu = curvedContextMenu;
            if (!curvedContextMenu) {
                closeContextMenu();
            }
        }
    }

    private boolean isPlainListMode() {
        return !selectedBanner && !carouselArc;
    }

    private boolean hasMoreBanners() {
        return selectedBanner && moreBanners;
    }

    private boolean hasAllUnfocusedBanners() {
        return selectedBanner && moreBanners && moreBannersAll;
    }

    private boolean hasCalculatedBannerSize() {
        return selectedBanner && moreBanners && moreBannersAll && moreBannersCalculatedSize;
    }

    private float getCalculatedBannerHeight(float distFromFocal) {
        float d = Math.abs(distFromFocal);
        if (d < 1f) {
            float t = d * d * (3f - 2f * d);
            return calculatedFullBannerHeightPx + (unfocusedBannerHeightPx - calculatedFullBannerHeightPx) * t;
        }
        if (d < 2f) {
            float u = d - 1f;
            float t = u * u * (3f - 2f * u);
            return unfocusedBannerHeightPx + (compactBannerHeightPx - unfocusedBannerHeightPx) * t;
        }
        return compactBannerHeightPx;
    }

    private boolean isSectionBoundaryVisual(int visualIdx) {
        for (int i = 0; i < sectionBoundaryVisuals.size(); i++) {
            if (sectionBoundaryVisuals.get(i) == visualIdx) {
                return true;
            }
        }
        return false;
    }

    private boolean isSnapScrollEnabled() {
        return selectedBanner && tactileScrollSnapping;
    }

    private boolean shouldShowSectionSeparators() {
        return ramHistorySort && ramHistorySeparators && !sectionBoundaryVisuals.isEmpty();
    }

    private float getMaxScrollItems() {
        int count = getItemCount();
        if (count <= 0) {
            return 0f;
        }
        if (isPlainListMode()) {
            return getPlainListMaxScrollItems(count, getHeight());
        }
        return Math.max(0, count - 1);
    }

    private float getPlainListContentHeight(int count) {
        if (count <= 0) {
            return 0f;
        }
        float sepTotal = shouldShowSectionSeparators() ? sectionBoundaryVisuals.size() * separatorGapPx : 0f;
        return count * (float) unfocusedHeightPx + sepTotal;
    }

    private float getPlainListMaxScrollItems(int count, int height) {
        if (count <= 0 || height <= 0) {
            return 0f;
        }
        float overflowPx = Math.max(0f, getPlainListContentHeight(count) - height);
        return overflowPx / Math.max(1f, unfocusedHeightPx);
    }

    public void setShowScrollbar(boolean showScrollbar) {
        if (this.showScrollbar != showScrollbar) {
            this.showScrollbar = showScrollbar;
            if (!showScrollbar) {
                removeCallbacks(hideScrollbarRunnable);
                cancelAnimator(scrollbarVisibilityAnimator);
                scrollbarVisibility = 0f;
                scrollbarVisibilityTargetShown = false;
                scrollbarEngaged = false;
                scrollbarEngagement = 0f;
            }
            invalidate();
        }
    }

    public void setOpenSesame(boolean openSesame) {
        this.openSesame = openSesame;
    }

    public void resetOpenSesame() {
        cancelAnimator(openSesameAnimator);
        boolean wasActive = openSesameActive;
        openSesameActive = false;
        openSesameProgress = 0f;
        lastSesameSatBucket = -1;
        lastSesameOutlineRadius = -1f;
        sesameUnfocusedHidden = false;
        for (int i = 0; i < boundUnfocusedViews.size(); i++) {
            View uv = boundUnfocusedViews.valueAt(i);
            if (uv != null && uv.getVisibility() != View.VISIBLE) {
                uv.setVisibility(View.VISIBLE);
            }
        }
        if (bannerView != null) {
            bannerView.setTag(R.id.banner_scrim, null);
            bannerView.setTag(R.id.banner_app_name, null);
            bannerView.setClipToOutline(true);
            bannerView.setElevation(sesameBannerBaseElevationPx > 0f
                    ? sesameBannerBaseElevationPx
                    : DrawableUtils.dpToPx(getContext(), 6f));
            bannerView.invalidateOutline();
            AppResult.BannerViewHolder holder = AppResult.obtainBannerHolder(bannerView, true);
            if (holder.headerView != null) {
                holder.headerView.setVisibility(View.VISIBLE);
                holder.headerView.setAlpha(1f);
            }
            if (holder.scrimView != null) {
                holder.scrimView.setVisibility(View.VISIBLE);
                holder.scrimView.setAlpha(1f);
            }
            if (holder.outlineView != null) {
                holder.outlineView.setVisibility(selectedBannerOutline && !hasCalculatedBannerSize() ? View.VISIBLE : View.GONE);
                holder.outlineView.setAlpha(1f);
            }
            if (holder.snapshotView != null) {
                holder.snapshotView.setColorFilter(greyscaleSnapshots ? AppResult.getGreyscaleColorFilter() : null);
            }
            if (!selectedBanner) {
                bannerView.setVisibility(View.GONE);
            } else if (hasCalculatedBannerSize()) {
                bannerBoundAdapterPos = -1;
            }
        }
        if (wasActive) {
            if (isPlainListMode()) {
                selectedAdapterPos = -1;
                selectedPojoId = null;
            }
            if (callback != null) {
                callback.onOpenSesameProgress(0f);
            }
            if (getItemCount() > 0) {
                if (selectedBanner && selectedAdapterPos >= 0) {
                    rebindBanner();
                }
                layoutCarousel();
            }
        }
    }

    public boolean isContextMenuOpen() {
        return contextMenuProgress > 0.05f;
    }

    public void closeContextMenu() {
        if (contextMenuProgress > 0f) {
            animateContextMenu(false);
        }
    }

    public boolean isAnimating() {
        return animatingClearAll || animatingSingleDismiss || reflowProgress < 1f || openSesameActive || launchExitActive;
    }

    public boolean isHomeExitActive() {
        return launchExitActive;
    }

    public boolean isLabelsFirstFramePending() {
        return labelsFirstFramePending;
    }

    public boolean startHomeExitAnimation(@NonNull Runnable onComplete) {
        return startHomeExitAnimation(onComplete, false);
    }

    public boolean startHomeExitAnimation(@NonNull Runnable onComplete, boolean allowWhenEmpty) {
        if (launchExitActive) {
            return true;
        }
        if (!launchEntranceAnim || openSesameActive || animatingClearAll || animatingSingleDismiss) {
            return false;
        }
        int count = getItemCount();
        if (count == 0) {
            if (!allowWhenEmpty) {
                return false;
            }
        } else {
            if (getWidth() <= 0 || getHeight() <= 0) {
                return false;
            }
            boolean hasAnyVisible = (bannerView != null && bannerView.getVisibility() == View.VISIBLE)
                    || boundUnfocusedViews.size() > 0;
            if (!hasAnyVisible) {
                return false;
            }
        }
        scrollController.stopMotion();
        removeCallbacks(stabilizeThumbnailsRunnable);
        removeCallbacks(longPressRunnable);
        cancelAnimator(horizontalAnimator);
        cancelAnimator(grabAnimator);
        cancelAnimator(launchEntranceAnimator);
        dragMode = DragMode.NONE;
        grabbedVisualIndex = -1;
        grabScale = 1f;
        horizontalSwipePx = 0f;
        contextMenuProgress = 0f;
        dismissingVisualIndex = -1;
        dismissingDx = 0f;
        updateContextMenuVisibilityAndLayout();
        pendingLaunchEntrance = false;
        launchEntranceProgress = 1f;

        launchExitActive = true;
        launchExitProgress = 0f;
        launchExitEndAction = onComplete;
        notifyLaunchTransition();
        cancelAnimator(launchExitAnimator);
        launchExitAnimator = ValueAnimator.ofFloat(0f, 1f);
        launchExitAnimator.setDuration(LAUNCH_EXIT_DURATION_MS);
        launchExitAnimator.setInterpolator(LINEAR);
        launchExitAnimator.addUpdateListener(anim -> {
            launchExitProgress = (float) anim.getAnimatedValue();
            notifyLaunchTransition();
            layoutCarousel();
        });
        launchExitAnimator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                Runnable endAction = launchExitEndAction;
                launchExitEndAction = null;
                launchExitProgress = 1f;
                notifyLaunchTransition();
                layoutCarousel();
                launchExitActive = false;
                if (endAction != null) {
                    endAction.run();
                }
            }
        });
        launchExitAnimator.start();
        return true;
    }

    public void cancelHomeExitAnimation() {
        launchExitEndAction = null;
        if (launchExitActive) {
            launchExitActive = false;
            launchExitProgress = 0f;
            cancelAnimator(launchExitAnimator);
            notifyLaunchTransition();
            layoutCarousel();
        } else {
            cancelAnimator(launchExitAnimator);
        }
    }

    public void resetSelection() {
        selectedPojoId = null;
        selectedAdapterPos = -1;
        bannerBoundAdapterPos = -1;
        lastBannerParallaxDy = 0f;
        lastBannerParallaxTx = 0f;
        shrinkingAdapterPos = -1;
        shrinkProgress = 1f;
        scrollController.reset();
        frameSlotCount = 0;
        thumbnailsSuppressed = false;
        bannerBoundLightweight = false;
        labelsFirstFramePending = true;
        deferHeavyVisuals = false;
        scrollbarEngaged = false;
        scrollbarEngagement = 0f;
        scrollbarVisibility = 0f;
        scrollbarVisibilityTargetShown = false;
        openSesameActive = false;
        openSesameProgress = 0f;
        grabScale = 1f;
        grabbed = false;
        grabbedVisualIndex = -1;
        pendingReflowAfterDismiss = false;
        pendingDismissReplacementPojoId = null;
        reflowStarts.clear();
        reflowProgress = 1f;
        removeCallbacks(stabilizeThumbnailsRunnable);
        removeCallbacks(deferredVisualsRunnable);
        removeCallbacks(longPressRunnable);
        removeCallbacks(hideScrollbarRunnable);
        cancelAnimator(grabAnimator);
        cancelAnimator(horizontalAnimator);
        cancelAnimator(dismissAnimator);
        cancelAnimator(clearAllAnimator);
        cancelAnimator(shrinkAnimator);
        cancelAnimator(reflowAnimator);
        cancelAnimator(scrollbarAnimator);
        cancelAnimator(scrollbarVisibilityAnimator);
        cancelAnimator(openSesameAnimator);
        cancelAnimator(launchEntranceAnimator);
        launchExitEndAction = null;
        cancelAnimator(launchExitAnimator);
        launchExitActive = false;
        launchExitProgress = 0f;
        animatingClearAll = false;
        clearAllProgress = 0f;
        bannerBoundAdapterPos = -1;
        launchEntranceProgress = 1f;
        pendingLaunchEntrance = launchEntranceAnim;
        pendingPlainListInitialScroll = isPlainListMode();
        horizontalSwipePx = 0f;
        contextMenuProgress = 0f;
        dismissingVisualIndex = -1;
        dismissingDx = 0f;
        contextMenuLayer.setVisibility(View.GONE);
        notifyContextMenuOpenChanged(false);
        clearAllItemViews();
        if (bannerView != null) {
            bannerView.setTag(R.id.banner_scrim, null);
            bannerView.setTag(R.id.banner_app_name, null);
            bannerView.invalidateOutline();
            bannerView.setVisibility(View.GONE);
        }
        notifyLaunchTransition();
        invalidateViewport();
    }

    public void onDatasetChanged(boolean resetScrollIfFresh) {
        removeCallbacks(stabilizeThumbnailsRunnable);
        removeCallbacks(deferredVisualsRunnable);
        cancelAnimator(shrinkAnimator);
        cancelAnimator(reflowAnimator);
        shrinkingAdapterPos = -1;
        shrinkProgress = 1f;
        thumbnailsSuppressed = false;

        int count = getItemCount();
        rebuildSectionGroups();
        frameSlotCount = 0;
        if (count == 0) {
            labelsFirstFramePending = false;
            deferHeavyVisuals = false;
            selectedAdapterPos = -1;
            selectedPojoId = null;
            scrollController.reset();
            pendingReflowAfterDismiss = false;
            pendingDismissReplacementPojoId = null;
            pendingPlainListInitialScroll = false;
            reflowStarts.clear();
            reflowProgress = 1f;
            animatingClearAll = false;
            clearAllProgress = 0f;
            clearAllDismissRanks.clear();
            cancelAnimator(clearAllAnimator);
            launchExitEndAction = null;
            launchExitActive = false;
            launchExitProgress = 0f;
            cancelAnimator(launchExitAnimator);
            cancelAnimator(launchEntranceAnimator);
            horizontalSwipePx = 0f;
            contextMenuProgress = 0f;
            dismissingVisualIndex = -1;
            dismissingDx = 0f;
            contextMenuLayer.setVisibility(View.GONE);
            notifyContextMenuOpenChanged(false);
            clearAllItemViews();
            if (launchEntranceAnim && pendingLaunchEntrance) {
                pendingLaunchEntrance = false;
                startLaunchEntranceAnimation();
            } else {
                pendingLaunchEntrance = false;
                launchEntranceProgress = 1f;
                notifyLaunchTransition();
            }
            if (callback != null && isAttachedToWindow()) {
                post(() -> {
                    if (callback != null && isAttachedToWindow()) {
                        callback.onLabelsReadyForDeferredWork();
                    }
                });
            }
            return;
        }

        boolean prioritizeLabelsFirst = labelsFirstFramePending || resetScrollIfFresh;
        if (prioritizeLabelsFirst) {
            labelsFirstFramePending = false;
            deferHeavyVisuals = true;
        }

        if (isPlainListMode()) {
            selectedAdapterPos = -1;
            selectedPojoId = null;
            if (resetScrollIfFresh || pendingPlainListInitialScroll) {
                int h = getHeight();
                if (h > 0) {
                    scrollController.setImmediate(reverseOrder ? 0f : getPlainListMaxScrollItems(count, h));
                    pendingPlainListInitialScroll = false;
                } else {
                    scrollController.setImmediate(0f);
                    pendingPlainListInitialScroll = true;
                }
            } else {
                scrollController.clampToBounds(getMaxScrollItems());
            }
        } else {
            pendingPlainListInitialScroll = false;
            int resolvedPos = -1;
            if (!resetScrollIfFresh && selectedPojoId != null) {
                for (int i = 0; i < count; i++) {
                    if (selectedPojoId.equals(adapter.getItem(i).getPojoId())) {
                        resolvedPos = i;
                        break;
                    }
                }
            }
            if (resolvedPos < 0) {
                resolvedPos = resolveDefaultAdapterPos(count);
                selectedPojoId = adapter.getItem(resolvedPos).getPojoId();
                scrollController.setImmediate(adapterToVisualPos(resolvedPos));
            } else {
                int resolvedVisual = adapterToVisualPos(resolvedPos);
                if (dragMode == DragMode.NONE && scrollController.isIdle()) {
                    scrollController.setImmediate(clamp(resolvedVisual, 0f, count - 1));
                } else {
                    scrollController.clampToBounds(count - 1);
                }
            }
            selectedAdapterPos = resolvedPos;
        }

        clearAllItemViews();
        boolean runReflow = pendingReflowAfterDismiss && !reflowStarts.isEmpty();
        pendingReflowAfterDismiss = false;
        if (runReflow) {
            pendingLaunchEntrance = false;
            cancelAnimator(launchEntranceAnimator);
            launchEntranceProgress = 1f;
            notifyLaunchTransition();
            startReflowAnimation();
        } else {
            reflowStarts.clear();
            reflowProgress = 1f;
            if (launchEntranceAnim && pendingLaunchEntrance) {
                pendingLaunchEntrance = false;
                startLaunchEntranceAnimation();
            } else {
                pendingLaunchEntrance = false;
                cancelAnimator(launchEntranceAnimator);
                launchEntranceProgress = 1f;
                notifyLaunchTransition();
            }
        }
        layoutCarousel();
        if (prioritizeLabelsFirst) {
            post(deferredVisualsRunnable);
        } else {
            requestSnapshotsAroundSelection(true);
        }
    }

    private void startLaunchEntranceAnimation() {
        cancelAnimator(launchEntranceAnimator);
        launchEntranceProgress = 0f;
        notifyLaunchTransition();
        launchEntranceAnimator = ValueAnimator.ofFloat(0f, 1f);
        launchEntranceAnimator.setDuration(LAUNCH_ENTRANCE_DURATION_MS);
        launchEntranceAnimator.setInterpolator(LINEAR);
        launchEntranceAnimator.addUpdateListener(anim -> {
            launchEntranceProgress = (float) anim.getAnimatedValue();
            notifyLaunchTransition();
            layoutCarousel();
        });
        launchEntranceAnimator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                launchEntranceProgress = 1f;
                notifyLaunchTransition();
                layoutCarousel();
            }
        });
        launchEntranceAnimator.start();
    }

    private void notifyLaunchTransition() {
        if (callback == null) {
            return;
        }
        if (launchExitActive) {
            float slideEased = EXIT_EASE_IN.getInterpolation(launchExitProgress);
            float fadeRaw = clamp(launchExitProgress / 0.90f, 0f, 1f);
            float fadeEased = FAST_OUT_SLOW_IN.getInterpolation(fadeRaw);
            callback.onLaunchTransitionChanged(1f - fadeEased, launchSlideDistancePx * slideEased);
            callback.onWallpaperBlurWipeChanged(Appearance.BLUR_WIPE_HIDE, fadeEased);
        } else if (launchEntranceAnim && (pendingLaunchEntrance || launchEntranceProgress < 1f)) {
            float p = pendingLaunchEntrance ? 0f : launchEntranceProgress;
            float eased = ENTRANCE_EASE_OUT.getInterpolation(p);
            callback.onLaunchTransitionChanged(eased, launchSlideDistancePx * (1f - eased));
            callback.onWallpaperBlurWipeChanged(Appearance.BLUR_WIPE_SHOW, eased);
        } else {
            callback.onLaunchTransitionChanged(1f, 0f);
            callback.onWallpaperBlurWipeChanged(Appearance.BLUR_WIPE_NONE, 1f);
        }
    }

    private int resolveDefaultAdapterPos(int count) {
        int currentPos = -1;
        int previousPos = -1;
        for (int i = 0; i < count; i++) {
            Object pojo = adapter.getItem(i).getPojo();
            if (pojo instanceof AppPojo) {
                int rank = ((AppPojo) pojo).recentTaskRank;
                if (rank == 0 && currentPos < 0) {
                    currentPos = i;
                } else if (rank == 1 && previousPos < 0) {
                    previousPos = i;
                }
            }
        }
        if (focusCurrentApp) {
            return currentPos >= 0 ? currentPos : Math.max(0, count - 1);
        }
        if (previousPos >= 0) {
            return previousPos;
        }
        if (currentPos >= 0) {
            return currentPos;
        }
        return Math.max(0, count - 2);
    }

    private void rebuildSectionGroups() {
        sectionBoundaryVisuals.clear();
        int count = getItemCount();
        if (!ramHistorySort || count <= 1 || adapter == null) {
            visualGroups = new int[0];
            return;
        }
        if (visualGroups.length != count) {
            visualGroups = new int[count];
        }
        int prevGroup = -1;
        for (int v = 0; v < count; v++) {
            int aPos = visualToAdapterPos(v);
            int group = 2;
            if (aPos >= 0) {
                Object pojo = adapter.getItem(aPos).getPojo();
                if (pojo instanceof AppPojo) {
                    AppPojo app = (AppPojo) pojo;
                    if (app.isTopHistory) {
                        group = 1;
                    } else if (app.rssKb > 0L) {
                        group = 0;
                    } else {
                        group = 2;
                    }
                }
            }
            visualGroups[v] = group;
            if (v > 0 && group != prevGroup) {
                sectionBoundaryVisuals.add(v);
            }
            prevGroup = group;
        }
    }

    public void refreshAllBoundItems() {
        boolean wantLight = thumbnailsSuppressed || deferHeavyVisuals;
        rebindBanner();
        for (int i = 0; i < boundUnfocusedViews.size(); i++) {
            int visualIdx = boundUnfocusedViews.keyAt(i);
            View v = boundUnfocusedViews.valueAt(i);
            int adapterPos = visualToAdapterPos(visualIdx);
            if (adapterPos >= 0 && adapterPos < getItemCount()) {
                Result<?> item = adapter.getItem(adapterPos);
                if (isUnfocusedBannerView(v) && item instanceof AppResult) {
                    AppResult appResult = (AppResult) item;
                    Bitmap cachedSnapshot = deferHeavyVisuals ? null : getResolvedUnfocusedSnapshot(appResult);
                    appResult.displayUnfocusedBanner(getContext(), v, cachedSnapshot, greyscaleSnapshots, wantLight);
                } else if (item instanceof AppResult) {
                    ((AppResult) item).display(getContext(), v, this, wantLight);
                } else {
                    item.display(getContext(), v, this);
                }
            }
        }
        layoutCarousel();
    }

    public void dismissAll() {
        if (animatingClearAll || animatingSingleDismiss || launchExitActive || openSesameActive
                || adapter == null || callback == null || adapter.getCount() == 0) {
            return;
        }
        deferHeavyVisuals = false;
        scrollController.stopMotion();
        removeCallbacks(deferredVisualsRunnable);
        removeCallbacks(longPressRunnable);
        cancelAnimator(horizontalAnimator);
        cancelAnimator(grabAnimator);
        cancelAnimator(launchEntranceAnimator);
        dragMode = DragMode.NONE;
        grabbedVisualIndex = -1;
        grabScale = 1f;
        horizontalSwipePx = 0f;
        contextMenuProgress = 0f;
        dismissingVisualIndex = -1;
        dismissingDx = 0f;
        updateContextMenuVisibilityAndLayout();
        pendingLaunchEntrance = false;
        launchEntranceProgress = 1f;
        notifyLaunchTransition();
        int count = adapter.getCount();
        final List<Result<?>> toDismiss = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            Result<?> r = adapter.getItem(i);
            if (callback.includeInClearAll(r)) {
                toDismiss.add(r);
            }
        }
        if (toDismiss.isEmpty()) {
            return;
        }

        final Set<Result<?>> toDismissSet = new HashSet<>(toDismiss);
        clearAllDismissRanks.clear();
        int dismissRank = 0;
        for (int v = count - 1; v >= 0; v--) {
            int adapterPos = visualToAdapterPos(v);
            Result<?> item = adapter.getItem(adapterPos);
            if (!toDismissSet.contains(item)) {
                continue;
            }
            View child = (selectedBanner && !hasCalculatedBannerSize() && adapterPos == selectedAdapterPos)
                    ? bannerView : boundUnfocusedViews.get(v);
            if (child != null && child.getParent() == this && child.getVisibility() == View.VISIBLE) {
                clearAllDismissRanks.put(v, dismissRank++);
            }
        }

        if (clearAllDismissRanks.size() == 0) {
            finishClearAllDismiss(toDismiss, toDismissSet);
            return;
        }

        animatingClearAll = true;
        clearAllProgress = 0f;
        clearAllTotalDurationMs = CLEAR_ALL_SLIDE_DURATION_MS
                + (long) Math.max(0, clearAllDismissRanks.size() - 1) * CLEAR_ALL_STAGGER_MS;
        cancelAnimator(clearAllAnimator);
        clearAllAnimator = ValueAnimator.ofFloat(0f, 1f);
        clearAllAnimator.setDuration(clearAllTotalDurationMs);
        clearAllAnimator.setInterpolator(LINEAR);
        clearAllAnimator.addUpdateListener(anim -> {
            clearAllProgress = (float) anim.getAnimatedValue();
            layoutCarousel();
        });
        clearAllAnimator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                animatingClearAll = false;
                clearAllProgress = 1f;
                clearAllDismissRanks.clear();
                finishClearAllDismiss(toDismiss, toDismissSet);
            }
        });
        clearAllAnimator.start();
    }

    private void finishClearAllDismiss(List<Result<?>> toDismiss, Set<Result<?>> toDismissSet) {
        captureReflowStarts(-1, toDismissSet);
        Result<?> currentSel = (selectedAdapterPos >= 0 && selectedAdapterPos < getItemCount())
                ? adapter.getItem(selectedAdapterPos) : null;
        if (currentSel != null && toDismissSet.contains(currentSel) && !isPlainListMode()) {
            int curVis = adapterToVisualPos(selectedAdapterPos);
            int count = getItemCount();
            String replacementId = null;
            for (int offset = 1; offset < count; offset++) {
                int up = curVis - offset;
                if (up >= 0) {
                    Result<?> r = adapter.getItem(visualToAdapterPos(up));
                    if (!toDismissSet.contains(r)) {
                        replacementId = r.getPojoId();
                        break;
                    }
                }
                int down = curVis + offset;
                if (down < count) {
                    Result<?> r = adapter.getItem(visualToAdapterPos(down));
                    if (!toDismissSet.contains(r)) {
                        replacementId = r.getPojoId();
                        break;
                    }
                }
            }
            selectedPojoId = replacementId;
        }
        pendingDismissReplacementPojoId = null;
        pendingReflowAfterDismiss = !reflowStarts.isEmpty();
        for (int i = 0; i < toDismiss.size(); i++) {
            Result<?> r = toDismiss.get(i);
            if (r.getPojo() instanceof AppPojo) {
                TaskSnapshotCache.invalidate(((AppPojo) r.getPojo()).taskId);
            }
        }
        if (callback != null) {
            callback.onDismissed(toDismiss);
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = getDefaultSize(getSuggestedMinimumWidth(), widthMeasureSpec);
        int height = getDefaultSize(getSuggestedMinimumHeight(), heightMeasureSpec);
        setMeasuredDimension(width, height);

        if (contextMenuLayer != null && contextMenuLayer.getVisibility() != GONE) {
            int wSpec = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY);
            int hSpec = MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY);
            contextMenuLayer.measure(wSpec, hSpec);
        }
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        inLayout = true;
        try {
            layoutCarousel();
        } finally {
            inLayout = false;
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && h > 0) {
            layoutCarousel();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        pendingNotTouchedAction = null;
        scrollController.reset();
        frameSlotCount = 0;
        pendingReflowAfterDismiss = false;
        pendingDismissReplacementPojoId = null;
        reflowStarts.clear();
        reflowProgress = 1f;
        deferHeavyVisuals = false;
        removeCallbacks(stabilizeThumbnailsRunnable);
        removeCallbacks(deferredVisualsRunnable);
        removeCallbacks(longPressRunnable);
        removeCallbacks(hideScrollbarRunnable);
        cancelAnimator(grabAnimator);
        cancelAnimator(horizontalAnimator);
        cancelAnimator(dismissAnimator);
        cancelAnimator(clearAllAnimator);
        cancelAnimator(shrinkAnimator);
        cancelAnimator(reflowAnimator);
        cancelAnimator(scrollbarAnimator);
        cancelAnimator(scrollbarVisibilityAnimator);
        cancelAnimator(openSesameAnimator);
        cancelAnimator(launchEntranceAnimator);
        launchExitEndAction = null;
        cancelAnimator(launchExitAnimator);
        launchExitActive = false;
        launchExitProgress = 0f;
        animatingClearAll = false;
        clearAllProgress = 0f;
        clearAllDismissRanks.clear();
        launchEntranceProgress = 1f;
        notifyLaunchTransition();
        inFlightSnapshots.clear();
        releaseTransientMemory();
        recycleVelocityTracker();
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        if (animatingClearAll || animatingSingleDismiss || openSesameActive || launchExitActive || getItemCount() == 0) {
            return true;
        }
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
            if (isContextMenuOpen() && isTouchInsideContextMenu(ev.getX(), ev.getY())) {
                return false;
            }
            return true;
        }
        return dragMode != DragMode.NONE;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (animatingClearAll || animatingSingleDismiss || openSesameActive || launchExitActive || getItemCount() == 0) {
            return false;
        }

        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                handleActionDown(event);
                return true;

            case MotionEvent.ACTION_MOVE:
                handleActionMove(event);
                return true;

            case MotionEvent.ACTION_UP:
                handleActionUp(event);
                return true;

            case MotionEvent.ACTION_CANCEL:
                handleActionCancel();
                return true;

            default:
                return super.onTouchEvent(event);
        }
    }

    private void handleActionDown(MotionEvent event) {
        scrollController.beginDrag();
        removeCallbacks(stabilizeThumbnailsRunnable);
        removeCallbacks(longPressRunnable);
        cancelAnimator(horizontalAnimator);
        cancelAnimator(reflowAnimator);
        reflowStarts.clear();
        reflowProgress = 1f;
        if (!animatingSingleDismiss) {
            cancelAnimator(dismissAnimator);
            dismissingVisualIndex = -1;
            dismissingDx = 0f;
        }

        downX = event.getX();
        downY = event.getY();
        lastY = downY;
        dragMode = DragMode.NONE;
        longPressTriggered = false;
        dismissHapticFired = false;
        suppressContextMenuOnHorizontalSnap = false;
        thumbnailsSuppressed = false;
        swipeStartX = downX;
        swipeStartOffsetPx = horizontalSwipePx;

        recycleVelocityTracker();
        velocityTracker = VelocityTracker.obtain();
        velocityTracker.addMovement(event);

        downVisualIndex = hitTestVisualIndex(downX, downY);
        if (showScrollbar && getMaxScrollItems() > 0.01f
                && downX >= (getWidth() - scrollbarHitWidthPx) && !isContextMenuOpen()) {
            dragMode = DragMode.SCROLLBAR_DRAG;
            if (callback != null) {
                callback.onUserInteracted();
            }
            setScrollbarEngaged(true);
            scrubToScrollbarY(downY, false);
            return;
        }
        if (!isContextMenuOpen() && downVisualIndex >= 0) {
            setGrabbedVisual(downVisualIndex, true);
            postDelayed(longPressRunnable, longPressTimeoutMs);
        }
    }

    private void handleActionMove(MotionEvent event) {
        if (velocityTracker != null) {
            velocityTracker.addMovement(event);
        }
        float x = event.getX();
        float y = event.getY();
        if (dragMode == DragMode.SCROLLBAR_DRAG) {
            scrubToScrollbarY(y, true);
            lastY = y;
            return;
        }
        float dx = x - downX;
        float dy = y - downY;

        if (longPressTriggered) {
            return;
        }

        if (dragMode == DragMode.NONE) {
            if (Math.abs(dy) > touchSlop && Math.abs(dy) >= Math.abs(dx)) {
                removeCallbacks(longPressRunnable);
                setGrabbedVisual(grabbedVisualIndex, false);
                if (isContextMenuOpen() || Math.abs(horizontalSwipePx) > 0.5f) {
                    animateHorizontalTo(0f);
                }
                dragMode = DragMode.SCROLL_VERTICAL;
                setScrollbarEngaged(true);
                showScrollbarTemporarily(true);
                if (callback != null) {
                    callback.onUserInteracted();
                }
            } else if (Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy) * 1.15f) {
                if (dx < 0f && !curvedContextMenu && !isContextMenuOpen()) {
                    lastY = y;
                    return;
                }
                removeCallbacks(longPressRunnable);
                swipeStartX = downX + (dx >= 0f ? touchSlop : -touchSlop);
                swipeStartOffsetPx = horizontalSwipePx;
                if (dx < 0f) {
                    if (!isContextMenuOpen() && downVisualIndex >= 0) {
                        int targetAdapterPos = visualToAdapterPos(downVisualIndex);
                        if (targetAdapterPos >= 0 && targetAdapterPos != selectedAdapterPos) {
                            selectAdapterPosition(targetAdapterPos, selectedBanner);
                        }
                    }
                    setGrabbedVisual(downVisualIndex >= 0 ? downVisualIndex : adapterToVisualPos(selectedAdapterPos), true);
                    dragMode = DragMode.SWIPE_CONTEXT;
                    dismissScrollbarForContext();
                } else if (isContextMenuOpen()) {
                    setGrabbedVisual(adapterToVisualPos(selectedAdapterPos), true);
                    dragMode = DragMode.SWIPE_CONTEXT;
                } else {
                    if (downVisualIndex >= 0) {
                        setGrabbedVisual(downVisualIndex, true);
                        int targetAdapterPos = visualToAdapterPos(downVisualIndex);
                        if (targetAdapterPos >= 0 && callback != null
                                && callback.canDismiss(adapter.getItem(targetAdapterPos))) {
                            dismissingVisualIndex = downVisualIndex;
                        }
                    } else {
                        setGrabbedVisual(grabbedVisualIndex, false);
                    }
                    dragMode = DragMode.SWIPE_DISMISS;
                }
                if (callback != null) {
                    callback.onUserInteracted();
                }
            }
        }

        if (dragMode == DragMode.SCROLL_VERTICAL) {
            float stepDy = y - lastY;
            float pxPerItem = getSlotStepPx();
            float deltaItems = -stepDy / Math.max(1f, pxPerItem);
            scrollController.dragBy(deltaItems, stepDy);
        } else if (dragMode == DragMode.SWIPE_CONTEXT || dragMode == DragMode.SWIPE_DISMISS) {
            float rawSwipe = swipeStartOffsetPx + (x - swipeStartX);
            horizontalSwipePx = rawSwipe;
            if (dragMode == DragMode.SWIPE_CONTEXT) {
                contextMenuProgress = clamp(-horizontalSwipePx / Math.max(1f, contextShiftPx), 0f, 1f);
            } else {
                contextMenuProgress = 0f;
            }
            if (dragMode == DragMode.SWIPE_DISMISS && dismissingVisualIndex >= 0) {
                dismissingDx = Math.max(0f, rawSwipe);
                boolean over = dismissingDx > getWidth() * DISMISS_THRESHOLD_RATIO;
                if (over != dismissHapticFired) {
                    dismissHapticFired = over;
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                }
            }
            updateContextMenuVisibilityAndLayout();
            layoutCarousel();
        }

        lastY = y;
    }

    private void handleActionUp(MotionEvent event) {
        removeCallbacks(longPressRunnable);
        setGrabbedVisual(grabbedVisualIndex, false);

        if (longPressTriggered) {
            resetTouchState();
            return;
        }

        float vx = 0f;
        float vy = 0f;
        if (velocityTracker != null) {
            velocityTracker.addMovement(event);
            velocityTracker.computeCurrentVelocity(1000, maxFlingVelocity);
            vx = velocityTracker.getXVelocity();
            vy = velocityTracker.getYVelocity();
        }

        boolean snapScroll = isSnapScrollEnabled();
        if (dragMode == DragMode.SCROLLBAR_DRAG) {
            setScrollbarEngaged(false);
            scrollController.finishScrollbarDrag();
        } else if (dragMode == DragMode.NONE) {
            if (isContextMenuOpen()) {
                animateHorizontalTo(0f);
            } else if (downVisualIndex >= 0) {
                int tappedAdapterPos = visualToAdapterPos(downVisualIndex);
                if (tappedAdapterPos >= 0 && tappedAdapterPos < getItemCount()) {
                    View tappedView = (selectedBanner && !hasCalculatedBannerSize() && tappedAdapterPos == selectedAdapterPos)
                            ? bannerView
                            : boundUnfocusedViews.get(downVisualIndex);
                    if (openSesame) {
                        startOpenSesameLaunch(adapter.getItem(tappedAdapterPos), tappedAdapterPos, tappedView);
                    } else {
                        if (selectedBanner) {
                            if (tappedAdapterPos == selectedAdapterPos) {
                                if (snapScroll) {
                                    scrollController.snapToNearest(false);
                                }
                            } else {
                                selectAdapterPosition(tappedAdapterPos, true);
                            }
                        }
                        if (callback != null) {
                            callback.onLaunchSelected(adapter.getItem(tappedAdapterPos), tappedView != null ? tappedView : bannerView);
                        }
                    }
                }
            } else if (snapScroll) {
                scrollController.snapToNearest(true);
            }
            scrollController.releaseSway();
            if (Math.abs(horizontalSwipePx) > 0.5f && !isContextMenuOpen()) {
                animateHorizontalTo(0f);
            }
        } else if (dragMode == DragMode.SCROLL_VERTICAL) {
            scrollController.finishDrag(vy, rawMinFlingVelocity, minFlingVelocity);
        } else if (dragMode == DragMode.SWIPE_CONTEXT) {
            boolean shouldOpen = horizontalSwipePx < -contextShiftPx * 0.35f || vx < -minFlingVelocity;
            if (swipeStartOffsetPx < -contextShiftPx * 0.5f
                    && (vx > minFlingVelocity || horizontalSwipePx > -contextShiftPx * 0.65f)) {
                shouldOpen = false;
            }
            if (shouldOpen) {
                bindContextButtons();
            }
            animateHorizontalTo(shouldOpen ? -contextShiftPx : 0f);
        } else if (dragMode == DragMode.SWIPE_DISMISS) {
            if (dismissingVisualIndex >= 0) {
                boolean shouldDismiss = dismissingDx > getWidth() * DISMISS_THRESHOLD_RATIO
                        || (vx > minFlingVelocity && dismissingDx > touchSlop * 2f);
                if (shouldDismiss) {
                    completeSingleDismiss(dismissingVisualIndex);
                    animateHorizontalTo(0f);
                } else {
                    animateHorizontalTo(0f);
                }
            } else {
                animateHorizontalTo(0f);
            }
        }

        resetTouchState();
    }

    private void handleActionCancel() {
        removeCallbacks(longPressRunnable);
        setGrabbedVisual(grabbedVisualIndex, false);
        if (dragMode == DragMode.SCROLLBAR_DRAG) {
            setScrollbarEngaged(false);
            scrollController.finishScrollbarDrag();
        } else if (dragMode == DragMode.SCROLL_VERTICAL) {
            scrollController.finishDrag(0f, rawMinFlingVelocity, minFlingVelocity);
        } else if (dragMode == DragMode.SWIPE_CONTEXT) {
            boolean shouldOpen = horizontalSwipePx < -contextShiftPx * 0.5f;
            if (shouldOpen) {
                bindContextButtons();
            }
            animateHorizontalTo(shouldOpen ? -contextShiftPx : 0f);
        } else if (dragMode == DragMode.SWIPE_DISMISS) {
            animateHorizontalTo(0f);
        } else {
            scrollController.releaseSway();
        }
        resetTouchState();
    }

    private void resetTouchState() {
        dragMode = DragMode.NONE;
        downVisualIndex = -1;
        longPressTriggered = false;
        recycleVelocityTracker();
        flushPendingNotTouchedAction();
    }

    public void runWhenNotTouched(@NonNull Runnable action) {
        if (dragMode == DragMode.NONE && !grabbed && !isAnimating()) {
            action.run();
        } else {
            pendingNotTouchedAction = action;
        }
    }

    public void cancelRunWhenNotTouched() {
        pendingNotTouchedAction = null;
    }

    private void flushPendingNotTouchedAction() {
        if (pendingNotTouchedAction != null && dragMode == DragMode.NONE && !grabbed && !isAnimating()) {
            Runnable action = pendingNotTouchedAction;
            pendingNotTouchedAction = null;
            post(action);
        }
    }

    private void recycleVelocityTracker() {
        if (velocityTracker != null) {
            velocityTracker.recycle();
            velocityTracker = null;
        }
    }

    public void selectAdapterPosition(int adapterPos, boolean animate) {
        int count = getItemCount();
        if (adapterPos < 0 || adapterPos >= count) {
            return;
        }
        int targetVisual = adapterToVisualPos(adapterPos);
        if (adapterPos == selectedAdapterPos) {
            if (animate) {
                scrollController.animateTo(targetVisual, true, false);
            }
            return;
        }

        int previousPos = selectedAdapterPos;
        selectedAdapterPos = adapterPos;
        bannerBoundAdapterPos = -1;
        selectedPojoId = adapter.getItem(adapterPos).getPojoId();

        if (animate) {
            startTransitionAnimations(previousPos);
            layoutCarousel();
            scrollController.animateTo(targetVisual, true, false);
        } else {
            scrollController.setImmediate(targetVisual);
            layoutCarousel();
        }

        if (isContextMenuOpen()) {
            bindContextButtons();
        }
        if (!thumbnailsSuppressed) {
            requestSnapshotsAroundSelection(!animate);
        }
    }

    private void updateAutoSelectionFromScroll(boolean playHaptic) {
        if (isPlainListMode()) {
            return;
        }
        int count = getItemCount();
        if (count == 0) {
            return;
        }
        int centerVisual = Math.round(clamp(scrollController.getPosition(), 0f, count - 1));
        int centerAdapterPos = visualToAdapterPos(centerVisual);
        if (centerAdapterPos >= 0 && centerAdapterPos != selectedAdapterPos) {
            int previousPos = selectedAdapterPos;
            selectedAdapterPos = centerAdapterPos;
            bannerBoundAdapterPos = -1;
            selectedPojoId = adapter.getItem(centerAdapterPos).getPojoId();
            if (playHaptic && isSnapScrollEnabled()) {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            }
            startTransitionAnimations(previousPos);
            if (isContextMenuOpen()) {
                bindContextButtons();
            }
            if (selectedBanner && !thumbnailsSuppressed) {
                requestSnapshotsAroundSelection(false);
            }
        }
    }

    private void startTransitionAnimations(int previousAdapterPos) {
        if (!carouselDepthEffects || !selectedBanner || hasCalculatedBannerSize()) {
            shrinkingAdapterPos = -1;
            shrinkProgress = 1f;
            return;
        }
        if (previousAdapterPos >= 0 && previousAdapterPos != selectedAdapterPos) {
            shrinkingAdapterPos = previousAdapterPos;
            cancelAnimator(shrinkAnimator);
            shrinkProgress = 0f;
            shrinkAnimator = ValueAnimator.ofFloat(0f, 1f);
            boolean snapScroll = isSnapScrollEnabled();
            shrinkAnimator.setDuration(snapScroll ? 165L : 190L);
            shrinkAnimator.setInterpolator(snapScroll ? DECELERATE : FAST_OUT_SLOW_IN);
            shrinkAnimator.addUpdateListener(anim -> {
                shrinkProgress = (float) anim.getAnimatedValue();
                layoutCarousel();
            });
            shrinkAnimator.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    shrinkingAdapterPos = -1;
                    shrinkProgress = 1f;
                    layoutCarousel();
                }
            });
            shrinkAnimator.start();
        }
    }

    private void scheduleThumbnailStabilize() {
        removeCallbacks(stabilizeThumbnailsRunnable);
        postDelayed(stabilizeThumbnailsRunnable, THUMBNAIL_STABILIZE_DELAY_MS);
    }

    private void onWheelStabilized() {
        removeCallbacks(stabilizeThumbnailsRunnable);
        thumbnailsSuppressed = false;
        setScrollbarEngaged(false);
        showScrollbarTemporarily(false);
        if (getItemCount() > 0 && selectedBanner && selectedAdapterPos >= 0) {
            if (bannerBoundLightweight) {
                rebindBanner();
            }
            if (hasMoreBanners()) {
                for (int i = 0; i < boundUnfocusedViews.size(); i++) {
                    View uv = boundUnfocusedViews.valueAt(i);
                    if (isUnfocusedBannerView(uv)) {
                        int aPos = visualToAdapterPos(boundUnfocusedViews.keyAt(i));
                        if (aPos >= 0 && aPos < getItemCount()) {
                            Result<?> r = adapter.getItem(aPos);
                            if (r instanceof AppResult) {
                                AppResult appResult = (AppResult) r;
                                Bitmap cached = getResolvedUnfocusedSnapshot(appResult);
                                appResult.displayUnfocusedBanner(getContext(), uv, cached, greyscaleSnapshots, false);
                                if (cached == null && !(clearDeadThumbnails && appResult.getPojo().rssKb <= 0L)) {
                                    requestSnapshotForAdapterPos(aPos, false, false);
                                }
                            }
                        }
                    }
                }
            }
            requestSnapshotsAroundSelection(true);
            layoutCarousel();
        }
    }

    private void setGrabbedVisual(int visualIdx, final boolean nextGrabbed) {
        if (!carouselDepthEffects) {
            cancelAnimator(grabAnimator);
            grabbed = false;
            grabbedVisualIndex = -1;
            grabScale = 1f;
            return;
        }
        if (nextGrabbed) {
            if (visualIdx < 0) {
                return;
            }
            if (grabbed && grabbedVisualIndex == visualIdx) {
                return;
            }
            grabbed = true;
            grabbedVisualIndex = visualIdx;
        } else {
            if (!grabbed) {
                return;
            }
            grabbed = false;
        }
        cancelAnimator(grabAnimator);
        grabAnimator = ValueAnimator.ofFloat(grabScale, nextGrabbed ? GRAB_SCALE : 1.0f);
        grabAnimator.setDuration(nextGrabbed ? 90 : 170);
        grabAnimator.setInterpolator(nextGrabbed ? DECELERATE : (tiltSwayOvershoot ? OVERSHOOT : DECELERATE));
        grabAnimator.addUpdateListener(anim -> {
            grabScale = (float) anim.getAnimatedValue();
            layoutCarousel();
        });
        grabAnimator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (!grabbed) {
                    grabbedVisualIndex = -1;
                    grabScale = 1f;
                }
                flushPendingNotTouchedAction();
            }
        });
        grabAnimator.start();
    }

    private void animateContextMenu(boolean open) {
        if (open) {
            bindContextButtons();
            dismissScrollbarForContext();
        }
        animateHorizontalTo(open ? -contextShiftPx : 0f);
    }

    private void animateHorizontalTo(final float targetPx) {
        cancelAnimator(horizontalAnimator);
        suppressContextMenuOnHorizontalSnap = (targetPx == 0f && horizontalSwipePx >= 0f);
        horizontalAnimator = ValueAnimator.ofFloat(horizontalSwipePx, targetPx);
        horizontalAnimator.setDuration(195);
        horizontalAnimator.setInterpolator(tiltSwayOvershoot ? ELASTIC_SNAP : FAST_OUT_SLOW_IN);
        horizontalAnimator.addUpdateListener(anim -> {
            horizontalSwipePx = (float) anim.getAnimatedValue();
            contextMenuProgress = suppressContextMenuOnHorizontalSnap
                    ? 0f
                    : clamp(-horizontalSwipePx / Math.max(1f, contextShiftPx), 0f, 1f);
            if (!animatingSingleDismiss && dismissingVisualIndex >= 0) {
                dismissingDx = Math.max(0f, horizontalSwipePx);
            }
            updateContextMenuVisibilityAndLayout();
            layoutCarousel();
        });
        horizontalAnimator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                suppressContextMenuOnHorizontalSnap = false;
                horizontalSwipePx = targetPx;
                contextMenuProgress = clamp(-horizontalSwipePx / Math.max(1f, contextShiftPx), 0f, 1f);
                if (!animatingSingleDismiss) {
                    dismissingVisualIndex = -1;
                    dismissingDx = 0f;
                }
                updateContextMenuVisibilityAndLayout();
                layoutCarousel();
            }
        });
        horizontalAnimator.start();
    }

    private void completeSingleDismiss(final int visualIndex) {
        final int adapterPos = visualToAdapterPos(visualIndex);
        int count = getItemCount();
        if (adapterPos < 0 || adapterPos >= count) {
            dismissingVisualIndex = -1;
            dismissingDx = 0f;
            return;
        }
        final Result<?> dismissedResult = adapter.getItem(adapterPos);
        if (adapterPos == selectedAdapterPos && count > 1) {
            int nextVisual = (visualIndex + 1 < count) ? (visualIndex + 1) : (visualIndex - 1);
            int nextIdx = visualToAdapterPos(nextVisual);
            pendingDismissReplacementPojoId = nextIdx >= 0 ? adapter.getItem(nextIdx).getPojoId() : null;
        } else {
            pendingDismissReplacementPojoId = null;
        }
        animatingSingleDismiss = true;
        cancelAnimator(dismissAnimator);
        float targetX = Math.max(getWidth(), 800);
        dismissAnimator = ValueAnimator.ofFloat(dismissingDx, targetX);
        dismissAnimator.setDuration(170);
        dismissAnimator.setInterpolator(ACCELERATE);
        dismissAnimator.addUpdateListener(anim -> {
            dismissingDx = (float) anim.getAnimatedValue();
            layoutCarousel();
        });
        dismissAnimator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                animatingSingleDismiss = false;
                captureReflowStarts(visualIndex, null);
                if (pendingDismissReplacementPojoId != null) {
                    selectedPojoId = pendingDismissReplacementPojoId;
                    pendingDismissReplacementPojoId = null;
                }
                pendingReflowAfterDismiss = true;
                dismissingVisualIndex = -1;
                dismissingDx = 0f;
                if (dismissedResult.getPojo() instanceof AppPojo) {
                    TaskSnapshotCache.invalidate(((AppPojo) dismissedResult.getPojo()).taskId);
                }
                List<Result<?>> list = new ArrayList<>(1);
                list.add(dismissedResult);
                if (callback != null) {
                    callback.onDismissed(list);
                }
            }
        });
        dismissAnimator.start();
    }

    private void captureReflowStarts(int dismissedVisualIdx, @Nullable Set<Result<?>> excludedResults) {
        reflowStarts.clear();
        int width = getWidth();
        int height = getHeight();
        int count = getItemCount();
        if (width <= 0 || height <= 0 || count == 0) {
            return;
        }
        boolean plainList = isPlainListMode();
        float scrollPos = scrollController.getPosition();
        computeFrameSlots(count, height, scrollPos);
        float focalY = height * 0.52f;
        float arcRadius = Math.max(height * 0.95f, DrawableUtils.dpToPx(getContext(), 520f));
        int selectedVisualIdx = selectedBanner ? adapterToVisualPos(selectedAdapterPos) : -1;
        int unfocusedLeftMargin = (carouselArc || selectedBanner) ? horizontalMarginPx : 0;

        boolean calcSize = hasCalculatedBannerSize();
        for (int v = 0; v < count; v++) {
            if (dismissedVisualIdx >= 0 && v == dismissedVisualIdx) {
                continue;
            }
            int adapterPos = visualToAdapterPos(v);
            if (adapterPos < 0) {
                continue;
            }
            Result<?> item = adapter.getItem(adapterPos);
            if (excludedResults != null && excludedResults.contains(item)) {
                continue;
            }
            String pojoId = item.getPojoId();
            View child = (selectedBanner && !calcSize && v == selectedVisualIdx) ? bannerView : boundUnfocusedViews.get(v);
            if (child != null && child.getParent() == this && child.getVisibility() == View.VISIBLE) {
                float centerY = child.getTop() + child.getTranslationY() + child.getHeight() * 0.5f;
                float screenLeft = child.getLeft() + child.getTranslationX();
                float visualHeight = child.getHeight() * child.getScaleY();
                reflowStarts.put(pojoId, new ReflowStart(centerY, screenLeft, visualHeight, child.getAlpha()));
            } else if (plainList) {
                reflowStarts.put(pojoId, new ReflowStart(frameCenterY[v], 0f, unfocusedHeightPx, 1f));
            } else {
                float centerY = frameCenterY[v];
                float dy = centerY - focalY;
                float normDist = Math.min(1.4f, Math.abs(dy) / Math.max(1f, height * 0.48f));
                float arcOffset = 0f;
                if (carouselArc) {
                    double underSqrt = Math.max(0.0, (double) arcRadius * arcRadius - (double) dy * dy);
                    arcOffset = (float) (arcRadius - Math.sqrt(underSqrt)) * 1.65f;
                    arcOffset = Math.min(arcOffset, width * 0.36f);
                }
                boolean isSel = selectedBanner && !calcSize && (v == selectedVisualIdx);
                float scale = isSel ? 1f
                        : (carouselDepthEffects
                            ? (calcSize ? Math.max(0.78f, 1.0f - normDist * 0.20f) : Math.max(0.78f, 0.95f - normDist * 0.14f))
                            : 1f);
                float left = isSel ? bannerHorizontalMarginPx : unfocusedLeftMargin + arcOffset;
                float h = frameSlotHeight[v] * scale;
                float alpha = isSel ? 1f : (carouselDepthEffects ? Math.max(0.55f, 1.0f - normDist * 0.28f) : 1f);
                reflowStarts.put(pojoId, new ReflowStart(centerY, left, h, alpha));
            }
        }
    }

    private void startReflowAnimation() {
        cancelAnimator(reflowAnimator);
        reflowProgress = 0f;
        reflowAnimator = ValueAnimator.ofFloat(0f, 1f);
        reflowAnimator.setDuration(REFLOW_DURATION_MS);
        reflowAnimator.setInterpolator(FAST_OUT_SLOW_IN);
        reflowAnimator.addUpdateListener(anim -> {
            reflowProgress = (float) anim.getAnimatedValue();
            layoutCarousel();
        });
        reflowAnimator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                reflowProgress = 1f;
                reflowStarts.clear();
                layoutCarousel();
                flushPendingNotTouchedAction();
            }
        });
        reflowAnimator.start();
    }

    private void layoutCarousel() {
        int width = getWidth();
        int height = getHeight();
        int count = getItemCount();
        if (width <= 0 || height <= 0 || count == 0) {
            return;
        }

        boolean plainList = isPlainListMode();
        if (plainList && pendingPlainListInitialScroll) {
            scrollController.setImmediate(reverseOrder ? 0f : getPlainListMaxScrollItems(count, height));
            pendingPlainListInitialScroll = false;
        }
        boolean calculatedSizeMode = hasCalculatedBannerSize();
        if ((!selectedBanner || calculatedSizeMode) && !openSesameActive && bannerView != null && bannerView.getVisibility() != View.GONE) {
            bannerView.setVisibility(View.GONE);
        }

        float sesameFadeOut = openSesameActive ? (1f - clamp(openSesameProgress * 1.8f, 0f, 1f)) : 1f;
        if (openSesameActive && sesameFadeOut <= 0f) {
            if (!sesameUnfocusedHidden) {
                for (int i = 0; i < boundUnfocusedViews.size(); i++) {
                    View uv = boundUnfocusedViews.valueAt(i);
                    if (uv != null) {
                        uv.setAlpha(0f);
                        uv.setVisibility(View.INVISIBLE);
                    }
                }
                sesameUnfocusedHidden = true;
            }
            applyOpenSesameLayout(width);
            invalidateViewport();
            return;
        }

        float scrollPos = scrollController.getPosition();
        float scrollSwayPx = scrollController.getSwayPx();
        computeFrameSlots(count, height, scrollPos);

        int unfocusedLeftMargin = (carouselArc || selectedBanner) ? horizontalMarginPx : 0;
        int unfocusedWidth = Math.max(1, width - 2 * unfocusedLeftMargin);
        int bannerWidth = Math.max(1, width - 2 * bannerHorizontalMarginPx);
        float focalY = height * 0.52f;
        float arcRadius = Math.max(height * 0.95f, DrawableUtils.dpToPx(getContext(), 520f));
        int selectedVisualIdx = selectedBanner ? adapterToVisualPos(selectedAdapterPos) : -1;
        boolean bannerGrabbed = (carouselDepthEffects && selectedVisualIdx >= 0 && grabbedVisualIndex == selectedVisualIdx);
        float bannerGrabScale = bannerGrabbed ? grabScale : 1f;
        boolean reflowActive = reflowProgress < 1f && !reflowStarts.isEmpty();

        int shrinkingVisualIdx = (carouselDepthEffects && selectedBanner && !calculatedSizeMode) ? adapterToVisualPos(shrinkingAdapterPos) : -1;
        float cullMargin = calculatedSizeMode ? calculatedFullBannerHeightPx : (selectedBanner ? bannerHeightPx : unfocusedHeightPx);

        // Track off-screen views to detach & recycle cleanly
        for (int i = boundUnfocusedViews.size() - 1; i >= 0; i--) {
            int v = boundUnfocusedViews.keyAt(i);
            if (v < 0 || v >= count || (selectedBanner && !calculatedSizeMode && v == selectedVisualIdx)) {
                View stale = boundUnfocusedViews.valueAt(i);
                boundUnfocusedViews.removeAt(i);
                recycleUnfocusedView(stale);
                continue;
            }
            float centerY = frameCenterY[v];
            if (reflowActive) {
                ReflowStart start = reflowStarts.get(adapter.getItem(visualToAdapterPos(v)).getPojoId());
                if (start != null) {
                    centerY = start.centerY + (centerY - start.centerY) * reflowProgress;
                }
            }
            if (centerY < -cullMargin || centerY > height + cullMargin) {
                View stale = boundUnfocusedViews.valueAt(i);
                boundUnfocusedViews.removeAt(i);
                recycleUnfocusedView(stale);
            }
        }

        float selectedScreenCenterY = focalY;
        float horizontalRubberRange = Math.max(160f, width * 0.75f);
        boolean entranceActive = launchEntranceAnim && (pendingLaunchEntrance || launchEntranceProgress < 1f) && !openSesameActive;
        for (int v = 0; v < count; v++) {
            int adapterPos = visualToAdapterPos(v);
            float targetCenterY = frameCenterY[v];
            ReflowStart reflowStart = reflowActive ? reflowStarts.get(adapter.getItem(adapterPos).getPojoId()) : null;
            float centerY = reflowStart != null
                    ? reflowStart.centerY + (targetCenterY - reflowStart.centerY) * reflowProgress
                    : targetCenterY;

            boolean isSelected = selectedBanner && (v == selectedVisualIdx);
            if (isSelected) {
                selectedScreenCenterY = centerY;
                if (openSesameActive && !calculatedSizeMode) {
                    continue;
                }
            }
            if (centerY < -cullMargin || centerY > height + cullMargin) {
                if (isSelected && !calculatedSizeMode && bannerView != null) {
                    bannerView.setVisibility(View.INVISIBLE);
                }
                continue;
            }

            View child;
            int childLeft;
            int childWidth;
            int childHeight = frameSlotHeight[v];
            float adjFactor = frameAdjFactor[v];
            boolean useUnfocusedBanner = false;
            float distFromFocal = Math.abs(v - scrollPos);
            if (calculatedSizeMode) {
                useUnfocusedBanner = true;
                child = obtainAndBindUnfocused(v, adapterPos, true);
                childLeft = unfocusedLeftMargin;
                childWidth = unfocusedWidth;
            } else if (isSelected) {
                child = obtainAndBindBanner(adapterPos);
                child.setVisibility(View.VISIBLE);
                childLeft = bannerHorizontalMarginPx;
                childWidth = bannerWidth;
            } else {
                useUnfocusedBanner = adjFactor > 0.02f;
                child = obtainAndBindUnfocused(v, adapterPos, useUnfocusedBanner);
                childLeft = unfocusedLeftMargin;
                childWidth = unfocusedWidth;
            }

            layoutChildAt(child, childLeft, Math.round(centerY - childHeight * 0.5f), childWidth, childHeight);

            float dy = targetCenterY - focalY;
            float normDist = Math.min(1.4f, Math.abs(dy) / Math.max(1f, height * 0.48f));
            float arcOffset = 0f;
            if (!plainList && carouselArc) {
                double underSqrt = Math.max(0.0, (double) arcRadius * arcRadius - (double) dy * dy);
                arcOffset = (float) (arcRadius - Math.sqrt(underSqrt)) * 1.65f;
                arcOffset = Math.min(arcOffset, width * 0.36f);
            }

            boolean isDismissTarget = (v == dismissingVisualIndex);
            float dismissAlpha = isDismissTarget
                    ? Math.max(0f, 1f - dismissingDx / (Math.max(1f, width) * 0.8f))
                    : 1f;

            float clearAllDx = 0f;
            float clearAllAlpha = 1f;
            if (animatingClearAll) {
                int dismissRank = clearAllDismissRanks.get(v, -1);
                if (dismissRank >= 0) {
                    float elapsedMs = clearAllProgress * clearAllTotalDurationMs;
                    float localP = clamp((elapsedMs - dismissRank * CLEAR_ALL_STAGGER_MS) / (float) CLEAR_ALL_SLIDE_DURATION_MS, 0f, 1f);
                    float eased = ACCELERATE.getInterpolation(localP);
                    clearAllDx = Math.max(width, 800) * eased;
                    clearAllAlpha = Math.max(0f, 1f - clearAllDx / (Math.max(1f, width) * 0.8f));
                }
            }

            float horizTx;
            if (clearAllDx > 0f) {
                horizTx = clearAllDx;
            } else if (isDismissTarget && (animatingSingleDismiss || horizontalSwipePx > 0f)) {
                horizTx = dismissingDx;
            } else if (horizontalSwipePx < 0f && curvedContextMenu) {
                float leftPull;
                if (-horizontalSwipePx <= contextShiftPx) {
                    leftPull = horizontalSwipePx;
                } else {
                    float over = -horizontalSwipePx - contextShiftPx;
                    leftPull = -contextShiftPx - rubberBand(over, horizontalRubberRange);
                }
                if (isSelected) {
                    horizTx = leftPull;
                } else {
                    float contextFalloff = Math.max(0.30f, 1.0f - normDist * 0.50f);
                    horizTx = leftPull * 0.85f * contextFalloff;
                }
            } else if (horizontalSwipePx > 0f && tiltSwayOvershoot) {
                float rightPull;
                if (horizontalSwipePx <= contextShiftPx) {
                    rightPull = horizontalSwipePx;
                } else {
                    float over = horizontalSwipePx - contextShiftPx;
                    rightPull = contextShiftPx + rubberBand(over, horizontalRubberRange);
                }
                float swayScale = (dismissingVisualIndex >= 0) ? 0.65f : 0.85f;
                if (isSelected) {
                    horizTx = (dismissingVisualIndex >= 0) ? rightPull * 0.65f : rightPull;
                } else {
                    float falloff = Math.max(0.30f, 1.0f - normDist * 0.50f);
                    horizTx = rightPull * swayScale * falloff;
                }
            } else {
                horizTx = 0f;
            }

            float targetScale;
            float targetAlpha;
            float targetTx;
            float targetRotation;
            if (isSelected && !calculatedSizeMode) {
                float swayTx = tiltSwayOvershoot ? scrollSwayPx * 0.45f : 0f;
                targetScale = bannerGrabScale;
                targetAlpha = dismissAlpha * clearAllAlpha;
                targetTx = horizTx + swayTx;
                targetRotation = tiltSwayOvershoot ? clamp(scrollSwayPx * 0.06f, -1.2f, 1.2f) : 0f;
            } else if (calculatedSizeMode) {
                float scale = carouselDepthEffects ? Math.max(0.78f, 1.0f - normDist * 0.20f) : 1f;
                if (carouselDepthEffects && v == grabbedVisualIndex) {
                    scale *= grabScale;
                }
                float baseAlpha = carouselDepthEffects ? Math.max(0.55f, 1.0f - normDist * 0.28f) : 1f;
                float swayTx = tiltSwayOvershoot ? scrollSwayPx * (0.50f + Math.min(1f, normDist) * 0.45f) : 0f;
                targetScale = scale;
                targetAlpha = baseAlpha * dismissAlpha * clearAllAlpha * sesameFadeOut;
                targetTx = arcOffset + horizTx + swayTx;
                targetRotation = tiltSwayOvershoot ? clamp(scrollSwayPx * 0.07f, -1.4f, 1.4f) : 0f;
            } else {
                float scale = carouselDepthEffects ? Math.max(0.78f, 0.95f - normDist * 0.14f) : 1f;
                if (carouselDepthEffects && v == shrinkingVisualIdx && shrinkProgress < 1f) {
                    float shrinkBoost = isSnapScrollEnabled() ? 0.28f : 0.10f;
                    scale *= (1f + shrinkBoost * (1f - clamp(shrinkProgress, 0f, 1f)));
                }
                if (carouselDepthEffects && v == grabbedVisualIndex) {
                    scale *= grabScale;
                }
                float baseAlpha = carouselDepthEffects ? Math.max(0.55f, 1.0f - normDist * 0.28f) : 1f;
                float swayTx = tiltSwayOvershoot ? scrollSwayPx * (0.65f + normDist * 0.35f) : 0f;
                targetScale = scale;
                targetAlpha = baseAlpha * dismissAlpha * clearAllAlpha * sesameFadeOut;
                targetTx = arcOffset + horizTx + swayTx;
                targetRotation = tiltSwayOvershoot ? clamp(scrollSwayPx * 0.08f, -1.4f, 1.4f) : 0f;
            }

            float finalScale = targetScale;
            float finalAlpha = targetAlpha;
            float finalTx = targetTx;
            if (reflowStart != null) {
                float startScale = reflowStart.visualHeight / Math.max(1f, childHeight);
                finalScale = startScale + (targetScale - startScale) * reflowProgress;
                float targetScreenLeft = childLeft + targetTx;
                float renderScreenLeft = reflowStart.screenLeft + (targetScreenLeft - reflowStart.screenLeft) * reflowProgress;
                finalTx = renderScreenLeft - childLeft;
                finalAlpha = reflowStart.alpha + (targetAlpha - reflowStart.alpha) * reflowProgress;
            }
            if (launchExitActive) {
                float distSlots = getSpreadDistanceFromCenter(v, count, targetCenterY, height, plainList, selectedVisualIdx);
                float slideStagger = distSlots * 0.045f;
                float slideWindow = Math.max(0.50f, 1f - slideStagger);
                float slideRaw = clamp((launchExitProgress - slideStagger) / slideWindow, 0f, 1f);
                float slideEased = EXIT_EASE_IN.getInterpolation(slideRaw);
                float fadeRaw = clamp((launchExitProgress - slideStagger) / Math.max(0.45f, slideWindow * 0.90f), 0f, 1f);
                float fadeEased = FAST_OUT_SLOW_IN.getInterpolation(fadeRaw);
                finalAlpha *= (1f - fadeEased);
                finalTx += launchSlideDistancePx * slideEased;
            } else if (entranceActive) {
                float entProgress = pendingLaunchEntrance ? 0f : launchEntranceProgress;
                float distSlots = getSpreadDistanceFromCenter(v, count, targetCenterY, height, plainList, selectedVisualIdx);
                float slideStagger = distSlots * 0.055f;
                float slideWindow = Math.max(0.45f, 1f - slideStagger);
                float slideRaw = clamp((entProgress - slideStagger) / slideWindow, 0f, 1f);
                float slideEased = ENTRANCE_EASE_OUT.getInterpolation(slideRaw);
                float fadeDelay = slideStagger + distSlots * 0.028f;
                float fadeWindow = Math.max(0.45f, 1f - fadeDelay);
                float fadeRaw = clamp((entProgress - fadeDelay) / fadeWindow, 0f, 1f);
                float fadeEased = ENTRANCE_EASE_OUT.getInterpolation(fadeRaw);
                finalAlpha *= fadeEased;
                finalTx += launchSlideDistancePx * (1f - slideEased);
            }

            child.setPivotX(0f);
            child.setPivotY(childHeight * 0.5f);
            child.setScaleX(finalScale);
            child.setScaleY(finalScale);
            child.setAlpha(finalAlpha);
            child.setTranslationX(finalTx);
            child.setRotation(targetRotation);
            if (isSelected && !calculatedSizeMode) {
                AppResult.BannerViewHolder selHolder = AppResult.obtainBannerHolder(child, true);
                if (selHolder.outlineView != null) {
                    selHolder.outlineView.setAlpha(1f);
                }
                applyBannerThumbnailParallax(centerY - focalY, finalTx);
            } else if (useUnfocusedBanner) {
                float fallbackScale = 1f;
                if (calculatedSizeMode) {
                    float tComp = clamp(distFromFocal - 1f, 0f, 1f);
                    fallbackScale = 1f - tComp * tComp * (3f - 2f * tComp);
                }
                applyUnfocusedCollapseVisuals(child, adjFactor, fallbackScale);
                applyCardParallax(child, false, centerY - focalY, finalTx);
            }
        }

        if (openSesameActive) {
            applyOpenSesameLayout(width);
        }

        lastSelectedScreenCenterY = selectedScreenCenterY;
        if (!openSesameActive && contextMenuLayer.getVisibility() != View.GONE) {
            layoutChildFrame(contextMenuLayer, 0, 0, width, height);
            layoutContextMenuButtons(selectedScreenCenterY);
        }
        if (transparentViewport || (!openSesameActive && (showScrollbar || shouldShowSectionSeparators()))) {
            invalidate();
        }
    }

    private float getSpreadDistanceFromCenter(int visualIdx, int count, float targetCenterY, int height,
                                              boolean plainList, int selectedVisualIdx) {
        if (!plainList) {
            float centerSlot = selectedVisualIdx >= 0
                    ? selectedVisualIdx
                    : clamp(scrollController.getPosition(), 0f, Math.max(0, count - 1));
            return Math.min(5f, Math.abs(visualIdx - centerSlot));
        }
        float contentH = getPlainListContentHeight(count);
        float midScreenY = contentH <= height
                ? (reverseOrder ? contentH * 0.5f : height - contentH * 0.5f)
                : height * 0.5f;
        return Math.min(5f, Math.abs(targetCenterY - midScreenY) / Math.max(1f, unfocusedHeightPx));
    }

    private void updateContextMenuVisibilityAndLayout() {
        if (contextMenuProgress > 0.01f) {
            if (contextMenuLayer.getVisibility() != View.VISIBLE) {
                bindContextButtons();
                contextMenuLayer.setVisibility(View.VISIBLE);
                dismissScrollbarForContext();
                notifyContextMenuOpenChanged(true);
            }
        } else {
            if (contextMenuLayer.getVisibility() != View.GONE) {
                contextMenuLayer.setVisibility(View.GONE);
                invalidateViewport();
                notifyContextMenuOpenChanged(false);
            }
        }
    }

    private void notifyContextMenuOpenChanged(boolean open) {
        if (lastReportedContextMenuOpen != open) {
            lastReportedContextMenuOpen = open;
            if (callback != null) {
                callback.onContextMenuOpenChanged(open);
            }
        }
    }

    private void bindContextButtons() {
        AppResult app = getSelectedAppResult();
        visibleContextButtons.clear();

        if (app != null && !app.getPojo().isDisabled()) {
            btnInfo.setVisibility(View.VISIBLE);
            visibleContextButtons.add(btnInfo);
        } else {
            btnInfo.setVisibility(View.GONE);
        }

        if (app != null && app.canUninstall(getContext())) {
            btnUninstall.setVisibility(View.VISIBLE);
            visibleContextButtons.add(btnUninstall);
        } else {
            btnUninstall.setVisibility(View.GONE);
        }

        if (app != null && app.canKeepAlive()) {
            btnKeep.setVisibility(View.VISIBLE);
            updateKeepButtonVisual(app.isKept(getContext()));
            visibleContextButtons.add(btnKeep);
        } else {
            btnKeep.setVisibility(View.GONE);
        }

        if (app != null && !app.getPojo().isDisabled()) {
            btnSplit.setVisibility(View.VISIBLE);
            btnPopup.setVisibility(View.VISIBLE);
            visibleContextButtons.add(btnSplit);
            visibleContextButtons.add(btnPopup);
        } else {
            btnSplit.setVisibility(View.GONE);
            btnPopup.setVisibility(View.GONE);
        }

        btnBack.setVisibility(View.VISIBLE);
        visibleContextButtons.add(btnBack);
    }

    private void updateKeepButtonVisual(boolean kept) {
        if (kept) {
            btnKeep.setImageResource(R.drawable.ic_action_keep_filled);
            btnKeep.setColorFilter(0xFFFF5277);
            btnKeep.setContentDescription(getContext().getString(R.string.menu_keep_alive_off));
        } else {
            btnKeep.setImageResource(R.drawable.ic_action_keep_outline);
            btnKeep.clearColorFilter();
            btnKeep.setContentDescription(getContext().getString(R.string.menu_keep_alive));
        }
    }

    private void layoutContextMenuButtons(float selectedScreenCenterY) {
        if (contextMenuProgress <= 0.01f || visibleContextButtons.isEmpty()) {
            return;
        }
        int width = getWidth();
        int height = getHeight();
        if (width <= 0 || height <= 0) {
            return;
        }

        int m = visibleContextButtons.size();
        float totalSpan = (m - 1) * contextMenuStepPx;
        float halfSpan = totalSpan * 0.5f + contextMenuButtonSizePx * 0.5f;
        float minCenterY = halfSpan + DrawableUtils.dpToPx(getContext(), 12f);
        float maxCenterY = height - halfSpan - DrawableUtils.dpToPx(getContext(), 12f);
        float arcCenterY = clamp(selectedScreenCenterY, Math.min(minCenterY, height * 0.5f), Math.max(minCenterY, maxCenterY));

        float baseRightMargin = DrawableUtils.dpToPx(getContext(), 14f);
        float arcBowPx = DrawableUtils.dpToPx(getContext(), 16f);
        float halfDenom = Math.max(1f, (m - 1) * 0.5f);

        for (int i = 0; i < m; i++) {
            ImageButton btn = visibleContextButtons.get(i);
            float offsetIdx = i - (m - 1) * 0.5f;
            float norm = offsetIdx / halfDenom;
            float btnCenterY = arcCenterY + offsetIdx * contextMenuStepPx;
            float rightInset = baseRightMargin + arcBowPx * (norm * norm);
            int left = Math.round(width - rightInset - contextMenuButtonSizePx);
            int top = Math.round(btnCenterY - contextMenuButtonSizePx * 0.5f);

            layoutChildFrame(btn, left, top, contextMenuButtonSizePx, contextMenuButtonSizePx);

            float stagger = i * 0.045f;
            float localP = clamp((contextMenuProgress - stagger) / (1f - stagger), 0f, 1f);
            btn.setAlpha(localP);
            float scale = 0.65f + 0.35f * localP;
            btn.setScaleX(scale);
            btn.setScaleY(scale);
            btn.setTranslationX((1f - localP) * DrawableUtils.dpToPx(getContext(), 28f));
        }
    }

    private View obtainAndBindBanner(int adapterPos) {
        if (bannerView == null) {
            bannerView = LayoutInflater.from(getContext()).inflate(R.layout.item_app_banner, this, false);
            int idx = contextMenuLayer != null && contextMenuLayer.getParent() == this
                    ? Math.max(0, getChildCount() - 1) : -1;
            attachChild(bannerView, idx);
            bannerBoundAdapterPos = -1;
        } else if (bannerView.getParent() != this) {
            int idx = contextMenuLayer != null && contextMenuLayer.getParent() == this
                    ? Math.max(0, getChildCount() - 1) : -1;
            attachChild(bannerView, idx);
            bannerBoundAdapterPos = -1;
        }
        boolean wantLight = thumbnailsSuppressed || deferHeavyVisuals;
        if (bannerBoundAdapterPos != adapterPos || (bannerBoundLightweight && !wantLight)) {
            bindBannerAt(adapterPos);
        }
        return bannerView;
    }

    private void rebindBanner() {
        if (hasCalculatedBannerSize() && !openSesameActive) {
            return;
        }
        if (bannerView != null && selectedAdapterPos >= 0 && selectedAdapterPos < getItemCount()) {
            bindBannerAt(selectedAdapterPos);
            applyBannerThumbnailParallax(lastBannerParallaxDy, lastBannerParallaxTx);
        }
    }

    private void bindBannerAt(int adapterPos) {
        if (bannerView == null || adapterPos < 0 || adapterPos >= getItemCount()) {
            return;
        }
        bannerBoundAdapterPos = adapterPos;
        boolean deferIcons = deferHeavyVisuals;
        boolean skipHeavy = thumbnailsSuppressed || deferIcons;
        Result<?> result = adapter.getItem(adapterPos);
        if (result instanceof AppResult) {
            AppResult appResult = (AppResult) result;
            Bitmap cachedSnapshot = deferIcons ? null : getResolvedBannerSnapshot(appResult);
            bannerBoundLightweight = deferIcons || (skipHeavy && (cachedSnapshot == null || cachedSnapshot.isRecycled()));
            boolean calcMode = hasCalculatedBannerSize();
            appResult.displayBanner(getContext(), bannerView, cachedSnapshot, greyscaleSnapshots, skipHeavy,
                    selectedBannerIcon || calcMode, !selectedBannerOutline || calcMode);
        } else {
            bannerBoundLightweight = skipHeavy;
        }
    }

    @Nullable
    private Bitmap getResolvedBannerSnapshot(@NonNull AppResult app) {
        if (clearDeadThumbnails && app.getPojo().rssKb <= 0L) {
            return null;
        }
        return TaskSnapshotCache.getBest(app.getPojo().taskId);
    }

    @Nullable
    private Bitmap getResolvedUnfocusedSnapshot(@NonNull AppResult app) {
        if (clearDeadThumbnails && app.getPojo().rssKb <= 0L) {
            return null;
        }
        return TaskSnapshotCache.getThumb(app.getPojo().taskId);
    }

    private void applyBannerThumbnailParallax(float dyFromFocal, float cardTx) {
        lastBannerParallaxDy = dyFromFocal;
        lastBannerParallaxTx = cardTx;
        applyCardParallax(bannerView, true, dyFromFocal, cardTx);
    }

    private void applyCardParallax(@Nullable View cardView, boolean isFocusedBanner, float dyFromFocal, float cardTx) {
        if (cardView == null) {
            return;
        }
        AppResult.BannerViewHolder holder = AppResult.obtainBannerHolder(cardView, isFocusedBanner);
        int vw = cardView.getWidth();
        int vh = cardView.getHeight();
        float sesameScale = openSesameActive && isFocusedBanner ? clamp(openSesameProgress, 0f, 1f) : 0f;

        ImageView snapshotView = holder.snapshotView;
        if (snapshotView != null && snapshotView.getVisibility() == View.VISIBLE && snapshotView.getDrawable() != null) {
            if (snapshotView.getScaleType() != ImageView.ScaleType.CENTER_CROP) {
                snapshotView.setScaleType(ImageView.ScaleType.CENTER_CROP);
            }
            if (vw > 0 && vh > 0) {
                snapshotView.setPivotX(vw * 0.5f);
                snapshotView.setPivotY(vh * 0.5f);
            }
            if (!thumbnailParallax) {
                snapshotView.setScaleX(1f);
                snapshotView.setScaleY(1f);
                snapshotView.setTranslationX(0f);
                snapshotView.setTranslationY(0f);
            } else {
                float overScale = 1.26f - 0.26f * sesameScale;
                snapshotView.setScaleX(overScale);
                snapshotView.setScaleY(overScale);
                if (vw > 0 && vh > 0) {
                    float slackX = Math.max(0f, vw * (overScale - 1f) * 0.5f);
                    float slackY = Math.max(0f, vh * (overScale - 1f) * 0.5f);
                    snapshotView.setTranslationX(clamp(-cardTx * 0.22f, -slackX, slackX));
                    snapshotView.setTranslationY(clamp(-dyFromFocal * 0.18f, -slackY, slackY));
                }
            }
        }

        ImageView fallbackIconView = holder.fallbackIconView;
        if (fallbackIconView != null && fallbackIconView.getVisibility() == View.VISIBLE) {
            if (!thumbnailParallax) {
                fallbackIconView.setTranslationX(0f);
                fallbackIconView.setTranslationY(0f);
            } else if (vw > 0 && vh > 0) {
                float iconFactor = 1f - sesameScale;
                float maxIconPanX = vw * 0.08f * iconFactor;
                float maxIconPanY = Math.max(DrawableUtils.dpToPx(getContext(), 12f), vh * 0.18f) * iconFactor;
                fallbackIconView.setTranslationX(clamp(-cardTx * 0.20f, -maxIconPanX, maxIconPanX));
                fallbackIconView.setTranslationY(clamp(-dyFromFocal * 0.16f, -maxIconPanY, maxIconPanY));
            }
        }
    }

    private static void applyUnfocusedCollapseVisuals(@NonNull View cardView, float factor, float fallbackScale) {
        float clamped = clamp(factor, 0f, 1f);
        AppResult.BannerViewHolder holder = AppResult.obtainBannerHolder(cardView, false);
        if (holder.snapshotView != null) {
            holder.snapshotView.setAlpha(clamped);
        }
        if (holder.scrimView != null) {
            holder.scrimView.setAlpha(clamped);
        }
        if (holder.fallbackIconView != null && holder.fallbackIconView.getVisibility() == View.VISIBLE) {
            holder.fallbackIconView.setAlpha(0.28f * clamped * clamp(fallbackScale, 0f, 1f));
        }
    }

    private View obtainAndBindUnfocused(int visualIdx, int adapterPos, boolean wantBanner) {
        boolean wantLight = thumbnailsSuppressed || deferHeavyVisuals;
        View view = boundUnfocusedViews.get(visualIdx);
        if (view != null) {
            if (isUnfocusedBannerView(view) == wantBanner) {
                if (wantBanner && !wantLight) {
                    Result<?> item = adapter.getItem(adapterPos);
                    if (item instanceof AppResult) {
                        AppResult appResult = (AppResult) item;
                        AppResult.BannerViewHolder holder = AppResult.obtainBannerHolder(view, false);
                        Bitmap cached = getResolvedUnfocusedSnapshot(appResult);
                        if (!holder.boundValid
                                || holder.boundLightweight
                                || holder.boundGreyscale != greyscaleSnapshots
                                || !appResult.getPojoId().equals(holder.boundPojoId)
                                || holder.boundSnapshot != cached) {
                            appResult.displayUnfocusedBanner(getContext(), view, cached, greyscaleSnapshots, false);
                        }
                    }
                } else if (!wantBanner && !wantLight && Boolean.TRUE.equals(view.getTag(R.id.item_app_icon))) {
                    Result<?> item = adapter.getItem(adapterPos);
                    if (item instanceof AppResult) {
                        ((AppResult) item).display(getContext(), view, this, false);
                    } else {
                        item.display(getContext(), view, this);
                    }
                }
                if (view.getVisibility() != View.VISIBLE) {
                    view.setVisibility(View.VISIBLE);
                }
                return view;
            }
            boundUnfocusedViews.remove(visualIdx);
            recycleUnfocusedView(view);
        }
        View bound;
        if (wantBanner) {
            View convertView = recycledUnfocusedBannerViews.isEmpty()
                    ? null
                    : recycledUnfocusedBannerViews.remove(recycledUnfocusedBannerViews.size() - 1);
            if (convertView == null) {
                convertView = LayoutInflater.from(getContext()).inflate(R.layout.item_app_unfocused_banner, this, false);
                convertView.setTag(R.id.unfocused_banner_icon, Boolean.TRUE);
            }
            Result<?> item = adapter.getItem(adapterPos);
            if (item instanceof AppResult) {
                AppResult appResult = (AppResult) item;
                Bitmap cached = deferHeavyVisuals ? null : getResolvedUnfocusedSnapshot(appResult);
                appResult.displayUnfocusedBanner(getContext(), convertView, cached, greyscaleSnapshots, wantLight);
            } else {
                convertView = item.display(getContext(), null, this);
            }
            bound = convertView;
        } else {
            View convertView = recycledUnfocusedViews.isEmpty()
                    ? null
                    : recycledUnfocusedViews.remove(recycledUnfocusedViews.size() - 1);
            Result<?> item = adapter.getItem(adapterPos);
            if (item instanceof AppResult) {
                bound = ((AppResult) item).display(getContext(), convertView, this, wantLight);
            } else {
                bound = item.display(getContext(), convertView, this);
            }
        }
        if (bound.getParent() != this) {
            attachChild(bound, 0);
        }
        bound.setVisibility(View.VISIBLE);
        boundUnfocusedViews.put(visualIdx, bound);
        return bound;
    }

    private void attachChild(View child, int index) {
        ViewGroup.LayoutParams lp = child.getLayoutParams();
        if (lp == null) {
            lp = generateDefaultLayoutParams();
        }
        if (inLayout) {
            addViewInLayout(child, index, lp, true);
        } else {
            addView(child, index, lp);
        }
    }

    private void detachChild(View child) {
        if (child.getParent() != this) {
            return;
        }
        if (inLayout) {
            removeViewInLayout(child);
        } else {
            removeView(child);
        }
    }

    private void clearAllItemViews() {
        bannerBoundAdapterPos = -1;
        if (bannerView != null) {
            bannerView.animate().cancel();
            bannerView.setTranslationX(0f);
            bannerView.setTranslationY(0f);
            bannerView.setRotation(0f);
            bannerView.setScaleX(1f);
            bannerView.setScaleY(1f);
            bannerView.setAlpha(1f);
        }
        for (int i = 0; i < boundUnfocusedViews.size(); i++) {
            recycleUnfocusedView(boundUnfocusedViews.valueAt(i));
        }
        boundUnfocusedViews.clear();
        invalidateViewport();
    }

    private void invalidateViewport() {
        if (transparentViewport) {
            invalidate();
        }
    }

    public void releaseTransientMemory() {
        clearAllItemViews();
        if (bannerView != null) {
            AppResult.BannerViewHolder holder = AppResult.obtainBannerHolder(bannerView, true);
            holder.boundValid = false;
            holder.boundPojoId = null;
            holder.boundSnapshot = null;
            Result.clearImageView(holder.snapshotView);
            Result.clearImageView(holder.fallbackIconView);
            Result.clearImageView(holder.headerIconView);
        }
        recycledUnfocusedViews.clear();
        recycledUnfocusedBannerViews.clear();
    }

    private void recycleUnfocusedView(View view) {
        view.animate().cancel();
        view.setTranslationX(0f);
        view.setTranslationY(0f);
        view.setRotation(0f);
        view.setScaleX(1f);
        view.setScaleY(1f);
        view.setAlpha(1f);
        detachChild(view);
        if (isUnfocusedBannerView(view)) {
            AppResult.BannerViewHolder holder = AppResult.obtainBannerHolder(view, false);
            holder.boundValid = false;
            holder.boundPojoId = null;
            holder.boundSnapshot = null;
            if (holder.snapshotView != null) {
                Result.clearImageView(holder.snapshotView);
                holder.snapshotView.setAlpha(1f);
                holder.snapshotView.setScaleX(1f);
                holder.snapshotView.setScaleY(1f);
                holder.snapshotView.setTranslationX(0f);
                holder.snapshotView.setTranslationY(0f);
            }
            if (holder.scrimView != null) {
                holder.scrimView.setAlpha(1f);
            }
            if (holder.fallbackIconView != null) {
                Result.clearImageView(holder.fallbackIconView);
                holder.fallbackIconView.setAlpha(0.28f);
                holder.fallbackIconView.setTranslationX(0f);
                holder.fallbackIconView.setTranslationY(0f);
            }
            Result.clearImageView(holder.headerIconView);
            if (recycledUnfocusedBannerViews.size() < MAX_RECYCLED_POOL_SIZE) {
                recycledUnfocusedBannerViews.add(view);
            }
        } else {
            View iconView = view.findViewById(R.id.item_app_icon);
            if (iconView instanceof ImageView) {
                Result.clearImageView((ImageView) iconView);
            }
            if (recycledUnfocusedViews.size() < MAX_RECYCLED_POOL_SIZE) {
                recycledUnfocusedViews.add(view);
            }
        }
    }

    private static boolean isUnfocusedBannerView(@Nullable View view) {
        return view != null && Boolean.TRUE.equals(view.getTag(R.id.unfocused_banner_icon));
    }

    private float getAdjacentBannerFactor(int visualIdx, float scrollPos) {
        if (!hasMoreBanners()) {
            return 0f;
        }
        if (hasAllUnfocusedBanners()) {
            return 1f;
        }
        float d = Math.abs(visualIdx - scrollPos);
        if (d <= 1.05f) {
            return 1f;
        }
        if (d >= 1.85f) {
            return 0f;
        }
        float t = (d - 1.05f) / 0.80f;
        return 1f - t * t * (3f - 2f * t);
    }

    private float getSlotStepPx() {
        if (isPlainListMode()) {
            return unfocusedHeightPx;
        }
        if (hasCalculatedBannerSize()) {
            return ((calculatedFullBannerHeightPx + unfocusedBannerHeightPx) * 0.5f) + itemGapPx;
        }
        int h = hasAllUnfocusedBanners() ? unfocusedBannerHeightPx : unfocusedHeightPx;
        return h + itemGapPx;
    }

    private static void layoutChildAt(View child, int left, int top, int width, int height) {
        if (child.getMeasuredWidth() != width || child.getMeasuredHeight() != height || child.isLayoutRequested()) {
            int wSpec = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY);
            int hSpec = MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY);
            child.measure(wSpec, hSpec);
            child.layout(left, 0, left + width, height);
        } else if (child.getLeft() != left || child.getTop() != 0
                || child.getWidth() != width || child.getHeight() != height) {
            child.layout(left, 0, left + width, height);
        }
        child.setTranslationY(top);
    }

    private static void layoutChildFrame(View child, int left, int top, int width, int height) {
        if (child.getMeasuredWidth() != width || child.getMeasuredHeight() != height || child.isLayoutRequested()) {
            int wSpec = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY);
            int hSpec = MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY);
            child.measure(wSpec, hSpec);
        }
        child.layout(left, top, left + width, top + height);
    }

    private final class ContextMenuOverlay extends ViewGroup {

        ContextMenuOverlay(Context context) {
            super(context);
            setClipChildren(false);
            setClipToPadding(false);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int w = MeasureSpec.getSize(widthMeasureSpec);
            int h = MeasureSpec.getSize(heightMeasureSpec);
            setMeasuredDimension(w, h);
            int btnSpec = MeasureSpec.makeMeasureSpec(contextMenuButtonSizePx, MeasureSpec.EXACTLY);
            for (int i = 0; i < getChildCount(); i++) {
                View child = getChildAt(i);
                if (child.getVisibility() != GONE) {
                    child.measure(btnSpec, btnSpec);
                }
            }
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            layoutContextMenuButtons(lastSelectedScreenCenterY);
        }
    }

    private void requestSnapshotsAroundSelection(boolean includeNeighbors) {
        if (!selectedBanner || !RecentsBridgeClient.isAvailable() || adapter == null || thumbnailsSuppressed) {
            return;
        }
        int count = getItemCount();
        if (selectedAdapterPos < 0 || selectedAdapterPos >= count) {
            return;
        }
        requestSnapshotForAdapterPos(selectedAdapterPos, true, includeNeighbors);
        if (includeNeighbors || hasMoreBanners()) {
            if (selectedAdapterPos - 1 >= 0) {
                requestSnapshotForAdapterPos(selectedAdapterPos - 1, false, false);
            }
            if (selectedAdapterPos + 1 < count) {
                requestSnapshotForAdapterPos(selectedAdapterPos + 1, false, false);
            }
        }
        if (hasAllUnfocusedBanners()) {
            int selectedVisualIdx = adapterToVisualPos(selectedAdapterPos);
            List<Integer> visibleAdapters = new ArrayList<>(boundUnfocusedViews.size());
            for (int i = 0; i < boundUnfocusedViews.size(); i++) {
                int v = boundUnfocusedViews.keyAt(i);
                int aPos = visualToAdapterPos(v);
                if (aPos >= 0 && aPos < count && isUnfocusedBannerView(boundUnfocusedViews.valueAt(i))) {
                    visibleAdapters.add(aPos);
                }
            }
            visibleAdapters.sort((a, b) -> Integer.compare(
                    Math.abs(adapterToVisualPos(a) - selectedVisualIdx),
                    Math.abs(adapterToVisualPos(b) - selectedVisualIdx)));
            for (int aPos : visibleAdapters) {
                requestSnapshotForAdapterPos(aPos, false, false);
            }
        }
    }

    private void requestSnapshotForAdapterPos(int adapterPos, boolean hiRes, boolean refreshEvenIfCached) {
        Result<?> item = adapter.getItem(adapterPos);
        if (!(item.getPojo() instanceof AppPojo)) {
            return;
        }
        AppPojo pojo = (AppPojo) item.getPojo();
        final int taskId = pojo.taskId;
        if (taskId <= 0 || (clearDeadThumbnails && pojo.rssKb <= 0L)) {
            return;
        }
        if (!refreshEvenIfCached) {
            Bitmap cached = hiRes ? TaskSnapshotCache.get(taskId) : TaskSnapshotCache.getThumb(taskId);
            if (cached != null) {
                return;
            }
        }
        final String key = (hiRes ? "H:" : "T:") + taskId;
        if (!inFlightSnapshots.add(key)) {
            return;
        }
        final int maxDimPx = hiRes ? (openSesame ? 1440 : 1280) : 720;
        final boolean preferLowRes = !hiRes;
        HistorySearcher.getSnapshotExecutor().execute(() -> {
            Bitmap fresh = RecentsBridgeClient.getTaskSnapshot(taskId, maxDimPx, preferLowRes);
            post(() -> {
                inFlightSnapshots.remove(key);
                if (fresh != null) {
                    if (hiRes) {
                        TaskSnapshotCache.put(taskId, fresh);
                    } else {
                        TaskSnapshotCache.putThumb(taskId, fresh);
                    }
                    if (!isAttachedToWindow() || adapter == null) {
                        return;
                    }
                    AppResult selected = getSelectedAppResult();
                    if (selected != null && selected.getPojo().taskId == taskId) {
                        rebindBanner();
                    }
                    if (hasMoreBanners()) {
                        for (int i = 0; i < boundUnfocusedViews.size(); i++) {
                            View uv = boundUnfocusedViews.valueAt(i);
                            if (isUnfocusedBannerView(uv)) {
                                int aPos = visualToAdapterPos(boundUnfocusedViews.keyAt(i));
                                if (aPos >= 0 && aPos < getItemCount()) {
                                    Result<?> r = adapter.getItem(aPos);
                                    if (r instanceof AppResult && ((AppResult) r).getPojo().taskId == taskId) {
                                        AppResult appRes = (AppResult) r;
                                        Bitmap thumb = getResolvedUnfocusedSnapshot(appRes);
                                        appRes.displayUnfocusedBanner(getContext(), uv, thumb, greyscaleSnapshots, thumbnailsSuppressed);
                                        float dy = uv.getTop() + uv.getTranslationY() + uv.getHeight() * 0.5f - getHeight() * 0.52f;
                                        applyCardParallax(uv, false, dy, uv.getTranslationX());
                                    }
                                }
                            }
                        }
                    }
                }
            });
        });
    }

    private int hitTestVisualIndex(float x, float y) {
        int count = getItemCount();
        if (count == 0) {
            return -1;
        }
        int selectedVisualIdx = selectedBanner ? adapterToVisualPos(selectedAdapterPos) : -1;
        if (!hasCalculatedBannerSize() && selectedVisualIdx >= 0 && bannerView != null && bannerView.getVisibility() == View.VISIBLE) {
            if (isPointInsideTransformedView(bannerView, x, y)) {
                return selectedVisualIdx;
            }
        }
        for (int i = 0; i < boundUnfocusedViews.size(); i++) {
            int v = boundUnfocusedViews.keyAt(i);
            View child = boundUnfocusedViews.valueAt(i);
            if (isPointInsideTransformedView(child, x, y)) {
                return v;
            }
        }
        return -1;
    }

    private boolean isTouchInsideContextMenu(float x, float y) {
        for (int i = 0; i < visibleContextButtons.size(); i++) {
            if (isPointInsideTransformedView(visibleContextButtons.get(i), x, y)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isPointInsideTransformedView(View view, float x, float y) {
        float left = view.getLeft() + view.getTranslationX();
        float top = view.getTop() + view.getTranslationY();
        float right = left + view.getWidth();
        float bottom = top + view.getHeight();
        return x >= left && x <= right && y >= top && y <= bottom;
    }

    @Nullable
    private AppResult getSelectedAppResult() {
        if (adapter == null || selectedAdapterPos < 0 || selectedAdapterPos >= adapter.getCount()) {
            return null;
        }
        Result<?> r = adapter.getItem(selectedAdapterPos);
        return r instanceof AppResult ? (AppResult) r : null;
    }

    @Nullable
    private View getSelectedAnchorView() {
        if (selectedBanner && !hasCalculatedBannerSize()) {
            return bannerView;
        }
        return boundUnfocusedViews.get(adapterToVisualPos(selectedAdapterPos));
    }

    private int getItemCount() {
        return adapter != null ? adapter.getCount() : 0;
    }

    private int visualToAdapterPos(int visualIdx) {
        int count = getItemCount();
        if (visualIdx < 0 || visualIdx >= count) {
            return -1;
        }
        return reverseOrder ? (count - 1 - visualIdx) : visualIdx;
    }

    private int adapterToVisualPos(int adapterPos) {
        int count = getItemCount();
        if (adapterPos < 0 || adapterPos >= count) {
            return -1;
        }
        return reverseOrder ? (count - 1 - adapterPos) : adapterPos;
    }

    private void ensureFrameCapacity(int count) {
        if (frameCenterY.length < count) {
            int newCap = Math.max(count, frameCenterY.length * 2);
            frameCenterY = new float[newCap];
            frameSlotHeight = new int[newCap];
            frameAdjFactor = new float[newCap];
        }
    }

    private void computeFrameSlots(int count, int height, float scrollPos) {
        ensureFrameCapacity(count);
        frameSlotCount = count;
        boolean sepAllowed = shouldShowSectionSeparators();
        int boundaryCount = sepAllowed ? sectionBoundaryVisuals.size() : 0;

        if (isPlainListMode()) {
            float contentH = getPlainListContentHeight(count);
            float baseTopY = (contentH <= height && !reverseOrder) ? (height - contentH) : 0f;
            float curTop = baseTopY - scrollPos * unfocusedHeightPx;
            int nextBoundaryIdx = 0;
            for (int v = 0; v < count; v++) {
                if (nextBoundaryIdx < boundaryCount && sectionBoundaryVisuals.get(nextBoundaryIdx) == v) {
                    curTop += separatorGapPx;
                    nextBoundaryIdx++;
                }
                frameCenterY[v] = curTop + unfocusedHeightPx * 0.5f;
                frameSlotHeight[v] = unfocusedHeightPx;
                frameAdjFactor[v] = 0f;
                curTop += unfocusedHeightPx;
            }
            return;
        }

        float focalY = height * 0.52f;
        if (hasCalculatedBannerSize()) {
            for (int v = 0; v < count; v++) {
                frameAdjFactor[v] = 1f;
                frameSlotHeight[v] = Math.round(getCalculatedBannerHeight(v - scrollPos));
            }
            int anchor = (int) Math.floor(scrollPos);
            float frac = scrollPos - anchor;
            float anchorH = getCalculatedBannerHeight(anchor - scrollPos);
            float nextH = getCalculatedBannerHeight(anchor + 1 - scrollPos);
            float anchorSep = (sepAllowed && isSectionBoundaryVisual(anchor + 1)) ? separatorGapPx : 0f;
            float anchorSpan = itemGapPx + anchorSep + 0.5f * (anchorH + nextH);
            float anchorY = focalY - frac * anchorSpan;
            if (anchor >= 0 && anchor < count) {
                frameCenterY[anchor] = anchorY;
            }

            float curY = anchorY;
            float prevH = anchorH;
            for (int k = anchor; k < count - 1; k++) {
                float kNextH = getCalculatedBannerHeight((k + 1) - scrollPos);
                float sep = (sepAllowed && isSectionBoundaryVisual(k + 1)) ? separatorGapPx : 0f;
                curY += itemGapPx + sep + 0.5f * (prevH + kNextH);
                if (k + 1 >= 0) {
                    frameCenterY[k + 1] = curY;
                }
                prevH = kNextH;
            }

            curY = anchorY;
            prevH = anchorH;
            for (int k = anchor; k > 0; k--) {
                float kPrevH = getCalculatedBannerHeight((k - 1) - scrollPos);
                float sep = (sepAllowed && isSectionBoundaryVisual(k)) ? separatorGapPx : 0f;
                curY -= itemGapPx + sep + 0.5f * (prevH + kPrevH);
                if (k - 1 < count) {
                    frameCenterY[k - 1] = curY;
                }
                prevH = kPrevH;
            }
            return;
        }

        float stepPx = getSlotStepPx();
        int selectedVisualIdx = selectedBanner ? adapterToVisualPos(selectedAdapterPos) : -1;
        boolean bannerGrabbed = (carouselDepthEffects && selectedVisualIdx >= 0 && grabbedVisualIndex == selectedVisualIdx);
        float bannerScale = bannerGrabbed ? grabScale : 1f;
        float grabInset = selectedBanner ? (bannerHeightPx * 0.5f * (1f - bannerScale)) : 0f;
        int baseUnfocusedH = hasAllUnfocusedBanners() ? unfocusedBannerHeightPx : unfocusedHeightPx;
        float extraHalf = selectedBanner ? Math.max(0f, (bannerHeightPx - baseUnfocusedH) * 0.5f - grabInset) : 0f;
        float adjExtraHalf = (hasMoreBanners() && !hasAllUnfocusedBanners())
                ? Math.max(0f, (unfocusedBannerHeightPx - unfocusedHeightPx) * 0.5f)
                : 0f;

        float runningSep = 0f;
        for (int i = 0; i < boundaryCount; i++) {
            int b = sectionBoundaryVisuals.get(i);
            float bFrac = clamp(scrollPos - (b - 1f), 0f, 1f);
            float bEased = bFrac * bFrac * (3f - 2f * bFrac);
            runningSep -= bEased * separatorGapPx;
        }

        int nextBoundaryIdx = 0;
        for (int v = 0; v < count; v++) {
            if (nextBoundaryIdx < boundaryCount && sectionBoundaryVisuals.get(nextBoundaryIdx) == v) {
                runningSep += separatorGapPx;
                nextBoundaryIdx++;
            }
            float distIdx = v - scrollPos;
            float d = Math.abs(distIdx);
            float t = clamp(d, 0f, 1f);
            float eased = t * t * (3f - 2f * t);
            float sign = distIdx >= 0f ? 1f : -1f;
            float push = sign * extraHalf * eased;
            if (adjExtraHalf > 0f) {
                float tAdj = clamp(d * 0.5f, 0f, 1f);
                float easedAdj = tAdj * tAdj * (3f - 2f * tAdj);
                push += sign * (2f * adjExtraHalf) * easedAdj;
            }
            frameCenterY[v] = focalY + distIdx * stepPx + push + runningSep;

            boolean isSel = selectedBanner && (v == selectedVisualIdx);
            float adj = isSel ? 1f : getAdjacentBannerFactor(v, scrollPos);
            frameAdjFactor[v] = adj;
            if (isSel) {
                frameSlotHeight[v] = bannerHeightPx;
            } else if (adj > 0.02f) {
                frameSlotHeight[v] = Math.round(unfocusedHeightPx + (unfocusedBannerHeightPx - unfocusedHeightPx) * adj);
            } else {
                frameSlotHeight[v] = unfocusedHeightPx;
            }
        }
    }

    private void scrubToScrollbarY(float y, boolean playHaptic) {
        int count = getItemCount();
        int height = getHeight();
        float maxScroll = getMaxScrollItems();
        if (count <= 1 || height <= 0 || maxScroll <= 0.001f) {
            return;
        }
        showScrollbarTemporarily(true);
        float trackTop = scrollbarPaddingVPx;
        float trackBottom = Math.max(trackTop + 1f, height - scrollbarPaddingVPx);
        float trackHeight = trackBottom - trackTop;
        float thumbHeight = computeScrollbarThumbHeight(trackHeight, count);
        float usable = Math.max(1f, trackHeight - thumbHeight);
        float frac = clamp((y - trackTop - thumbHeight * 0.5f) / usable, 0f, 1f);
        scrollController.scrubToFraction(frac, playHaptic);
        invalidate();
    }

    private float computeScrollbarThumbHeight(float trackHeight, int count) {
        if (count <= 1) {
            return trackHeight;
        }
        int h = getHeight();
        if (isPlainListMode()) {
            float contentH = getPlainListContentHeight(count);
            if (contentH <= h || h <= 0) {
                return trackHeight;
            }
            float visibleFraction = clamp(h / contentH, 0.08f, 0.85f);
            return clamp(trackHeight * visibleFraction, scrollbarMinThumbPx, trackHeight * 0.85f);
        }
        float viewH = Math.max(1f, h - 2f * scrollbarPaddingVPx);
        float baseH = hasCalculatedBannerSize() ? compactBannerHeightPx
                : (hasAllUnfocusedBanners() ? unfocusedBannerHeightPx : unfocusedHeightPx);
        float slotStep = Math.max(1f, baseH + itemGapPx);
        float focusedH = hasCalculatedBannerSize()
                ? calculatedFullBannerHeightPx
                : (selectedBanner ? bannerHeightPx : baseH);
        float extraSelected = Math.max(0f, focusedH - baseH);
        float adjExtra = hasCalculatedBannerSize()
                ? Math.min(2, Math.max(0, count - 1)) * Math.max(0f, unfocusedBannerHeightPx - compactBannerHeightPx)
                : ((hasMoreBanners() && !hasAllUnfocusedBanners())
                    ? Math.min(2, Math.max(0, count - 1)) * Math.max(0f, unfocusedBannerHeightPx - unfocusedHeightPx)
                    : 0f);
        float sepTotal = shouldShowSectionSeparators() ? sectionBoundaryVisuals.size() * separatorGapPx : 0f;
        float totalContentPx = focusedH + Math.max(0, count - 1) * slotStep + adjExtra + sepTotal;
        float visibleFraction = totalContentPx > 0f
                ? clamp((viewH - extraSelected * 0.25f) / totalContentPx, 0.08f, 0.85f)
                : clamp(5.5f / count, 0.12f, 0.72f);
        return clamp(trackHeight * visibleFraction, scrollbarMinThumbPx, trackHeight * 0.82f);
    }

    private void showScrollbarTemporarily(boolean keepAwake) {
        if (!showScrollbar || isContextMenuOpen() || dragMode == DragMode.SWIPE_CONTEXT) {
            return;
        }
        removeCallbacks(hideScrollbarRunnable);
        if (!scrollbarVisibilityTargetShown) {
            scrollbarVisibilityTargetShown = true;
            cancelAnimator(scrollbarVisibilityAnimator);
            if (scrollbarVisibility < 0.99f) {
                scrollbarVisibilityAnimator = ValueAnimator.ofFloat(scrollbarVisibility, 1f);
                scrollbarVisibilityAnimator.setDuration(110L);
                scrollbarVisibilityAnimator.setInterpolator(FAST_OUT_SLOW_IN);
                scrollbarVisibilityAnimator.addUpdateListener(anim -> {
                    scrollbarVisibility = (float) anim.getAnimatedValue();
                    invalidate();
                });
                scrollbarVisibilityAnimator.start();
            } else {
                scrollbarVisibility = 1f;
                invalidate();
            }
        }
        if (!keepAwake) {
            postDelayed(hideScrollbarRunnable, SCROLLBAR_HIDE_DELAY_MS);
        }
    }

    private void fadeOutScrollbar() {
        removeCallbacks(hideScrollbarRunnable);
        if (!showScrollbar || scrollbarEngaged
                || dragMode == DragMode.SCROLLBAR_DRAG
                || dragMode == DragMode.SCROLL_VERTICAL) {
            return;
        }
        scrollbarVisibilityTargetShown = false;
        cancelAnimator(scrollbarVisibilityAnimator);
        scrollbarVisibilityAnimator = ValueAnimator.ofFloat(scrollbarVisibility, 0f);
        scrollbarVisibilityAnimator.setDuration(260L);
        scrollbarVisibilityAnimator.setInterpolator(FAST_OUT_SLOW_IN);
        scrollbarVisibilityAnimator.addUpdateListener(anim -> {
            scrollbarVisibility = (float) anim.getAnimatedValue();
            invalidate();
        });
        scrollbarVisibilityAnimator.start();
    }

    private void dismissScrollbarForContext() {
        if (!showScrollbar) {
            return;
        }
        removeCallbacks(hideScrollbarRunnable);
        if (scrollbarEngaged) {
            scrollbarEngaged = false;
            cancelAnimator(scrollbarAnimator);
            scrollbarAnimator = ValueAnimator.ofFloat(scrollbarEngagement, 0f);
            scrollbarAnimator.setDuration(120L);
            scrollbarAnimator.setInterpolator(FAST_OUT_SLOW_IN);
            scrollbarAnimator.addUpdateListener(anim -> {
                scrollbarEngagement = (float) anim.getAnimatedValue();
                invalidate();
            });
            scrollbarAnimator.start();
        }
        if (scrollbarVisibility > 0.005f || scrollbarVisibilityTargetShown) {
            scrollbarVisibilityTargetShown = false;
            cancelAnimator(scrollbarVisibilityAnimator);
            scrollbarVisibilityAnimator = ValueAnimator.ofFloat(scrollbarVisibility, 0f);
            scrollbarVisibilityAnimator.setDuration(120L);
            scrollbarVisibilityAnimator.setInterpolator(FAST_OUT_SLOW_IN);
            scrollbarVisibilityAnimator.addUpdateListener(anim -> {
                scrollbarVisibility = (float) anim.getAnimatedValue();
                invalidate();
            });
            scrollbarVisibilityAnimator.start();
        }
    }

    private void setScrollbarEngaged(boolean engaged) {
        if (!showScrollbar) {
            return;
        }
        if (engaged) {
            showScrollbarTemporarily(true);
        } else {
            showScrollbarTemporarily(false);
        }
        if (scrollbarEngaged == engaged) {
            return;
        }
        scrollbarEngaged = engaged;
        cancelAnimator(scrollbarAnimator);
        scrollbarAnimator = ValueAnimator.ofFloat(scrollbarEngagement, engaged ? 1f : 0f);
        scrollbarAnimator.setDuration(engaged ? 110 : 220);
        scrollbarAnimator.setInterpolator(FAST_OUT_SLOW_IN);
        scrollbarAnimator.addUpdateListener(anim -> {
            scrollbarEngagement = (float) anim.getAnimatedValue();
            invalidate();
        });
        scrollbarAnimator.start();
    }

    private static int clampGroupIndex(int group) {
        return group < 0 ? 0 : Math.min(group, 2);
    }

    private String getGroupLabel(int group) {
        if (group == 0) {
            return labelRam;
        }
        if (group == 1) {
            return labelHistory;
        }
        return labelDead;
    }

    @Override
    protected void dispatchDraw(@NonNull Canvas canvas) {
        int count = getItemCount();
        int width = getWidth();
        int height = getHeight();
        if (shouldShowSectionSeparators() && !openSesameActive && width > 0 && height > 0
                && visualGroups.length == count) {
            if (frameSlotCount != count) {
                computeFrameSlots(count, height, scrollController.getPosition());
            }
            float focalY = height * 0.52f;
            float marginH = (carouselArc || selectedBanner) ? horizontalMarginPx : 0f;
            float lineLeft = marginH + separatorLineInsetPx;
            float lineRight = width - marginH - separatorLineInsetPx;

            for (int i = 0; i < sectionBoundaryVisuals.size(); i++) {
                int b = sectionBoundaryVisuals.get(i);
                if (b <= 0 || b >= count) {
                    continue;
                }
                int prevV = b - 1;
                float prevCenterY = frameCenterY[prevV];
                float currCenterY = frameCenterY[b];
                int prevH = frameSlotHeight[prevV];
                int currH = frameSlotHeight[b];
                float prevBottom = prevCenterY + prevH * 0.5f;
                float currTop = currCenterY - currH * 0.5f;
                float sepY = (prevBottom + currTop) * 0.5f;
                if (sepY < -separatorGapPx || sepY > height + separatorGapPx) {
                    continue;
                }
                float distFactor = carouselDepthEffects
                        ? (1f - Math.min(0.6f, Math.abs(sepY - focalY) / Math.max(1f, height * 0.55f)))
                        : 1f;
                if (launchExitActive) {
                    distFactor *= (1f - clamp(launchExitProgress * 1.4f, 0f, 1f));
                } else if (launchEntranceAnim && (pendingLaunchEntrance || launchEntranceProgress < 1f)) {
                    distFactor *= pendingLaunchEntrance ? 0f : clamp(launchEntranceProgress * 1.4f, 0f, 1f);
                }
                if (animatingClearAll) {
                    distFactor *= (1f - clamp(clearAllProgress * 1.4f, 0f, 1f));
                }
                int gPrev = clampGroupIndex(visualGroups[prevV]);
                int gCurr = clampGroupIndex(visualGroups[b]);
                String text = separatorLabels[gPrev][gCurr];
                float textWidth = separatorTextWidths[gPrev][gCurr];
                float pillHalfW = textWidth * 0.5f + separatorPillPadXPx;
                float centerX = width * 0.5f;

                separatorLinePaint.setAlpha(Math.round(Color.alpha(0x3DFFFFFF) * distFactor));
                if (centerX - pillHalfW > lineLeft + 4f) {
                    canvas.drawLine(lineLeft, sepY, centerX - pillHalfW - 4f, sepY, separatorLinePaint);
                    canvas.drawLine(centerX + pillHalfW + 4f, sepY, lineRight, sepY, separatorLinePaint);
                }

                separatorPillRect.set(
                        centerX - pillHalfW,
                        sepY - separatorTextHalfHeight - separatorPillPadYPx,
                        centerX + pillHalfW,
                        sepY + separatorTextHalfHeight + separatorPillPadYPx);
                separatorPillPaint.setAlpha(Math.round(Color.alpha(0x9A181B22) * distFactor));
                canvas.drawRoundRect(separatorPillRect, separatorPillRadiusPx, separatorPillRadiusPx, separatorPillPaint);

                separatorTextPaint.setAlpha(Math.round(Color.alpha(0xCCFFFFFF) * distFactor));
                canvas.drawText(text, centerX - textWidth * 0.5f, sepY + separatorTextBaselineOffset, separatorTextPaint);
            }
        }

        super.dispatchDraw(canvas);
        float maxScroll = getMaxScrollItems();
        if (!showScrollbar || count <= 1 || height <= 0 || openSesameActive || maxScroll <= 0.001f
                || (scrollbarVisibility <= 0.005f && !scrollbarEngaged)) {
            return;
        }
        float visAlpha = clamp(scrollbarVisibility, 0f, 1f);
        if (contextMenuProgress > 0.001f) {
            visAlpha *= (1f - clamp(contextMenuProgress * 2.5f, 0f, 1f));
        }
        if (launchExitActive) {
            visAlpha *= (1f - clamp(launchExitProgress * 1.6f, 0f, 1f));
        } else if (animatingClearAll) {
            visAlpha *= (1f - clamp(clearAllProgress * 1.6f, 0f, 1f));
        }
        if (visAlpha <= 0.003f) {
            return;
        }
        float trackTop = scrollbarPaddingVPx;
        float trackBottom = Math.max(trackTop + 1f, height - scrollbarPaddingVPx);
        float trackHeight = trackBottom - trackTop;
        float baseThumbH = computeScrollbarThumbHeight(trackHeight, count);
        float scrollPos = scrollController.getPosition();
        float norm = clamp(scrollPos / maxScroll, 0f, 1f);
        float overscroll = 0f;
        if (scrollPos < 0f) {
            overscroll = Math.min(0.45f, -scrollPos * 0.25f);
        } else if (scrollPos > maxScroll) {
            overscroll = Math.min(0.45f, (scrollPos - maxScroll) * 0.25f);
        }
        float thumbH = Math.max(scrollbarMinThumbPx * 0.6f, baseThumbH * (1f - overscroll));
        float thumbTop = trackTop + norm * (trackHeight - thumbH);
        float widthBar = scrollbarIdleWidthPx + (scrollbarActiveWidthPx - scrollbarIdleWidthPx) * scrollbarEngagement;
        float right = width - scrollbarOffsetXPx;
        float left = right - widthBar;
        float radius = widthBar * 0.5f;

        scrollbarTrackPaint.setAlpha(Math.round(Color.alpha(0x14FFFFFF) * (0.25f + 0.75f * scrollbarEngagement) * visAlpha));
        scrollbarTrackRect.set(left, trackTop, right, trackBottom);
        canvas.drawRoundRect(scrollbarTrackRect, radius, radius, scrollbarTrackPaint);

        scrollbarThumbPaint.setAlpha(Math.round(255f * (0.22f + 0.36f * scrollbarEngagement) * visAlpha));
        scrollbarThumbRect.set(left, thumbTop, right, thumbTop + thumbH);
        canvas.drawRoundRect(scrollbarThumbRect, radius, radius, scrollbarThumbPaint);
    }

    private void startOpenSesameLaunch(final Result<?> result, final int tappedAdapterPos, @Nullable View tappedView) {
        if (openSesameActive) {
            return;
        }
        scrollController.stopMotion();
        removeCallbacks(stabilizeThumbnailsRunnable);
        removeCallbacks(deferredVisualsRunnable);
        removeCallbacks(longPressRunnable);
        cancelAnimator(horizontalAnimator);
        cancelAnimator(grabAnimator);
        cancelAnimator(openSesameAnimator);
        cancelAnimator(launchEntranceAnimator);
        pendingLaunchEntrance = false;
        launchEntranceProgress = 1f;
        notifyLaunchTransition();

        View sourceRectView = tappedView != null ? tappedView : bannerView;
        if (sourceRectView != null) {
            sesameStartLeft = sourceRectView.getLeft() + sourceRectView.getTranslationX();
            sesameStartTop = sourceRectView.getTop() + sourceRectView.getTranslationY();
            sesameStartWidth = Math.max(1f, sourceRectView.getWidth() * sourceRectView.getScaleX());
            sesameStartHeight = Math.max(1f, sourceRectView.getHeight() * sourceRectView.getScaleY());
        } else {
            sesameStartLeft = bannerHorizontalMarginPx;
            sesameStartTop = (getHeight() - bannerHeightPx) * 0.5f;
            sesameStartWidth = Math.max(1f, getWidth() - 2 * bannerHorizontalMarginPx);
            sesameStartHeight = bannerHeightPx;
        }

        sesameTargetHeight = getHeight();
        ViewParent p = getParent();
        if (p instanceof View && ((View) p).getParent() instanceof View) {
            View root = (View) ((View) p).getParent();
            int rootH = root.getHeight();
            int topInRoot = ((View) p).getTop() + getTop();
            if (rootH > topInRoot) {
                sesameTargetHeight = rootH - topInRoot;
            }
        }

        if (tappedAdapterPos != selectedAdapterPos) {
            selectedAdapterPos = tappedAdapterPos;
            selectedPojoId = result.getPojoId();
            bannerBoundAdapterPos = -1;
        }
        if (tappedView != null && tappedView != bannerView && getHeight() > 0) {
            lastBannerParallaxDy = tappedView.getTop() + tappedView.getTranslationY()
                    + tappedView.getHeight() * 0.5f - getHeight() * 0.52f;
            lastBannerParallaxTx = tappedView.getTranslationX();
        }
        thumbnailsSuppressed = false;
        deferHeavyVisuals = false;
        lastSesameSatBucket = -1;
        lastSesameOutlineRadius = -1f;
        sesameUnfocusedHidden = false;
        sesameBannerBaseElevationPx = DrawableUtils.dpToPx(getContext(), 6f);
        View bv = obtainAndBindBanner(tappedAdapterPos);
        bv.setVisibility(View.VISIBLE);
        bv.bringToFront();
        contextMenuLayer.setVisibility(View.GONE);
        notifyContextMenuOpenChanged(false);

        openSesameActive = true;
        openSesameProgress = 0f;
        if (callback != null) {
            callback.onOpenSesameProgress(0f);
        }
        applyOpenSesameLayout(getWidth());

        openSesameAnimator = ValueAnimator.ofFloat(0f, 1f);
        openSesameAnimator.setDuration(190L);
        openSesameAnimator.setInterpolator(FAST_OUT_SLOW_IN);
        openSesameAnimator.addUpdateListener(anim -> {
            openSesameProgress = (float) anim.getAnimatedValue();
            if (callback != null) {
                callback.onOpenSesameProgress(openSesameProgress);
            }
            layoutCarousel();
        });
        openSesameAnimator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                openSesameProgress = 1f;
                applyOpenSesameLayout(getWidth());
                if (bannerView != null) {
                    bannerView.setTag(R.id.banner_scrim, Boolean.TRUE);
                }
                if (callback != null) {
                    callback.onOpenSesameProgress(1f);
                    callback.onLaunchSelected(result, bannerView);
                }
            }
        });
        openSesameAnimator.start();
    }

    private void applyOpenSesameLayout(int width) {
        if (bannerView == null || width <= 0) {
            return;
        }
        float p = clamp(openSesameProgress, 0f, 1f);
        float curLeft = sesameStartLeft + (0f - sesameStartLeft) * p;
        float curTop = sesameStartTop + (0f - sesameStartTop) * p;
        float curW = sesameStartWidth + (width - sesameStartWidth) * p;
        float targetH = sesameTargetHeight > 0f ? sesameTargetHeight : getHeight();
        float curH = sesameStartHeight + (targetH - sesameStartHeight) * p;

        layoutChildAt(bannerView, Math.round(curLeft), Math.round(curTop), Math.max(1, Math.round(curW)), Math.max(1, Math.round(curH)));
        bannerView.setPivotX(0f);
        bannerView.setPivotY(0f);
        bannerView.setScaleX(1f);
        bannerView.setScaleY(1f);
        bannerView.setTranslationX(0f);
        bannerView.setRotation(0f);
        bannerView.setAlpha(1f);

        float elevFade = 1f - clamp(p * 2.5f, 0f, 1f);
        bannerView.setElevation(elevFade <= 0f ? 0f : sesameBannerBaseElevationPx * elevFade);

        float baseCorner = hasCalculatedBannerSize() ? unfocusedBannerCornerRadiusPx : bannerCornerRadiusPx;
        float curRadius = baseCorner * (1f - p);
        if (curRadius <= 0.25f) {
            if (lastSesameOutlineRadius != 0f) {
                lastSesameOutlineRadius = 0f;
                bannerView.setTag(R.id.banner_app_name, Float.valueOf(0f));
                bannerView.invalidateOutline();
                bannerView.setClipToOutline(false);
            }
        } else if (lastSesameOutlineRadius < 0f || Math.abs(curRadius - lastSesameOutlineRadius) >= 0.35f) {
            lastSesameOutlineRadius = curRadius;
            bannerView.setClipToOutline(true);
            bannerView.setTag(R.id.banner_app_name, Float.valueOf(curRadius));
            bannerView.invalidateOutline();
        }

        float uiFade = 1f - clamp(p * 2.1f, 0f, 1f);
        AppResult.BannerViewHolder holder = AppResult.obtainBannerHolder(bannerView, true);
        if (uiFade <= 0f) {
            if (holder.outlineView != null && holder.outlineView.getVisibility() != View.GONE) {
                holder.outlineView.setAlpha(0f);
                holder.outlineView.setVisibility(View.GONE);
            }
            if (holder.scrimView != null && holder.scrimView.getVisibility() != View.GONE) {
                holder.scrimView.setAlpha(0f);
                holder.scrimView.setVisibility(View.GONE);
            }
            if (holder.headerView != null && holder.headerView.getVisibility() != View.GONE) {
                holder.headerView.setAlpha(0f);
                holder.headerView.setVisibility(View.GONE);
            }
        } else {
            if (holder.outlineView != null) {
                holder.outlineView.setAlpha(uiFade);
            }
            if (holder.scrimView != null) {
                holder.scrimView.setAlpha(uiFade);
            }
            if (holder.headerView != null) {
                holder.headerView.setAlpha(uiFade);
            } else {
                if (holder.headerIconView != null && holder.headerIconView.getVisibility() == View.VISIBLE) {
                    holder.headerIconView.setAlpha(uiFade);
                }
                holder.appNameView.setAlpha(uiFade);
                holder.metaView.setAlpha(uiFade);
            }
        }

        if (holder.snapshotView != null && greyscaleSnapshots && holder.snapshotView.getVisibility() == View.VISIBLE) {
            float sat = clamp((p - 0.1f) * 1.4f, 0f, 1f);
            int satBucket = Math.round(sat * SESAME_SAT_STEPS);
            if (satBucket <= 0) {
                if (lastSesameSatBucket != 0) {
                    lastSesameSatBucket = 0;
                    holder.snapshotView.setColorFilter(AppResult.getGreyscaleColorFilter());
                }
            } else if (satBucket >= SESAME_SAT_STEPS) {
                if (lastSesameSatBucket < SESAME_SAT_STEPS) {
                    lastSesameSatBucket = SESAME_SAT_STEPS;
                    holder.snapshotView.setColorFilter(null);
                }
            } else if (satBucket != lastSesameSatBucket) {
                lastSesameSatBucket = satBucket;
                holder.snapshotView.setColorFilter(SESAME_SAT_FILTERS[satBucket]);
            }
        }
        applyBannerThumbnailParallax(lastBannerParallaxDy * (1f - p), lastBannerParallaxTx * (1f - p));
    }

    private static float rubberBand(float distance, float range) {
        if (distance <= 0f || range <= 0f) {
            return 0f;
        }
        return (distance * range) / (distance + range);
    }

    private static float clamp(float val, float min, float max) {
        return Math.max(min, Math.min(max, val));
    }

    private static void cancelAnimator(@Nullable ValueAnimator animator) {
        if (animator != null) {
            animator.removeAllListeners();
            animator.removeAllUpdateListeners();
            if (animator.isRunning()) {
                animator.cancel();
            }
        }
    }
}
