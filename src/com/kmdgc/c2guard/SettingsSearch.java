package com.kmdgc.c2guard;

import android.app.AlertDialog;
import android.content.Context;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;

import java.util.ArrayList;
import java.util.Locale;

/** Searches existing setting labels and navigates to the selected row. */
final class SettingsSearch {
    interface Listener { void navigate(int category, int item); }
    private static final class Match {
        final int category, item;
        final String label, searchable;
        Match(int category, int item, String label, String searchable) {
            this.category = category; this.item = item; this.label = label;
            this.searchable = searchable.toLowerCase(Locale.ROOT);
        }
        @Override public String toString() { return label; }
    }

    static void show(Context context, Listener listener) {
        LinearLayout layout = new LinearLayout(context); layout.setOrientation(LinearLayout.VERTICAL);
        int pad = DesignTokens.dp(context, DesignTokens.LG); layout.setPadding(pad, pad, pad, pad);
        EditText query = new EditText(context); query.setSingleLine(true); query.setHint(R.string.diag_search);
        layout.addView(query);
        ListView list = new ListView(context);
        layout.addView(list, new LinearLayout.LayoutParams(-1, DesignTokens.dp(context, 260)));
        ArrayList<Match> all = new ArrayList<>(), shown = new ArrayList<>();
        for (int c = 0; c < Params.ITEMS.length; c++) for (int i = 0; i < Params.ITEMS[c].length; i++) {
            Params.Spec spec = Params.ITEMS[c][i];
            if ("settings_search".equals(spec.key)) continue;
            String label = Params.CAT_NAMES[c] + " · " + spec.title;
            all.add(new Match(c, i, label, label + " " + spec.sub));
        }
        shown.addAll(all);
        ArrayAdapter<Match> adapter = new ArrayAdapter<>(context, android.R.layout.simple_list_item_1, shown);
        list.setAdapter(adapter);
        query.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                String term = s.toString().trim().toLowerCase(Locale.ROOT);
                adapter.setNotifyOnChange(false); shown.clear();
                for (Match match : all) if (match.searchable.contains(term)) shown.add(match);
                adapter.notifyDataSetChanged(); list.setSelection(0);
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        AlertDialog dialog = new AlertDialog.Builder(context).setTitle(R.string.diag_search)
                .setView(layout).setNegativeButton(R.string.diag_cancel, null).create();
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= shown.size()) return;
            Match match = shown.get(position); dialog.dismiss(); listener.navigate(match.category, match.item);
        });
        dialog.show();
        if (dialog.getWindow() != null) dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        list.requestFocus();
    }

    private SettingsSearch() {}
}
