package ap.andruavmiddlelibrary.webrtc.classes;

import com.andruav.protocol.communication.tls.TlsTrustPolicy;

import org.webrtc.PeerConnection;

import java.util.ArrayList;
import java.util.List;

/**
 * GL-0463: the built-in ICE servers follow the deployment.
 * <ul>
 * <li>private auth server (airgap, .local, LAN address): the coturn on that same host only.
 *     Internet servers are left out, because an airgapped network cannot reach them.</li>
 * <li>any other auth server: the production list.</li>
 * </ul>
 * The "STUN Server" preference is applied after this, in {@link PnRTC_3ameel}, and still wins.
 */
final class IceServerPolicy {

    private static final int COTURN_PORT = 3478;

    // TURN_PWD in scripts_wiki server_installation/prepare-airgapped-server_w_ap.sh.
    // A site with other credentials sets its own list in the "STUN Server" preference.
    private static final String LOCAL_TURN_USER = "airgap";
    private static final String LOCAL_TURN_PASSWORD = "1234";

    // AP_IP in the same installer is 192.169.9.1/24. That is not an RFC 1918 range (192.168 is),
    // so TlsTrustPolicy.isPrivateEndpoint calls it public. It is the airgap access point.
    private static final String AIRGAP_AP_PREFIX = "192.169.9.";

    private IceServerPolicy() {
    }

    /** True when the auth server is on a local deployment that has its own coturn. */
    static boolean isLocalDeployment(final String authHost) {
        if (authHost == null) return false;
        return authHost.trim().startsWith(AIRGAP_AP_PREFIX) || TlsTrustPolicy.isPrivateEndpoint(authHost);
    }

    /**
     * @param authHost        configured auth server host
     * @param localDeployment see {@link #isLocalDeployment}
     */
    static List<PeerConnection.IceServer> builtInServers(final String authHost, final boolean localDeployment) {
        final String host = (authHost == null) ? "" : authHost.trim();
        if (!localDeployment || host.isEmpty()) return PnSignalingParams.defaultIceServers();
        return localServers(host);
    }

    /** The same three entries the airgap installer writes for the webclient. */
    private static List<PeerConnection.IceServer> localServers(final String host) {
        // an IPv6 literal needs brackets in a stun:/turn: URL
        final boolean bareIPv6 = host.indexOf(':') >= 0 && !host.startsWith("[");
        final String address = (bareIPv6 ? "[" + host + "]" : host) + ":" + COTURN_PORT;

        final List<PeerConnection.IceServer> servers = new ArrayList<>(3);
        servers.add(new PeerConnection.IceServer("stun:" + address));
        servers.add(new PeerConnection.IceServer("turn:" + address, LOCAL_TURN_USER, LOCAL_TURN_PASSWORD));
        servers.add(new PeerConnection.IceServer("turn:" + address + "?transport=tcp", LOCAL_TURN_USER, LOCAL_TURN_PASSWORD));
        return servers;
    }
}
