package fr.neamar.kiss.result;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.ImageView;

import androidx.annotation.ColorInt;
import androidx.annotation.DrawableRes;
import androidx.annotation.LayoutRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.preference.PreferenceManager;

import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

import fr.neamar.kiss.KissApplication;
import fr.neamar.kiss.R;
import fr.neamar.kiss.UIColors;
import fr.neamar.kiss.adapter.RecordAdapter;
import fr.neamar.kiss.pojo.AppPojo;
import fr.neamar.kiss.pojo.Pojo;
import fr.neamar.kiss.searcher.QueryInterface;
import fr.neamar.kiss.ui.ListPopup;
import fr.neamar.kiss.utils.DrawableUtils;
import fr.neamar.kiss.utils.Log;
import fr.neamar.kiss.utils.Utilities;

public abstract class Result<T extends Pojo> {

    private static final String TAG = Result.class.getSimpleName();
    private static final int TAG_RUNNING_TASK = R.id.item_app_icon;

    /**
     * Current information pojo
     */
    @NonNull
    protected final T pojo;

    protected Result(@NonNull T pojo) {
        this.pojo = pojo;
    }

    public static Result<?> fromPojo(QueryInterface parent, @NonNull Pojo pojo) {
        if (pojo instanceof AppPojo)
            return new AppResult((AppPojo) pojo);

        throw new UnsupportedOperationException("Unable to create a result from POJO");
    }

    public static int getItemViewType(Result<?> result) {
        if (result instanceof AppResult)
            return 0;
        else
            return -1;
    }

    public String getPojoId() {
        return pojo.id;
    }

    @NonNull
    public T getPojo() {
        return this.pojo;
    }

    @NonNull
    @Override
    public String toString() {
        return pojo.getName();
    }

    @NonNull
    public abstract View display(Context context, View convertView, @NonNull ViewGroup parent);

    /**
     * How to display the popup menu
     */
    public ListPopup getPopupMenu(final Context context, final RecordAdapter parent, final View parentView) {
        ArrayAdapter<ListPopup.Item> popupMenuAdapter = new ArrayAdapter<>(context, R.layout.popup_list_item);
        buildPopupMenu(context, popupMenuAdapter);
        ListPopup menu = new ListPopup(context);
        menu.setAdapter(popupMenuAdapter);

        menu.setOnItemClickListener((adapter, view, position) -> {
            ListPopup.Item item = (ListPopup.Item) adapter.getItem(position);
            popupMenuClickHandler(view.getContext(), parent, item.stringId, parentView);
        });

        return menu;
    }

    protected abstract void buildPopupMenu(Context context, ArrayAdapter<ListPopup.Item> adapter);

    protected boolean popupMenuClickHandler(Context context, RecordAdapter parent, @StringRes int stringId, View parentView) {
        return false;
    }

    public final void launch(Context context, View v, @Nullable QueryInterface queryInterface) {
        Log.i(this.getClass().getSimpleName(), "Launching " + pojo.id);

        doLaunch(context, v);

        recordLaunch(context, queryInterface);
    }

    protected final void recordLaunch(Context context, @Nullable QueryInterface queryInterface) {
        if (canAddToHistory()) {
            Pojo recordLaunchPojo = getPojoForRecordLaunch(context);
            KissApplication.getApplication(context).getDataHandler().addToHistory(recordLaunchPojo.getHistoryId());
        }
        Handler handler = new Handler(Looper.getMainLooper());
        handler.postDelayed(() -> {
            if (queryInterface != null) {
                queryInterface.launchOccurred();
            }
        }, KissApplication.TOUCH_DELAY * 3);
    }

    @NonNull
    protected Pojo getPojoForRecordLaunch(Context context) {
        return pojo;
    }

    protected boolean canAddToHistory() {
        return !pojo.isDisabled();
    }

    protected abstract void doLaunch(Context context, View v);

    public Drawable getDrawable(Context context) {
        return null;
    }

    boolean isDrawableCached() {
        return false;
    }

    void setDrawableCache(Drawable drawable) {
    }

    public void clearIcon() {
        setDrawableCache(null);
    }

    protected void setAsyncDrawable(@NonNull ImageView view) {
        setAsyncDrawable(view, android.R.color.transparent);
    }

    protected void setAsyncDrawable(@NonNull ImageView view, @DrawableRes int resId) {
        setAsyncDrawable(view, resId, false, this::isDrawableCached, this::getDrawable, this::setDrawableCache);
    }

    public static void clearImageView(@Nullable ImageView imageView) {
        if (imageView == null) {
            return;
        }
        Object tag = imageView.getTag(TAG_RUNNING_TASK);
        if (tag instanceof Utilities.AsyncRun) {
            Utilities.AsyncRun<?> task = (Utilities.AsyncRun<?>) tag;
            if (!task.isCancelled()) {
                task.cancel();
            }
            imageView.setTag(TAG_RUNNING_TASK, null);
        }
        imageView.setImageDrawable(null);
    }

    protected void cancelAsyncDrawable(@NonNull ImageView imageView) {
        Utilities.AsyncRun<Drawable> taskToCancel = getTask(imageView);
        if (taskToCancel != null) {
            if (!taskToCancel.isCancelled()) {
                taskToCancel.cancel();
            }
            imageView.setTag(TAG_RUNNING_TASK, null);
        }
    }

    protected void setAsyncDrawable(@NonNull ImageView imageView,
                                    @DrawableRes int defaultResId,
                                    boolean invalidateDrawable,
                                    @NonNull Supplier<Boolean> isCachedSupplier,
                                    @NonNull Function<Context, Drawable> drawableGetter,
                                    @NonNull Consumer<Drawable> cachedDrawableSetter) {
        cancelAsyncDrawable(imageView);

        if (isCachedSupplier.get()) {
            imageView.setImageDrawable(drawableGetter.apply(imageView.getContext()));
            imageView.setTag(TAG_RUNNING_TASK, null);
        } else {
            if (defaultResId != 0) {
                imageView.setImageResource(defaultResId);
            }
            Utilities.AsyncRun<Drawable> newTask = Utilities.runAsync((task) -> {
                if (task.isCancelled()) {
                    return null;
                }
                return drawableGetter.apply(imageView.getContext());
            }, (task, drawable) -> {
                if (task.isCancelled() || drawable == null) {
                    Log.w(TAG, "Cannot set drawable for " + getPojoId());
                } else {
                    imageView.setTag(TAG_RUNNING_TASK, null);
                    cachedDrawableSetter.accept(drawable);
                    imageView.setImageDrawable(drawable);
                    if (invalidateDrawable) {
                        imageView.invalidateDrawable(drawable);
                    }
                }
            });
            imageView.setTag(TAG_RUNNING_TASK, newTask);
        }
    }

    @SuppressWarnings("unchecked")
    private Utilities.AsyncRun<Drawable> getTask(ImageView view) {
        Object tag = view.getTag(TAG_RUNNING_TASK);
        return tag instanceof Utilities.AsyncRun ? (Utilities.AsyncRun<Drawable>) tag : null;
    }

    View inflateFromId(Context context, @LayoutRes int id, @NonNull ViewGroup parent) {
        LayoutInflater inflater = LayoutInflater.from(context);
        return inflater.inflate(id, parent, false);
    }

    @ColorInt
    int getThemeFillColor(Context context) {
        if (DrawableUtils.hasThemedIcons() &&
                DrawableUtils.isThemedIconEnabled(context)) {
            return UIColors.getIconColors(context)[1];
        } else {
            return UIColors.getResultColor(context);
        }
    }

    @NonNull
    protected Drawable getThemedDrawable(@NonNull Context context, @NonNull Pojo pojo, @DrawableRes int resId) {
        return KissApplication.getApplication(context).getIconsHandler().getThemedDrawable(context, pojo, resId, getBackgroundColor(context), getTextColor(context), getThemeFillColor(context), makeThemedIcon());
    }

    @ColorInt
    protected int getBackgroundColor(Context context) {
        if (DrawableUtils.hasThemedIcons() &&
                DrawableUtils.isThemedIconEnabled(context)) {
            return UIColors.getIconColors(context)[0];
        } else {
            return Color.WHITE;
        }
    }

    @ColorInt
    protected int getTextColor(Context context) {
        if (DrawableUtils.hasThemedIcons() &&
                DrawableUtils.isThemedIconEnabled(context)) {
            return UIColors.getIconColors(context)[1];
        } else {
            return UIColors.getPrimaryColor(context);
        }
    }

    public long getUniqueId() {
        return this.pojo.id.hashCode();
    }

    protected boolean isHideIcons(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        return prefs.getBoolean("icons-hide", false);
    }

    public final String getCustomIconId() {
        return pojo.getCustomIconId();
    }

    protected boolean makeThemedIcon() {
        return false;
    }
}
