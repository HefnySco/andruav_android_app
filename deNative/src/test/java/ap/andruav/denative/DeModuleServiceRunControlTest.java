package ap.andruav.denative;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public class DeModuleServiceRunControlTest {

    @Test
    public void stopBeforeNativeRunIsKeptForThatRun() {
        DeModuleService.ModuleRunController control = new DeModuleService.ModuleRunController();
        final long generation = control.reserveRun();

        assertTrue(control.requestStop());

        assertTrue(control.stopAtStart(generation));
    }

    @Test
    public void stopDoesNotLeakIntoTheNextRun() {
        DeModuleService.ModuleRunController control = new DeModuleService.ModuleRunController();
        final long first = control.reserveRun();
        assertTrue(control.requestStop());
        control.finishRun(first, new Thread());

        final long second = control.reserveRun();

        assertFalse(control.stopAtStart(second));
    }

    @Test
    public void stopWithoutARunIsIgnored() {
        DeModuleService.ModuleRunController control = new DeModuleService.ModuleRunController();

        assertFalse(control.requestStop());
        final long generation = control.reserveRun();

        assertFalse(control.stopAtStart(generation));
    }

    @Test
    public void liveRunThreadSurvivesAcrossServiceObjects() throws Exception {
        DeModuleService.ModuleRunController control = new DeModuleService.ModuleRunController();
        final CountDownLatch release = new CountDownLatch(1);
        final Thread runThread = new Thread(() -> {
            try {
                release.await(2, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }, "test_de_run");
        final long generation = control.reserveRun();
        control.attachThread(generation, runThread);
        runThread.start();

        assertSame(runThread, control.liveThread());
        assertSame(runThread, control.liveThread());

        release.countDown();
        runThread.join(2000);
        control.finishRun(generation, runThread);
        assertNull(control.liveThread());
    }

    @Test
    public void oldGenerationCannotClearStopOfANewRun() {
        DeModuleService.ModuleRunController control = new DeModuleService.ModuleRunController();
        final Thread oldThread = new Thread();
        final long first = control.reserveRun();
        control.finishRun(first, oldThread);
        final long second = control.reserveRun();
        assertTrue(control.requestStop());

        control.finishRun(first, oldThread);

        assertTrue(control.stopAtStart(second));
    }
}
