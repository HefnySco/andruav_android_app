package ap.andruav_ap.activities.settings;

import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.preference.CheckBoxPreference;
import androidx.preference.EditTextPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;

import com.andruav.Constants;

import ap.andruav_ap.R;
import ap.andruav_ap.activities.AppThemes;
import ap.andruav_ap.denative.NativeUnitController;

/**
 * Created by mhefny on 2/27/17.
 * <p>
 * Migrated from the deprecated {@code android.preference.PreferenceActivity} to
 * {@link AppCompatActivity} + {@link PreferenceFragmentCompat} (androidx.preference).
 */
public class SettingsDrone extends AppCompatActivity {

    @Override
    protected void attachBaseContext(final Context newBase) {
        super.attachBaseContext(AppThemes.wrapFontScale(newBase));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        AppThemes.apply(this, false);
        super.onCreate(savedInstanceState);

        if (savedInstanceState == null) {
            getSupportFragmentManager().beginTransaction()
                    .replace(android.R.id.content, new SettingsDroneFragment())
                    .commit();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        AppThemes.recreateIfChanged(this, false);
    }


    /**
     * Preference fragment that hosts all drone-related settings.
     * Loads {@code R.xml.pref_drone_root} which consolidates the previously
     * separate preference XMLs (general, fcb, fpv, recovery, feedback) into
     * a single resource with {@code PreferenceCategory} sections.
     */
    public static class SettingsDroneFragment extends PreferenceFragmentCompat {

        private EditTextPreference txtGCSBlockChannelNumber;
        private EditTextPreference txtGCSBlockPMWMinValue;
        private EditTextPreference txtRCCamChannelNumber;
        private EditTextPreference txtRCCamPMWMinValue;
        private EditTextPreference txtBatteryMinPercentage;
        private CheckBoxPreference chkGPSInjection;
        private CheckBoxPreference chkIgnoreMobileSensors;
        private CheckBoxPreference chkNtripEnable;
        private EditTextPreference txtNtripPort;

        // The static XML summary ("Inject mobile GPS into FCB.") - kept so the live FC-state line
        // added in refreshGPSInjectionStatus() prepends to it instead of replacing it outright.
        private CharSequence baseGPSInjectionSummary;

        @Override
        public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
            NativeUnitController.isExperimentalFeaturesEnabled(requireContext());
            setPreferencesFromResource(R.xml.pref_drone_root, rootKey);

            txtRCCamChannelNumber = findPreference("sw_cam_rc_num");
            txtRCCamPMWMinValue = findPreference("sw_cam_rc_pwm");
            txtGCSBlockChannelNumber = findPreference("key_block_channel");
            txtGCSBlockPMWMinValue = findPreference("key_block_pwm_min");
            txtBatteryMinPercentage = findPreference("WiDVQ");
            chkGPSInjection = findPreference("gps_inject");
            chkIgnoreMobileSensors = findPreference("mePMWRUHZFwA");
            chkNtripEnable = findPreference("ntrip_enable");
            txtNtripPort = findPreference("ntrip_port");
            baseGPSInjectionSummary = chkGPSInjection.getSummary();

            // AN-0168: NTRIP is wired now - the switch works. The host/mount
            // guard below stays the only gate on enabling it.

            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                chkGPSInjection.setEnabled(false);
                ap.andruavmiddlelibrary.preference.Preference.isGPSInjecttionEnabled(null, false);
            }

            // GPS Injection relies on the phone's own GPS sensor to feed the FC, so it cannot be
            // combined with "Ignore Mobile Sensors" (which keeps the phone GPS/IMU switched off).
            chkGPSInjection.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
                @Override
                public boolean onPreferenceChange(Preference preference, Object newValue) {
                    if (Boolean.TRUE.equals(newValue) && chkIgnoreMobileSensors.isChecked()) {
                        Toast.makeText(getContext(), "Disable 'Ignore Mobile Sensors' first to enable GPS Injection.", Toast.LENGTH_LONG).show();
                        return false;
                    }
                    return true;
                }
            });

            chkIgnoreMobileSensors.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
                @Override
                public boolean onPreferenceChange(Preference preference, Object newValue) {
                    if (Boolean.TRUE.equals(newValue) && chkGPSInjection.isChecked()) {
                        Toast.makeText(getContext(), "Disable 'GPS Injection' first to ignore mobile sensors.", Toast.LENGTH_LONG).show();
                        return false;
                    }
                    return true;
                }
            });

            // NTRIP needs at least a host and mountpoint before it can do anything - refuse the
            // toggle otherwise, exactly like the GPS-injection conflict guard above.
            chkNtripEnable.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
                @Override
                public boolean onPreferenceChange(Preference preference, Object newValue) {
                    if (Boolean.TRUE.equals(newValue)) {
                        final String host = ap.andruavmiddlelibrary.preference.Preference.getNtripHost(null);
                        final String mountPoint = ap.andruavmiddlelibrary.preference.Preference.getNtripMountPoint(null);
                        if (host.isEmpty() || mountPoint.isEmpty()) {
                            Toast.makeText(getContext(), "Set NTRIP caster host and mountpoint first.", Toast.LENGTH_LONG).show();
                            return false;
                        }
                    }
                    return true;
                }
            });

            txtNtripPort.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
                @Override
                public boolean onPreferenceChange(Preference preference, Object newValue) {
                    int val;
                    try {
                        val = Integer.parseInt(newValue.toString());
                    } catch (NumberFormatException e) {
                        Toast.makeText(getContext(), "NTRIP port must be a number from 1 to 65535", Toast.LENGTH_LONG).show();
                        return false;
                    }
                    if ((val >= 1) && (val <= 65535)) {
                        return true;
                    } else {
                        Toast.makeText(getContext(), "NTRIP port must be a number from 1 to 65535", Toast.LENGTH_LONG).show();
                        return false;
                    }
                }
            });

            txtRCCamChannelNumber.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
                @Override
                public boolean onPreferenceChange(Preference preference, Object newValue) {
                    int val;
                    try {
                        val = Integer.parseInt(newValue.toString());
                    } catch (NumberFormatException e) {
                        Toast.makeText(getContext(), "bad channel number. choose from 1 to 18", Toast.LENGTH_LONG).show();
                        return false;
                    }
                    if ((val >= 1) && (val <= 18)) {
                        return true;
                    } else {
                        Toast.makeText(getContext(), "bad channel number. choose from 1 to 18", Toast.LENGTH_LONG).show();
                        return false;
                    }
                }
            });
            txtGCSBlockChannelNumber.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
                @Override
                public boolean onPreferenceChange(Preference preference, Object newValue) {
                    int val;
                    try {
                        val = Integer.parseInt(newValue.toString());
                    } catch (NumberFormatException e) {
                        Toast.makeText(getContext(), "bad channel number. choose from 1 to 16", Toast.LENGTH_LONG).show();
                        return false;
                    }
                    if ((val >= 1) && (val <= 16)) {
                        return true;
                    } else {
                        Toast.makeText(getContext(), "bad channel number. choose from 1 to 16", Toast.LENGTH_LONG).show();
                        return false;
                    }
                }
            });

            txtRCCamPMWMinValue.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
                @Override
                public boolean onPreferenceChange(Preference preference, Object newValue) {
                    int val;
                    try {
                        val = Integer.parseInt(newValue.toString());
                    } catch (NumberFormatException e) {
                        Toast.makeText(getContext(), "error range number in PWM", Toast.LENGTH_LONG).show();
                        return false;
                    }
                    if ((val >= Constants.Default_RC_MIN_VALUE) && (val <= Constants.Default_RC_MAX_VALUE)) {
                        return true;
                    } else {
                        Toast.makeText(getContext(), "error range number in PWM", Toast.LENGTH_LONG).show();
                        return false;
                    }
                }
            });
            txtGCSBlockPMWMinValue.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
                @Override
                public boolean onPreferenceChange(Preference preference, Object newValue) {
                    int val;
                    try {
                        val = Integer.parseInt(newValue.toString());
                    } catch (NumberFormatException e) {
                        Toast.makeText(getContext(), "error range number in PWM", Toast.LENGTH_LONG).show();
                        return false;
                    }
                    if ((val >= Constants.Default_RC_MIN_VALUE) && (val <= Constants.Default_RC_MAX_VALUE)) {
                        return true;
                    } else {
                        Toast.makeText(getContext(), "error range number in PWM", Toast.LENGTH_LONG).show();
                        return false;
                    }
                }
            });

            txtBatteryMinPercentage.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
                @Override
                public boolean onPreferenceChange(Preference preference, Object newValue) {
                    int val;
                    try {
                        val = Integer.parseInt(newValue.toString());
                    } catch (NumberFormatException e) {
                        Toast.makeText(getContext(), "Battery percentage from 0% to 100%", Toast.LENGTH_LONG).show();
                        return false;
                    }
                    if ((val >= 0) && (val <= 100)) {
                        return true;
                    } else {
                        Toast.makeText(getContext(), "Battery percentage from 0% to 100%", Toast.LENGTH_LONG).show();
                        return false;
                    }
                }
            });

            // C6 (AN-0054): the 'Native unit' switch is gone - the Java stack
            // is hidden in src/legacy/java and native is the only stack. The
            // category stays for the native-module settings below.
            final androidx.preference.PreferenceCategory nativeCategory =
                    new androidx.preference.PreferenceCategory(requireContext());
            nativeCategory.setTitle("DroneEngage native");
            getPreferenceScreen().addPreference(nativeCategory);

            // DE-0027 (AN-0074): comm-loss flight failsafe prefs - DeConfigGenerator
            // seeds them into the generated de_mavlink config so what the user
            // sees is what the module runs.
            final CheckBoxPreference chkFailsafe = new CheckBoxPreference(requireContext());
            chkFailsafe.setKey(ap.andruav_ap.denative.config.DeConfigGenerator.PREF_FAILSAFE_ON_COMM_LOST);
            chkFailsafe.setTitle("Comm-loss flight failsafe");
            chkFailsafe.setSummary("When the link to the comm server drops, de_mavlink drives the FC into the failsafe mode itself - no app or GCS needed.");
            chkFailsafe.setDefaultValue(true);
            nativeCategory.addPreference(chkFailsafe);

            final EditTextPreference edtFailsafeMode = new EditTextPreference(requireContext());
            edtFailsafeMode.setKey(ap.andruav_ap.denative.config.DeConfigGenerator.PREF_FAILSAFE_ON_COMM_LOST_MODE);
            edtFailsafeMode.setTitle("Failsafe flight mode");
            edtFailsafeMode.setSummary("Mode driven on comm loss: rtl (default), smart_rtl, land, loiter, pos_hold, brake - unknown names fall back to rtl.");
            edtFailsafeMode.setDefaultValue("rtl");
            nativeCategory.addPreference(edtFailsafeMode);
        }

        @Override
        public void onResume() {
            super.onResume();
            org.greenrobot.eventbus.EventBus.getDefault().register(this);
            refreshGPSInjectionStatus();
        }

        @Override
        public void onPause() {
            super.onPause();
            org.greenrobot.eventbus.EventBus.getDefault().unregister(this);
        }

        @org.greenrobot.eventbus.Subscribe
        public void onEvent(final ap.andruav_ap.guiEvent.GUIEvent_GnssInjectStatus event) {
            refreshGPSInjectionStatus();
        }

        /***
         * Appends the flight controller's actual GPS_TYPE state to the GPS-injection preference's
         * summary, so enabling the checkbox is never a blind toggle: a user should not be able to
         * turn this on, see nothing happen once connected, and have no way to tell why.
         * AN-0169: de_mavlink reports the state over the bus (6549) - the summary shows the FC
         * GPS slot type, the injection state with the GPS_INPUT rate, and the NTRIP state.
         */
        private void refreshGPSInjectionStatus() {
            if ((chkGPSInjection == null) || (getContext() == null)) return;

            final ap.andruav_ap.denative.GnssInjectStatus status =
                    ap.andruav_ap.denative.GnssInjectStatus.getInstance();
            if (!status.isFresh()) {
                chkGPSInjection.setSummary(getString(
                        ap.andruavmiddlelibrary.R.string.pref_gr_fcb_gps_injection_status_not_connected,
                        baseGPSInjectionSummary));
                return;
            }

            final StringBuilder summary = new StringBuilder(baseGPSInjectionSummary);
            summary.append("\n\n").append(fcGpsTypeLine(status));
            summary.append('\n').append(getString(
                    ap.andruavmiddlelibrary.R.string.gnss_inject_status_inject_line,
                    status.injectState,
                    status.framesPerSecond >= 0
                            ? String.format(java.util.Locale.US, "%.1f Hz", status.framesPerSecond)
                            : getString(R.string.phone_status_na)));
            summary.append('\n').append(getString(
                    ap.andruavmiddlelibrary.R.string.gnss_inject_status_ntrip_line,
                    ntripStateText(status)));
            chkGPSInjection.setSummary(summary);
        }

        private CharSequence fcGpsTypeLine(final ap.andruav_ap.denative.GnssInjectStatus status) {
            if (status.fcGpsType == ap.andruav_ap.denative.GnssInjectStatus.GPS_TYPE_MAV) {
                return getString(
                        ap.andruavmiddlelibrary.R.string.gnss_inject_status_fc_gps_mav,
                        status.gpsId >= 0 ? status.gpsId + 1 : 1);
            }
            return getString(
                    ap.andruavmiddlelibrary.R.string.gnss_inject_status_fc_gps_wrong,
                    status.gpsId >= 0 ? status.gpsId + 1 : 1,
                    status.fcGpsType >= 0 ? String.valueOf(status.fcGpsType) : "?");
        }

        private String ntripStateText(final ap.andruav_ap.denative.GnssInjectStatus status) {
            final String state = status.ntripState;
            if ("connected".equals(state)) {
                final String base = getString(ap.andruavmiddlelibrary.R.string.gnss_inject_status_ntrip_connected);
                return status.ntripBps >= 0 ? base + " (" + status.ntripBps + " B/s)" : base;
            }
            if ("off".equals(state)) {
                return getString(ap.andruavmiddlelibrary.R.string.gnss_inject_status_ntrip_off);
            }
            if (status.ntripError != null) {
                return state + " (" + status.ntripError + ")";
            }
            return state;
        }
    }
}
