package fr.neamar.kiss.ui;

import android.content.Context;
import android.os.SystemClock;
import android.view.View;
import android.view.animation.Interpolator;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;

import androidx.annotation.NonNull;

import fr.neamar.kiss.utils.DrawableUtils;

/**
 * Single-owner scroll, fling, overscroll, detent, and snap controller for {@link RecentsCarouselView}.
 * Drives all scroll and sway settling from one frame tick so animators never compete over scroll position.
 */
final class CarouselScrollController {

    interface Host {
        float getMaxScrollItems();

        float getSlotStepPx();

        boolean isSnapScrollEnabled();

        boolean isTiltSwayOvershootEnabled();

        void onScrollFrame(boolean movingFast, boolean playSnapHaptic, boolean updateAutoSelection);

        void onScrollSettled(boolean updateAutoSelection);

        void onSwayFrame();
    }

    private enum Mode {
        IDLE,
        FLING,
        OVERSHOOT_BRAKE,
        SPRING_SNAP,
        CURVE_SNAP
    }

    private static final float FAST_WHEEL_ITEMS_PER_SEC = 5.5f;
    private static final float EDGE_OVERSCROLL_RANGE_ITEMS = 2.6f;
    private static final float MOMENTUM_OVERSHOOT_MAX_ITEMS = 0.70f;
    private static final float MOMENTUM_OVERSHOOT_BRAKE_RATE = 13.0f;
    private static final float MOMENTUM_OVERSHOOT_STOP_VEL = 1.8f;
    private static final float WHEEL_DETENT_AMP = 0.075f;
    private static final float LOW_VEL_SNAP_SPEED = 1.35f;
    private static final float FLICK_NOTCH_CATCH_DIST = 0.14f;
    private static final float FLICK_NOTCH_CATCH_SPEED = 2.0f;
    private static final float FLING_DECAY_FREE = 3.2f;
    private static final float FLING_DECAY_SNAP = 5.0f;
    private static final float FLING_STOP_VEL = 0.14f;
    private static final float SPRING_STIFFNESS = 460f;
    private static final float SPRING_DAMPING_RATIO = 0.72f;
    private static final float SPRING_STOP_POS_EPS = 0.003f;
    private static final float SPRING_STOP_VEL_EPS = 0.10f;
    private static final long SWAY_RELEASE_DURATION_MS = 200L;

    private static final Interpolator FAST_OUT_SLOW_IN = new PathInterpolator(0.4f, 0f, 0.2f, 1f);
    private static final Interpolator OVERSHOOT = new OvershootInterpolator(0.95f);
    private static final Interpolator ELASTIC_SNAP = new OvershootInterpolator(0.85f);

    private final View view;
    private final Host host;
    private final float maxScrollSwayPx;
    private final float swayFlingGainPx;
    private final float swaySpringGainPx;

    private Mode mode = Mode.IDLE;
    private float scrollItemPos = 0f;
    private float rawDragPos = 0f;
    private float velocityItemsPerSec = 0f;
    private float wheelSpeedItemsPerSec = 0f;
    private long lastVelSampleTimeMs = 0L;
    private long lastTickMs = 0L;

    private float brakeEdge = 0f;
    private float brakeRawOvershoot = 0f;

    private float springTargetPos = 0f;

    private float curveStartPos = 0f;
    private float curveTargetPos = 0f;
    private long curveStartTimeMs = 0L;
    private long curveDurationMs = 0L;
    private boolean curveElastic = false;
    private boolean curveUpdateAutoSelect = true;

    private float scrollSwayPx = 0f;
    private boolean swayReleasing = false;
    private float swayStartPx = 0f;
    private long swayStartTimeMs = 0L;

    private boolean tickScheduled = false;

    private final Runnable tickRunnable = new Runnable() {
        @Override
        public void run() {
            tickScheduled = false;
            stepFrame();
        }
    };

    CarouselScrollController(@NonNull View view, @NonNull Host host, int maxScrollSwayPx) {
        this.view = view;
        this.host = host;
        Context context = view.getContext();
        this.maxScrollSwayPx = maxScrollSwayPx;
        this.swayFlingGainPx = DrawableUtils.dpToPx(context, 6f);
        this.swaySpringGainPx = DrawableUtils.dpToPx(context, 2.5f);
    }

    float getPosition() {
        return scrollItemPos;
    }

    float getSwayPx() {
        return scrollSwayPx;
    }

    boolean isIdle() {
        return mode == Mode.IDLE;
    }

    boolean isMovingFast() {
        return wheelSpeedItemsPerSec >= FAST_WHEEL_ITEMS_PER_SEC
                || (mode == Mode.SPRING_SNAP && Math.abs(velocityItemsPerSec) >= FAST_WHEEL_ITEMS_PER_SEC)
                || (mode == Mode.FLING && Math.abs(velocityItemsPerSec) >= FAST_WHEEL_ITEMS_PER_SEC);
    }

    void reset() {
        stopMotion();
        scrollItemPos = 0f;
        rawDragPos = 0f;
        wheelSpeedItemsPerSec = 0f;
        lastVelSampleTimeMs = 0L;
        scrollSwayPx = 0f;
        swayReleasing = false;
    }

    void stopMotion() {
        view.removeCallbacks(tickRunnable);
        tickScheduled = false;
        mode = Mode.IDLE;
        velocityItemsPerSec = 0f;
        swayReleasing = false;
    }

    void abortFlingKeepSway() {
        view.removeCallbacks(tickRunnable);
        tickScheduled = false;
        mode = Mode.IDLE;
        velocityItemsPerSec = 0f;
    }

    void setImmediate(float targetPos) {
        stopMotion();
        scrollItemPos = targetPos;
        rawDragPos = unmapScrollPos(targetPos, host.getMaxScrollItems());
        wheelSpeedItemsPerSec = 0f;
    }

    void clampToBounds(float maxScroll) {
        stopMotion();
        scrollItemPos = clamp(scrollItemPos, 0f, maxScroll);
        rawDragPos = unmapScrollPos(scrollItemPos, maxScroll);
        scrollSwayPx = 0f;
        wheelSpeedItemsPerSec = 0f;
    }

    void clearSway() {
        swayReleasing = false;
        scrollSwayPx = 0f;
    }

    void beginDrag() {
        stopMotion();
        rawDragPos = unmapScrollPos(scrollItemPos, host.getMaxScrollItems());
        wheelSpeedItemsPerSec = 0f;
        lastVelSampleTimeMs = SystemClock.uptimeMillis();
    }

    boolean dragBy(float deltaItems, float stepDyPx) {
        float maxScroll = host.getMaxScrollItems();
        float oldPos = scrollItemPos;
        rawDragPos += deltaItems;
        if (!host.isTiltSwayOvershootEnabled()) {
            rawDragPos = clamp(rawDragPos, 0f, maxScroll);
        }
        scrollItemPos = applyWheelDetent(rawDragPos, maxScroll);
        scrollSwayPx = host.isTiltSwayOvershootEnabled()
                ? clamp(-stepDyPx * 0.35f, -maxScrollSwayPx, maxScrollSwayPx)
                : 0f;
        updateWheelSpeed(oldPos, scrollItemPos);
        boolean fast = isMovingFast();
        host.onScrollFrame(fast, host.isSnapScrollEnabled(), true);
        return fast;
    }

    boolean scrubToFraction(float frac, boolean playHaptic) {
        float maxScroll = host.getMaxScrollItems();
        float oldPos = scrollItemPos;
        scrollItemPos = clamp(frac, 0f, 1f) * maxScroll;
        rawDragPos = unmapScrollPos(scrollItemPos, maxScroll);
        updateWheelSpeed(oldPos, scrollItemPos);
        boolean fast = isMovingFast();
        host.onScrollFrame(fast, playHaptic && host.isSnapScrollEnabled(), true);
        return fast;
    }

    void finishDrag(float vyPxPerSec, float rawMinFlingVel, float snapMinFlingVel) {
        float maxScroll = host.getMaxScrollItems();
        boolean snapScroll = host.isSnapScrollEnabled();
        boolean overshootEnabled = host.isTiltSwayOvershootEnabled();

        if (scrollItemPos < 0f || scrollItemPos > maxScroll) {
            if (overshootEnabled) {
                animateTo(clamp(scrollItemPos, 0f, maxScroll), true, true);
                releaseSway();
            } else {
                clampToBounds(maxScroll);
                host.onScrollSettled(true);
            }
            return;
        }

        if (!snapScroll) {
            if (Math.abs(vyPxPerSec) >= rawMinFlingVel && maxScroll > 0.001f) {
                startFling(-vyPxPerSec / Math.max(1f, host.getSlotStepPx()));
            } else {
                rawDragPos = unmapScrollPos(scrollItemPos, maxScroll);
                wheelSpeedItemsPerSec = 0f;
                host.onScrollSettled(true);
                releaseSway();
            }
            return;
        }

        if (Math.abs(vyPxPerSec) >= snapMinFlingVel && maxScroll > 0.001f) {
            float velItems = -vyPxPerSec / Math.max(1f, host.getSlotStepPx());
            if (Math.abs(velItems) <= LOW_VEL_SNAP_SPEED) {
                snapToNearest(true);
                releaseSway();
            } else {
                startFling(velItems);
            }
        } else {
            snapToNearest(true);
            releaseSway();
        }
    }

    void finishScrollbarDrag() {
        if (!host.isSnapScrollEnabled()) {
            float maxScroll = host.getMaxScrollItems();
            scrollItemPos = clamp(scrollItemPos, 0f, maxScroll);
            rawDragPos = unmapScrollPos(scrollItemPos, maxScroll);
            wheelSpeedItemsPerSec = 0f;
            host.onScrollSettled(true);
        } else {
            snapToNearest(true);
        }
        releaseSway();
    }

    void snapToNearest(boolean elastic) {
        float maxScroll = host.getMaxScrollItems();
        int target = Math.round(clamp(scrollItemPos, 0f, maxScroll));
        animateTo(target, elastic, true);
    }

    void animateTo(float targetPos, boolean elastic, boolean updateAutoSelect) {
        view.removeCallbacks(tickRunnable);
        tickScheduled = false;
        mode = Mode.IDLE;
        velocityItemsPerSec = 0f;

        if (Math.abs(scrollItemPos - targetPos) < 0.002f) {
            scrollItemPos = targetPos;
            rawDragPos = unmapScrollPos(targetPos, host.getMaxScrollItems());
            wheelSpeedItemsPerSec = 0f;
            host.onScrollSettled(updateAutoSelect);
            return;
        }

        float maxScroll = host.getMaxScrollItems();
        float dist = Math.abs(targetPos - scrollItemPos);
        boolean isEdgeSpring = elastic && (scrollItemPos < 0f || scrollItemPos > maxScroll);
        boolean useElastic = elastic && host.isTiltSwayOvershootEnabled();
        curveDurationMs = isEdgeSpring ? 210L : (useElastic ? Math.round(clamp(175f + dist * 40f, 180f, 235f)) : 185L);
        curveStartPos = scrollItemPos;
        curveTargetPos = targetPos;
        curveStartTimeMs = SystemClock.uptimeMillis();
        curveElastic = useElastic;
        curveUpdateAutoSelect = updateAutoSelect;
        mode = Mode.CURVE_SNAP;
        lastTickMs = curveStartTimeMs;
        scheduleTick();
    }

    void releaseSway() {
        if (!host.isTiltSwayOvershootEnabled() || Math.abs(scrollSwayPx) < 0.5f) {
            boolean hadSway = Math.abs(scrollSwayPx) > 0.001f;
            scrollSwayPx = 0f;
            swayReleasing = false;
            if (hadSway) {
                host.onSwayFrame();
            }
            return;
        }
        swayReleasing = true;
        swayStartPx = scrollSwayPx;
        swayStartTimeMs = SystemClock.uptimeMillis();
        scheduleTick();
    }

    private void startFling(float initialVelocityItemsPerSec) {
        velocityItemsPerSec = initialVelocityItemsPerSec;
        mode = Mode.FLING;
        swayReleasing = false;
        lastTickMs = SystemClock.uptimeMillis();
        scheduleTick();
    }

    private void startSpringSnap(float targetPos, float initialVelItemsPerSec) {
        springTargetPos = targetPos;
        velocityItemsPerSec = initialVelItemsPerSec;
        if (Math.abs(springTargetPos - scrollItemPos) < SPRING_STOP_POS_EPS
                && Math.abs(velocityItemsPerSec) < SPRING_STOP_VEL_EPS) {
            scrollItemPos = springTargetPos;
            rawDragPos = unmapScrollPos(scrollItemPos, host.getMaxScrollItems());
            mode = Mode.IDLE;
            velocityItemsPerSec = 0f;
            wheelSpeedItemsPerSec = 0f;
            host.onScrollSettled(true);
            return;
        }
        mode = Mode.SPRING_SNAP;
        lastTickMs = SystemClock.uptimeMillis();
        scheduleTick();
    }

    private void stepFrame() {
        long now = SystemClock.uptimeMillis();
        boolean needsLayoutForScroll = false;
        boolean settledNow = false;
        boolean settledAutoSelect = false;

        if (mode != Mode.IDLE) {
            float dt = clamp((now - lastTickMs) / 1000f, 0.001f, 0.033f);
            lastTickMs = now;
            boolean overshootEnabled = host.isTiltSwayOvershootEnabled();
            boolean snapScroll = host.isSnapScrollEnabled();
            float maxScroll = host.getMaxScrollItems();

            if (mode == Mode.FLING) {
                float decay = snapScroll ? FLING_DECAY_SNAP : FLING_DECAY_FREE;
                float expFactor = (float) Math.exp(-decay * dt);
                float oldPos = scrollItemPos;
                float displacement = velocityItemsPerSec * (1f - expFactor) / decay;
                float nextPos = oldPos + displacement;
                velocityItemsPerSec *= expFactor;

                if (nextPos < 0f || nextPos > maxScroll) {
                    if (!overshootEnabled) {
                        scrollItemPos = clamp(nextPos, 0f, maxScroll);
                        rawDragPos = unmapScrollPos(scrollItemPos, maxScroll);
                        velocityItemsPerSec = 0f;
                        wheelSpeedItemsPerSec = 0f;
                        scrollSwayPx = 0f;
                        swayReleasing = false;
                        mode = Mode.IDLE;
                        settledNow = true;
                        settledAutoSelect = true;
                    } else {
                        brakeEdge = nextPos < 0f ? 0f : maxScroll;
                        float sign = nextPos < 0f ? -1f : 1f;
                        brakeRawOvershoot = clamp(nextPos - brakeEdge, -0.15f, 0.15f);
                        velocityItemsPerSec = sign * Math.min(Math.abs(velocityItemsPerSec) * 0.65f, 24f);
                        scrollItemPos = mapMomentumOvershoot(brakeEdge, brakeRawOvershoot);
                        float avgVel = (scrollItemPos - oldPos) / dt;
                        scrollSwayPx = clamp(avgVel * swayFlingGainPx, -maxScrollSwayPx, maxScrollSwayPx);
                        updateWheelSpeed(oldPos, scrollItemPos);
                        mode = Mode.OVERSHOOT_BRAKE;
                        needsLayoutForScroll = true;
                    }
                } else {
                    scrollItemPos = nextPos;
                    float avgVel = (scrollItemPos - oldPos) / dt;
                    scrollSwayPx = overshootEnabled
                            ? clamp(avgVel * swayFlingGainPx, -maxScrollSwayPx, maxScrollSwayPx)
                            : 0f;
                    updateWheelSpeed(oldPos, scrollItemPos);

                    if (snapScroll) {
                        int nearestIdx = Math.round(clamp(scrollItemPos, 0f, maxScroll));
                        float absVel = Math.abs(velocityItemsPerSec);
                        float distToSelected = Math.abs(scrollItemPos - nearestIdx);
                        if (absVel <= LOW_VEL_SNAP_SPEED
                                || (distToSelected <= FLICK_NOTCH_CATCH_DIST && absVel <= FLICK_NOTCH_CATCH_SPEED)) {
                            boolean movingTowardSelected = (nearestIdx - scrollItemPos) * velocityItemsPerSec >= 0f;
                            float transferVel = movingTowardSelected
                                    ? clamp(velocityItemsPerSec * 0.60f, -3.5f, 3.5f)
                                    : clamp(Math.signum(velocityItemsPerSec) * Math.min(absVel, 0.8f) * 0.25f, -0.2f, 0.2f);
                            startSpringSnap(nearestIdx, transferVel);
                            releaseSway();
                            needsLayoutForScroll = (mode != Mode.IDLE);
                            settledNow = (mode == Mode.IDLE);
                            settledAutoSelect = true;
                        } else {
                            needsLayoutForScroll = true;
                        }
                    } else if (Math.abs(velocityItemsPerSec) <= FLING_STOP_VEL) {
                        velocityItemsPerSec = 0f;
                        rawDragPos = unmapScrollPos(scrollItemPos, maxScroll);
                        wheelSpeedItemsPerSec = 0f;
                        mode = Mode.IDLE;
                        settledNow = true;
                        settledAutoSelect = true;
                        releaseSway();
                    } else {
                        needsLayoutForScroll = true;
                    }
                }
            } else if (mode == Mode.OVERSHOOT_BRAKE) {
                if (!overshootEnabled) {
                    scrollItemPos = clamp(scrollItemPos, 0f, maxScroll);
                    rawDragPos = unmapScrollPos(scrollItemPos, maxScroll);
                    velocityItemsPerSec = 0f;
                    wheelSpeedItemsPerSec = 0f;
                    scrollSwayPx = 0f;
                    swayReleasing = false;
                    mode = Mode.IDLE;
                    settledNow = true;
                    settledAutoSelect = true;
                } else {
                    velocityItemsPerSec *= (float) Math.exp(-MOMENTUM_OVERSHOOT_BRAKE_RATE * dt);
                    brakeRawOvershoot += velocityItemsPerSec * dt;
                    float oldPos = scrollItemPos;
                    scrollItemPos = mapMomentumOvershoot(brakeEdge, brakeRawOvershoot);
                    float avgVel = (scrollItemPos - oldPos) / dt;
                    scrollSwayPx = clamp(avgVel * swayFlingGainPx, -maxScrollSwayPx, maxScrollSwayPx);
                    updateWheelSpeed(oldPos, scrollItemPos);

                    if (Math.abs(velocityItemsPerSec) <= MOMENTUM_OVERSHOOT_STOP_VEL) {
                        animateTo(brakeEdge, true, true);
                        releaseSway();
                        return;
                    }
                    needsLayoutForScroll = true;
                }
            } else if (mode == Mode.SPRING_SNAP) {
                int subSteps = dt > 0.012f ? 2 : 1;
                float subDt = dt / subSteps;
                float omega = (float) Math.sqrt(SPRING_STIFFNESS);
                float dampingCoeff = 2f * SPRING_DAMPING_RATIO * omega;
                float oldPos = scrollItemPos;
                for (int s = 0; s < subSteps; s++) {
                    float accel = SPRING_STIFFNESS * (springTargetPos - scrollItemPos)
                            - dampingCoeff * velocityItemsPerSec;
                    velocityItemsPerSec += accel * subDt;
                    scrollItemPos += velocityItemsPerSec * subDt;
                }
                float avgVel = (scrollItemPos - oldPos) / dt;
                if (!swayReleasing) {
                    scrollSwayPx = overshootEnabled
                            ? clamp(avgVel * swaySpringGainPx, -maxScrollSwayPx, maxScrollSwayPx)
                            : 0f;
                }
                updateWheelSpeed(oldPos, scrollItemPos);

                if (Math.abs(springTargetPos - scrollItemPos) < SPRING_STOP_POS_EPS
                        && Math.abs(velocityItemsPerSec) < SPRING_STOP_VEL_EPS) {
                    scrollItemPos = springTargetPos;
                    rawDragPos = unmapScrollPos(scrollItemPos, maxScroll);
                    velocityItemsPerSec = 0f;
                    wheelSpeedItemsPerSec = 0f;
                    mode = Mode.IDLE;
                    settledNow = true;
                    settledAutoSelect = true;
                    if (!swayReleasing) {
                        releaseSway();
                    }
                } else {
                    needsLayoutForScroll = true;
                }
            } else if (mode == Mode.CURVE_SNAP) {
                float rawT = curveDurationMs > 0L
                        ? clamp((now - curveStartTimeMs) / (float) curveDurationMs, 0f, 1f)
                        : 1f;
                Interpolator interp = curveElastic ? ELASTIC_SNAP : FAST_OUT_SLOW_IN;
                float eased = interp.getInterpolation(rawT);
                float oldPos = scrollItemPos;
                scrollItemPos = curveStartPos + (curveTargetPos - curveStartPos) * eased;
                updateWheelSpeed(oldPos, scrollItemPos);

                if (rawT >= 1f) {
                    scrollItemPos = curveTargetPos;
                    rawDragPos = unmapScrollPos(scrollItemPos, maxScroll);
                    wheelSpeedItemsPerSec = 0f;
                    mode = Mode.IDLE;
                    settledNow = true;
                    settledAutoSelect = curveUpdateAutoSelect;
                } else {
                    needsLayoutForScroll = true;
                }
            }
        }

        boolean swayStepped = false;
        if (swayReleasing) {
            float swayT = clamp((now - swayStartTimeMs) / (float) SWAY_RELEASE_DURATION_MS, 0f, 1f);
            float eased = OVERSHOOT.getInterpolation(swayT);
            scrollSwayPx = swayStartPx * (1f - eased);
            swayStepped = true;
            if (swayT >= 1f) {
                scrollSwayPx = 0f;
                swayReleasing = false;
            }
        }

        if (settledNow) {
            host.onScrollSettled(settledAutoSelect);
        } else if (needsLayoutForScroll) {
            boolean snapHaptic = (mode == Mode.FLING || mode == Mode.OVERSHOOT_BRAKE || mode == Mode.SPRING_SNAP)
                    ? host.isSnapScrollEnabled()
                    : (mode == Mode.CURVE_SNAP && curveUpdateAutoSelect && host.isSnapScrollEnabled());
            boolean updateAuto = (mode != Mode.CURVE_SNAP) || curveUpdateAutoSelect;
            host.onScrollFrame(isMovingFast(), snapHaptic, updateAuto);
        } else if (swayStepped) {
            host.onSwayFrame();
        }

        if (mode != Mode.IDLE || swayReleasing) {
            scheduleTick();
        }
    }

    private void scheduleTick() {
        if (!tickScheduled) {
            tickScheduled = true;
            view.postOnAnimation(tickRunnable);
        }
    }

    private void updateWheelSpeed(float prevPos, float newPos) {
        long now = SystemClock.uptimeMillis();
        if (lastVelSampleTimeMs > 0L) {
            long dtMs = Math.max(8L, Math.min(120L, now - lastVelSampleTimeMs));
            float instSpeed = Math.abs(newPos - prevPos) * (1000f / dtMs);
            wheelSpeedItemsPerSec = wheelSpeedItemsPerSec * 0.55f + instSpeed * 0.45f;
        }
        lastVelSampleTimeMs = now;
    }

    private float applyWheelDetent(float rawPos, float maxScroll) {
        if (rawPos < 0f || rawPos > maxScroll) {
            return host.isTiltSwayOvershootEnabled() ? mapOverscroll(rawPos, maxScroll) : clamp(rawPos, 0f, maxScroll);
        }
        if (!host.isSnapScrollEnabled()) {
            return rawPos;
        }
        float base = (float) Math.floor(rawPos);
        float frac = rawPos - base;
        return base + frac - WHEEL_DETENT_AMP * (float) Math.sin(2.0 * Math.PI * frac);
    }

    private float unmapScrollPos(float pos, float maxScroll) {
        if (pos < 0f || pos > maxScroll) {
            return host.isTiltSwayOvershootEnabled() ? unmapOverscroll(pos, maxScroll) : clamp(pos, 0f, maxScroll);
        }
        if (!host.isSnapScrollEnabled()) {
            return pos;
        }
        float base = (float) Math.floor(pos);
        float target = pos - base;
        float x = target;
        double twoPi = 2.0 * Math.PI;
        for (int i = 0; i < 4; i++) {
            double fx = x - WHEEL_DETENT_AMP * Math.sin(twoPi * x) - target;
            double dfx = 1.0 - twoPi * WHEEL_DETENT_AMP * Math.cos(twoPi * x);
            x = clamp((float) (x - fx / Math.max(0.1, dfx)), 0f, 1f);
        }
        return base + x;
    }

    private static float mapOverscroll(float rawPos, float maxScroll) {
        if (rawPos < 0f) {
            return -rubberBand(-rawPos, EDGE_OVERSCROLL_RANGE_ITEMS);
        }
        if (rawPos > maxScroll) {
            return maxScroll + rubberBand(rawPos - maxScroll, EDGE_OVERSCROLL_RANGE_ITEMS);
        }
        return rawPos;
    }

    private static float mapMomentumOvershoot(float edge, float rawOvershoot) {
        if (rawOvershoot < 0f) {
            return edge - rubberBand(-rawOvershoot, MOMENTUM_OVERSHOOT_MAX_ITEMS);
        }
        return edge + rubberBand(rawOvershoot, MOMENTUM_OVERSCROLL_MAX_ITEMS);
    }

    private static float unmapOverscroll(float mappedPos, float maxScroll) {
        if (mappedPos < 0f) {
            float d = Math.min(EDGE_OVERSCROLL_RANGE_ITEMS * 0.92f, -mappedPos);
            return -(d * EDGE_OVERSCROLL_RANGE_ITEMS) / Math.max(0.05f, EDGE_OVERSCROLL_RANGE_ITEMS - d);
        }
        if (mappedPos > maxScroll) {
            float d = Math.min(EDGE_OVERSCROLL_RANGE_ITEMS * 0.92f, mappedPos - maxScroll);
            return maxScroll + (d * EDGE_OVERSCROLL_RANGE_ITEMS) / Math.max(0.05f, EDGE_OVERSCROLL_RANGE_ITEMS - d);
        }
        return mappedPos;
    }

    private static float rubberBand(float distance, float range) {
        if (distance <= 0f || range <= 0f) {
            return 0f;
        }
        return (distance * range) / (distance + range);
    }

    static float clamp(float val, float min, float max) {
        return Math.max(min, Math.min(max, val));
    }
}
