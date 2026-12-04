package ap.andruav_ap.denative.modules;

import android.bluetooth.BluetoothSocket;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

import ap.andruav.denative.fclink.SppConnector;

/** Production DE-IO connector: opens the configured board over Bluetooth SPP. */
public final class DeIoSppConnector implements DeIoController.Connector {

    private final String m_address;

    public DeIoSppConnector(final String address) {
        m_address = address;
    }

    @Override
    public DeIoLink open() throws IOException {
        return new SppDeIoLink(SppConnector.connect(m_address));
    }

    private static final class SppDeIoLink implements DeIoLink {
        private final BluetoothSocket m_socket;

        SppDeIoLink(final BluetoothSocket socket) {
            m_socket = socket;
        }

        @Override
        public String name() {
            return "bt:" + m_socket.getRemoteDevice().getAddress();
        }

        @Override
        public InputStream input() throws IOException {
            return m_socket.getInputStream();
        }

        @Override
        public OutputStream output() throws IOException {
            return m_socket.getOutputStream();
        }

        @Override
        public Integer rssiDbm() {
            // Android exposes discovery RSSI only, not a connected RFCOMM RSSI.
            return null;
        }

        @Override
        public void close() {
            try { m_socket.close(); } catch (IOException ignored) { }
        }
    }
}
