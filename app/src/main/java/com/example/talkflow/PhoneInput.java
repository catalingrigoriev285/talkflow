package com.example.talkflow;

import android.content.Context;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.BaseAdapter;
import android.widget.ListView;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.text.Collator;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import io.michaelrocks.libphonenumber.android.AsYouTypeFormatter;
import io.michaelrocks.libphonenumber.android.Phonenumber;

/**
 * Telegram-style phone entry bound to {@code view_phone_input.xml}: a country picker, the
 * calling code (typing it selects the country) and the number, formatted as you type.
 * {@link #result()} validates it and gives the E.164 form that is stored ("+37360123456").
 */
final class PhoneInput {

    /** E.164 allows at most 15 digits including the calling code. */
    private static final int MAX_DIGITS = 15;

    private final Context context;
    private final TextInputLayout codeLayout;
    private final TextInputLayout numberLayout;
    private final TextInputEditText codeInput;
    private final TextInputEditText numberInput;

    /** The selected country, or null while the calling code is empty or unknown. */
    @Nullable
    private String region;
    /** True while the text is changed from code, so the watchers ignore it. */
    private boolean updating;
    private int lastCodeLength;
    /** Set when backspace removed only a space or dash: the digit before it goes too. */
    private int deletedSeparatorAt = -1;

    PhoneInput(View root) {
        context = root.getContext();
        codeLayout = root.findViewById(R.id.code_layout);
        numberLayout = root.findViewById(R.id.number_layout);
        codeInput = root.findViewById(R.id.code_input);
        numberInput = root.findViewById(R.id.number_input);

        // The flag in front of the code and the arrow after it open the country list.
        codeLayout.setEndIconOnClickListener(v -> pickCountry());
        codeLayout.getPrefixTextView().setOnClickListener(v -> pickCountry());
        codeInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (!updating) onCodeChanged(s.toString());
            }
        });
        numberInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                deletedSeparatorAt = !updating && count == 1 && after == 0
                        && !Character.isDigit(s.charAt(start)) ? start : -1;
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (!updating) onNumberChanged(s);
            }
        });
        setNumber(null);
    }

    /** Fills the fields from a stored number; empty starts with the phone's own country. */
    void setNumber(@Nullable String stored) {
        Phonenumber.PhoneNumber number = Phones.parse(stored, Phones.defaultRegion());
        if (number != null) {
            show(number);
            return;
        }
        region = Phones.defaultRegion();
        updating = true;
        setCode(Phones.codeOf(region));
        numberInput.setText(stored == null ? "" : stored);
        updating = false;
        showCountry();
        reformat();
    }

    /** Called when "Done" on the number's keyboard should do something (e.g. save). */
    void setOnDone(Runnable onDone) {
        numberInput.setImeOptions(EditorInfo.IME_ACTION_DONE);
        numberInput.setOnEditorActionListener((v, actionId, event) -> {
            onDone.run();
            return true;
        });
    }

    /**
     * The number to store: "" if none was entered, "+37360123456" if it is valid, or null if
     * it isn't (the error is then shown on the field).
     */
    @Nullable
    String result() {
        showCodeError();
        String digits = digitsOf(text(numberInput));
        if (digits.isEmpty()) {
            numberLayout.setError(null);
            return "";
        }
        if (region == null) {
            numberLayout.setError(context.getString(digitsOf(text(codeInput)).isEmpty()
                    ? R.string.choose_country : R.string.error_country_code));
            return null;
        }
        Phonenumber.PhoneNumber number = Phones.parse(digits, region);
        if (number == null || !Phones.util().isValidNumber(number)) {
            numberLayout.setError(context.getString(R.string.error_invalid_phone));
            numberInput.requestFocus();
            return null;
        }
        return Phones.toE164(number);
    }

    // ---- Typing ----------------------------------------------------------------------------

    private void onCodeChanged(String text) {
        String digits = digitsOf(text);
        boolean grew = digits.length() > lastCodeLength;
        lastCodeLength = digits.length();
        numberLayout.setError(null);
        if (digits.isEmpty()) {
            region = null;
        } else {
            int code = Integer.parseInt(digits);
            // Keep the chosen country if it shares the code (+1 is the US, Canada, …).
            if (region == null || Phones.codeOf(region) != code) {
                String main = Phones.regionOf(code);
                region = Phones.UNKNOWN.equals(main) ? null : main;
            }
            // Like Telegram: once the code can't get longer, continue with the number.
            if (region != null && grew && codeInput.hasFocus() && Phones.isCompleteCode(code)) {
                numberInput.requestFocus();
                numberInput.setSelection(text(numberInput).length());
            }
        }
        showCountry();
        reformat();
    }

    private void onNumberChanged(Editable s) {
        showCodeError();
        String text = s.toString();
        if (text.indexOf('+') >= 0) {
            // A whole international number (pasted, or typed with its "+") fills in the code.
            Phonenumber.PhoneNumber number = Phones.parse(text.substring(text.indexOf('+')), Phones.UNKNOWN);
            if (number != null) {
                show(number);
                return;
            }
            // Just "+": the code goes in the code field.
            updating = true;
            s.replace(0, s.length(), text.replace("+", ""));
            updating = false;
            codeInput.requestFocus();
            codeInput.selectAll();
        }
        if (deletedSeparatorAt >= 0) {
            // Backspace on "60 |123" removed only the space, which formatting would put back.
            int at = Math.min(deletedSeparatorAt, s.length());
            deletedSeparatorAt = -1;
            for (int i = at - 1; i >= 0; i--) {
                if (Character.isDigit(s.charAt(i))) {
                    updating = true;
                    s.delete(i, i + 1);
                    updating = false;
                    numberInput.setSelection(i);
                    break;
                }
            }
        }
        reformat();
    }

    /** Re-formats the number for the selected country, keeping the cursor after the same digit. */
    private void reformat() {
        Editable s = numberInput.getText();
        if (s == null) return;
        String text = s.toString();
        int cursor = numberInput.getSelectionEnd();
        if (cursor < 0 || cursor > text.length()) cursor = text.length();
        int digitsBeforeCursor = digitsOf(text.substring(0, cursor)).length();

        int code = region == null ? 0 : Phones.codeOf(region);
        int max = MAX_DIGITS - (code == 0 ? 1 : String.valueOf(code).length());
        String digits = digitsOf(text);
        if (digits.length() > max) digits = digits.substring(0, max);

        String formatted = region == null || digits.isEmpty() ? digits : format(region, code, digits);
        if (!formatted.equals(text)) {
            updating = true;
            s.replace(0, s.length(), formatted);
            updating = false;
        }
        int pos = 0;
        for (int seen = 0; pos < s.length() && seen < digitsBeforeCursor; pos++) {
            if (Character.isDigit(s.charAt(pos))) seen++;
        }
        numberInput.setSelection(Math.min(pos, s.length()));
    }

    /**
     * "601 23 456" for Moldova. The number is formatted as "+373 601 23 456" and the code cut
     * off, because as-you-type formatting of national numbers only kicks in after the trunk
     * prefix ("0601 23 456"), which is kept as typed if the user enters it.
     */
    private static String format(String region, int code, String digits) {
        AsYouTypeFormatter formatter = Phones.util().getAsYouTypeFormatter(region);
        String trunk = Phones.util().getNddPrefixForRegion(region, true);
        boolean national = trunk != null && !trunk.isEmpty() && digits.startsWith(trunk);
        String prefix = "+" + code;
        String input = national ? digits : prefix + digits;
        String out = input;
        for (int i = 0; i < input.length(); i++) out = formatter.inputDigit(input.charAt(i));
        if (!national) out = out.startsWith(prefix) ? out.substring(prefix.length()).trim() : digits;
        return out;
    }

    private void show(Phonenumber.PhoneNumber number) {
        int code = number.getCountryCode();
        String numberRegion = Phones.util().getRegionCodeForNumber(number);
        if (numberRegion == null || Phones.UNKNOWN.equals(numberRegion)) numberRegion = Phones.regionOf(code);
        region = Phones.UNKNOWN.equals(numberRegion) ? null : numberRegion;
        updating = true;
        setCode(code);
        numberInput.setText(Phones.util().getNationalSignificantNumber(number));
        updating = false;
        numberInput.setSelection(text(numberInput).length());
        showCountry();
        reformat();
    }

    private void setCode(int code) {
        String text = code == 0 ? "" : String.valueOf(code);
        codeInput.setText(text);
        lastCodeLength = text.length();
    }

    /** The country inline with the code: its name as the label, its flag before the "+". */
    private void showCountry() {
        codeLayout.setHint(region == null ? context.getString(R.string.hint_country)
                : Phones.countryName(context, region));
        codeLayout.setPrefixText(region == null ? "+" : Phones.flag(region) + " +");
        showCodeError();
    }

    /** "Invalid country code" under the number while the typed code matches no country. */
    private void showCodeError() {
        boolean unknownCode = region == null && !digitsOf(text(codeInput)).isEmpty();
        numberLayout.setError(unknownCode ? context.getString(R.string.error_country_code) : null);
    }

    private void select(String newRegion) {
        region = newRegion;
        updating = true;
        setCode(Phones.codeOf(newRegion));
        updating = false;
        showCountry();
        numberInput.requestFocus();
        reformat();
        numberInput.setSelection(text(numberInput).length());
    }

    // ---- Country picker --------------------------------------------------------------------

    private static final class Country {
        final String region;
        final String label;
        final String code;
        final String key;

        Country(String region, String name, int code) {
            this.region = region;
            this.label = Phones.flag(region) + "  " + name;
            this.code = String.valueOf(code);
            this.key = plain(name);
        }
    }

    private void pickCountry() {
        Locale locale = BaseActivity.appLocale(context);
        List<Country> all = new ArrayList<>();
        for (String r : Phones.util().getSupportedRegions()) {
            all.add(new Country(r, Phones.countryName(context, r), Phones.codeOf(r)));
        }
        Collator collator = Collator.getInstance(locale);
        all.sort((a, b) -> collator.compare(a.key, b.key));

        View view = LayoutInflater.from(context).inflate(R.layout.dialog_country_picker, null);
        ListView list = view.findViewById(R.id.country_list);
        CountryAdapter adapter = new CountryAdapter(all);
        list.setAdapter(adapter);
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).region.equals(region)) {
                list.setSelection(Math.max(0, i - 2));
                break;
            }
        }
        TextInputEditText search = view.findViewById(R.id.search_input);
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                adapter.filter(s.toString());
                list.setSelection(0);
            }
        });

        AlertDialog dialog = new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.choose_country)
                .setView(view)
                .setNegativeButton(R.string.cancel, null)
                .create();
        list.setOnItemClickListener((parent, item, position, id) -> {
            select(adapter.getItem(position).region);
            dialog.dismiss();
        });
        dialog.show();
    }

    private static final class CountryAdapter extends BaseAdapter {
        private final List<Country> all;
        private List<Country> shown;

        CountryAdapter(List<Country> all) {
            this.all = all;
            this.shown = all;
        }

        /** By name (any part, ignoring accents) or by calling code ("373", "+373"). */
        void filter(String query) {
            String q = plain(query).replace("+", "").trim();
            if (q.isEmpty()) {
                shown = all;
            } else {
                boolean digits = q.chars().allMatch(Character::isDigit);
                List<Country> matches = new ArrayList<>();
                for (Country c : all) {
                    if (digits ? c.code.startsWith(q) : c.key.contains(q)) matches.add(c);
                }
                shown = matches;
            }
            notifyDataSetChanged();
        }

        @Override
        public int getCount() {
            return shown.size();
        }

        @Override
        public Country getItem(int position) {
            return shown.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View row = convertView != null ? convertView
                    : LayoutInflater.from(parent.getContext()).inflate(R.layout.item_country, parent, false);
            Country c = shown.get(position);
            ((TextView) row.findViewById(R.id.country_name)).setText(c.label);
            ((TextView) row.findViewById(R.id.country_code)).setText(
                    parent.getContext().getString(R.string.country_code_format, c.code));
            return row;
        }
    }

    // ---- Helpers ---------------------------------------------------------------------------

    private static String text(TextInputEditText input) {
        return input.getText() == null ? "" : input.getText().toString();
    }

    private static String digitsOf(String s) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') out.append(c);
        }
        return out.toString();
    }

    /** Lowercase without accents, for searching ("România" → "romania"). */
    private static String plain(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "")
                .toLowerCase(Locale.ROOT);
    }
}
