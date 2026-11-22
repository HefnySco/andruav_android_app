package ap.andruav.denative;

import java.io.File;

/**
 * Hosts the de_perceive AI module (AN-0200) in its own :de_perceive
 * process. The onnx backend reads frames off the frame bus - the Android
 * v4l2loopback replacement - so it follows the camera feature the same
 * way a Linux de_perceive follows its capture device.
 */
public class DePerceiveService extends DeModuleService {

    @Override
    protected String getModuleName() {
        return "de_perceive";
    }

    @Override
    protected String[] getModuleArgv() {
        return new String[]{
                "de_perceive",
                "-c", "de_perceive.config.module.json",
                "-b", "de_perceive.local"
        };
    }

    /**
     * AN-0202: keeps thermal_feed.json updated for the native governor's
     * fallback path (used when AThermal is unavailable, API < 30).
     */
    @Override
    protected void onModuleStarting(File workDir) {
        ThermalFeed.start(this, workDir);
    }
}
