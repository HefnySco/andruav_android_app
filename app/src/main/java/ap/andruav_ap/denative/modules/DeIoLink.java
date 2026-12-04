package ap.andruav_ap.denative.modules;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** One ordered byte stream to a DE-IO board (Bluetooth SPP in production). */
public interface DeIoLink {
    String name();

    InputStream input() throws IOException;

    OutputStream output() throws IOException;

    /** RSSI in dBm when the transport exposes it, null otherwise. */
    Integer rssiDbm();

    void close();
}
