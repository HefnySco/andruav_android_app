package ap.andruav_ap.denative.config;

import org.junit.Test;

import ap.andruav.denative.DeUnitSupervisor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * DE-0333: the live flag-transition decision DeConfigSync applies when a
 * module ENABLE / AUTO-START pref lands. ENABLE on->off stops the
 * module; AUTO-START off->on starts a stopped enabled one; ENABLE
 * off->on alone never starts - the module joins the next stack
 * bring-up.
 *
 * DE-0334: the restart-START gate decision - a queued START must not
 * resurrect a module the memory monitor keeps shed.
 */
public class DeConfigSyncTest {

    private static final DeUnitSupervisor.State RUN = DeUnitSupervisor.State.RUNNING;
    private static final DeUnitSupervisor.State STOP = DeUnitSupervisor.State.STOPPED;

    private static DeConfigSync.FlagAction transition(
            final boolean wasEnabled, final boolean wasAuto,
            final boolean enabled, final boolean autoStart,
            final DeUnitSupervisor.State state) {
        return DeConfigSync.flagTransition(wasEnabled, wasAuto, enabled, autoStart, state);
    }

    @Test
    public void enableOffStopsARunningModule() {
        assertEquals(DeConfigSync.FlagAction.STOP,
                transition(true, true, false, true, RUN));
    }

    @Test
    public void enableOffStopsEvenWhenAlreadyStopped() {
        // a web write and a shed can race - the stop stays idempotent
        assertEquals(DeConfigSync.FlagAction.STOP,
                transition(true, false, false, false, STOP));
    }

    @Test
    public void enableOnAloneNeverStarts() {
        // off->on with auto-start already on still waits for the next
        // native-stack bring-up - that is what the switch promises
        assertEquals(DeConfigSync.FlagAction.NONE,
                transition(false, true, true, true, STOP));
        assertEquals(DeConfigSync.FlagAction.NONE,
                transition(false, false, true, false, STOP));
    }

    @Test
    public void autoStartOnStartsAStoppedEnabledModule() {
        assertEquals(DeConfigSync.FlagAction.START,
                transition(true, false, true, true, STOP));
    }

    @Test
    public void autoStartOnDoesNotRestartARunningModule() {
        assertEquals(DeConfigSync.FlagAction.NONE,
                transition(true, false, true, true, RUN));
    }

    @Test
    public void autoStartOnDoesNothingWhileDisabled() {
        assertEquals(DeConfigSync.FlagAction.NONE,
                transition(false, false, false, true, STOP));
    }

    @Test
    public void autoStartOffDoesNothing() {
        assertEquals(DeConfigSync.FlagAction.NONE,
                transition(true, true, true, false, RUN));
        assertEquals(DeConfigSync.FlagAction.NONE,
                transition(true, true, true, false, STOP));
    }

    @Test
    public void unchangedFlagsDoNothing() {
        assertEquals(DeConfigSync.FlagAction.NONE,
                transition(true, true, true, true, RUN));
        assertEquals(DeConfigSync.FlagAction.NONE,
                transition(false, false, false, false, STOP));
    }

    @Test
    public void enableAndAutoStartArrivingTogetherStart() {
        // both flips landing in one debounced pass are the live-start
        // path too
        assertEquals(DeConfigSync.FlagAction.START,
                transition(false, false, true, true, STOP));
    }

    private static boolean blocked(
            final boolean frameBusOn, final boolean enabled, final boolean shed) {
        return DeConfigSync.startBlocked(frameBusOn, enabled, shed);
    }

    @Test
    public void queuedStartDropsAShedModule() {
        // DE-0334: the START fires while the module sits in the
        // monitor's shed list - it must drop, not resurrect it
        assertTrue(blocked(true, true, true));
    }

    @Test
    public void queuedStartRunsAnUnshedModule() {
        // the restore side: nothing held, the restart START still runs
        assertFalse(blocked(true, true, false));
    }

    @Test
    public void frameBusOffStillBlocksTheStart() {
        assertTrue(blocked(false, true, false));
    }

    @Test
    public void disabledModuleStillBlocksTheStart() {
        assertTrue(blocked(true, false, false));
    }

    @Test
    public void shedDominatesEveryOtherGate() {
        // shed alone decides - no frame-bus or enable state rescues it
        assertTrue(blocked(false, false, true));
    }
}
