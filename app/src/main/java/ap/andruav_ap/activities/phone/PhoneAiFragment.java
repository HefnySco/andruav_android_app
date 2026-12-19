package ap.andruav_ap.activities.phone;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import ap.andruav.denative.DeUnitSupervisor;
import ap.andruav_ap.R;
import ap.andruav_ap.activities.AppThemes;
import ap.andruav_ap.activities.ThemeColors;
import ap.andruav_ap.denative.NativeUnitController;
import ap.andruav_ap.denative.config.DeConfigGenerator;

/***
 * AN-0226 (TASK-191): AI tab of the PHONE screen - one card per frame-bus
 * consumer (de_perceive, de_precland, de_tracker) with two independent
 * switches: ENABLE (the module may run at all) and AUTO-START (it rides
 * the native-stack bring-up), plus the live run state the supervisor
 * reports. The switches live in the RCMOBILE_FPV store - the file a GCS
 * Config_Preference write lands on - so the tab and the web write the
 * same keys. The view is built in code: the task's scope is the
 * activities/phone package and res/ stays untouched.
 */
public class PhoneAiFragment extends Fragment {

    private static final long STATE_POLL_MS = 1500;

    private static final DeUnitSupervisor.Module[] MODULES = {
            DeUnitSupervisor.Module.DE_PERCEIVE,
            DeUnitSupervisor.Module.DE_PRECLAND,
            DeUnitSupervisor.Module.DE_TRACKER,
    };

    private final Handler mHandle = new Handler(Looper.getMainLooper());
    private final Runnable mPoll = new Runnable() {
        @Override
        public void run() {
            renderStates();
            mHandle.postDelayed(this, STATE_POLL_MS);
        }
    };

    private LinearLayout mCards;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        final ScrollView scroll = new ScrollView(requireContext());
        scroll.setFillViewport(true);
        mCards = new LinearLayout(requireContext());
        mCards.setOrientation(LinearLayout.VERTICAL);
        mCards.setPadding(dp(20), dp(18), dp(20), dp(24));
        scroll.addView(mCards, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        for (final DeUnitSupervisor.Module module : MODULES) {
            mCards.addView(moduleCard(module));
        }
        final TextView footer = new TextView(requireContext());
        footer.setText("A disabled module never starts. With all three disabled "
                + "the frame bus releases the camera, so the torch works again.");
        footer.setTextColor(ThemeColors.get(requireContext(), R.attr.deTextDim));
        footer.setTextSize(11);
        final LinearLayout.LayoutParams footerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        footerLp.topMargin = dp(12);
        footer.setLayoutParams(footerLp);
        mCards.addView(footer);
        return scroll;
    }

    ////////// card builders

    private View moduleCard(final DeUnitSupervisor.Module module) {
        final LinearLayout card = new LinearLayout(requireContext());
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackgroundResource(R.drawable.bg_home_card);
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        final LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.topMargin = mCards.getChildCount() == 0 ? 0 : dp(12);
        card.setLayoutParams(cardLp);

        // header: module name + live state
        final LinearLayout header = new LinearLayout(requireContext());
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        final TextView name = new TextView(requireContext());
        name.setText(friendlyLabel(module));
        name.setTextColor(ThemeColors.get(requireContext(), R.attr.deTextPrimary));
        name.setTextSize(14);
        name.setTypeface(null, android.graphics.Typeface.BOLD);
        name.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        header.addView(name);
        final TextView state = new TextView(requireContext());
        state.setTag("state");
        state.setTextColor(ThemeColors.get(requireContext(), R.attr.deTextDim));
        state.setTextSize(11);
        state.setTypeface(android.graphics.Typeface.MONOSPACE);
        header.addView(state);
        card.addView(header);

        card.addView(switchRow("ENABLE", "the module may run at all", "enable", module));
        card.addView(switchRow("AUTO-START", "starts with the native stack", "autostart", module));
        if (module == DeUnitSupervisor.Module.DE_PERCEIVE) {
            // AN-0264: the first-start/reset default, not the live detection state
            card.addView(perceiveDefaultRow());
            card.addView(heatPauseRow());
        }
        if (module == DeUnitSupervisor.Module.DE_TRACKER) {
            // AN-0262: the video zooms on the locked target (AN-0205)
            card.addView(switchRow("LOCK ZOOM", "the video zooms on the locked target",
                    "lockzoom", module));
            // AN-0263: the de_tracker algorithm - a change restarts de_tracker
            card.addView(algorithmRow());
        }

        renderModuleState(card, module);
        return card;
    }

    private View switchRow(final String title, final String hint, final String kind,
                           final DeUnitSupervisor.Module module) {
        final LinearLayout row = new LinearLayout(requireContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        final LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = dp(10);
        row.setLayoutParams(rowLp);

        final LinearLayout texts = new LinearLayout(requireContext());
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final TextView txtTitle = new TextView(requireContext());
        txtTitle.setText(title);
        txtTitle.setTextColor(ThemeColors.get(requireContext(), R.attr.deTextDim));
        txtTitle.setTextSize(11);
        txtTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        txtTitle.setLetterSpacing(0.09f);
        texts.addView(txtTitle);
        final TextView txtHint = new TextView(requireContext());
        txtHint.setText(hint);
        txtHint.setTextColor(ThemeColors.get(requireContext(), R.attr.deTextDimDarker));
        txtHint.setTextSize(11);
        texts.addView(txtHint);
        row.addView(texts);

        final TextView toggle = new TextView(requireContext());
        toggle.setTag(kind);
        toggle.setGravity(Gravity.CENTER);
        toggle.setTextColor(ThemeColors.get(requireContext(), R.attr.deTextPrimary));
        toggle.setTextSize(11);
        toggle.setTypeface(null, android.graphics.Typeface.BOLD);
        final LinearLayout.LayoutParams toggleLp = new LinearLayout.LayoutParams(dp(48), dp(28));
        toggleLp.setMarginStart(dp(12));
        toggle.setLayoutParams(toggleLp);
        toggle.setOnClickListener(v -> onToggle(module, kind, toggle));
        row.addView(toggle);

        applyToggle(toggle, readSwitch(module, kind));
        return row;
    }

    /** AN-0263: the algorithms de_tracker builds on the phone, in combo order. */
    private static final String[] ALGORITHM_NAMES = {"KCF", "CSRT", "MIL", "Auto"};
    private static final int[] ALGORITHM_INDEXES = {2, 7, 1, -1};

    private static int algorithmPosition(final int index) {
        for (int i = 0; i < ALGORITHM_INDEXES.length; i++) {
            if (ALGORITHM_INDEXES[i] == index) return i;
        }
        return 0;
    }

    private View algorithmRow() {
        return comboRow("ALGORITHM", "KCF fast · CSRT accurate · Auto by RAM - restarts the tracker",
                "algorithm", ALGORITHM_NAMES,
                algorithmPosition(ap.andruavmiddlelibrary.preference.Preference.getTrackerAlgorithm(null)),
                position -> {
                    final int index = ALGORITHM_INDEXES[position];
                    if (index == ap.andruavmiddlelibrary.preference.Preference
                            .getTrackerAlgorithm(null)) {
                        return;
                    }
                    // DeConfigSync sees the write, regenerates the de_tracker
                    // config and restarts de_tracker on the new algorithm.
                    ap.andruavmiddlelibrary.preference.Preference.setTrackerAlgorithm(null, index);
                });
    }

    private static final String[] HEAT_PAUSE_NAMES = {"Critical", "Emergency", "Never"};
    private static final int[] HEAT_PAUSE_VALUES = {
            ap.andruavmiddlelibrary.preference.Preference.PERCEIVE_THERMAL_PAUSE_CRITICAL,
            ap.andruavmiddlelibrary.preference.Preference.PERCEIVE_THERMAL_PAUSE_EMERGENCY,
            ap.andruavmiddlelibrary.preference.Preference.PERCEIVE_THERMAL_PAUSE_NEVER};

    private static int heatPausePosition(final int value) {
        for (int i = 0; i < HEAT_PAUSE_VALUES.length; i++) {
            if (HEAT_PAUSE_VALUES[i] == value) return i;
        }
        return 0;
    }

    private View heatPauseRow() {
        return comboRow("HEAT PAUSE", "when detection stops for heat - a change restarts the AI",
                "heat_pause", HEAT_PAUSE_NAMES,
                heatPausePosition(ap.andruavmiddlelibrary.preference.Preference
                        .getPerceiveThermalPauseFrom(null)),
                position -> {
                    final int value = HEAT_PAUSE_VALUES[position];
                    if (value == ap.andruavmiddlelibrary.preference.Preference
                            .getPerceiveThermalPauseFrom(null)) {
                        return;
                    }
                    ap.andruavmiddlelibrary.preference.Preference
                            .setPerceiveThermalPauseFrom(null, value);
                    renderStates();
                });
    }

    /** AN-0264: what de_perceive detects at start when the web gives no
     *  class list. The combo position is the Preference mode. */
    private static final String[] PERCEIVE_DEFAULT_NAMES = {"Off", "All", "List"};

    private View perceiveDefaultRow() {
        final View row = comboRow("FIRST START", perceiveDefaultHint(), "perceive_default",
                PERCEIVE_DEFAULT_NAMES,
                ap.andruavmiddlelibrary.preference.Preference.getPerceiveDefaultMode(null),
                position -> {
                    if (position == ap.andruavmiddlelibrary.preference.Preference.PERCEIVE_DEFAULT_LIST) {
                        showPerceiveClassDialog();
                        return;
                    }
                    if (position == ap.andruavmiddlelibrary.preference.Preference
                            .getPerceiveDefaultMode(null)) {
                        return;
                    }
                    // a phone choice is a fresh default: drop the saved web
                    // state, then DeConfigSync regenerates the de_perceive
                    // config and the next start applies this choice.
                    DeConfigGenerator.clearPerceiveSavedState(requireContext());
                    ap.andruavmiddlelibrary.preference.Preference.setPerceiveDefaultMode(null, position);
                    renderStates();
                });
        // a tap on the hint edits the list again
        final View hint = row.findViewWithTag("perceive_default_hint");
        if (hint != null) {
            hint.setOnClickListener(v -> {
                if (ap.andruavmiddlelibrary.preference.Preference.getPerceiveDefaultMode(null)
                        == ap.andruavmiddlelibrary.preference.Preference.PERCEIVE_DEFAULT_LIST) {
                    showPerceiveClassDialog();
                }
            });
        }
        return row;
    }

    private static String perceiveDefaultHint() {
        switch (ap.andruavmiddlelibrary.preference.Preference.getPerceiveDefaultMode(null)) {
            case ap.andruavmiddlelibrary.preference.Preference.PERCEIVE_DEFAULT_OFF:
                return "first start or reset: no detection until the web selects classes";
            case ap.andruavmiddlelibrary.preference.Preference.PERCEIVE_DEFAULT_LIST: {
                final java.util.List<String> list = DeConfigGenerator.splitClasses(
                        ap.andruavmiddlelibrary.preference.Preference.getPerceiveDefaultClasses(null));
                return list.isEmpty() ? "first start or reset: every class (the list is empty)"
                        : "first start or reset: " + android.text.TextUtils.join(", ", list) + " · tap to edit";
            }
            default:
                return "first start or reset: every class until the web selects classes";
        }
    }

    /** AN-0264: multi-choice list of the de_perceive class names. OK saves
     *  the list and the LIST mode and drops the saved web state, so the
     *  next start applies the list; Cancel keeps everything. */
    private void showPerceiveClassDialog() {
        final java.util.List<String> names = DeConfigGenerator.perceiveClassNames(requireContext());
        if (names.isEmpty()) {
            renderStates();
            return;
        }
        final java.util.List<String> saved = DeConfigGenerator.splitClasses(
                ap.andruavmiddlelibrary.preference.Preference.getPerceiveDefaultClasses(null));
        final String[] items = names.toArray(new String[0]);
        final boolean[] checked = new boolean[items.length];
        for (int i = 0; i < items.length; i++) {
            checked[i] = saved.contains(items[i]);
        }
        new android.app.AlertDialog.Builder(requireContext())
                .setTitle("First-start classes")
                .setMultiChoiceItems(items, checked, (d, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton("OK", (d, w) -> {
                    final StringBuilder csv = new StringBuilder();
                    for (int i = 0; i < items.length; i++) {
                        if (!checked[i]) continue;
                        if (csv.length() > 0) csv.append(',');
                        csv.append(items[i]);
                    }
                    DeConfigGenerator.clearPerceiveSavedState(requireContext());
                    ap.andruavmiddlelibrary.preference.Preference.setPerceiveDefaultClasses(null, csv.toString());
                    ap.andruavmiddlelibrary.preference.Preference.setPerceiveDefaultMode(null,
                            ap.andruavmiddlelibrary.preference.Preference.PERCEIVE_DEFAULT_LIST);
                    renderStates();
                })
                .setNegativeButton("Cancel", (d, w) -> renderStates())
                .setOnCancelListener(d -> renderStates())
                .show();
    }

    /** A title + hint row with a combo on the right; onPick gets the
     *  position the user selects (not the initial one). */
    private View comboRow(final String title, final String hint, final String tag,
                          final String[] names, final int position,
                          final java.util.function.IntConsumer onPick) {
        final LinearLayout row = new LinearLayout(requireContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        final LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = dp(10);
        row.setLayoutParams(rowLp);

        final LinearLayout texts = new LinearLayout(requireContext());
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final TextView txtTitle = new TextView(requireContext());
        txtTitle.setText(title);
        txtTitle.setTextColor(ThemeColors.get(requireContext(), R.attr.deTextDim));
        txtTitle.setTextSize(11);
        txtTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        txtTitle.setLetterSpacing(0.09f);
        texts.addView(txtTitle);
        final TextView txtHint = new TextView(requireContext());
        txtHint.setTag(tag + "_hint");
        txtHint.setText(hint);
        txtHint.setTextColor(ThemeColors.get(requireContext(), R.attr.deTextDimDarker));
        txtHint.setTextSize(11);
        texts.addView(txtHint);
        row.addView(texts);

        final int textColor = ThemeColors.get(requireContext(), R.attr.deTextPrimary);
        final ArrayAdapter<String> adapter = new ArrayAdapter<String>(requireContext(),
                android.R.layout.simple_spinner_item, names) {
            @NonNull
            @Override
            public View getView(final int pos, @Nullable final View convertView,
                                @NonNull final ViewGroup parent) {
                final View v = super.getView(pos, convertView, parent);
                if (v instanceof TextView) {
                    ((TextView) v).setTextColor(textColor);
                    ((TextView) v).setTextSize(12);
                    ((TextView) v).setTypeface(null, android.graphics.Typeface.BOLD);
                }
                return v;
            }
        };
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        final Spinner combo = new Spinner(requireContext());
        combo.setTag(tag);
        combo.setAdapter(adapter);
        combo.setSelection(Math.max(0, Math.min(position, names.length - 1)), false);
        combo.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(final AdapterView<?> parent, final View view,
                                       final int pos, final long id) {
                onPick.accept(pos);
            }

            @Override
            public void onNothingSelected(final AdapterView<?> parent) {
            }
        });
        final LinearLayout.LayoutParams comboLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        comboLp.setMarginStart(dp(12));
        combo.setLayoutParams(comboLp);
        row.addView(combo);
        return row;
    }

    ////////// state

    private boolean readSwitch(final DeUnitSupervisor.Module module, final String kind) {
        if ("lockzoom".equals(kind)) {
            return ap.andruavmiddlelibrary.preference.Preference.isLockZoomEnabled(null);
        }
        return "enable".equals(kind)
                ? NativeUnitController.isModuleEnabled(requireContext(), module)
                : NativeUnitController.isModuleAutoStart(requireContext(), module);
    }

    private void onToggle(final DeUnitSupervisor.Module module, final String kind,
                          final TextView toggle) {
        // AN-0227: a disabled module can never auto-start - the toggle is
        // visual-only then, so the press is refused
        if ("autostart".equals(kind)
                && !NativeUnitController.isModuleEnabled(requireContext(), module)) {
            return;
        }
        final boolean on = !readSwitch(module, kind);
        if ("lockzoom".equals(kind)) {
            ap.andruavmiddlelibrary.preference.Preference.setLockZoomEnabled(null, on);
        } else if ("enable".equals(kind)) {
            NativeUnitController.applyModuleEnabled(requireContext(), module, on);
            if (!on) {
                // AN-0227: one press, two effects - ENABLE off also forces
                // AUTO-START off; re-enabling does not turn it back on
                NativeUnitController.applyModuleAutoStart(requireContext(), module, false);
            }
        } else {
            NativeUnitController.applyModuleAutoStart(requireContext(), module, on);
        }
        applyToggle(toggle, on);
        renderStates();
    }

    private void applyToggle(final TextView toggle, final boolean on) {
        toggle.setText(AppThemes.switchLabel(requireContext(), on));
        toggle.setBackgroundResource(on
                ? R.drawable.bg_home_bt_toggle_on : R.drawable.bg_home_bt_toggle_off);
    }

    /** Refresh every card's switches and state line - cheap enough to
     *  poll, and it also picks up flips written from the web. */
    private void renderStates() {
        if (mCards == null || !isAdded()) return;
        for (int i = 0; i < MODULES.length; i++) {
            renderModuleState(mCards.getChildAt(i), MODULES[i]);
        }
    }

    private void renderModuleState(final View card, final DeUnitSupervisor.Module module) {
        if (!(card instanceof ViewGroup)) return;
        final boolean enabled = NativeUnitController.isModuleEnabled(requireContext(), module);
        final TextView stateView = card.findViewWithTag("state");
        if (stateView != null) {
            if (!enabled) {
                stateView.setText("DISABLED");
                stateView.setTextColor(ThemeColors.get(requireContext(), R.attr.deBadText));
            } else {
                final DeUnitSupervisor.State state =
                        DeUnitSupervisor.get().getState(module);
                final int pid = DeUnitSupervisor.get().getPid(module);
                stateView.setText(state == DeUnitSupervisor.State.RUNNING && pid > 0
                        ? state + " · pid " + pid : String.valueOf(state));
                stateView.setTextColor(ThemeColors.get(requireContext(),
                        state == DeUnitSupervisor.State.RUNNING
                                ? R.attr.deGood : R.attr.deTextDim));
            }
        }
        final TextView enable = card.findViewWithTag("enable");
        if (enable != null) {
            applyToggle(enable, enabled);
        }
        final TextView autostart = card.findViewWithTag("autostart");
        if (autostart != null) {
            applyToggle(autostart,
                    NativeUnitController.isModuleAutoStart(requireContext(), module));
            autostart.setAlpha(enabled ? 1.0f : 0.35f);
        }
        final TextView lockzoom = card.findViewWithTag("lockzoom");
        if (lockzoom != null) {
            applyToggle(lockzoom, ap.andruavmiddlelibrary.preference.Preference.isLockZoomEnabled(null));
        }
        final Spinner perceiveDefault = card.findViewWithTag("perceive_default");
        if (perceiveDefault != null) {
            final int mode = ap.andruavmiddlelibrary.preference.Preference.getPerceiveDefaultMode(null);
            if (perceiveDefault.getSelectedItemPosition() != mode
                    && mode >= 0 && mode < PERCEIVE_DEFAULT_NAMES.length) {
                perceiveDefault.setSelection(mode, false);
            }
            final TextView hint = card.findViewWithTag("perceive_default_hint");
            if (hint != null) {
                hint.setText(perceiveDefaultHint());
            }
        }
        final Spinner heatPause = card.findViewWithTag("heat_pause");
        if (heatPause != null) {
            final int position = heatPausePosition(
                    ap.andruavmiddlelibrary.preference.Preference.getPerceiveThermalPauseFrom(null));
            if (heatPause.getSelectedItemPosition() != position) {
                heatPause.setSelection(position, false);
            }
        }
        final Spinner algorithm = card.findViewWithTag("algorithm");
        if (algorithm != null) {
            final int position = algorithmPosition(
                    ap.andruavmiddlelibrary.preference.Preference.getTrackerAlgorithm(null));
            if (algorithm.getSelectedItemPosition() != position) {
                algorithm.setSelection(position, false);
            }
        }
    }

    private static String moduleName(final DeUnitSupervisor.Module module) {
        return module.name().toLowerCase(java.util.Locale.US);
    }

    /** AN-0227: friendly name with the technical name in grey -
     *  "Tracker (de_tracker)". Built as a spannable so the header stays
     *  one TextView. */
    private CharSequence friendlyLabel(final DeUnitSupervisor.Module module) {
        final String friendly;
        switch (module) {
            case DE_PERCEIVE:
                friendly = "Perception";
                break;
            case DE_PRECLAND:
                friendly = "Precision Landing";
                break;
            case DE_TRACKER:
                friendly = "Tracker";
                break;
            default:
                friendly = moduleName(module);
                break;
        }
        final String full = friendly + " (" + moduleName(module) + ")";
        final SpannableString span = new SpannableString(full);
        final int dim = ThemeColors.get(requireContext(), R.attr.deTextDim);
        final int start = friendly.length() + 1;
        span.setSpan(new ForegroundColorSpan(dim), start, full.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        span.setSpan(new RelativeSizeSpan(0.82f), start, full.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return span;
    }

    private int dp(final int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    @Override
    public void onResume() {
        super.onResume();
        renderStates();
        mHandle.postDelayed(mPoll, STATE_POLL_MS);
    }

    @Override
    public void onPause() {
        super.onPause();
        mHandle.removeCallbacks(mPoll);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        mHandle.removeCallbacksAndMessages(null);
        mCards = null;
    }
}
