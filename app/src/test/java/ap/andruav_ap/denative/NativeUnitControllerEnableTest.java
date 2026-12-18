package ap.andruav_ap.denative;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** AN-0254: ENABLE on starts the module at once while the stack runs. */
public class NativeUnitControllerEnableTest {

    @Test
    public void enableWithStackUpAndBusOnStartsAtOnce() {
        assertTrue(NativeUnitController.startOnEnable(true, true, true));
    }

    @Test
    public void enableWithStackDownOnlySaves() {
        assertFalse(NativeUnitController.startOnEnable(true, false, true));
    }

    @Test
    public void enableWithBusOffDoesNotStart() {
        assertFalse(NativeUnitController.startOnEnable(true, true, false));
    }

    @Test
    public void disableNeverStarts() {
        assertFalse(NativeUnitController.startOnEnable(false, true, true));
        assertFalse(NativeUnitController.startOnEnable(false, false, false));
    }
}
