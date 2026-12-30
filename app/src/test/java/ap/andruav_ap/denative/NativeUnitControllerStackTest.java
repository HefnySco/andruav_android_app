package ap.andruav_ap.denative;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * AN-0301: the native stack runs while the Mission Server CONNECT (with an
 * account) or the FCB CONNECT is on. The server line is on only for the
 * server CONNECT; de_comm restarts when the line must change, de_mavlink
 * does not.
 */
public class NativeUnitControllerStackTest {

    private static NativeUnitController.StackPlan plan(final boolean server, final boolean account,
                                                       final boolean fcb) {
        return NativeUnitController.planStack(server, account, fcb);
    }

    // --- rule 1: FCB CONNECT with the server disconnected ---------------

    @Test
    public void fcbConnectWithServerOffRunsTheStackOffline() {
        final NativeUnitController.StackPlan p = plan(false, true, true);
        assertTrue("the FCB alone keeps the stack up", p.stackUp);
        assertFalse("no server line while the server is disconnected", p.serverLine);
    }

    @Test
    public void fcbConnectWithNoAccountRunsTheStackOffline() {
        // DE-0138 + AN-0301: no access code still shows the board
        final NativeUnitController.StackPlan p = plan(true, false, true);
        assertTrue(p.stackUp);
        assertFalse("no login is tried without an account", p.serverLine);
    }

    // --- rule 2: server DISCONNECT while the FCB is on ------------------

    @Test
    public void serverDisconnectWithFcbOnKeepsTheStack() {
        final NativeUnitController.StackPlan p = plan(false, true, true);
        assertTrue(p.stackUp);
        assertFalse(p.serverLine);
        // the running de_comm had the line on: only de_comm restarts
        assertTrue(NativeUnitController.commNeedsRestart(true, Boolean.TRUE, p.serverLine));
    }

    // --- rule 3: FCB DISCONNECT with the server disconnected ------------

    @Test
    public void fcbDisconnectWithServerOffStopsTheStack() {
        assertFalse(plan(false, true, false).stackUp);
        assertFalse(plan(false, false, false).stackUp);
    }

    @Test
    public void serverOnlyWithNoAccountIsRefused() {
        // DE-0138: unchanged - no account and no FCB, nothing starts
        assertFalse(plan(true, false, false).stackUp);
    }

    // --- rule 4: server CONNECT while the FCB keeps the stack up --------

    @Test
    public void serverConnectOnAnFcbStackTurnsTheLineOn() {
        final NativeUnitController.StackPlan p = plan(true, true, true);
        assertTrue(p.stackUp);
        assertTrue(p.serverLine);
        // de_comm was started with the line off: it restarts with it on
        assertTrue(NativeUnitController.commNeedsRestart(true, Boolean.FALSE, p.serverLine));
    }

    @Test
    public void serverConnectWithFcbOffIsTheOldPath() {
        final NativeUnitController.StackPlan p = plan(true, true, false);
        assertTrue(p.stackUp);
        assertTrue(p.serverLine);
    }

    // --- de_comm restart decision ----------------------------------------

    @Test
    public void commRestartsOnlyWhenRunningWithAnotherLine() {
        assertFalse("same line - no restart",
                NativeUnitController.commNeedsRestart(true, Boolean.TRUE, true));
        assertFalse("same line off - no restart",
                NativeUnitController.commNeedsRestart(true, Boolean.FALSE, false));
        assertFalse("not running - the start applies the line",
                NativeUnitController.commNeedsRestart(false, Boolean.TRUE, false));
        assertFalse("never started in this process",
                NativeUnitController.commNeedsRestart(true, null, false));
    }

    // --- de_comm argv -----------------------------------------------------

    @Test
    public void commArgsCarryTheServerLine() {
        assertArrayEquals(new String[]{"--unitID", "u1", "--server_line", "false"},
                NativeUnitController.withServerLine(new String[]{"--unitID", "u1"}, false));
        assertArrayEquals(new String[]{"--server_line", "true"},
                NativeUnitController.withServerLine(null, true));
    }

    // --- no repeated START on a second bring-up ---------------------------

    @Test
    public void aSecondBringUpDoesNotRestartRunningModules() {
        // the launch brings the stack up for the FCB, then the server
        // CONNECT a second later: de_mavlink must keep its process
        assertFalse(NativeUnitController.moduleNeedsStart(true, true));
    }

    @Test
    public void aStoppedOrAdoptedModuleStillStarts() {
        assertTrue("not running", NativeUnitController.moduleNeedsStart(false, true));
        assertTrue("first bring-up", NativeUnitController.moduleNeedsStart(false, false));
        assertTrue("adopted from an earlier main process",
                NativeUnitController.moduleNeedsStart(true, false));
    }
}
