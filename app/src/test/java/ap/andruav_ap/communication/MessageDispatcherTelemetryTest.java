package ap.andruav_ap.communication;

import static org.junit.Assert.assertEquals;

import com.andruav.Constants;
import com.andruav.event.droneReport_Event.Event_TelemetryGCSRequest;

import org.junit.Test;

public class MessageDispatcherTelemetryTest {

    @Test
    public void adjustRateStoresTheLevel() {
        for (int lvl = 0; lvl <= 4; lvl++) {
            assertEquals(lvl, MessageDispatcher.telemetryLevelToStore(
                    Event_TelemetryGCSRequest.ADJUST_RATE, lvl));
        }
    }

    @Test
    public void adjustRateWithoutLevelStoresNothing() {
        assertEquals(Constants.SMART_TELEMETRY_LEVEL_NEGLECT, MessageDispatcher.telemetryLevelToStore(
                Event_TelemetryGCSRequest.ADJUST_RATE, Constants.SMART_TELEMETRY_LEVEL_NEGLECT));
    }

    @Test
    public void otherActsStoreNothing() {
        final int[] acts = {Event_TelemetryGCSRequest.REQUEST_START, Event_TelemetryGCSRequest.REQUEST_END,
                Event_TelemetryGCSRequest.REQUEST_RESUME, Event_TelemetryGCSRequest.REQUEST_PAUSE};
        for (final int act : acts) {
            assertEquals(Constants.SMART_TELEMETRY_LEVEL_NEGLECT,
                    MessageDispatcher.telemetryLevelToStore(act, 2));
        }
    }
}
