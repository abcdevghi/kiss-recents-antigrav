package fr.neamar.kiss.utils;

import android.content.Context;
import android.content.SharedPreferences;

public final class Prefs {

    private Prefs() {
    }

    public static SharedPreferences getDefaultSharedPreferences(Context context) {
        return context.getSharedPreferences(context.getPackageName() + "_preferences", Context.MODE_PRIVATE);
    }
}
