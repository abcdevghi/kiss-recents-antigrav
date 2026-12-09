package fr.neamar.kiss;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.ComponentCallbacks2;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.database.DataSetObserver;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.PowerManager;
import android.os.RemoteException;
import android.os.SystemClock;
import android.text.TextUtils;
import android.text.format.Formatter;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import android.window.SplashScreenView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

import fr.neamar.kiss.adapter.RecordAdapter;
import fr.neamar.kiss.pojo.AppPojo;
import fr.neamar.kiss.result.AppResult;
import fr.neamar.kiss.result.Result;
import fr.neamar.kiss.searcher.HistorySearcher;
import fr.neamar.kiss.searcher.QueryInterface;
import fr.neamar.kiss.searcher.SearchHandler;
import fr.neamar.kiss.searcher.Searcher;
import fr.neamar.kiss.settings.ConfigSlots;
import fr.neamar.kiss.ui.ListPopup;
import fr.neamar.kiss.ui.RecentsCarouselView;
import fr.neamar.kiss.ui.WallpaperClearLayout;
import fr.neamar.kiss.utils.DrawableUtils;
import fr.neamar.kiss.utils.Log;
import fr.neamar.kiss.utils.Prefs;
import fr.neamar.kiss.utils.RecentsBridgeClient;
import fr.neamar.kiss.utils.RunningApps;
import fr.neamar.kiss.utils.SystemBars;
import fr.neamar.kiss.utils.Utilities;
import fr.neamar.kiss.utils.WallpaperBlurCache;

/**
 * The only screen: a list of recently used apps, a bar that sends the user Home when tapped,
 * a button to clear all recents and a button opening the settings.
 */
public class MainActivity extends Activity implements QueryInterface {

    public static final String START_LOAD = "fr.neamar.summon.START_LOAD";
    public static final String LOAD_OVER = "fr.neamar.summon.LOAD_OVER";
    public static final String REFRESH_FAVORITES = "fr.neamar.summon.REFRESH_FAVORITES";

    /** Put by the LSPosed hook on the intent it opens this screen with when the recents button is pressed */
    public static final String EXTRA_RECENTS_PRESSED = "fr.neamar.kiss.RECENTS_PRESSED";
    public static final String EXTRA_OPENED_FROM_HOME = "fr.neamar.kiss.OPENED_FROM_HOME";
    public static final String EXTRA_PRESS_UPTIME_MS = "fr.neamar.kiss.PRESS_UPTIME_MS";
    public static final String EXTRA_SESSION_START_UPTIME_MS = "fr.neamar.kiss.SESSION_START_UPTIME_MS";
    public static final String EXTRA_PRESS_COUNT = "fr.neamar.kiss.PRESS_COUNT";
    public static final String EXTRA_PRESS_SEQUENCE = "fr.neamar.kiss.PRESS_SEQUENCE";
    /** Minimum gap between two human taps; anything faster is a duplicate hook callback. */
    private static final long DUPLICATE_BOUNCE_WINDOW_MS = 105;
    /** A second press of recents within this window while Recents is open switches to the previous app. */
    private static final long DOUBLE_PRESS_WINDOW_MS = 1500;
    private static final long CACHED_TASKS_MAX_AGE_MS = 2500;

    private static final String TAG = "MainActivity";

    public RecordAdapter adapter;
    public SharedPreferences prefs;
    public RecentsCarouselView carousel;

    private WallpaperClearLayout rootLayout;
    private View listContainer;
    private View searchBarView;
    private View homeBarView;
    private TextView maxRamText;
    private LinearLayout quickConfigBar;
    private View emptyListView;
    private View launcherButton;
    private View loaderSpinner;
    private ListPopup mPopup;
    private String appearanceSignature;
    private boolean started;
    private boolean resumed;
    private boolean stoppedWhileUnlocked;
    private boolean explicitlyNavigatedAway;
    private boolean lockedWhileInRecents;
    private boolean homeSentForCurrentLock;
    private boolean sessionOpenedFromHome;
    private boolean userInteractedInRecents;
    private boolean resetCarouselOnNextResume;
    private boolean lastFocusCurrentApp;
    private boolean lastReverseOrder;
    private boolean lastSelectedBanner;
    private boolean lastCarouselArc;
    private boolean lastRamHistorySort;
    private boolean lastWallpaperEnabled;
    private boolean lastDimOverlay;
    private boolean lastBlurEnabled;
    private boolean lastNativeBlur;
    private boolean lastHasCachedBlur;
    private boolean openingSettings;
    private boolean recreatingActivity;
    private boolean isFastFinishing;
    private boolean backCallbackRegistered;
    @Nullable
    private OnBackInvokedCallback contextMenuBackCallback;
    private float launchTransitionAlpha = 1f;
    private float launchTransitionTx = 0f;
    private float openSesameFadeAlpha = 1f;
    private boolean openSesameContainerElevated = false;
    private final Appearance.BlurWipeState blurWipeState = new Appearance.BlurWipeState();
    private long lastRecentsPress;
    private long sessionStartUptimeMs;
    private long lastPressSequence;
    private long lastPausedUptimeMs;
    @Nullable
    private BroadcastReceiver screenLockReceiver;
    private final Runnable updateRamRunnable = this::updateTotalRamDisplay;
    private final IBinder homeExitBinder = new Binder() {
        @Override
        protected boolean onTransact(int code, @NonNull Parcel data, @Nullable Parcel reply, int flags)
                throws RemoteException {
            if (code == INTERFACE_TRANSACTION) {
                if (reply != null) {
                    reply.writeString(RecentsBridgeClient.HOME_LISTENER_DESCRIPTOR);
                }
                return true;
            }
            if (code == RecentsBridgeClient.CB_ON_HOME_PRESSED) {
                data.enforceInterface(RecentsBridgeClient.HOME_LISTENER_DESCRIPTOR);
                runOnUiThread(() -> {
                    if (!resumed || isFinishing() || isDestroyed()) {
                        return;
                    }
                    dismissPopup();
                    goHome();
                });
                return true;
            }
            return super.onTransact(code, data, reply, flags);
        }
    };

    @Override
    public void onCreate(Bundle savedInstanceState) {
        openingSettings = false;
        recreatingActivity = false;
        isFastFinishing = false;
        boolean isKissApp = getApplication() instanceof KissApplication;
        Intent launchIntent = getIntent();
        if (isKissApp) {
            prefs = Prefs.getDefaultSharedPreferences(this);
            ConfigSlots.migrateLegacyPrefsIfNeeded(prefs);
            RecentsBridgeClient.attachFromIntent(launchIntent);
            if (canHandleColdDoubleTapEarly(launchIntent)) {
                isFastFinishing = true;
                super.onCreate(savedInstanceState);
                disableActivityTransition();
                executeColdDoubleTap(launchIntent);
                return;
            }
            // Theme must be applied before super.onCreate() so window attributes initialize cleanly
            Appearance.applyTheme(this, prefs);
            appearanceSignature = Appearance.signature(prefs);
            UIColors.clearColorCache();
        }

        super.onCreate(savedInstanceState);

        // During a full backup restore, Android may start the process in restricted mode with a plain Application.
        if (!isKissApp) {
            Log.w(TAG, "Not running in KissApplication, process is likely in restricted mode (backup/restore)");
            finish();
            return;
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            getSplashScreen().setOnExitAnimationListener(SplashScreenView::remove);
        }

        disableActivityTransition();
        UIColors.updateThemePrimaryColor(this);

        KissApplication.getApplication(this).getDataHandler().setMainActivity(this);

        setContentView(R.layout.main);
        View contentView = findViewById(android.R.id.content);
        SystemBars.applyInsets(contentView, contentView);

        boolean wallpaperEnabled = Appearance.isWallpaperEnabled(prefs);
        rootLayout = findViewById(R.id.mainRoot);
        listContainer = findViewById(R.id.resultLayout);
        searchBarView = findViewById(R.id.searchEditLayout);
        homeBarView = findViewById(R.id.homeBar);
        maxRamText = findViewById(R.id.maxRamText);
        quickConfigBar = findViewById(R.id.quickConfigBar);
        carousel = findViewById(R.id.recentsCarousel);
        carousel.setTransparentViewport(wallpaperEnabled);
        if (prefs.getBoolean("launch-entrance-anim", false)) {
            blurWipeState.set(Appearance.BLUR_WIPE_SHOW, 0f);
            if (rootLayout != null) {
                rootLayout.setBlurWipe(Appearance.BLUR_WIPE_SHOW, 0f);
            }
        }
        syncWallpaperEffects(true);
        Appearance.applyRoundedCorners(prefs, searchBarView, listContainer);
        emptyListView = findViewById(android.R.id.empty);
        launcherButton = findViewById(R.id.launcherButton);
        loaderSpinner = findViewById(R.id.loaderBar);
        ImageView clearButton = findViewById(R.id.clearButton);

        boolean providersLoaded = KissApplication.getApplication(this).getDataHandler().isAllProvidersLoaded();
        displayLoader(!providersLoaded);

        adapter = new RecordAdapter(this, new ArrayList<>());
        syncFeaturePrefs(true);
        carousel.setCallback(new RecentsCarouselView.Callback() {
            @Override
            public boolean canDismiss(Result<?> result) {
                return result instanceof AppResult && canControlRecents();
            }

            @Override
            public boolean includeInClearAll(Result<?> result) {
                if (!(result instanceof AppResult)) {
                    return false;
                }
                AppResult appResult = (AppResult) result;
                // Apps marked "Don't clear" keep running
                if (KeepAlive.isKept(MainActivity.this, appResult.getPackageName())) {
                    return false;
                }
                // Optionally protect top 5 history tasks from Clear All
                if (prefs != null
                        && prefs.getBoolean("clear-all-keep-history", false)
                        && appResult.getPojo().isTopHistory) {
                    return false;
                }
                return true;
            }

            @Override
            public void onDismissed(List<Result<?>> results) {
                userInteractedInRecents = true;
                stopApps(results);
                adapter.removeResults(results);
                if (maxRamText != null) {
                    maxRamText.removeCallbacks(updateRamRunnable);
                    maxRamText.postDelayed(updateRamRunnable, 350L);
                }
            }

            @Override
            public void onLaunchSelected(Result<?> result, @Nullable View sourceView) {
                explicitlyNavigatedAway = true;
                resetCarouselOnNextResume = true;
                resetRecentsPressState();
                RecentsBridgeClient.notifyRecentsLeft();
                updateHomeExitListener();
                if (sourceView != null && Boolean.TRUE.equals(sourceView.getTag(R.id.banner_scrim))) {
                    disableActivityTransition();
                }
                result.launch(MainActivity.this, sourceView, MainActivity.this);
            }

            @Override
            public void onKeepAliveToggled() {
                userInteractedInRecents = true;
                carousel.refreshAllBoundItems();
            }

            @Override
            public void onExternalNavigation() {
                explicitlyNavigatedAway = true;
                resetCarouselOnNextResume = true;
                resetRecentsPressState();
                RecentsBridgeClient.notifyRecentsLeft();
                updateHomeExitListener();
            }

            @Override
            public void onUserInteracted() {
                userInteractedInRecents = true;
            }

            @Override
            public void onOpenSesameProgress(float progress) {
                float nextAlpha = Math.max(0f, 1f - progress * 2.2f);
                if (nextAlpha != openSesameFadeAlpha) {
                    openSesameFadeAlpha = nextAlpha;
                    if (searchBarView != null) {
                        searchBarView.setAlpha(openSesameFadeAlpha);
                    }
                    applyMaxRamTransforms();
                }
                if (listContainer != null) {
                    boolean wantElevated = progress > 0f;
                    if (wantElevated != openSesameContainerElevated) {
                        openSesameContainerElevated = wantElevated;
                        if (wantElevated) {
                            listContainer.setClipToOutline(false);
                            listContainer.setTranslationZ(32f);
                        } else {
                            listContainer.setTranslationZ(0f);
                        }
                    }
                }
            }

            @Override
            public void onLaunchTransitionChanged(float alphaFactor, float translationXPx) {
                launchTransitionAlpha = alphaFactor;
                launchTransitionTx = translationXPx;
                applyMaxRamTransforms();
            }

            @Override
            public void onWallpaperBlurWipeChanged(int mode, float progress) {
                boolean changed = blurWipeState.set(mode, progress);
                if (rootLayout != null) {
                    rootLayout.setBlurWipe(mode, progress);
                }
                if (changed && lastWallpaperEnabled && lastBlurEnabled && lastHasCachedBlur && getWindow() != null) {
                    getWindow().getDecorView().invalidate();
                }
            }

            @Override
            public void onLabelsReadyForDeferredWork() {
                if (prefs != null && Appearance.isWallpaperEnabled(prefs) && Appearance.isBlurEnabled(prefs)
                        && WallpaperBlurCache.get(MainActivity.this) == null) {
                    requestWallpaperBlurAsync();
                }
                if (RecentsBridgeClient.isAvailable() && !isRootActivated() && RunningApps.isBridgeMemoryStale()) {
                    RunningApps.refreshBridgeMemoryAsync(MainActivity.this::refreshSearchRecordsQuietly);
                }
            }

            @Override
            public void onContextMenuOpenChanged(boolean open) {
                updateBackCallback(open);
            }
        });
        carousel.setAdapter(adapter);
        carousel.resetSelection();

        // Show a message when nothing is open
        adapter.registerDataSetObserver(new DataSetObserver() {
            @Override
            public void onChanged() {
                super.onChanged();
                boolean empty = adapter.isEmpty();
                listContainer.setVisibility(empty ? View.GONE : View.VISIBLE);
                emptyListView.setVisibility(empty ? View.VISIBLE : View.GONE);
                carousel.onDatasetChanged(false);
                if (rootLayout != null) {
                    rootLayout.invalidate();
                }
            }
        });

        // The search bar only sends the user Home
        searchBarView.setOnClickListener(v -> goHome());
        homeBarView.setOnClickListener(v -> goHome());

        // Left button: settings on tap, quick config load on horizontal drag
        launcherButton.setOnClickListener(v -> {
            openingSettings = true;
            explicitlyNavigatedAway = true;
            resetRecentsPressState();
            RecentsBridgeClient.notifyRecentsLeft();
            updateHomeExitListener();
            startActivity(new Intent(this, SettingsActivity.class));
        });
        setupLauncherQuickConfigDrag();

        // Right button: clear all recents
        clearButton.setOnClickListener(v -> {
            userInteractedInRecents = true;
            clearAllRecents();
        });

        updateTotalRamDisplay();
        registerScreenLockReceiver();
        handleRecentsPress(launchIntent, true, false);
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (isFastFinishing) {
            return;
        }
        started = true;
        stoppedWhileUnlocked = false;
        if (sessionStartUptimeMs == 0L) {
            sessionStartUptimeMs = SystemClock.uptimeMillis();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (isFastFinishing) {
            return;
        }
        openingSettings = false;

        if (lockedWhileInRecents) {
            lockedWhileInRecents = false;
            homeSentForCurrentLock = false;
            goHome();
            return;
        }

        resumed = true;
        explicitlyNavigatedAway = false;
        stoppedWhileUnlocked = false;
        lastPausedUptimeMs = 0L;
        if (rootLayout != null && rootLayout.getVisibility() != View.VISIBLE) {
            rootLayout.setVisibility(View.VISIBLE);
        }

        if (!Appearance.signature(prefs).equals(appearanceSignature)) {
            // The appearance was imported while this screen was open: rebuild it with the new theme
            recreatingActivity = true;
            recreate();
            return;
        }

        dismissPopup();
        resetOpenSesameUi();
        syncWallpaperEffects(false);
        syncFeaturePrefs(false);
        updateTotalRamDisplay();
        updateHomeExitListener();

        if (KissApplication.getApplication(this).getDataHandler().isAllProvidersLoaded()) {
            displayLoader(false);
        }

        if (resetCarouselOnNextResume) {
            resetCarouselOnNextResume = false;
            if (carousel != null) {
                carousel.closeContextMenu();
                carousel.resetSelection();
            }
        }

        // Open apps change while we are in the background: always rebuild the list
        updateSearchRecords();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (isFastFinishing) {
            return;
        }
        resumed = false;
        updateHomeExitListener();
        hideQuickConfigBar();
        lastPausedUptimeMs = SystemClock.uptimeMillis();
        if (!explicitlyNavigatedAway && isDeviceLockedOrScreenOff()) {
            triggerLockToHome();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (isFastFinishing) {
            RecentsBridgeClient.notifyRecentsLeft();
            if (!isFinishing() && !isDestroyed()) {
                disableActivityTransition();
                finish();
            }
            return;
        }
        started = false;
        resumed = false;
        updateBackCallback(false);
        updateHomeExitListener();
        hideQuickConfigBar();
        if (!explicitlyNavigatedAway && !lockedWhileInRecents && isDeviceLockedOrScreenOff()) {
            triggerLockToHome();
        } else if (!lockedWhileInRecents) {
            stoppedWhileUnlocked = true;
        }
        if (!lockedWhileInRecents && rootLayout != null && rootLayout.getVisibility() != View.VISIBLE) {
            rootLayout.setVisibility(View.VISIBLE);
        }
        resetCarouselOnNextResume = true;
        resetRecentsPressState();
        resetOpenSesameUi();
        if (carousel != null) {
            carousel.cancelHomeExitAnimation();
            carousel.closeContextMenu();
            carousel.resetSelection();
            carousel.releaseTransientMemory();
        }
        if (!openingSettings && !recreatingActivity && !isChangingConfigurations()) {
            RecentsBridgeClient.notifyRecentsLeft();
            if (!isFinishing() && !isDestroyed()) {
                disableActivityTransition();
                finish();
            }
        }
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN && adapter != null) {
            adapter.trimCachedIcons(level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ? 0 : 12);
        }
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (prefs != null && !isFastFinishing) {
            UIColors.clearColorCache();
            recreatingActivity = true;
            recreate();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        RecentsBridgeClient.attachFromIntent(intent);
        if (isFastFinishing || adapter == null) {
            return;
        }
        boolean wasNavigatedAway = explicitlyNavigatedAway;
        openingSettings = false;
        lockedWhileInRecents = false;
        homeSentForCurrentLock = false;
        explicitlyNavigatedAway = false;
        stoppedWhileUnlocked = false;
        if (rootLayout != null && rootLayout.getVisibility() != View.VISIBLE) {
            rootLayout.setVisibility(View.VISIBLE);
        }
        disableActivityTransition();
        setIntent(intent);
        if (carousel != null) {
            carousel.cancelHomeExitAnimation();
        }
        resetOpenSesameUi();
        syncWallpaperEffects(false);
        syncFeaturePrefs(false);
        updateTotalRamDisplay();
        updateHomeExitListener();
        handleRecentsPress(intent, false, wasNavigatedAway);
    }

    private void updateBackCallback(boolean register) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return;
        }
        if (register) {
            if (backCallbackRegistered) {
                return;
            }
            if (contextMenuBackCallback == null) {
                contextMenuBackCallback = () -> {
                    if (carousel != null && carousel.isContextMenuOpen()) {
                        carousel.closeContextMenu();
                    }
                };
            }
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, contextMenuBackCallback);
            backCallbackRegistered = true;
        } else if (backCallbackRegistered && contextMenuBackCallback != null) {
            try {
                getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(contextMenuBackCallback);
            } catch (IllegalArgumentException ignored) {
            }
            backCallbackRegistered = false;
        }
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (carousel != null && carousel.isContextMenuOpen()) {
            carousel.closeContextMenu();
            return;
        }
        RecentsBridgeClient.notifyRecentsLeft();
        super.onBackPressed();
    }

    private void syncFeaturePrefs(boolean initial) {
        if (prefs == null || carousel == null) {
            return;
        }
        ConfigSlots.migrateLegacyPrefsIfNeeded(prefs);

        boolean focusCurrent = prefs.getBoolean("focus-current-app", false);
        boolean reverseOrder = prefs.getBoolean("reverse-order", false);
        boolean ramHistorySort = prefs.getBoolean("ram-history-sort", false);
        boolean ramHistorySeparators = prefs.getBoolean("ram-history-separators", false);

        boolean selectedBanner = prefs.getBoolean("selected-banner", false);
        boolean moreBanners = prefs.getBoolean("more-banners", false);
        boolean moreBannersAll = prefs.getBoolean("more-banners-all", false);
        boolean moreBannersCalculatedSize = prefs.getBoolean("more-banners-calculated-size", false);
        boolean selectedBannerIcon = prefs.getBoolean("selected-banner-icon", false);
        boolean selectedBannerOutline = prefs.getBoolean("selected-banner-outline", false);
        boolean greyscale = prefs.getBoolean("snapshot-greyscale", false);
        boolean thumbnailParallax = prefs.getBoolean("thumbnail-parallax", false);
        boolean clearDeadThumbnails = prefs.getBoolean("clear-dead-thumbnails", false);

        boolean carouselArc = prefs.getBoolean("carousel-arc", false);
        boolean carouselDepthEffects = prefs.getBoolean("carousel-depth-effects", false);
        boolean tiltSwayOvershoot = prefs.getBoolean("tilt-sway-overshoot", false);
        boolean tactileScrollSnapping = prefs.getBoolean("tactile-scroll-snapping", false);
        boolean launchEntranceAnim = prefs.getBoolean("launch-entrance-anim", false);
        boolean openSesame = prefs.getBoolean("open-sesame", false);
        boolean curvedContextMenu = prefs.getBoolean("curved-context-menu", false);
        boolean showScrollbar = prefs.getBoolean("show-scrollbar", false);

        if (!initial && (focusCurrent != lastFocusCurrentApp
                || reverseOrder != lastReverseOrder
                || selectedBanner != lastSelectedBanner
                || carouselArc != lastCarouselArc
                || ramHistorySort != lastRamHistorySort)) {
            resetCarouselOnNextResume = true;
        }
        lastFocusCurrentApp = focusCurrent;
        lastReverseOrder = reverseOrder;
        lastSelectedBanner = selectedBanner;
        lastCarouselArc = carouselArc;
        lastRamHistorySort = ramHistorySort;

        if (!initial && searchBarView != null && listContainer != null) {
            Appearance.applyRoundedCorners(prefs, searchBarView, listContainer);
        }

        carousel.setSelectedBanner(selectedBanner);
        carousel.setMoreBanners(moreBanners, moreBannersAll, moreBannersCalculatedSize);
        carousel.setSelectedBannerIcon(selectedBannerIcon);
        carousel.setSelectedBannerOutline(selectedBannerOutline);
        carousel.setGreyscaleSnapshots(greyscale);
        carousel.setThumbnailParallax(thumbnailParallax);
        carousel.setClearDeadThumbnails(clearDeadThumbnails);

        carousel.setCarouselArc(carouselArc);
        carousel.setCarouselDepthEffects(carouselDepthEffects);
        carousel.setTiltSwayOvershoot(tiltSwayOvershoot);
        carousel.setTactileScrollSnapping(tactileScrollSnapping);
        carousel.setLaunchEntranceAnim(launchEntranceAnim);
        carousel.setOpenSesame(openSesame);
        carousel.setCurvedContextMenu(curvedContextMenu);
        carousel.setShowScrollbar(showScrollbar);

        carousel.setRamHistorySort(ramHistorySort, ramHistorySeparators);
        carousel.setFocusCurrentApp(focusCurrent);
        carousel.setReverseOrder(reverseOrder);

        if (!initial) {
            updateHomeExitListener();
        }
    }

    private void resetOpenSesameUi() {
        if (carousel != null) {
            carousel.resetOpenSesame();
        }
        openSesameFadeAlpha = 1f;
        if (searchBarView != null) {
            searchBarView.setAlpha(1f);
        }
        applyMaxRamTransforms();
        if (listContainer != null) {
            listContainer.setTranslationZ(0f);
            if (prefs != null) {
                Appearance.applyRoundedCorners(prefs, searchBarView, listContainer);
            }
        }
    }

    private void applyMaxRamTransforms() {
        if (maxRamText == null) {
            return;
        }
        maxRamText.setAlpha(0.8f * launchTransitionAlpha * openSesameFadeAlpha);
        maxRamText.setTranslationX(launchTransitionTx);
    }

    private void updateTotalRamDisplay() {
        if (maxRamText == null || prefs == null) {
            return;
        }
        if (!prefs.getBoolean("show-total-ram", false)) {
            maxRamText.setText("");
            maxRamText.setVisibility(View.GONE);
            return;
        }
        ActivityManager am = ContextCompat.getSystemService(this, ActivityManager.class);
        if (am == null) {
            maxRamText.setText("");
            maxRamText.setVisibility(View.GONE);
            return;
        }
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        if (mi.totalMem <= 0L) {
            maxRamText.setText("");
            maxRamText.setVisibility(View.GONE);
            return;
        }
        long usedBytes = Math.max(0L, mi.totalMem - mi.availMem);
        String usedStr = Formatter.formatShortFileSize(this, usedBytes);
        String totalStr = Formatter.formatShortFileSize(this, mi.totalMem);
        boolean alignLeft = prefs.getBoolean("total-ram-align-left", false);
        int defaultPadH = getResources().getDimensionPixelSize(R.dimen.launcher_button_width);
        int startPad = alignLeft ? DrawableUtils.dpToPx(this, 42f) : defaultPadH;
        maxRamText.setPaddingRelative(startPad, 0, defaultPadH, 0);
        maxRamText.setGravity(alignLeft ? (Gravity.START | Gravity.CENTER_VERTICAL) : Gravity.CENTER);
        maxRamText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        maxRamText.setText(getString(R.string.total_ram_format, usedStr, totalStr));
        maxRamText.setVisibility(View.VISIBLE);
        applyMaxRamTransforms();
    }

    private void updateHomeExitListener() {
        boolean enable = resumed
                && !explicitlyNavigatedAway
                && !lockedWhileInRecents
                && prefs != null
                && prefs.getBoolean("launch-entrance-anim", false)
                && (carousel == null || !carousel.isHomeExitActive());
        RecentsBridgeClient.setHomeExitListener(enable ? homeExitBinder : null, enable);
    }

    private void setupLauncherQuickConfigDrag() {
        if (launcherButton == null || quickConfigBar == null) {
            return;
        }
        final int touchSlop = ViewConfiguration.get(this).getScaledTouchSlop();
        final float cancelZonePx = DrawableUtils.dpToPx(this, 24f);
        final float maxTugPx = DrawableUtils.dpToPx(this, 10f);
        final List<Integer> optionSlots = new ArrayList<>(ConfigSlots.SLOT_COUNT + 1);
        final List<TextView> optionViews = new ArrayList<>(ConfigSlots.SLOT_COUNT + 1);
        final int[] barScreenLoc = new int[2];

        launcherButton.setOnTouchListener(new View.OnTouchListener() {
            private float downRawX;
            private float downRawY;
            private boolean dragging;
            private boolean disallowed;
            private int activeOptionIdx = -1;

            @Override
            public boolean onTouch(View v, MotionEvent event) {
                if (v.getVisibility() != View.VISIBLE) {
                    return false;
                }
                boolean isRtl = rootLayout != null && rootLayout.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downRawX = event.getRawX();
                        downRawY = event.getRawY();
                        dragging = false;
                        disallowed = false;
                        activeOptionIdx = -1;
                        return false;

                    case MotionEvent.ACTION_MOVE: {
                        float rawDx = event.getRawX() - downRawX;
                        float rawDy = event.getRawY() - downRawY;
                        float inwardDx = isRtl ? -rawDx : rawDx;
                        if (!dragging) {
                            if (Math.abs(rawDy) > touchSlop && Math.abs(rawDy) > Math.abs(rawDx)) {
                                disallowed = true;
                                return false;
                            }
                            if (disallowed || inwardDx <= touchSlop || Math.abs(rawDx) <= Math.abs(rawDy)) {
                                return false;
                            }
                            dragging = true;
                            v.setPressed(false);
                            ViewParent parent = v.getParent();
                            if (parent != null) {
                                parent.requestDisallowInterceptTouchEvent(true);
                            }
                            populateQuickConfigOptions(optionSlots, optionViews);
                            showQuickConfigBar();
                        }

                        float tugRatio = Math.max(-1f, Math.min(1f, inwardDx / (cancelZonePx * 3f)));
                        float signedTug = (isRtl ? -1f : 1f) * tugRatio * maxTugPx;
                        v.setTranslationX(signedTug);
                        v.setScaleX(1.06f);
                        v.setScaleY(1.06f);

                        int nextIdx = resolveQuickConfigHover(
                                event.getRawX(), inwardDx, cancelZonePx, isRtl, optionViews, barScreenLoc);
                        if (nextIdx != activeOptionIdx) {
                            activeOptionIdx = nextIdx;
                            updateQuickConfigHighlight(optionViews, activeOptionIdx);
                            if (activeOptionIdx >= 0) {
                                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                            }
                        }
                        return true;
                    }

                    case MotionEvent.ACTION_UP: {
                        if (!dragging) {
                            return false;
                        }
                        int chosenIdx = activeOptionIdx;
                        int chosenSlot = (chosenIdx >= 0 && chosenIdx < optionSlots.size())
                                ? optionSlots.get(chosenIdx) : Integer.MIN_VALUE;
                        resetDragVisuals(v);
                        hideQuickConfigBar();
                        dragging = false;
                        activeOptionIdx = -1;
                        if (chosenSlot != Integer.MIN_VALUE) {
                            int haptic = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                                    ? HapticFeedbackConstants.CONFIRM
                                    : HapticFeedbackConstants.CLOCK_TICK;
                            v.performHapticFeedback(haptic);
                            applyQuickConfigSlot(chosenSlot);
                        }
                        return true;
                    }

                    case MotionEvent.ACTION_CANCEL:
                        if (!dragging) {
                            return false;
                        }
                        resetDragVisuals(v);
                        hideQuickConfigBar();
                        dragging = false;
                        activeOptionIdx = -1;
                        return true;

                    default:
                        return dragging;
                }
            }

            private void resetDragVisuals(View v) {
                v.setTranslationX(0f);
                v.setScaleX(1f);
                v.setScaleY(1f);
            }
        });
    }

    private void populateQuickConfigOptions(List<Integer> optionSlots, List<TextView> optionViews) {
        optionSlots.clear();
        optionViews.clear();
        quickConfigBar.removeAllViews();

        GradientDrawable barBg = new GradientDrawable();
        barBg.setColor(0xDD1A1D24);
        barBg.setCornerRadius(DrawableUtils.dpToPx(this, 20f));
        barBg.setStroke(Math.max(1, DrawableUtils.dpToPx(this, 1f)), 0x33FFFFFF);
        quickConfigBar.setBackground(barBg);
        int pad = DrawableUtils.dpToPx(this, 4f);
        quickConfigBar.setPadding(pad, pad, pad, pad);

        for (int i = 0; i < ConfigSlots.SLOT_COUNT; i++) {
            ConfigSlots.SlotInfo info = ConfigSlots.getSlotInfo(this, i);
            if (!info.empty) {
                String label = info.name != null
                        ? info.name
                        : getString(R.string.config_slot_default_title, i + 1);
                addQuickConfigChip(i, label, optionSlots, optionViews);
            }
        }
        addQuickConfigChip(-1, getString(R.string.quick_config_empty), optionSlots, optionViews);
        updateQuickConfigHighlight(optionViews, -1);
    }

    private void addQuickConfigChip(int slotIndex, String label,
                                    List<Integer> optionSlots, List<TextView> optionViews) {
        TextView chip = new TextView(this);
        chip.setText(label);
        chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        chip.setSingleLine(true);
        chip.setEllipsize(TextUtils.TruncateAt.END);
        chip.setMaxWidth(DrawableUtils.dpToPx(this, 108f));
        chip.setGravity(Gravity.CENTER);
        int padH = DrawableUtils.dpToPx(this, 11f);
        int padV = DrawableUtils.dpToPx(this, 6f);
        chip.setPadding(padH, padV, padH, padV);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        int gap = DrawableUtils.dpToPx(this, 2f);
        lp.setMarginStart(gap);
        lp.setMarginEnd(gap);
        quickConfigBar.addView(chip, lp);
        optionSlots.add(slotIndex);
        optionViews.add(chip);
    }

    private void updateQuickConfigHighlight(List<TextView> optionViews, int activeIdx) {
        int accent = UIColors.getPrimaryColor(this);
        if (Color.alpha(accent) == 0) {
            accent = UIColors.COLOR_DEFAULT;
        }
        int activeText = ColorUtils.calculateContrast(Color.BLACK, accent)
                >= ColorUtils.calculateContrast(Color.WHITE, accent) ? Color.BLACK : Color.WHITE;
        float radius = DrawableUtils.dpToPx(this, 16f);

        for (int i = 0; i < optionViews.size(); i++) {
            TextView chip = optionViews.get(i);
            if (i == activeIdx) {
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(accent);
                bg.setCornerRadius(radius);
                chip.setBackground(bg);
                chip.setTextColor(activeText);
            } else {
                chip.setBackground(null);
                chip.setTextColor(0xD9FFFFFF);
            }
        }
    }

    private int resolveQuickConfigHover(float rawX, float inwardDx, float cancelZonePx,
                                        boolean isRtl, List<TextView> optionViews, int[] barLoc) {
        if (optionViews.isEmpty() || inwardDx < cancelZonePx) {
            return -1;
        }
        if (quickConfigBar.getWidth() > 0) {
            quickConfigBar.getLocationOnScreen(barLoc);
            float localX = rawX - barLoc[0];
            for (int i = 0; i < optionViews.size(); i++) {
                View chip = optionViews.get(i);
                if (localX >= chip.getLeft() && localX <= chip.getRight()) {
                    return i;
                }
            }
            View first = optionViews.get(0);
            View last = optionViews.get(optionViews.size() - 1);
            if (isRtl) {
                if (localX > first.getRight()) {
                    return 0;
                }
                if (localX < last.getLeft()) {
                    return optionViews.size() - 1;
                }
            } else {
                if (localX < first.getLeft()) {
                    return 0;
                }
                if (localX > last.getRight()) {
                    return optionViews.size() - 1;
                }
            }
        }
        float stepPx = DrawableUtils.dpToPx(this, 72f);
        int idx = (int) ((inwardDx - cancelZonePx) / Math.max(1f, stepPx));
        return Math.max(0, Math.min(optionViews.size() - 1, idx));
    }

    private void showQuickConfigBar() {
        if (quickConfigBar == null) {
            return;
        }
        quickConfigBar.animate().cancel();
        quickConfigBar.setVisibility(View.VISIBLE);
        quickConfigBar.setAlpha(0f);
        quickConfigBar.setTranslationY(DrawableUtils.dpToPx(this, 6f));
        quickConfigBar.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(110L)
                .setListener(null)
                .start();
    }

    private void hideQuickConfigBar() {
        if (quickConfigBar == null || quickConfigBar.getVisibility() != View.VISIBLE) {
            return;
        }
        quickConfigBar.animate().cancel();
        quickConfigBar.animate()
                .alpha(0f)
                .translationY(DrawableUtils.dpToPx(this, 4f))
                .setDuration(100L)
                .setListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        quickConfigBar.setVisibility(View.GONE);
                        quickConfigBar.setAlpha(1f);
                        quickConfigBar.setTranslationY(0f);
                    }
                })
                .start();
    }

    private void applyQuickConfigSlot(int slotIndex) {
        if (prefs == null) {
            return;
        }
        boolean ok = slotIndex < 0
                ? ConfigSlots.resetToEmptyConfig(this)
                : ConfigSlots.loadSlot(this, slotIndex);
        if (!ok) {
            return;
        }
        boolean prevFocus = lastFocusCurrentApp;
        boolean prevReverse = lastReverseOrder;
        boolean prevBanner = lastSelectedBanner;
        boolean prevArc = lastCarouselArc;
        boolean prevRamSort = lastRamHistorySort;

        Appearance.applyRoundedCorners(prefs, searchBarView, listContainer);
        syncWallpaperEffects(false);
        syncFeaturePrefs(false);
        resetCarouselOnNextResume = false;
        updateTotalRamDisplay();
        updateHomeExitListener();

        boolean needsReset = (lastFocusCurrentApp != prevFocus)
                || (lastReverseOrder != prevReverse)
                || (lastSelectedBanner != prevBanner)
                || (lastCarouselArc != prevArc)
                || (lastRamHistorySort != prevRamSort);
        if (carousel != null) {
            if (needsReset) {
                carousel.closeContextMenu();
                carousel.resetSelection();
            } else {
                carousel.refreshAllBoundItems();
            }
        }
        updateSearchRecords();
    }

    private boolean canHandleColdDoubleTapEarly(@Nullable Intent intent) {
        if (intent == null || !intent.getBooleanExtra(EXTRA_RECENTS_PRESSED, false)) {
            return false;
        }
        return intent.getIntExtra(EXTRA_PRESS_COUNT, 1) >= 2 && canControlRecents();
    }

    private void executeColdDoubleTap(@NonNull Intent intent) {
        intent.removeExtra(EXTRA_RECENTS_PRESSED);
        boolean openedFromHome = intent.getBooleanExtra(EXTRA_OPENED_FROM_HOME, false);
        long hookSessionStart = intent.getLongExtra(EXTRA_SESSION_START_UPTIME_MS, 0L);
        long pressUptimeMs = intent.getLongExtra(EXTRA_PRESS_UPTIME_MS, SystemClock.uptimeMillis());
        long delta = hookSessionStart > 0L ? Math.max(0L, pressUptimeMs - hookSessionStart) : 0L;
        boolean cleanDoubleTap = delta < DOUBLE_PRESS_WINDOW_MS;
        int desiredIndex = (openedFromHome || !cleanDoubleTap) ? 0 : 1;

        List<AppPojo> cached = hookSessionStart > 0L
                ? HistorySearcher.getRecentCachedTasks(CACHED_TASKS_MAX_AGE_MS, hookSessionStart)
                : java.util.Collections.emptyList();
        if (!cached.isEmpty()) {
            launchTaskAndFinish(cached.get(Math.min(desiredIndex, cached.size() - 1)));
            return;
        }
        final RootHandler rootHandler = KissApplication.getApplication(this).getRootHandler();
        Searcher.SEARCH_THREAD.execute(() -> {
            final AppPojo target = HistorySearcher.fetchQuickSwitchTask(this, rootHandler, desiredIndex);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                if (target != null) {
                    launchTaskAndFinish(target);
                } else {
                    RecentsBridgeClient.notifyRecentsLeft();
                    disableActivityTransition();
                    finish();
                }
            });
        });
    }

    private void resetRecentsPressState() {
        lastRecentsPress = 0L;
        sessionStartUptimeMs = 0L;
        lastPressSequence = 0L;
        sessionOpenedFromHome = false;
        userInteractedInRecents = false;
    }

    /**
     * Single tap opens KISS Recents; a clean quick second tap while Recents is open jumps to the
     * previous app (or the current/last app when opened from Home, or after scrolling/interacting).
     */
    private void handleRecentsPress(@Nullable Intent intent, boolean created, boolean wasNavigatedAway) {
        if (intent == null || !intent.getBooleanExtra(EXTRA_RECENTS_PRESSED, false)) {
            return;
        }
        intent.removeExtra(EXTRA_RECENTS_PRESSED);

        boolean openedFromHome = intent.getBooleanExtra(EXTRA_OPENED_FROM_HOME, false);
        long now = SystemClock.uptimeMillis();
        long pressUptimeMs = intent.getLongExtra(EXTRA_PRESS_UPTIME_MS, now);
        long hookSessionStart = intent.getLongExtra(EXTRA_SESSION_START_UPTIME_MS, 0L);
        int pressCount = intent.getIntExtra(EXTRA_PRESS_COUNT, 1);
        long pressSequence = intent.getLongExtra(EXTRA_PRESS_SEQUENCE, 0L);

        if (pressSequence != 0L && pressSequence == lastPressSequence) {
            return;
        }
        lastPressSequence = pressSequence;

        boolean hasHookSession = hookSessionStart > 0L;
        boolean continuation = !created
                && !wasNavigatedAway
                && (hasHookSession ? pressCount >= 2 : (started && lastRecentsPress != 0L));

        if (!continuation) {
            sessionStartUptimeMs = hasHookSession ? hookSessionStart : now;
            lastRecentsPress = pressUptimeMs;
            sessionOpenedFromHome = openedFromHome;
            userInteractedInRecents = false;
            if (pressCount >= 2 && !wasNavigatedAway && canControlRecents()) {
                long delta = hookSessionStart > 0L ? Math.max(0L, pressUptimeMs - hookSessionStart) : 0L;
                boolean cleanDoubleTap = delta < DOUBLE_PRESS_WINDOW_MS;
                boolean targetCurrentApp = sessionOpenedFromHome || !cleanDoubleTap;
                switchToTaskAtOffset(targetCurrentApp ? 0 : 1);
            }
            return;
        }

        long prevPressUptime = lastRecentsPress > 0L ? lastRecentsPress : sessionStartUptimeMs;
        long delta = prevPressUptime > 0L ? (pressUptimeMs - prevPressUptime) : (now - lastRecentsPress);
        if (delta < DUPLICATE_BOUNCE_WINDOW_MS) {
            return;
        }

        boolean cleanDoubleTap = delta < DOUBLE_PRESS_WINDOW_MS
                && !userInteractedInRecents;
        boolean targetCurrentApp = sessionOpenedFromHome || !cleanDoubleTap;
        lastRecentsPress = pressUptimeMs;
        switchToTaskAtOffset(targetCurrentApp ? 0 : 1);
    }

    /**
     * Launch the task at the given index in recents order (0 = current / most recent, 1 = previous).
     */
    private void switchToTaskAtOffset(final int desiredIndex) {
        if (!canControlRecents()) {
            return;
        }
        List<AppPojo> cached = HistorySearcher.getRecentCachedTasks(CACHED_TASKS_MAX_AGE_MS, sessionStartUptimeMs);
        if (!cached.isEmpty()) {
            launchTaskAndFinish(cached.get(Math.min(desiredIndex, cached.size() - 1)));
            return;
        }
        final RootHandler rootHandler = KissApplication.getApplication(this).getRootHandler();
        Searcher.SEARCH_THREAD.execute(() -> {
            AppPojo quickTarget = HistorySearcher.fetchQuickSwitchTask(this, rootHandler, desiredIndex);
            if (quickTarget == null) {
                List<AppPojo> tasks = HistorySearcher.loadRunning(this).tasks;
                if (!tasks.isEmpty()) {
                    quickTarget = tasks.get(Math.min(desiredIndex, tasks.size() - 1));
                }
            }
            if (quickTarget == null) {
                return;
            }
            final AppPojo target = quickTarget;
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) {
                    launchTaskAndFinish(target);
                }
            });
        });
    }

    private void launchTaskAndFinish(AppPojo target) {
        launchTask(target);
        disableActivityTransition();
        finish();
    }

    private void launchTask(AppPojo target) {
        explicitlyNavigatedAway = true;
        resetCarouselOnNextResume = true;
        resetRecentsPressState();
        RecentsBridgeClient.notifyRecentsLeft();
        updateHomeExitListener();
        HistorySearcher.clearDismissed(target.packageName);
        if (target.taskId > 0) {
            HistorySearcher.clearDismissedTask(target.taskId);
        }
        Result.fromPojo(this, target).launch(this, null, null);
    }

    @Override
    protected void onDestroy() {
        updateBackCallback(false);
        RecentsBridgeClient.setHomeExitListener(null, false);
        unregisterScreenLockReceiver();
        if (maxRamText != null) {
            maxRamText.removeCallbacks(updateRamRunnable);
        }
        super.onDestroy();
        if (adapter == null) {
            // onCreate() bailed out early, nothing to clean up
            return;
        }
        adapter.trimCachedIcons(0);
        adapter.clear();
        KissApplication.getApplication(this).getDataHandler().removeMainActivity(this);
    }

    /**
     * Receive events from DataHandler and providers, see {@link DataHandler#notifyMainActivity(String)}
     */
    public void onDataEvent(String action) {
        if (REFRESH_FAVORITES.equals(action)) {
            updateSearchRecords();
        } else if (LOAD_OVER.equals(action)) {
            updateSearchRecords();
            displayLoader(!KissApplication.getApplication(this).getDataHandler().isAllProvidersLoaded());
        } else if (START_LOAD.equals(action)) {
            displayLoader(true);
        }
    }

    private void goHome() {
        boolean allowEmptyExit = (maxRamText != null && maxRamText.getVisibility() == View.VISIBLE)
                || (lastWallpaperEnabled && lastBlurEnabled && lastHasCachedBlur);
        if (carousel != null && carousel.startHomeExitAnimation(() -> sendHomeIntent(true), allowEmptyExit)) {
            explicitlyNavigatedAway = true;
            resetCarouselOnNextResume = true;
            resetRecentsPressState();
            RecentsBridgeClient.notifyRecentsLeft();
            updateHomeExitListener();
            return;
        }
        sendHomeIntent(true);
    }

    private void sendHomeIntent(boolean markExplicit) {
        if (markExplicit) {
            explicitlyNavigatedAway = true;
        }
        resetCarouselOnNextResume = true;
        resetRecentsPressState();
        RecentsBridgeClient.notifyRecentsLeft();
        Intent home = new Intent(Intent.ACTION_MAIN);
        home.addCategory(Intent.CATEGORY_HOME);
        home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            Bundle noAnim = ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle();
            startActivity(home, noAnim);
        } catch (Throwable ignored) {
            try {
                startActivity(home);
            } catch (Throwable ignored2) {
            }
        }
        disableActivityTransition();
    }

    private boolean isDeviceLockedOrScreenOff() {
        PowerManager pm = ContextCompat.getSystemService(this, PowerManager.class);
        if (pm != null && !pm.isInteractive()) {
            return true;
        }
        KeyguardManager km = ContextCompat.getSystemService(this, KeyguardManager.class);
        return km != null && km.isKeyguardLocked();
    }

    private void registerScreenLockReceiver() {
        if (screenLockReceiver != null) {
            return;
        }
        screenLockReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent != null && Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                    onScreenTurnedOff();
                }
            }
        };
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        ContextCompat.registerReceiver(this, screenLockReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED);
    }

    private void unregisterScreenLockReceiver() {
        if (screenLockReceiver != null) {
            try {
                unregisterReceiver(screenLockReceiver);
            } catch (IllegalArgumentException ignored) {
            }
            screenLockReceiver = null;
        }
    }

    private void onScreenTurnedOff() {
        if (explicitlyNavigatedAway || stoppedWhileUnlocked) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        boolean wasInRecents = resumed
                || started
                || (lastPausedUptimeMs > 0L && (now - lastPausedUptimeMs) < 2500L);
        if (wasInRecents) {
            triggerLockToHome();
        }
    }

    private void triggerLockToHome() {
        lockedWhileInRecents = true;
        resetCarouselOnNextResume = true;
        resetRecentsPressState();
        RecentsBridgeClient.notifyRecentsLeft();
        if (rootLayout != null) {
            rootLayout.setVisibility(View.INVISIBLE);
        }
        if (!homeSentForCurrentLock) {
            homeSentForCurrentLock = true;
            sendHomeIntent(false);
        }
    }

    private void syncWallpaperEffects(boolean forceApplyWindow) {
        boolean wallpaperEnabled = Appearance.isWallpaperEnabled(prefs);
        boolean dimOverlay = prefs.getBoolean("wallpaper-dim-overlay", false);
        boolean blurEnabled = Appearance.isBlurEnabled(prefs);
        boolean hasCachedBlur = blurEnabled && WallpaperBlurCache.get(this) != null;
        boolean nativeBlur = blurEnabled && !hasCachedBlur && Appearance.isCrossWindowBlurSupported(this);

        if (forceApplyWindow
                || wallpaperEnabled != lastWallpaperEnabled
                || dimOverlay != lastDimOverlay
                || blurEnabled != lastBlurEnabled
                || nativeBlur != lastNativeBlur
                || hasCachedBlur != lastHasCachedBlur) {
            lastWallpaperEnabled = wallpaperEnabled;
            lastDimOverlay = dimOverlay;
            lastBlurEnabled = blurEnabled;
            lastNativeBlur = nativeBlur;
            lastHasCachedBlur = hasCachedBlur;
            Appearance.applyWindowWallpaper(this, prefs, blurWipeState);
        }

        if (rootLayout != null) {
            rootLayout.setClearTransparentViewport(wallpaperEnabled);
            rootLayout.setDarkWallpaperOverlay(dimOverlay);
            rootLayout.setWallpaperBlurEnabled(wallpaperEnabled && blurEnabled);
        }
        if (carousel != null) {
            carousel.setTransparentViewport(wallpaperEnabled);
        }

        boolean shouldDeferBlur = wallpaperEnabled && blurEnabled
                && WallpaperBlurCache.get(this) == null
                && carousel != null
                && carousel.isLabelsFirstFramePending();
        if (wallpaperEnabled && blurEnabled && !shouldDeferBlur) {
            requestWallpaperBlurAsync();
        }
    }

    private void requestWallpaperBlurAsync() {
        final WeakReference<MainActivity> activityRef = new WeakReference<>(this);
        WallpaperBlurCache.requestAsyncIfNeeded(this, () -> {
            MainActivity activity = activityRef.get();
            if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
                return;
            }
            activity.runOnUiThread(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) {
                    return;
                }
                activity.syncWallpaperEffects(false);
                if (activity.rootLayout != null) {
                    activity.rootLayout.invalidate();
                }
                if (activity.getWindow() != null) {
                    activity.getWindow().getDecorView().invalidate();
                }
            });
        });
    }

    private void disableActivityTransition() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0);
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0);
        } else {
            overridePendingTransitionCompat();
        }
    }

    @SuppressWarnings("deprecation")
    private void overridePendingTransitionCompat() {
        overridePendingTransition(0, 0);
    }

    private boolean isRootActivated() {
        return KissApplication.getApplication(this).getRootHandler().isRootActivated();
    }

    private boolean canControlRecents() {
        return isRootActivated() || RecentsBridgeClient.isAvailable();
    }

    /**
     * Slide every row out, then remove their tasks / stop the apps listed.
     */
    private void clearAllRecents() {
        if (canControlRecents()) {
            carousel.dismissAll();
        }
    }

    /**
     * Remove system tasks by taskId via the Recents bridge and force-stop eligible apps in a single batch shell call.
     */
    private void stopApps(List<Result<?>> results) {
        final List<Integer> taskIds = new ArrayList<>();
        final List<String> forceStopPackages = new ArrayList<>();
        for (Result<?> result : results) {
            if (result instanceof AppResult) {
                AppPojo app = ((AppResult) result).getPojo();
                if (app.taskId > 0) {
                    taskIds.add(app.taskId);
                }
                if (!app.isTaskOnly && !AppResult.isProtectedSystemPackage(app.packageName)) {
                    forceStopPackages.add(app.packageName);
                }
            }
        }
        if (taskIds.isEmpty() && forceStopPackages.isEmpty()) {
            return;
        }
        HistorySearcher.invalidateCachedTasks();
        HistorySearcher.markDismissedTasks(taskIds);
        if (!forceStopPackages.isEmpty()) {
            HistorySearcher.markDismissed(forceStopPackages);
        }
        final RootHandler rootHandler = KissApplication.getApplication(this).getRootHandler();
        final boolean rootActive = rootHandler.isRootActivated();
        Utilities.getDefaultExecutor().execute(() -> {
            for (Integer taskId : taskIds) {
                RecentsBridgeClient.removeTask(taskId);
            }
            if (rootActive && !forceStopPackages.isEmpty()) {
                rootHandler.hibernateApps(forceStopPackages);
            }
        });
    }

    public void updateSearchRecords() {
        if (carousel != null && carousel.isAnimating()) {
            // A row is sliding out and could be reused for another item: the removal updates the list anyway
            return;
        }
        SearchHandler.getInstance().search(Searcher.Type.HISTORY, this, "", false);
    }

    private void refreshSearchRecordsQuietly() {
        if (!resumed || isFinishing() || isDestroyed()) {
            return;
        }
        if (carousel != null && carousel.isAnimating()) {
            return;
        }
        SearchHandler.getInstance().search(Searcher.Type.HISTORY, this, "", true);
    }

    public void displayLoader(boolean display) {
        if (!display) {
            // Do not display animation if launcher button is already visible
            if (launcherButton.getVisibility() != View.VISIBLE) {
                launcherButton.setVisibility(View.VISIBLE);

                int animationDuration = getResources().getInteger(android.R.integer.config_longAnimTime);

                // Animate transition from loader to launch button
                launcherButton.animate()
                        .alpha(1f)
                        .setDuration(animationDuration)
                        .setListener(null);
                loaderSpinner.animate()
                        .alpha(0f)
                        .setDuration(animationDuration)
                        .setListener(new AnimatorListenerAdapter() {
                            @Override
                            public void onAnimationEnd(Animator animation) {
                                loaderSpinner.setVisibility(View.GONE);
                            }
                        });
            }
        } else {
            launcherButton.animate().cancel();
            launcherButton.setAlpha(0);
            launcherButton.setVisibility(View.INVISIBLE);

            loaderSpinner.animate().cancel();
            loaderSpinner.setAlpha(1);
            loaderSpinner.setVisibility(View.VISIBLE);
        }
    }

    private void dismissPopup() {
        if (mPopup != null) {
            mPopup.dismiss();
            mPopup = null;
        }
    }

    /*
     * QueryInterface
     */

    @Override
    public void launchOccurred() {
        resetRecentsPressState();
    }

    @Override
    public void registerPopup(ListPopup popup) {
        if (mPopup == popup) {
            return;
        }
        dismissPopup();
        mPopup = popup;
        popup.setOnDismissListener(() -> MainActivity.this.mPopup = null);
    }
}
