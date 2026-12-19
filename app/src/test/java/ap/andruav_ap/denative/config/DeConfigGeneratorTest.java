package ap.andruav_ap.denative.config;

import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.attribute.FileTime;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** Golden tests for the generated de_mavlink config seeds (AN-0168). */
public class DeConfigGeneratorTest {

    @Rule
    public final TemporaryFolder mFolder = new TemporaryFolder();

    private static DeConfigSettings settings() {
        DeConfigSettings s = new DeConfigSettings();
        s.ntripEnable = true;
        s.ntripHost = "caster.example.com";
        s.ntripPort = 2101;
        s.ntripMount = "MOUNT_1";
        s.ntripUser = "rover1";
        s.ntripPassword = "topsecret";
        s.ntripSendGga = false;
        return s;
    }

    @Test
    public void mavlinkConfigSeedsNtripKeysFromSettings() throws Exception {
        final String json = DeConfigGenerator.mavlinkConfigText(
                "{\"failsafe_on_comm_lost\": false, \"other\": 1}", true, "rtl", settings());
        final JSONObject config = new JSONObject(json);
        assertEquals(true, config.getBoolean("ntrip_enable"));
        assertEquals("caster.example.com", config.getString("ntrip_host"));
        assertEquals(2101, config.getInt("ntrip_port"));
        assertEquals("MOUNT_1", config.getString("ntrip_mount"));
        assertEquals("rover1", config.getString("ntrip_user"));
        assertEquals("topsecret", config.getString("ntrip_password"));
        assertEquals(false, config.getBoolean("ntrip_send_gga"));
        // The rest of the file is untouched.
        assertEquals(1, config.getInt("other"));
    }

    @Test
    public void ntripOnlyChangeFlagsOnlyTheNtripDiff() {
        final DeConfigSettings s = settings();
        final String a = DeConfigGenerator.mavlinkConfigText(
                "{\"failsafe_on_comm_lost\": false, \"other\": 1}", true, "rtl", s);
        s.ntripMount = "MOUNT_2";
        final String b = DeConfigGenerator.mavlinkConfigText(
                "{\"failsafe_on_comm_lost\": false, \"other\": 1}", true, "rtl", s);
        assertTrue(DeConfigGenerator.ntripOnlyChange(a, b));

        // A non-ntrip difference is NOT an ntrip-only change: it restarts.
        final String c = b.replace("\"other\": 1", "\"other\": 2");
        assertFalse(DeConfigGenerator.ntripOnlyChange(b, c));

        // Identical files change nothing.
        assertFalse(DeConfigGenerator.ntripOnlyChange(a, a));
    }

    @Test
    public void ntripOnlyChangeWorksOnAModuleNormalizedFile() {
        // de_mavlink rewrites its config after an APPLY_CONFIG in normalized
        // JSON: comments gone, keys reordered, whitespace different. The
        // compare is semantic, so a later ntrip change still applies live.
        final DeConfigSettings s = settings();
        final String generated = DeConfigGenerator.mavlinkConfigText(
                "{\n// a comment\n\"other\": 1, \"failsafe_on_comm_lost\": false}",
                true, "rtl", s);
        final String normalized = "{\"ntrip_mount\":\"MOUNT_1\",\"failsafe_on_comm_lost\":true,"
                + "\"ntrip_port\":2101,\"other\":1,\"ntrip_user\":\"rover1\",\"ntrip_enable\":true,"
                + "\"ntrip_send_gga\":false,\"ntrip_password\":\"topsecret\","
                + "\"ntrip_host\":\"caster.example.com\"}";
        s.ntripMount = "MOUNT_2";
        final String next = DeConfigGenerator.mavlinkConfigText(
                "{\n// a comment\n\"other\": 1, \"failsafe_on_comm_lost\": false}",
                true, "rtl", s);
        assertTrue(DeConfigGenerator.ntripOnlyChange(normalized, next));
        assertTrue(DeConfigGenerator.ntripOnlyChange(generated, next));
        assertFalse(DeConfigGenerator.ntripOnlyChange(generated, generated));
    }

    @Test
    public void firstSeedAgainstAnOldConfigIsNtripOnly() {
        // A file written before the ntrip keys existed differs only by the
        // added ntrip block - the live apply adds them without a restart.
        assertTrue(DeConfigGenerator.ntripOnlyChange(
                "{\"other\": 1}",
                DeConfigGenerator.mavlinkConfigText("{\"other\": 1}", true, "rtl", settings())));
    }

    @Test
    public void overrideConfigIsTheEffectiveConfig() throws Exception {
        // DeModuleService copies the override into the module dir on every
        // START. The generator must expect that exact text, or each
        // preference write restarts de_comm and de_mavlink.
        final File root = mFolder.newFolder("de_override");
        final File dir = new File(root, DeConfigGenerator.COMM);
        assertTrue(dir.mkdirs());
        final String override = "{\n  \"unitID\": \"caf\u00e9\"\n}\n";
        Files.write(new File(dir, "de_comm.config.module.json").toPath(),
                override.getBytes(StandardCharsets.UTF_8));

        assertEquals(override, DeConfigGenerator.effectiveConfigText(
                DeConfigGenerator.overrideConfigFile(root, DeConfigGenerator.COMM), "{}"));
    }

    @Test
    public void generatedConfigIsUsedWithoutAnOverride() throws Exception {
        final File root = mFolder.newFolder("de_override");
        // an override of another module, or of de_comm.local only, does
        // not replace the module config
        final File dir = new File(root, DeConfigGenerator.COMM);
        assertTrue(dir.mkdirs());
        assertTrue(new File(dir, "de_comm.local").createNewFile());

        assertNull(DeConfigGenerator.overrideConfigFile(root, DeConfigGenerator.COMM));
        assertNull(DeConfigGenerator.overrideConfigFile(root, DeConfigGenerator.MAVLINK));
        assertNull(DeConfigGenerator.overrideConfigFile(null, DeConfigGenerator.COMM));
        assertEquals("{}", DeConfigGenerator.effectiveConfigText(null, "{}"));
    }

    @Test
    public void applyConfigKeepsThePasswordOffTheBus() throws Exception {
        final JSONObject c = DeConfigGenerator.mavlinkNtripConfig(settings());
        assertFalse(c.has("ntrip_password"));
        assertEquals("caster.example.com", c.getString("ntrip_host"));
        assertEquals(2101, c.getInt("ntrip_port"));
        assertEquals("MOUNT_1", c.getString("ntrip_mount"));
        assertEquals("rover1", c.getString("ntrip_user"));
        assertEquals(true, c.getBoolean("ntrip_enable"));
        assertEquals(false, c.getBoolean("ntrip_send_gga"));
    }

    @Test
    public void moduleConfigWriteKeepsPerceiveAndTrackerLocalFiles() throws Exception {
        for (final String module : new String[]{DeConfigGenerator.PERCEIVE, DeConfigGenerator.TRACKER}) {
            final File dir = mFolder.newFolder(module);
            final File local = new File(dir, module + ".local");
            final byte[] saved = "{\"saved\":true}".getBytes(StandardCharsets.UTF_8);
            Files.write(local.toPath(), saved);
            final FileTime localTime = FileTime.fromMillis(123456789L);
            Files.setLastModifiedTime(local.toPath(), localTime);

            assertTrue(DeConfigGenerator.writeModuleConfig(dir, module, "{\"regenerated\":true}\n", false));

            assertArrayEquals(saved, Files.readAllBytes(local.toPath()));
            assertEquals(localTime, Files.getLastModifiedTime(local.toPath()));
            assertTrue(new File(dir, module + ".config.module.json").isFile());
        }
    }

    private static final String TRACKER_TEMPLATE =
            "{\"frame_bus_socket\": \"\", \"tracking\": {\n"
            + "    \"tracker_algorithm_index\": 2,\n"
            + "    \"camera_flipped\": false\n"
            + "}}";

    @Test
    public void trackerConfigSeedsTheSelectedAlgorithm() throws Exception {
        for (final int index : new int[]{-1, 1, 2, 7}) {
            final JSONObject config = new JSONObject(DeConfigGenerator.trackerConfigText(
                    TRACKER_TEMPLATE, "/data/bus.sock", index));
            assertEquals(index, config.getJSONObject("tracking").getInt("tracker_algorithm_index"));
            assertEquals("/data/bus.sock", config.getString("frame_bus_socket"));
            assertFalse(config.getJSONObject("tracking").getBoolean("camera_flipped"));
        }
    }

    @Test
    public void trackerConfigKeepsTheTemplateForAnAlgorithmThePhoneCannotBuild() throws Exception {
        for (final int index : new int[]{0, 3, 4, 5, 6, 8, -2}) {
            final JSONObject config = new JSONObject(DeConfigGenerator.trackerConfigText(
                    TRACKER_TEMPLATE, "/data/bus.sock", index));
            assertEquals(2, config.getJSONObject("tracking").getInt("tracker_algorithm_index"));
        }
    }

    private static final String PERCEIVE_TEMPLATE =
            "{\"frame_bus_socket\": \"\",\n"
            + "    // Auto-enable detection on startup\n"
            + "    \"auto_enable_detection\": true,\n"
            + "    \"class_names\" : [\n"
            + "    \"person\", \"bicycle\", \"car\",\n"
            + "    \"traffic light\"\n"
            + "    ]\n"
            + "}";

    private static JSONObject perceive(final String template, final int mode, final String classes)
            throws Exception {
        return new JSONObject(DeConfigGenerator.perceiveConfigText(
                template.replace("    // Auto-enable detection on startup\n", ""),
                "/data/bus.sock", mode, classes));
    }

    @Test
    public void perceiveDefaultOffAllAndListSeedTheStartKeys() throws Exception {
        final int off = ap.andruavmiddlelibrary.preference.Preference.PERCEIVE_DEFAULT_OFF;
        final int all = ap.andruavmiddlelibrary.preference.Preference.PERCEIVE_DEFAULT_ALL;
        final int list = ap.andruavmiddlelibrary.preference.Preference.PERCEIVE_DEFAULT_LIST;

        JSONObject c = perceive(PERCEIVE_TEMPLATE, off, "person");
        assertFalse(c.getBoolean("auto_enable_detection"));
        assertEquals(0, c.getJSONArray("auto_enable_classes").length());
        assertEquals("/data/bus.sock", c.getString("frame_bus_socket"));

        c = perceive(PERCEIVE_TEMPLATE, all, "person");
        assertTrue(c.getBoolean("auto_enable_detection"));
        assertEquals(0, c.getJSONArray("auto_enable_classes").length());

        c = perceive(PERCEIVE_TEMPLATE, list, " person, traffic light ,person,");
        assertTrue(c.getBoolean("auto_enable_detection"));
        assertEquals(2, c.getJSONArray("auto_enable_classes").length());
        assertEquals("person", c.getJSONArray("auto_enable_classes").getString(0));
        assertEquals("traffic light", c.getJSONArray("auto_enable_classes").getString(1));
        assertEquals(4, c.getJSONArray("class_names").length());

        // a list mode with no labels is every class
        c = perceive(PERCEIVE_TEMPLATE, list, "");
        assertTrue(c.getBoolean("auto_enable_detection"));
        assertEquals(0, c.getJSONArray("auto_enable_classes").length());
    }

    @Test
    public void perceiveDefaultReplacesAnExistingClassesKey() throws Exception {
        final String withKey = PERCEIVE_TEMPLATE.replace("\"auto_enable_detection\": true,",
                "\"auto_enable_detection\": true,\n    \"auto_enable_classes\": [\"car\"],");
        final JSONObject c = perceive(withKey,
                ap.andruavmiddlelibrary.preference.Preference.PERCEIVE_DEFAULT_LIST, "bicycle");
        assertEquals(1, c.getJSONArray("auto_enable_classes").length());
        assertEquals("bicycle", c.getJSONArray("auto_enable_classes").getString(0));
    }

    private static final String PERCEIVE_THERMAL_TEMPLATE =
            "{\"frame_bus_socket\": \"\",\n"
            + "    \"auto_enable_detection\": true,\n"
            + "    \"thermal\": {\n"
            + "        \"enabled\": true,\n"
            + "        \"poll_ms\": 5000,\n"
            + "        \"cooldown_samples\": 3\n"
            + "    },\n"
            + "    \"class_names\" : [\"person\"]\n"
            + "}";

    @Test
    public void perceiveThermalPauseFromDefaultsToCriticalAndKeepsThermalKeys() throws Exception {
        final JSONObject config = new JSONObject(DeConfigGenerator.perceiveConfigText(
                PERCEIVE_THERMAL_TEMPLATE, "/data/bus.sock",
                ap.andruavmiddlelibrary.preference.Preference.PERCEIVE_DEFAULT_ALL, ""));
        final JSONObject thermal = config.getJSONObject("thermal");
        assertEquals(4, thermal.getInt("pause_from"));
        assertTrue(thermal.getBoolean("enabled"));
        assertEquals(5000, thermal.getInt("poll_ms"));
        assertEquals(3, thermal.getInt("cooldown_samples"));
    }

    @Test
    public void perceiveThermalPauseFromSeedsEmergencyAndNever() throws Exception {
        final int all = ap.andruavmiddlelibrary.preference.Preference.PERCEIVE_DEFAULT_ALL;
        for (final int pauseFrom : new int[]{5, 7}) {
            final JSONObject config = new JSONObject(DeConfigGenerator.perceiveConfigText(
                    PERCEIVE_THERMAL_TEMPLATE, "/data/bus.sock", all, "", pauseFrom));
            assertEquals(pauseFrom, config.getJSONObject("thermal").getInt("pause_from"));
            assertEquals(5000, config.getJSONObject("thermal").getInt("poll_ms"));
        }
    }

    @Test
    public void perceiveThermalPauseFromReplacesAnExistingValue() throws Exception {
        final String withPause = PERCEIVE_THERMAL_TEMPLATE.replace(
                "\"cooldown_samples\": 3", "\"cooldown_samples\": 3,\n        \"pause_from\": 4");
        final JSONObject config = new JSONObject(DeConfigGenerator.perceiveConfigText(
                withPause, "/data/bus.sock",
                ap.andruavmiddlelibrary.preference.Preference.PERCEIVE_DEFAULT_ALL, "", 7));
        final JSONObject thermal = config.getJSONObject("thermal");
        assertEquals(7, thermal.getInt("pause_from"));
        assertTrue(thermal.getBoolean("enabled"));
        assertEquals(3, thermal.getInt("cooldown_samples"));
    }

    @Test
    public void classNamesReadsTheTemplateLabelsInOrder() {
        final java.util.List<String> names = DeConfigGenerator.classNames(PERCEIVE_TEMPLATE);
        assertEquals(java.util.Arrays.asList("person", "bicycle", "car", "traffic light"), names);
        assertTrue(DeConfigGenerator.classNames("{}").isEmpty());
    }

    @Test
    public void trackerConfigReplacesANegativeTemplateValue() throws Exception {
        final String auto = TRACKER_TEMPLATE.replace("\"tracker_algorithm_index\": 2",
                "\"tracker_algorithm_index\": -1");
        final JSONObject config = new JSONObject(DeConfigGenerator.trackerConfigText(
                auto, "", 7));
        assertEquals(7, config.getJSONObject("tracking").getInt("tracker_algorithm_index"));
    }

    @Test
    public void withoutPerceiveSavedStateDropsOnlyThePerceiveKeys() throws Exception {
        final String cleared = DeConfigGenerator.withoutPerceiveSavedState(
                "{\"perceive_classes\":\"\",\"perceive_detecting\":1,\"other\":5}");
        final JSONObject local = new JSONObject(cleared);
        assertFalse(local.has("perceive_classes"));
        assertFalse(local.has("perceive_detecting"));
        assertEquals(5, local.getInt("other"));
    }

    @Test
    public void withoutPerceiveSavedStateIgnoresAFileWithNoSavedState() {
        assertNull(DeConfigGenerator.withoutPerceiveSavedState("{\"other\":5}"));
        assertNull(DeConfigGenerator.withoutPerceiveSavedState(""));
        assertNull(DeConfigGenerator.withoutPerceiveSavedState("not json"));
    }

    @Test
    public void clearPerceiveSavedStateRewritesTheLocalFile() throws Exception {
        final File dir = mFolder.newFolder("de_perceive");
        final File local = new File(dir, "de_perceive.local");
        Files.write(local.toPath(),
                "{\"perceive_classes\":\"cat\",\"perceive_detecting\":1}".getBytes(StandardCharsets.UTF_8));
        assertTrue(DeConfigGenerator.clearPerceiveSavedState(dir));
        final JSONObject after = new JSONObject(
                new String(Files.readAllBytes(local.toPath()), StandardCharsets.UTF_8));
        assertFalse(after.has("perceive_detecting"));
        assertFalse(DeConfigGenerator.clearPerceiveSavedState(dir));
        assertFalse(DeConfigGenerator.clearPerceiveSavedState(mFolder.newFolder("empty")));
    }
}
