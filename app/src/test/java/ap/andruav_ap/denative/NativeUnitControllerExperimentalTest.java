package ap.andruav_ap.denative;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** AN-0241: the experimental-features default and upgrade migration. */
public class NativeUnitControllerExperimentalTest {

    @Test
    public void freshInstallDefaultsOff() {
        assertFalse(NativeUnitController.experimentalFeaturesValue(
                false, false, false, true));
        assertFalse(NativeUnitController.experimentalFeaturesValue(
                false, false, false, false));
    }

    @Test
    public void upgradeWithAnEnabledAiModuleMigratesOn() {
        assertTrue(NativeUnitController.experimentalFeaturesValue(
                false, false, true, true));
    }

    @Test
    public void upgradeWithEveryAiModuleDisabledStaysOff() {
        assertFalse(NativeUnitController.experimentalFeaturesValue(
                false, false, true, false));
    }

    @Test
    public void storedChoiceWinsOverMigration() {
        assertFalse(NativeUnitController.experimentalFeaturesValue(
                true, false, true, true));
        assertTrue(NativeUnitController.experimentalFeaturesValue(
                true, true, false, false));
    }

    @Test
    public void packageTimesDetectAnUpgrade() {
        assertFalse(NativeUnitController.upgradedInstall(1000, 1000));
        assertTrue(NativeUnitController.upgradedInstall(1000, 1001));
    }
}
