package ap.andruav.denative;

/**
 * Hosts the de_tracker visual tracker module (AN-0204) in its own
 * :de_tracker process. The module reads frames off the frame bus -
 * the Android v4l2loopback replacement - tracks objects with the
 * configured OpenCV tracker (KCF on the phone) and publishes the
 * tracking messages on the de_comm bus the same way a Linux
 * de_tracker does.
 */
public class DeTrackerService extends DeModuleService {

    @Override
    protected String getModuleName() {
        return "de_tracker";
    }

    @Override
    protected String[] getModuleArgv() {
        return new String[]{
                "de_tracker",
                "-c", "de_tracker.config.module.json",
                "-b", "de_tracker.local"
        };
    }
}
