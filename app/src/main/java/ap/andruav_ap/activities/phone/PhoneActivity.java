package ap.andruav_ap.activities.phone;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.TextView;

import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentTransaction;

import ap.andruav_ap.R;
import ap.andruav_ap.activities.AppThemes;
import ap.andruav_ap.activities.ThemeColors;
import ap.andruav_ap.activities.baseview.BaseAndruavShasha;
import ap.andruav_ap.denative.NativeUnitController;
import ap.andruavmiddlelibrary.factory.util.GMail;
import ap.andruavmiddlelibrary.preference.Preference;

/***
 * AN-0134 (TASK-113): PHONE screen - the renamed entry point of the old IMU
 * tile. Tactical home-style shell: back chevron, PHONE title, overflow kebab
 * and a three-tab strip (IMU | GPS | SMS) with an amber underline on the
 * active tab. The IMU tab holds the logic that used to live in IMUShasha
 * (it stays in the codebase unreferenced); GPS and SMS are placeholders for
 * TASK-115 and TASK-117. The SMS tab dot mirrors the key_sms_rx_chk state.
 */
public class PhoneActivity extends BaseAndruavShasha {

    private static final int TAB_IMU = 0;
    private static final int TAB_GPS = 1;
    private static final int TAB_SMS = 2;
    private static final int TAB_AI = 3;

    private View[] mTabRows;
    private TextView[] mTabLabels;
    private View[] mTabIndicators;
    private View mSmsDot;
    private boolean mAiTabVisible;

    private final Fragment[] mFragments = new Fragment[4];

    @Override
    protected void attachBaseContext(final Context newBase) {
        super.attachBaseContext(AppThemes.wrapFontScale(newBase));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        AppThemes.apply(this, true);
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_phone);
        initGUI();
    }

    private void initGUI() {
        if (isInEditMode) return;

        findViewById(R.id.phone_btn_back).setOnClickListener(v -> finish());
        findViewById(R.id.phone_btn_menu).setOnClickListener(this::showMenuPopup);

        mTabRows = new View[]{
                findViewById(R.id.phone_tab_imu),
                findViewById(R.id.phone_tab_gps),
                findViewById(R.id.phone_tab_sms)};
        mTabLabels = new TextView[]{
                findViewById(R.id.phone_tab_imu_label),
                findViewById(R.id.phone_tab_gps_label),
                findViewById(R.id.phone_tab_sms_label)};
        mTabIndicators = new View[]{
                findViewById(R.id.phone_tab_imu_indicator),
                findViewById(R.id.phone_tab_gps_indicator),
                findViewById(R.id.phone_tab_sms_indicator)};

        // AN-0226 (TASK-191): the fourth tab (AI) is appended in code so
        // res/ stays untouched - the strip is the tabs' parent layout.
        final LinearLayout strip = (LinearLayout) mTabRows[TAB_SMS].getParent();
        final TextView aiLabel;
        final View aiIndicator;
        final LinearLayout aiRow = new LinearLayout(this);
        aiRow.setOrientation(LinearLayout.VERTICAL);
        aiRow.setGravity(Gravity.CENTER_HORIZONTAL);
        aiRow.setClickable(true);
        aiRow.setFocusable(true);
        final TypedValue selectable = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, selectable, true);
        aiRow.setBackgroundResource(selectable.resourceId);
        aiRow.setPadding(0, dp(14), 0, 0);
        aiLabel = new TextView(this);
        aiLabel.setText(R.string.phone_tab_demo);
        aiLabel.setTextColor(ThemeColors.get(this, R.attr.deTextDim));
        aiLabel.setTextSize(13);
        aiLabel.setTypeface(null, android.graphics.Typeface.BOLD);
        aiLabel.setLetterSpacing(0.06f);
        aiRow.addView(aiLabel);
        aiIndicator = new View(this);
        aiIndicator.setBackgroundColor(ThemeColors.get(this, R.attr.deAccent));
        aiIndicator.setVisibility(View.INVISIBLE);
        final LinearLayout.LayoutParams indicatorLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(3));
        indicatorLp.topMargin = dp(12);
        aiRow.addView(aiIndicator, indicatorLp);
        mAiTabVisible = NativeUnitController.isExperimentalFeaturesEnabled(this);
        if (!mAiTabVisible) {
            aiRow.setVisibility(View.GONE);
        }
        strip.addView(aiRow, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        mTabRows = new View[]{mTabRows[0], mTabRows[1], mTabRows[2], aiRow};
        mTabLabels = new TextView[]{mTabLabels[0], mTabLabels[1], mTabLabels[2], aiLabel};
        mTabIndicators = new View[]{mTabIndicators[0], mTabIndicators[1], mTabIndicators[2],
                aiIndicator};

        for (int i = 0; i < mTabRows.length; i++) {
            final int index = i;
            mTabRows[i].setOnClickListener(v -> selectTab(index));
        }

        mSmsDot = findViewById(R.id.phone_tab_sms_dot);
        final Drawable dotBg = mSmsDot.getBackground();
        if (dotBg instanceof GradientDrawable) {
            ((GradientDrawable) dotBg.mutate()).setColor(
                    ThemeColors.get(this, R.attr.deGood));
        }

        mFragments[TAB_IMU] = new PhoneImuFragment();
        mFragments[TAB_GPS] = new PhoneGpsFragment();
        mFragments[TAB_SMS] = new PhoneSmsFragment();
        if (mAiTabVisible) {
            mFragments[TAB_AI] = new PhoneAiFragment();
        }
        selectTab(TAB_IMU);
    }

    private int dp(final int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void selectTab(final int index) {
        final int active = ThemeColors.get(this, R.attr.deAccentText);
        final int dim = ThemeColors.get(this, R.attr.deTextDim);
        for (int i = 0; i < mTabLabels.length; i++) {
            mTabLabels[i].setTextColor(i == index ? active : dim);
            mTabIndicators[i].setVisibility(i == index ? View.VISIBLE : View.INVISIBLE);
        }
        final FragmentTransaction tx = getSupportFragmentManager().beginTransaction();
        for (int i = 0; i < mFragments.length; i++) {
            final Fragment f = mFragments[i];
            if (f == null) continue;
            if (i == index) {
                if (f.isAdded()) tx.show(f); else tx.add(R.id.phone_content, f);
            } else if (f.isAdded()) {
                tx.hide(f);
            }
        }
        tx.commit();
    }

    /***
     * The green dot on the SMS tab - SMS command receiving on/off follows the
     * same key_sms_rx_chk preference Settings writes.
     */
    private void updateSmsDot() {
        if (mSmsDot == null) return;
        mSmsDot.setVisibility(Preference.isSMSRXEnabled(null) ? View.VISIBLE : View.GONE);
    }

    /***
     * Overflow kebab - same Help action the IMU screen carried on its menu.
     * Built in code: the home popup has no layout resource of its own here.
     */
    private void showMenuPopup(final View anchor) {
        final float density = getResources().getDisplayMetrics().density;
        final TextView item = new TextView(this);
        item.setText(R.string.phone_menu_help);
        item.setTextColor(ThemeColors.get(this, R.attr.deTextPrimary));
        item.setTextSize(14);
        item.setPadding((int) (16 * density), (int) (12 * density),
                (int) (16 * density), (int) (12 * density));

        final PopupWindow popup = new PopupWindow(item,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, true);
        popup.setBackgroundDrawable(ContextCompat.getDrawable(this, R.drawable.bg_home_popup));
        popup.setElevation(12 * density);
        item.setOnClickListener(v -> {
            popup.dismiss();
            GMail.sendGMail(this,
                    getString(ap.andruavmiddlelibrary.R.string.email_title),
                    getString(ap.andruavmiddlelibrary.R.string.email_to),
                    getString(ap.andruavmiddlelibrary.R.string.email_subject),
                    getString(ap.andruavmiddlelibrary.R.string.email_body), null);
        });
        popup.showAsDropDown(anchor);
    }

    @Override
    public void onResume() {
        super.onResume();
        if (NativeUnitController.isExperimentalFeaturesEnabled(this) != mAiTabVisible) {
            recreate();
            return;
        }
        AppThemes.recreateIfChanged(this, true);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        updateSmsDot();
    }
}
