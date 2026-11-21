package ap.andruav_ap.denative.framebus;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import ap.andruavmiddlelibrary.webrtc.camera.CameraProfile;

/**
 * Landing-profile decision and the consumer request-line parser
 * (AN-0197): "profile=landing" locks focus, drops OIS/EIS and fixes
 * the zoom on the repeating request.
 */
public class CameraProfileTest {

    @Test
    public void landingLocksFocusStabilizationAndZoom() {
        final CameraProfile.Mods mods = CameraProfile.modsFor(CameraProfile.LANDING);
        assertNotNull(mods);
        assertTrue(mods.lockFocus);
        assertTrue(mods.oisOff);
        assertTrue(mods.eisOff);
        assertTrue(mods.fixZoom);
    }

    @Test
    public void defaultProfileAddsNoMods() {
        assertNull(CameraProfile.modsFor(CameraProfile.DEFAULT));
        assertNull(CameraProfile.modsFor(999));
    }

    @Test
    public void profileNamesResolve() {
        assertEquals(CameraProfile.LANDING, CameraProfile.fromName("landing"));
        assertEquals(CameraProfile.LANDING, CameraProfile.fromName(" Landing "));
        assertEquals(CameraProfile.DEFAULT, CameraProfile.fromName("default"));
        assertEquals(-1, CameraProfile.fromName("hover"));
        assertEquals(-1, CameraProfile.fromName(null));
    }

    @Test
    public void requestLinesParseToProfiles() {
        assertEquals(CameraProfile.LANDING, CameraProfile.parseRequest("profile=landing"));
        assertEquals(CameraProfile.LANDING, CameraProfile.parseRequest("profile:landing"));
        assertEquals(CameraProfile.LANDING, CameraProfile.parseRequest("profile landing"));
        assertEquals(CameraProfile.LANDING, CameraProfile.parseRequest("landing"));
        assertEquals(CameraProfile.DEFAULT, CameraProfile.parseRequest("profile=default"));
        assertEquals(-1, CameraProfile.parseRequest("profile="));
        assertEquals(-1, CameraProfile.parseRequest("profile=hover"));
        assertEquals(-1, CameraProfile.parseRequest("hello"));
        assertEquals(-1, CameraProfile.parseRequest(null));
        assertEquals(-1, CameraProfile.parseRequest(""));
    }
}
