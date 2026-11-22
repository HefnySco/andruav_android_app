package ap.andruav.denative;

/**
 * Hosts the de_precland precision-landing module (AN-0207) in its own
 * :de_precland process. The module reads frames off the frame bus -
 * the Android v4l2loopback replacement - asks for the landing camera
 * profile and publishes PRECLAND_TARGET on the de_comm bus the same
 * way a Linux de_precland does.
 */
public class DePreclandService extends DeModuleService {

    @Override
    protected String getModuleName() {
        return "de_precland";
    }

    @Override
    protected String[] getModuleArgv() {
        return new String[]{
                "de_precland",
                "-c", "de_precland.config.module.json",
                "-b", "de_precland.local"
        };
    }
}
