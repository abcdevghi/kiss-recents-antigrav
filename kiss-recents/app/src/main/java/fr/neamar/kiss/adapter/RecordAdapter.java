package fr.neamar.kiss.adapter;

import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;

import androidx.annotation.NonNull;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

import fr.neamar.kiss.pojo.Pojo;
import fr.neamar.kiss.result.Result;
import fr.neamar.kiss.searcher.QueryInterface;
import fr.neamar.kiss.ui.ListPopup;
import fr.neamar.kiss.utils.Log;

public class RecordAdapter extends BaseAdapter {
    private static final String TAG = RecordAdapter.class.getSimpleName();

    private final QueryInterface parent;
    private final List<Result<?>> results;

    public RecordAdapter(QueryInterface parent, List<Result<?>> results) {
        this.parent = parent;
        this.results = results;
    }

    @Override
    public int getViewTypeCount() {
        return 1;
    }

    @Override
    public int getItemViewType(int position) {
        return Result.getItemViewType(getItem(position));
    }

    @Override
    public boolean hasStableIds() {
        return true;
    }

    @Override
    public int getCount() {
        return results.size();
    }

    @Override
    public Result<?> getItem(int position) {
        return results.get(position);
    }

    @Override
    public long getItemId(int position) {
        return position < results.size() ? getItem(position).getUniqueId() : -1;
    }

    @Override
    @NonNull
    public View getView(int position, View convertView, @NonNull ViewGroup parent) {
        return getItem(position).display(parent.getContext(), convertView, parent);
    }

    public void onLongClick(final int pos, View v) {
        ListPopup menu = getItem(pos).getPopupMenu(v.getContext(), this, v);

        if (menu.getAdapter().getCount() > 0) {
            parent.registerPopup(menu);
            menu.show(v);
        }
    }

    public void onClick(final int position, View v) {
        try {
            final Result<?> result = getItem(position);
            result.launch(v.getContext(), v, parent);
        } catch (IndexOutOfBoundsException e) {
            Log.w(TAG, "Unable to click", e);
        }
    }

    public void removeResults(java.util.Collection<? extends Result<?>> toRemove) {
        results.removeAll(toRemove);
        notifyDataSetChanged();
    }

    public void updateWithPojos(@NonNull List<Pojo> pojos) {
        Map<Pojo, Result<?>> existingResults = this.results.stream()
                .collect(Collectors.toMap(Result::getPojo, Function.identity(), (a, b) -> a));
        List<Result<?>> updatedResults = pojos.stream()
                .filter(Objects::nonNull)
                .map(pojo -> existingResults.getOrDefault(pojo, Result.fromPojo(parent, pojo)))
                .collect(Collectors.toList());

        this.results.clear();
        this.results.addAll(updatedResults);
        notifyDataSetChanged();
    }

    public void trimCachedIcons(int keepCount) {
        for (int i = Math.max(0, keepCount); i < results.size(); i++) {
            results.get(i).clearIcon();
        }
    }

    public void clear() {
        this.results.clear();
        notifyDataSetChanged();
    }
}
