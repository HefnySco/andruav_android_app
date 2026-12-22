package ap.andruavmiddlelibrary.webrtc.classes;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.webrtc.PeerConnection;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** GL-0463: the built-in ICE list follows the auth server. No test here needs DNS. */
public class IceServerPolicyTest {

    private static List<String> urls(final List<PeerConnection.IceServer> servers) {
        final List<String> urls = new ArrayList<>();
        for (PeerConnection.IceServer server : servers) urls.addAll(server.urls);
        return urls;
    }

    /** The two calls PnRTC_3ameel makes. */
    private static List<PeerConnection.IceServer> select(final String host) {
        return IceServerPolicy.builtInServers(host, IceServerPolicy.isLocalDeployment(host));
    }

    @Test
    public void airgapHostUsesOnlyItsOwnCoturn() {
        for (String host : new String[]{"airgap", "airgap.local", "Airgap.Local", "192.168.1.42", "10.42.0.219", "192.169.9.1"}) {
            assertEquals(Arrays.asList(
                    "stun:" + host + ":3478",
                    "turn:" + host + ":3478",
                    "turn:" + host + ":3478?transport=tcp"), urls(select(host)));
        }
    }

    @Test
    public void localTurnEntriesCarryTheInstallerCredentials() {
        final List<PeerConnection.IceServer> servers = select("airgap.local");
        for (PeerConnection.IceServer server : servers.subList(1, 3)) {
            assertEquals("airgap", server.username);
            assertEquals("1234", server.password);
        }
    }

    @Test
    public void ipv6LiteralGetsBrackets() {
        assertEquals("stun:[fe80::1]:3478", urls(select("fe80::1")).get(0));
        assertEquals("stun:[fe80::1]:3478", urls(select("[fe80::1]")).get(0));
    }

    @Test
    public void publicHostKeepsTheProductionList() {
        final List<String> production = urls(PnSignalingParams.defaultIceServers());
        assertTrue(production.contains("turn:cloud.ardupilot.org:3478"));
        assertEquals(production, urls(select("8.8.8.8")));
        // only the airgap access point range, not all of 192.169
        assertEquals(production, urls(select("192.169.10.1")));
        // the flag is passed in, so the cloud name needs no DNS lookup here
        assertEquals(production, urls(IceServerPolicy.builtInServers("Cloud.Ardupilot.org", false)));
    }

    @Test
    public void missingHostKeepsTheProductionList() {
        final List<String> production = urls(PnSignalingParams.defaultIceServers());
        assertEquals(production, urls(select("")));
        assertEquals(production, urls(select(null)));
        assertEquals(production, urls(IceServerPolicy.builtInServers(" ", true)));
    }

    @Test
    public void manualServerCanStillBePutFirst() {
        // PnRTC_3ameel adds the plain "STUN Server" value in front of this list
        final List<PeerConnection.IceServer> servers = select("airgap.local");
        servers.addAll(0, Collections.singletonList(new PeerConnection.IceServer("stun:10.0.0.9:3478")));
        assertEquals("stun:10.0.0.9:3478", urls(servers).get(0));
        assertFalse(urls(servers).toString().contains("cloud.ardupilot.org"));
    }
}
