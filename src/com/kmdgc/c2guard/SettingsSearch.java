package com.kmdgc.c2guard;

import android.app.Activity;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Locale;

/** Searches existing setting labels and navigates to the selected row（复用统一 iOS 弹窗样式）。 */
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
        if (!(context instanceof Activity)) return;
        final Activity activity = (Activity) context;
        final DiagTheme theme = DiagTheme.resolve(activity);
        LinearLayout layout = new LinearLayout(activity);
        layout.setOrientation(LinearLayout.VERTICAL);
        EditText query = new EditText(activity);
        query.setSingleLine(true);
        query.setHint(R.string.diag_search_hint);
        UiTokens.applyText(activity, query, UiTokens.FS_BODY, theme.text, 0);
        query.setHintTextColor(theme.text2);
        query.setPadding(dp(activity, 14), dp(activity, 10), dp(activity, 14), dp(activity, 10));
        query.setBackground(boxBg(activity, theme.inset, theme.glass ? theme.cardStroke : theme.sep, 14, 1));
        layout.addView(query);
        ListView list = new ListView(activity);
        list.setDivider(new android.graphics.drawable.ColorDrawable(theme.sep));
        list.setDividerHeight(dp(activity, 1));
        list.setBackground(boxBg(activity, theme.inset, theme.glass ? theme.cardStroke : theme.sep, 14, 1));
        list.setPadding(dp(activity, 4), dp(activity, 4), dp(activity, 4), dp(activity, 4));
        list.setClipToPadding(false);
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(-1, dp(activity, 260));
        listLp.setMargins(0, dp(activity, 8), 0, 0);
        layout.addView(list, listLp);

        final ArrayList<Match> all = new ArrayList<>(), shown = new ArrayList<>();
        for (int c = 0; c < Params.ITEMS.length; c++) for (int i = 0; i < Params.ITEMS[c].length; i++) {
            Params.Spec spec = Params.ITEMS[c][i];
            if ("settings_search".equals(spec.key)) continue;
            String label = spec.title;
            String searchable = Params.CAT_NAMES[c] + " " + spec.title + " " + spec.sub;
            all.add(new Match(c, i, label, searchable));
        }
        shown.addAll(all);
        final ArrayAdapter<Match> adapter = new ArrayAdapter<Match>(activity, android.R.layout.simple_list_item_1, shown) {
            @Override public View getView(int position, View convertView, ViewGroup parent) {
                TextView tv = (TextView) super.getView(position, convertView, parent);
                UiTokens.applyText(activity, tv, UiTokens.FS_BODY, theme.text, 0);
                tv.setGravity(Gravity.CENTER_VERTICAL);
                tv.setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 10));
                return tv;
            }
        };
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
        final OverlayScaffold dialog = IosDialog.show(activity, activity.getString(R.string.diag_search), null, layout,
                null, activity.getString(R.string.diag_cancel), null, null, query);
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= shown.size()) return;
            Match match = shown.get(position);
            dialog.dismiss(() -> listener.navigate(match.category, match.item));
        });
        list.requestFocus();
    }

    private static int dp(Activity a, int n) { return DesignTokens.dp(a, n); }

    private static GradientDrawable boxBg(Activity a, int fill, int stroke, int radiusDp, int strokeDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(a, radiusDp));
        d.setStroke(dp(a, strokeDp), stroke);
        return d;
    }

    private SettingsSearch() {}
}
