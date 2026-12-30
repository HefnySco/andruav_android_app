package ap.andruav_ap.activities.main;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.andruav.Constants;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;

import ap.andruav_ap.App;
import ap.andruav_ap.DeviceManagerFacade;
import ap.andruav_ap.R;
import ap.andruav_ap.activities.AppThemes;
import ap.andruav_ap.activities.ThemeColors;
import ap.andruav_ap.activities.fcb.drone.Adapter_BluetoothList;
import ap.andruav_ap.activities.fcb.drone.ListItem_BluetoothUnit;
import ap.andruav_ap.communication.telemetry.TelemetryModeer;
import ap.andruav_ap.denative.NativeUnitController;
import ap.andruavmiddlelibrary.factory.communication.NetInfoAdapter;
import ap.andruavmiddlelibrary.factory.util.ProgressDialogHelper;
import ap.andruavmiddlelibrary.preference.Preference;

/***
 * Restyled entry point for the FCB (flight controller board) connection settings,
 * per the Home screen redesign handoff. The field-handling here is intentionally
 * duplicated (not shared) from {@link ap.andruav_ap.activities.fcb.drone.FCB_AndruavShashaL2},
 * which stays in the codebase unreferenced until a later cleanup pass; controls it
 * exposes that aren't part of the new design (auto-connect toggle, dual-band toggle,
 * smart-telemetry dialog, live SysID readout) are not reproduced here.
 */
public class FcbConnectionSheet extends BottomSheetDialogFragment implements Adapter_BluetoothList.OnCustomClickListener {

    public static final String TAG = "FcbConnectionSheet";

    public static FcbConnectionSheet newInstance() {
        return new FcbConnectionSheet();
    }

    private boolean isConnected;
    private int selectedType;

    private View rowBt, rowUsb, rowWifi, rowUdp;
    private View dotBt, dotUsb, dotWifi, dotUdp;
    private View groupBt, groupUsb, groupWifi, groupUdp;
    private TextView btnBtToggle;
    private TextView btnBtScan;
    private LinearLayout listBt;
    private View listBtScroll;
    private static final int BT_LIST_MAX_DP = 240;
    private Adapter_BluetoothList btAdapter;
    private View selectedBtRow;
    private Spinner spinnerBaud;
    private TextView txtUsbStatus;
    private EditText edtHubIp;
    private EditText edtHubPort;
    private TextView txtLocalIp;
    private EditText edtUdpPort;
    private TextView btnConnect;
    private TextView btnDisconnect;

    private final BroadcastReceiver btReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, android.content.Intent intent) {
            final String action = intent.getAction();
            if (BluetoothDevice.ACTION_FOUND.equals(action)) {
                final BluetoothDevice device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                if ((device != null) && (btAdapter != null)) {
                    btAdapter.add(device);
                    refreshBtList();
                }
            } else if (BluetoothAdapter.ACTION_DISCOVERY_STARTED.equals(action)) {
                btnBtScan.setText(getString(R.string.home_fcb_bt_scanning));
                ProgressDialogHelper.doProgressDialog(requireContext(), getString(R.string.home_fcb_bluetooth));
            } else if (BluetoothAdapter.ACTION_DISCOVERY_FINISHED.equals(action)) {
                btnBtScan.setText(getString(R.string.home_fcb_bt_scan));
                ProgressDialogHelper.exitProgressDialog();
            }
        }
    };

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.sheet_fcb_connection, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        // native mode: the FC link belongs to de_mavlink (TelemetryModeer
        // stays at CURRENTCONNECTION_NON). The button follows the user's
        // switch only: Disconnect while the link is on (linked or still
        // trying), Connect right after Disconnect. Live telemetry lags both
        // ways by seconds (link up, staleness timeout), so it cannot drive it.
        isConnected = NativeUnitController.isNativeMode()
                ? fcbLinkShownOn(Preference.isFCBLinkEnabled(null),
                        NativeUnitController.isNativeStackActive(),
                        ap.andruav_ap.communication.NativeUnitMirror.isOwnFcLinked())
                : TelemetryModeer.getConnectionInfo() != TelemetryModeer.CURRENTCONNECTION_NON;
        selectedType = Preference.getFCBTargetComm(null);

        bindViews(view);
        wireAccordion();
        updateAccordionVisibility();
        updateAccordionEnabled();
        wireBluetooth();
        loadFields();
        wireConnectButtons();
    }

    @Override
    public void onStart() {
        super.onStart();
        final IntentFilter filter = new IntentFilter();
        filter.addAction(BluetoothDevice.ACTION_FOUND);
        filter.addAction(BluetoothAdapter.ACTION_DISCOVERY_STARTED);
        filter.addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED);
        requireContext().registerReceiver(btReceiver, filter);
    }

    @Override
    public void onStop() {
        super.onStop();
        try {
            requireContext().unregisterReceiver(btReceiver);
        } catch (IllegalArgumentException ignored) {
            // was never registered (e.g. onViewCreated threw before onStart) - nothing to undo.
        }
        ProgressDialogHelper.exitProgressDialog();
    }

    private void bindViews(View view) {
        rowBt = view.findViewById(R.id.fcb_sheet_row_bt);
        rowUsb = view.findViewById(R.id.fcb_sheet_row_usb);
        rowWifi = view.findViewById(R.id.fcb_sheet_row_wifi);
        rowUdp = view.findViewById(R.id.fcb_sheet_row_udp);

        dotBt = view.findViewById(R.id.fcb_sheet_dot_bt);
        dotUsb = view.findViewById(R.id.fcb_sheet_dot_usb);
        dotWifi = view.findViewById(R.id.fcb_sheet_dot_wifi);
        dotUdp = view.findViewById(R.id.fcb_sheet_dot_udp);

        groupBt = view.findViewById(R.id.fcb_sheet_group_bt);
        groupUsb = view.findViewById(R.id.fcb_sheet_group_usb);
        groupWifi = view.findViewById(R.id.fcb_sheet_group_wifi);
        groupUdp = view.findViewById(R.id.fcb_sheet_group_udp);

        btnBtToggle = view.findViewById(R.id.fcb_sheet_btn_bt_toggle);
        btnBtScan = view.findViewById(R.id.fcb_sheet_btn_bt_scan);
        listBt = view.findViewById(R.id.fcb_sheet_list_bt);
        listBtScroll = view.findViewById(R.id.fcb_sheet_list_bt_scroll);

        spinnerBaud = view.findViewById(R.id.fcb_sheet_spinner_baud);
        txtUsbStatus = view.findViewById(R.id.fcb_sheet_txt_usb_status);

        edtHubIp = view.findViewById(R.id.fcb_sheet_edt_hub_ip);
        edtHubPort = view.findViewById(R.id.fcb_sheet_edt_hub_port);
        txtLocalIp = view.findViewById(R.id.fcb_sheet_txt_local_ip);
        edtUdpPort = view.findViewById(R.id.fcb_sheet_edt_udp_port);

        btnConnect = view.findViewById(R.id.fcb_sheet_btn_connect);
        btnDisconnect = view.findViewById(R.id.fcb_sheet_btn_disconnect);
    }

    private void wireAccordion() {
        final View.OnClickListener rowClick = v -> {
            if (isConnected) return; // must disconnect before changing transport
            if (v == rowBt) selectedType = Preference.FCB_COM_BT;
            else if (v == rowUsb) selectedType = Preference.FCB_COM_USB;
            else if (v == rowWifi) selectedType = Preference.FCB_COM_TCP;
            else selectedType = Preference.FCB_COM_UDP;
            Preference.setFCBTargetComm(null, selectedType);
            updateAccordionVisibility();
        };
        rowBt.setOnClickListener(rowClick);
        rowUsb.setOnClickListener(rowClick);
        rowWifi.setOnClickListener(rowClick);
        rowUdp.setOnClickListener(rowClick);
    }

    private void updateAccordionVisibility() {
        groupBt.setVisibility(selectedType == Preference.FCB_COM_BT ? View.VISIBLE : View.GONE);
        groupUsb.setVisibility(selectedType == Preference.FCB_COM_USB ? View.VISIBLE : View.GONE);
        groupWifi.setVisibility(selectedType == Preference.FCB_COM_TCP ? View.VISIBLE : View.GONE);
        groupUdp.setVisibility(selectedType == Preference.FCB_COM_UDP ? View.VISIBLE : View.GONE);

        tintDot(dotBt, selectedType == Preference.FCB_COM_BT);
        tintDot(dotUsb, selectedType == Preference.FCB_COM_USB);
        tintDot(dotWifi, selectedType == Preference.FCB_COM_TCP);
        tintDot(dotUdp, selectedType == Preference.FCB_COM_UDP);
    }

    private void tintDot(View dot, boolean selected) {
        setColor(dot, ThemeColors.get(requireContext(),
                selected ? R.attr.deAccent : R.attr.deBorderInput));
    }

    private void setColor(View view, @ColorInt int color) {
        final Drawable bg = view.getBackground();
        if (bg instanceof GradientDrawable) {
            ((GradientDrawable) bg.mutate()).setColor(color);
        }
    }

    private void updateAccordionEnabled() {
        final float alpha = isConnected ? 0.55f : 1f;
        for (View row : new View[]{rowBt, rowUsb, rowWifi, rowUdp}) {
            row.setEnabled(!isConnected);
            row.setAlpha(alpha);
        }
    }

    private boolean isBluetoothUsable() {
        if (!DeviceManagerFacade.hasBlueTooth()) return false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
                && ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    private void wireBluetooth() {
        final boolean usable = isBluetoothUsable() && !isConnected;
        rowBt.setEnabled(usable);
        rowBt.setAlpha(usable ? 1f : 0.55f);

        btAdapter = new Adapter_BluetoothList(requireActivity(), this);
        // Paired devices (a telemetry radio is normally paired once) are listed
        // straight away; a scan only finds devices that are discoverable now.
        try {
            final BluetoothAdapter sys = BluetoothAdapter.getDefaultAdapter();
            if (usable && sys != null && sys.isEnabled()) {
                for (BluetoothDevice d : sys.getBondedDevices()) {
                    btAdapter.add(d);
                }
            }
        } catch (SecurityException e) {
            // no BLUETOOTH_CONNECT yet - the scan path still works once granted
        }
        refreshBtList();

        btnBtToggle.setOnClickListener(v -> {
            if (btEnabled()) {
                turnOffBlueTooth();
            } else {
                turnOnBlueTooth();
            }
            updateBtToggleUi();
        });

        btnBtScan.setOnClickListener(v -> {
            if (btEnabled()) {
                scanForDevices();
            }
        });

        listBtScroll.setNestedScrollingEnabled(false);
        applySheetDragLock(listBtScroll);

        updateBtToggleUi();
    }

    /***
     * The device list must keep its drag gestures: BottomSheetBehavior checks
     * only the sheet's outer scroll view, so a downward drag on the list was
     * intercepted and pulled the whole sheet down. While the list is scrollable
     * this blocks ancestor touch interception for the gesture; it is attached
     * to each row as well because clickable rows consume ACTION_DOWN before the
     * scroll container sees it.
     */
    private void applySheetDragLock(final View view) {
        view.setOnTouchListener((v, event) -> {
            listBtScroll.getParent().requestDisallowInterceptTouchEvent(
                    listBtScroll.canScrollVertically(-1) || listBtScroll.canScrollVertically(1));
            return false;
        });
    }

    private void turnOnBlueTooth() {
        try {
            final BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
            if ((a != null) && !a.isEnabled()) {
                a.enable();
            }
        } catch (SecurityException ignored) {
        }
    }

    private void turnOffBlueTooth() {
        btCancelDiscovery();
        try {
            final BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
            if (a != null) {
                a.disable();
            }
        } catch (SecurityException ignored) {
        }
    }

    private void scanForDevices() {
        btCancelDiscovery();
        btAdapter.clear();
        selectedBtRow = null;
        refreshBtList();
        try {
            final BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
            if (a != null) {
                a.startDiscovery();
            }
        } catch (SecurityException ignored) {
        }
    }

    private boolean btEnabled() {
        final BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        return (a != null) && a.isEnabled();
    }

    private void btCancelDiscovery() {
        try {
            final BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
            if ((a != null) && a.isDiscovering()) {
                a.cancelDiscovery();
            }
        } catch (SecurityException ignored) {
        }
    }

    private void updateBtToggleUi() {
        final boolean on = btEnabled();
        btnBtToggle.setText(AppThemes.switchLabel(requireContext(), on));
        btnBtToggle.setBackgroundResource(on ? R.drawable.bg_home_bt_toggle_on : R.drawable.bg_home_bt_toggle_off);
        listBtScroll.setVisibility(on ? View.VISIBLE : View.GONE);
    }

    /***
     * Rebuilds the Bluetooth device list. The container is wrapped in its own
     * NestedScrollView with maxHeight so it scrolls independently when there are
     * many devices, avoiding bottom-sheet collapse gesture interference.
     */
    private void refreshBtList() {
        listBt.removeAllViews();
        selectedBtRow = null;
        final String savedMac = Preference.getFCBBlueToothMAC(null);
        final int count = btAdapter.getCount();
        for (int i = 0; i < count; i++) {
            final View child = btAdapter.getView(i, null, listBt);
            applySheetDragLock(child);
            listBt.addView(child);
            final ListItem_BluetoothUnit item = (ListItem_BluetoothUnit) btAdapter.getItem(i);
            if ((item != null) && item.getDeviceMAC().equalsIgnoreCase(savedMac)) {
                child.setBackgroundResource(R.drawable.bg_home_bt_row_selected);
                selectedBtRow = child;
            }
        }
        capBtListHeight();
    }

    /***
     * NestedScrollView ignores android:maxHeight, so with many devices the list
     * grew to full height and never scrolled. Cap it to BT_LIST_MAX_DP here.
     */
    private void capBtListHeight() {
        final int maxPx = (int) (BT_LIST_MAX_DP * getResources().getDisplayMetrics().density);
        listBt.measure(View.MeasureSpec.makeMeasureSpec(listBtScroll.getWidth() > 0 ? listBtScroll.getWidth()
                        : getResources().getDisplayMetrics().widthPixels, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        final android.view.ViewGroup.LayoutParams lp = listBtScroll.getLayoutParams();
        lp.height = listBt.getMeasuredHeight() > maxPx ? maxPx : android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
        listBtScroll.setLayoutParams(lp);
    }

    @Override
    public void onItemClick(View aView, int position) {
        final ListItem_BluetoothUnit item = (ListItem_BluetoothUnit) btAdapter.getItem(position);
        if (item == null) return;

        Preference.setFCBBlueToothMAC(null, item.getDeviceMAC());
        Preference.setFCBBlueToothName(null, item.getDeviceName());

        if (selectedBtRow != null) {
            selectedBtRow.setBackgroundResource(android.R.color.transparent);
        }
        aView.setBackgroundResource(R.drawable.bg_home_bt_row_selected);
        selectedBtRow = aView;

        btCancelDiscovery();
    }

    private void loadFields() {
        final ArrayAdapter<CharSequence> baudAdapter = new ArrayAdapter<>(requireContext(),
                R.layout.spinner_item_home, Constants.baudRateItems);
        baudAdapter.setDropDownViewResource(R.layout.spinner_dropdown_item_home);
        spinnerBaud.setAdapter(baudAdapter);
        spinnerBaud.setSelection(Preference.getFCBUSBBaudRateSelector(null));

        final boolean usbSupported = DeviceManagerFacade.hasUSBHost();
        txtUsbStatus.setText(usbSupported ? R.string.home_fcb_usb_supported : R.string.home_fcb_usb_unsupported);
        final boolean usbUsable = usbSupported && !isConnected;
        rowUsb.setEnabled(usbUsable);
        rowUsb.setAlpha(usbUsable ? 1f : 0.55f);

        edtHubIp.setText(Preference.getFCBDroneTCPServerIP(null));
        edtHubPort.setText(Preference.getFCBDroneTCPServerPort(null));
        edtUdpPort.setText(Preference.getFCBDroneUDPServerPort(null));

        // Same source the old FCB activity used: falls through wlan0/tethering/AP interface
        // names, then any private-range IPv4 as a last resort - so this reads correctly
        // whether the phone is on Wi-Fi, USB/Wi-Fi tethering, or acting as its own AP.
        String localIp = NetInfoAdapter.getIPWifi();
        if (localIp == null) localIp = "127.0.0.1";
        txtLocalIp.setText(localIp);
    }

    private void savePreferences() {
        Preference.setFCBDroneTCPServerIP(null, edtHubIp.getText().toString());
        Preference.setFCBDroneTCPServerPort(null, edtHubPort.getText().toString());
        Preference.setFCBDroneUDPServerPort(null, edtUdpPort.getText().toString());
        Preference.setFCBTargetLib(null, Preference.FCB_LIB_3DR);
        Preference.setFCBTargetComm(null, selectedType);
        Preference.setFCBUSBBaudRateSelector(null, spinnerBaud.getSelectedItemPosition());
    }

    private void wireConnectButtons() {
        btnConnect.setVisibility(isConnected ? View.GONE : View.VISIBLE);
        btnDisconnect.setVisibility(isConnected ? View.VISIBLE : View.GONE);

        btnConnect.setOnClickListener(v -> {
            savePreferences();
            connectFcbLink();
            dismiss();
        });

        btnDisconnect.setOnClickListener(v -> {
            // AN-0301: a stack only the FCB kept up stops first (that also
            // disarms DeConfigSync); with the server line on, DeConfigSync
            // sees the change and restarts de_mavlink with no FC link
            NativeUnitController.disconnectFcbStack(requireContext());
            Preference.setFCBLinkEnabled(null, false);
            TelemetryModeer.closeAllConnections();
            dismiss();
        });
    }

    /** AN-0174: the FCB link switch, behind a seam for JVM unit tests. */
    interface FcbLinkSwitch {
        boolean isEnabled();
        void setEnabled(boolean enabled);
    }

    private static final FcbLinkSwitch PREFERENCE_LINK_SWITCH = new FcbLinkSwitch() {
        @Override
        public boolean isEnabled() {
            return Preference.isFCBLinkEnabled(null);
        }

        @Override
        public void setEnabled(final boolean enabled) {
            Preference.setFCBLinkEnabled(null, enabled);
        }
    };

    /**
     * AN-0174: the one "connect FCB" action - the CONNECT button in this
     * sheet and a remote CONNECT_FCB (WebClient FLIGHT MODE "No FCB"
     * click) both call it. In native mode the FC link belongs to
     * de_mavlink: enabling the saved link makes DeConfigSync restart
     * de_mavlink with the saved FCB connection (USB, Bluetooth, TCP or
     * UDP broadcast).
     *
     * @return true when the link was off and is now switched on; false
     *         when it was already on - nothing changes, so de_mavlink is
     *         not restarted.
     */
    public static boolean connectFcbLink() {
        final boolean switched = connectFcbLink(PREFERENCE_LINK_SWITCH);
        if (switched) {
            TelemetryModeer.connectToPreferredConnection(null, false);
        }
        // AN-0301: with no server CONNECT the stack is down - start it for
        // the flight controller (server line off). Also when the link was
        // already on but the stack is down, e.g. after an app restart.
        NativeUnitController.connectFcbStack(ap.andruav_ap.App.getAppContext());
        return switched;
    }

    /**
     * AN-0301: the sheet shows DISCONNECT while the FC link is on - the
     * switch is on and the stack runs - or while an FC is really linked,
     * so the button never disagrees with a LINKED tile.
     */
    static boolean fcbLinkShownOn(final boolean linkEnabled, final boolean stackActive,
                                  final boolean fcLinked) {
        return fcLinked || (linkEnabled && stackActive);
    }

    static boolean connectFcbLink(final FcbLinkSwitch link) {
        if (link.isEnabled()) return false;
        link.setEnabled(true);
        return true;
    }
}
