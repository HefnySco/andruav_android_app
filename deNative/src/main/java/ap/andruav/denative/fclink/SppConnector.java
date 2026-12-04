package ap.andruav.denative.fclink;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;

import java.io.IOException;
import java.util.UUID;

/**
 * Shared Bluetooth Classic SPP open logic. It keeps the FcLinkBridge
 * behavior exactly: cancel discovery, try a secure RFCOMM channel, close
 * it on failure, then try an insecure channel for SPP servers that do not
 * persist bonds.
 */
public final class SppConnector {

    public static final UUID SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");

    private SppConnector() {
    }

    public static BluetoothSocket connect(final String address) throws IOException {
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) {
            throw new IOException("no bluetooth adapter");
        }
        BluetoothDevice device;
        try {
            device = adapter.getRemoteDevice(address);
        } catch (IllegalArgumentException e) {
            throw new IOException("bad bluetooth address");
        }
        if (device == null) {
            throw new IOException("no bluetooth device configured");
        }
        adapter.cancelDiscovery();
        BluetoothSocket socket = device.createRfcommSocketToServiceRecord(SPP_UUID);
        try {
            socket.connect();
            return socket;
        } catch (IOException e) {
            try { socket.close(); } catch (IOException ignored) { }
        }
        socket = device.createInsecureRfcommSocketToServiceRecord(SPP_UUID);
        adapter.cancelDiscovery();
        socket.connect();
        return socket;
    }
}
