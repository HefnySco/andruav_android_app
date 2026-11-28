package ap.andruav_ap.denative.providers.phone;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * AN-0128: the SMS surface of the "phone" namespace.
 *
 * keywords: normalized keyword list ({@code SmsKeywords.parse} output)
 * advertised as class-"sms" resources {@code sms_<kw>} under the
 * {@code *.received} fact pattern. contacts: contact name (lowercase)
 * -&gt; number, built from the "name=number" SMS allow-list; it is the
 * only address book {@code phone.sms_send} may use - it accepts a name,
 * never a number. sender: the send seam ({@code SMS.sendSMS} in the
 * app, a recorder in tests). send_limit/send_window_ms rate-limit
 * sms_send so a mission loop cannot send without limit.
 */
public class PhoneSmsConfig {

    /** The send seam: phone number + message text. */
    public interface SmsSender {
        void send(String number, String text);
    }

    public List<String> keywords = new ArrayList<>();
    /* WC-0070: keywords is the attach-time advert snapshot. onSmsKeyword
     * asks keywords_live instead when the app wires one - the same live
     * prefs the SMS gate reads - so a keyword configured while the
     * service runs fires its fact instead of dropping. Null keeps the
     * snapshot behavior (tests, headless use).
     * AN-0232: while wired, the advert also declares the live list and
     * the provider republishes it when the configured set changes. */
    public Supplier<List<String>> keywords_live = null;
    public Map<String, String> contacts = new HashMap<>();
    public SmsSender sender = null;
    public int send_limit = 3;
    public long send_window_ms = 60_000L;
}
