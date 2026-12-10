package ap.andruav_ap.denative.providers.phone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.json.JSONObject;
import org.junit.Test;

import de.databus.CModule;
import de.databus.caps.CapabilityHost;

import static de.databus.Messages.ANDRUAV_PROTOCOL_MESSAGE_CMD;
import static de.databus.Messages.ANDRUAV_PROTOCOL_MESSAGE_TYPE;
import static de.databus.Messages.CMD_COMM_INDIVIDUAL;
import static de.databus.Messages.CMD_TYPE_INTERMODULE;
import static de.databus.Messages.CMD_TYPE_SYSTEM_MSG;
import static de.databus.Messages.INTERMODULE_ROUTING_TYPE;
import static de.databus.Messages.TYPE_AndruavMessage_Sync_EventFire;

/**
 * AN-0249: a mission emit leaves de_comm through
 * forwardCommandsToModules stamped {@code ty "i"}. The wire-level
 * path module -> CapabilityHost -> PhoneProvider must deliver it to
 * the torch output. Before the fix the host dropped every 1061 whose
 * routing was not {@code "uv"}, so mission commands never reached any
 * phone provider.
 */
public class PhoneEventWireTest {

    private static final class FakeDriver implements PhoneOutput.Driver {
        final List<Boolean> calls = new ArrayList<>();

        @Override
        public String apply(boolean on) {
            calls.add(on);
            return null;
        }
    }

    private static final class ManualScheduler implements PhoneOutput.Scheduler {
        final List<Runnable> queue = new ArrayList<>();

        @Override
        public void schedule(long delayMs, Runnable task) {
            queue.add(task);
        }
    }

    /** No bus: wire messages are fed straight into onReceive. */
    private static final class WireModule extends CModule {
    }

    private FakeDriver m_driver;
    private PhoneOutputBank m_bank;
    private WireModule m_module;

    private CapabilityHost makeHost() {
        m_driver = new FakeDriver();
        final ManualScheduler scheduler = new ManualScheduler();
        m_bank = new PhoneOutputBank(PhoneDevices.defaultSpecs(),
                spec -> m_driver, scheduler);
        final PhoneProvider provider = new PhoneProvider(PhoneHealthConfig.defaults(), m_bank);
        m_module = new WireModule();
        final CapabilityHost host = new CapabilityHost(m_module,
                Collections.singletonList(provider));
        host.start();
        return host;
    }

    private static JSONObject eventMsg(String routing_type, String d, String nonce) throws Exception {
        return new JSONObject()
                .put(INTERMODULE_ROUTING_TYPE, routing_type)
                .put(ANDRUAV_PROTOCOL_MESSAGE_TYPE, TYPE_AndruavMessage_Sync_EventFire)
                .put(ANDRUAV_PROTOCOL_MESSAGE_CMD, new JSONObject()
                        .put("d", d).put("n", nonce).put("ed", new JSONObject()));
    }

    /** JSON header + NUL terminator, as de_comm puts it on the wire. */
    private static void feed(CModule module, JSONObject jMsg) {
        final byte[] json = jMsg.toString().getBytes(StandardCharsets.UTF_8);
        final byte[] wire = new byte[json.length + 1];
        System.arraycopy(json, 0, wire, 0, json.length);
        module.onReceive(wire, wire.length);
    }

    @Test
    public void missionEventWithIndividualRoutingDrivesTheTorchOn() throws Exception {
        final CapabilityHost host = makeHost();
        final WireModule module = m_module;

        feed(module, eventMsg(CMD_COMM_INDIVIDUAL, "phone.torch.on", "x1"));
        assertTrue(m_bank.output("torch").isOn());
        assertEquals(Collections.singletonList(true), m_driver.calls);

        // the same d|n again is deduped: no second driver write
        feed(module, eventMsg(CMD_COMM_INDIVIDUAL, "phone.torch.on", "x1"));
        assertEquals(1, m_driver.calls.size());

        // a fresh nonce delivers again; the output is already on so the
        // edge logic does not re-write, but off must reach the driver
        feed(module, eventMsg(CMD_COMM_INDIVIDUAL, "phone.torch.off", "x2"));
        assertFalse(m_bank.output("torch").isOn());
        assertEquals(2, m_driver.calls.size());
        assertFalse(m_driver.calls.get(1));
    }

    @Test
    public void intermoduleRoutingStillDeliversAndSystemRoutingDoesNot() throws Exception {
        final CapabilityHost host = makeHost();
        final WireModule module = m_module;

        feed(module, eventMsg(CMD_TYPE_INTERMODULE, "phone.torch.on", "u1"));
        assertTrue(m_bank.output("torch").isOn());

        m_bank.output("torch").write(false, "test");
        final int writes_before = m_driver.calls.size();
        feed(module, eventMsg(CMD_TYPE_SYSTEM_MSG, "phone.torch.on", "s1"));
        assertFalse(m_bank.output("torch").isOn());
        assertEquals(writes_before, m_driver.calls.size());
    }
}
