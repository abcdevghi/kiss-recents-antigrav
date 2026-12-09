package fr.neamar.kiss;

import android.app.ActionBar;
import android.app.Activity;
import android.content.res.TypedArray;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.view.MenuItem;
import android.widget.Toolbar;

import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

import fr.neamar.kiss.settings.SettingsFragment;
import fr.neamar.kiss.utils.Prefs;
import fr.neamar.kiss.utils.SystemBars;

public class SettingsActivity extends Activity {

    @Override
    @SuppressWarnings("deprecation")
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        // The theme must be set before the activity is created
        Appearance.applySettingsTheme(this, Prefs.getDefaultSharedPreferences(this));
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_toolbar_content);

        Toolbar toolbar = findViewById(R.id.main_toolbar);
        setActionBar(toolbar);
        SystemBars.applyInsets(findViewById(R.id.settings_root), toolbar);
        ActionBar actionBar = getActionBar();
        if (actionBar != null) {
            actionBar.setDisplayHomeAsUpEnabled(true);
        }
        applyToolbarContrast(toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());

        if (savedInstanceState == null) {
            getFragmentManager()
                    .beginTransaction()
                    .replace(R.id.content_container, new SettingsFragment())
                    .commit();
        }
    }

    private void applyToolbarContrast(Toolbar toolbar) {
        try (TypedArray array = obtainStyledAttributes(new int[]{android.R.attr.colorPrimary, android.R.attr.windowBackground})) {
            int bg = ColorUtils.compositeColors(
                    array.getColor(0, UIColors.COLOR_DEFAULT),
                    array.getColor(1, Color.WHITE));
            int fg = ColorUtils.calculateContrast(Color.BLACK, bg) >= ColorUtils.calculateContrast(Color.WHITE, bg)
                    ? Color.BLACK
                    : Color.WHITE;
            toolbar.setTitleTextColor(fg);
            Drawable nav = toolbar.getNavigationIcon();
            if (nav != null) {
                nav.mutate().setTint(fg);
            }
        }
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            finish();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    public boolean onNavigateUp() {
        finish();
        return true;
    }
}
