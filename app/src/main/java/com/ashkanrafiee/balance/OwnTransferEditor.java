package com.ashkanrafiee.balance;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.Filter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

/** Dialogs for reviewing and explicitly linking movements between the user's own accounts. */
final class OwnTransferEditor {
    private OwnTransferEditor() {}

    /** The host supplies eligible candidates from all history, nearest first, and shows the dialog. */
    static AlertDialog choose(Activity activity, Transaction source,
            List<Transaction> nearestCandidates, Consumer<Transaction> pick) {
        AlertDialog.Builder builder = new AlertDialog.Builder(activity);
        Context context = builder.getContext();
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setLayoutDirection(context.getResources().getConfiguration().getLayoutDirection());
        content.setFocusableInTouchMode(true);
        content.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);

        ListView list = new ListView(context);
        String header = context.getString(R.string.own_transfer_editor_source) + "\n"
            + description(context, source);
        if (!nearestCandidates.isEmpty()) {
            header += "\n\n" + context.getString(R.string.own_transfer_editor_choose_help);
        }
        TextView sourceRow = row(context);
        sourceRow.setText(header);
        list.addHeaderView(sourceRow, null, false);
        CandidateAdapter candidates = new CandidateAdapter(context, nearestCandidates);
        list.setAdapter(candidates);
        list.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);

        if (!nearestCandidates.isEmpty()) {
            EditText search = new EditText(context);
            search.setHint(R.string.own_transfer_editor_search);
            search.setSingleLine(true);
            search.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            search.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
            search.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            int inset = dp(context, 20);
            params.setMarginStart(inset);
            params.setMarginEnd(inset);
            content.addView(search, params);
            search.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                    candidates.search(s, list);
                }
                @Override public void afterTextChanged(Editable s) {}
            });
        }
        // Keep the source in the scrolling list so it cannot crowd out candidates at large font sizes.
        content.addView(list, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        content.requestFocus();
        AlertDialog dialog = builder
            .setTitle(R.string.own_transfer_editor_choose_title)
            .setView(content)
            .setNegativeButton(R.string.lock_cancel, null)
            .create();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
            | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        list.setOnItemClickListener((parent, view, position, id) -> {
            Transaction candidate = (Transaction) parent.getItemAtPosition(position);
            if (candidate == null || !dialog.isShowing()) return;
            dialog.dismiss();
            pick.accept(candidate);
        });
        return dialog;
    }

    static AlertDialog confirmLink(Activity activity, Transaction source, Transaction partner,
            Runnable confirmed) {
        AlertDialog.Builder builder = new AlertDialog.Builder(activity);
        Context context = builder.getContext();
        String help = context.getString(R.string.own_transfer_editor_confirm_help);
        if (source.account == null || partner.account == null) {
            help += "\n\n" + context.getString(R.string.own_transfer_editor_confirm_unknown);
        }
        return builder.setTitle(R.string.own_transfer_editor_confirm_title)
            .setMessage(pairDetails(context, source, partner) + "\n\n" + help)
            .setPositiveButton(R.string.own_transfer_editor_link, onAction(confirmed))
            .setNegativeButton(R.string.lock_cancel, null)
            .create();
    }

    static AlertDialog linked(Activity activity, Transaction source, Transaction partner,
            Runnable openPartner, Runnable requestUnlink) {
        AlertDialog.Builder builder = new AlertDialog.Builder(activity);
        return builder.setTitle(R.string.own_transfer_label)
            .setMessage(pairDetails(builder.getContext(), source, partner))
            .setNegativeButton(android.R.string.ok, null)
            .setNeutralButton(R.string.own_transfer_editor_unlink, onAction(requestUnlink))
            .setPositiveButton(R.string.own_transfer_editor_open_other, onAction(openPartner))
            .create();
    }

    static AlertDialog confirmUnlink(Activity activity, Transaction source, Transaction partner,
            Runnable confirmed) {
        AlertDialog.Builder builder = new AlertDialog.Builder(activity);
        Context context = builder.getContext();
        return builder.setTitle(R.string.own_transfer_editor_unlink_title)
            .setMessage(pairDetails(context, source, partner) + "\n\n"
                + context.getString(R.string.own_transfer_editor_unlink_help))
            .setPositiveButton(R.string.own_transfer_editor_unlink, onAction(confirmed))
            .setNegativeButton(R.string.lock_cancel, null)
            .create();
    }

    private static DialogInterface.OnClickListener onAction(Runnable action) {
        return (dialog, which) -> {
            if (!((AlertDialog) dialog).isShowing()) return;
            dialog.dismiss();
            action.run();
        };
    }

    private static String pairDetails(Context context, Transaction source, Transaction partner) {
        return description(context, source) + "\n\n" + description(context, partner);
    }

    private static String description(Context context, Transaction transaction) {
        String direction = context.getString(transaction.amount < 0
            ? R.string.history_withdrawal : R.string.history_deposit);
        String amount = NotificationAmounts.format(context, transaction.amount);
        String bank = BankRules.displayName(context, transaction.bank);
        String account = transaction.account == null
            ? context.getString(R.string.own_transfer_editor_bank_unknown_account, bank)
            : context.getString(R.string.own_transfer_editor_bank_account,
                bank, maskedAccount(context, transaction.account));
        return context.getString(R.string.own_transfer_editor_amount, direction, amount) + "\n"
            + account + "\n"
            + FigureExplanation.time(context, transaction.date);
    }

    private static String maskedAccount(Context context, String account) {
        String digits = Digits.ascii(account).replaceAll("[^0-9]", "");
        // Even a short stored account number must never be displayed in full.
        int visibleDigits = Math.min(4, Math.max(0, digits.length() - 1));
        String suffix = digits.substring(digits.length() - visibleDigits);
        if (LocaleHelper.isPersian(context)) suffix = HistoryActivity.faDigitsString(suffix);
        return "\u2066••••" + suffix + "\u2069";
    }

    private static TextView row(Context context) {
        TextView row = new TextView(context);
        row.setTextAppearance(android.R.style.TextAppearance_Material_Body1);
        row.setTextSize(16);
        row.setPaddingRelative(dp(context, 24), dp(context, 12), dp(context, 24), dp(context, 12));
        return row;
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    /** Recycles visible rows and builds the search index only when a search is requested. */
    private static final class CandidateAdapter extends BaseAdapter {
        private final Context context;
        private final List<Transaction> all;
        private List<Transaction> visible;
        private String query = "";

        private final Filter filter = new Filter() {
            private List<String> searchIndex;

            @Override protected FilterResults performFiltering(CharSequence constraint) {
                List<String> tokens = HistoryActivity.searchTokens(constraint.toString());
                List<Transaction> matches = all;
                if (!tokens.isEmpty()) {
                    if (searchIndex == null) {
                        searchIndex = new ArrayList<>(all.size());
                        for (Transaction transaction : all) {
                            searchIndex.add(HistoryActivity.normalizeSearch(transaction.bank + " "
                                + description(context, transaction)));
                        }
                    }
                    matches = new ArrayList<>();
                    for (int i = 0; i < all.size(); i++) {
                        if (containsAll(searchIndex.get(i), tokens)) {
                            matches.add(all.get(i));
                        }
                    }
                }
                FilterResults result = new FilterResults();
                result.values = matches;
                result.count = matches.size();
                return result;
            }

            @Override protected void publishResults(CharSequence constraint, FilterResults results) {
                if (!TextUtils.equals(query, constraint)) return;
                @SuppressWarnings("unchecked")
                List<Transaction> matches = (List<Transaction>) results.values;
                visible = matches == null ? Collections.emptyList() : matches;
                notifyDataSetChanged();
            }
        };

        CandidateAdapter(Context context, List<Transaction> candidates) {
            this.context = context;
            this.all = new ArrayList<>(candidates);
            this.visible = all;
        }

        void search(CharSequence text, ListView list) {
            String constraint = text.toString();
            query = constraint;
            filter.filter(constraint, count -> {
                if (query.equals(constraint) && list.isAttachedToWindow()) list.setSelection(0);
            });
        }

        private static boolean containsAll(String indexedText, List<String> tokens) {
            for (String token : tokens) {
                if (!indexedText.contains(token)) return false;
            }
            return true;
        }

        @Override public int getCount() {
            return Math.max(1, visible.size()); // One disabled status row when there are no matches.
        }

        @Override public Transaction getItem(int position) {
            return visible.isEmpty() ? null : visible.get(position);
        }

        @Override public long getItemId(int position) {
            return position;
        }

        @Override public boolean areAllItemsEnabled() {
            return false;
        }

        @Override public boolean isEnabled(int position) {
            return !visible.isEmpty();
        }

        @Override public View getView(int position, View convertView, ViewGroup parent) {
            TextView text = convertView == null ? row(context) : (TextView) convertView;
            Transaction transaction = getItem(position);
            if (transaction == null) {
                text.setText(all.isEmpty() ? R.string.own_transfer_editor_no_candidates
                    : R.string.own_transfer_editor_no_search_matches);
            } else {
                text.setText(description(context, transaction));
            }
            return text;
        }
    }
}
