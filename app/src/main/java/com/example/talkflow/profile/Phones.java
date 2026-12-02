package com.example.talkflow.profile;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.Resources;
import android.telephony.TelephonyManager;
import android.text.TextUtils;

import androidx.annotation.Nullable;

import com.example.talkflow.BaseActivity;
import com.example.talkflow.TalkflowApp;

import java.util.Locale;

import io.michaelrocks.libphonenumber.android.NumberParseException;
import io.michaelrocks.libphonenumber.android.PhoneNumberUtil;
import io.michaelrocks.libphonenumber.android.Phonenumber;

/**
 * Phone number helpers on top of libphonenumber: the device's country, validation, the stored
 * E.164 form ("+37360123456") and display formatting. {@link #init} runs in {@link TalkflowApp}.
 */
public final class Phones {

    /** libphonenumber's "unknown region". */
    static final String UNKNOWN = "ZZ";

    @SuppressLint("StaticFieldLeak") // the application context, which lives as long as the process
    private static Context app;
    private static PhoneNumberUtil util;
    private static String defaultRegion;

    private Phones() {
    }

    public static void init(Context context) {
        app = context.getApplicationContext();
    }

    static synchronized PhoneNumberUtil util() {
        if (util == null) util = PhoneNumberUtil.createInstance(app);
        return util;
    }

    /** The phone's country: SIM, then mobile network, then the system locale, then the US. */
    static synchronized String defaultRegion() {
        if (defaultRegion != null) return defaultRegion;
        String region = null;
        TelephonyManager tm = app.getSystemService(TelephonyManager.class);
        if (tm != null) {
            region = known(tm.getSimCountryIso());
            if (region == null) region = known(tm.getNetworkCountryIso());
        }
        if (region == null) {
            region = known(Resources.getSystem().getConfiguration().getLocales().get(0).getCountry());
        }
        defaultRegion = region == null ? "US" : region;
        return defaultRegion;
    }

    @Nullable
    private static String known(@Nullable String iso) {
        if (TextUtils.isEmpty(iso)) return null;
        String region = iso.toUpperCase(Locale.ROOT);
        return util().getCountryCodeForRegion(region) != 0 ? region : null;
    }

    /** The calling code of {@code region} (373 for "MD"), or 0 if unknown. */
    static int codeOf(String region) {
        return util().getCountryCodeForRegion(region);
    }

    /** The main country for a calling code ("US" for 1), or {@link #UNKNOWN}. */
    static String regionOf(int code) {
        return util().getRegionCodeForCountryCode(code);
    }

    /** True if no longer calling code starts with {@code code}, so the code is complete. */
    static boolean isCompleteCode(int code) {
        for (int next = code * 10; next < code * 10 + 10 && next < 1000; next++) {
            if (!UNKNOWN.equals(regionOf(next))) return false;
        }
        return true;
    }

    /** Parses anything typed: "+373 60 123 456", or a local "060123456" in the phone's country. */
    @Nullable
    static Phonenumber.PhoneNumber parse(@Nullable String raw, String region) {
        if (TextUtils.isEmpty(raw)) return null;
        try {
            return util().parse(raw, region);
        } catch (NumberParseException e) {
            return null;
        }
    }

    /** "+37360123456" if {@code raw} is a valid number, else null. */
    @Nullable
    static String toE164(@Nullable String raw) {
        Phonenumber.PhoneNumber number = parse(raw, defaultRegion());
        return number != null && util().isValidNumber(number)
                ? util().format(number, PhoneNumberUtil.PhoneNumberFormat.E164) : null;
    }

    static String toE164(Phonenumber.PhoneNumber number) {
        return util().format(number, PhoneNumberUtil.PhoneNumberFormat.E164);
    }

    /** "+373 60 123 456" for showing a stored number; unparseable old input is shown as is. */
    @Nullable
    public static String display(@Nullable String stored) {
        Phonenumber.PhoneNumber number = parse(stored, defaultRegion());
        if (number == null) return stored;
        return util().format(number, PhoneNumberUtil.PhoneNumberFormat.INTERNATIONAL);
    }

    /** The flag emoji of a region ("MD" → 🇲🇩). */
    static String flag(String region) {
        if (region == null || region.length() != 2) return "";
        int first = 0x1F1E6 + Character.toUpperCase(region.charAt(0)) - 'A';
        int second = 0x1F1E6 + Character.toUpperCase(region.charAt(1)) - 'A';
        return new String(Character.toChars(first)) + new String(Character.toChars(second));
    }

    /** The country's name in the app's language. */
    static String countryName(Context context, String region) {
        try {
            return new Locale.Builder().setRegion(region).build()
                    .getDisplayCountry(BaseActivity.appLocale(context));
        } catch (java.util.IllformedLocaleException e) {
            return region;
        }
    }
}
