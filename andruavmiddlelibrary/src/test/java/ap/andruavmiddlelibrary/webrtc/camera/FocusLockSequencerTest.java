package ap.andruav_ap.denative.framebus;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import ap.andruavmiddlelibrary.webrtc.camera.FocusLockSequencer;

/**
 * AN-0220: a lock-focus profile acquires focus before it freezes the
 * lens - an immediate AF_MODE_OFF locks whatever position the hunt
 * happened to hold.
 */
public class FocusLockSequencerTest {

    @Test
    public void convergedAfLocksTheLens() {
        final FocusLockSequencer seq = new FocusLockSequencer();
        seq.engage(0);
        assertFalse(seq.locked());
        assertEquals(FocusLockSequencer.ACTION_LOCK,
                seq.onAfState(FocusLockSequencer.AF_STATE_PASSIVE_FOCUSED));
        assertTrue(seq.locked());
        // a rebuilt request keeps OFF - engage does not re-run the wait
        seq.engage(100);
        assertTrue(seq.locked());
    }

    @Test
    public void unconvergedAfEscalatesToAForcedScan() {
        final FocusLockSequencer seq = new FocusLockSequencer();
        seq.engage(0);
        assertEquals(FocusLockSequencer.ACTION_NONE,
                seq.onAfState(FocusLockSequencer.AF_STATE_PASSIVE_SCAN));
        assertEquals(FocusLockSequencer.ACTION_TRIGGER, seq.onTimeout());
        assertEquals(FocusLockSequencer.ACTION_LOCK,
                seq.onAfState(FocusLockSequencer.AF_STATE_FOCUSED_LOCKED));
        assertTrue(seq.locked());
    }

    @Test
    public void failedScanStillLocks() {
        final FocusLockSequencer seq = new FocusLockSequencer();
        seq.engage(0);
        assertEquals(FocusLockSequencer.ACTION_TRIGGER, seq.onTimeout());
        // the scan finished without focus - the lens freezes anyway
        assertEquals(FocusLockSequencer.ACTION_LOCK,
                seq.onAfState(FocusLockSequencer.AF_STATE_NOT_FOCUSED_LOCKED));
        assertTrue(seq.locked());
    }

    @Test
    public void scanWithoutResultLocksAtDeadline() {
        final FocusLockSequencer seq = new FocusLockSequencer();
        seq.engage(0);
        assertEquals(FocusLockSequencer.ACTION_TRIGGER, seq.onTimeout());
        assertEquals(FocusLockSequencer.ACTION_LOCK, seq.onTimeout());
        assertTrue(seq.locked());
    }

    @Test
    public void triggerSendFailureLocksAnyway() {
        final FocusLockSequencer seq = new FocusLockSequencer();
        seq.engage(0);
        seq.onTimeout();
        assertEquals(FocusLockSequencer.ACTION_LOCK, seq.onTriggerFailed());
        assertTrue(seq.locked());
    }

    @Test
    public void reOpenAcquiresAgain() {
        final FocusLockSequencer seq = new FocusLockSequencer();
        seq.engage(0);
        seq.onAfState(FocusLockSequencer.AF_STATE_PASSIVE_FOCUSED);
        assertTrue(seq.locked());
        // camera re-open: a fresh session converges before it locks
        seq.reset();
        assertFalse(seq.locked());
        seq.engage(1000);
        assertFalse(seq.locked());
        assertEquals(FocusLockSequencer.ACTION_LOCK,
                seq.onAfState(FocusLockSequencer.AF_STATE_PASSIVE_FOCUSED));
        assertTrue(seq.locked());
    }

    @Test
    public void timeoutArmsOnlyWhileWaiting() {
        final FocusLockSequencer seq = new FocusLockSequencer();
        assertEquals(-1, seq.timeoutInMs(0));
        seq.engage(0);
        assertEquals(FocusLockSequencer.ACQUIRE_TIMEOUT_MS, seq.timeoutInMs(0));
        seq.onTimeout();
        assertEquals(FocusLockSequencer.TRIGGER_TIMEOUT_MS,
                seq.timeoutInMs(FocusLockSequencer.ACQUIRE_TIMEOUT_MS));
        seq.onTimeout();
        assertEquals(-1, seq.timeoutInMs(FocusLockSequencer.ACQUIRE_TIMEOUT_MS
                + FocusLockSequencer.TRIGGER_TIMEOUT_MS));
    }
}
