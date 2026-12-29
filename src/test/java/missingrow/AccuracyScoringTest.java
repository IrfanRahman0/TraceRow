package missingrow;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/** An answer is right only when it names every cause and nothing extra. */
class AccuracyScoringTest {
    static final String FILTER = "{\"kind\": \"FILTER\", \"what\": \"orders.status  = 'PAID'\", \"rows\": [\"orders 4\"]}";
    static final String NO_MATCH = "{\"kind\": \"NO_MATCH\", \"what\": \"drivers\", \"rows\": [\"orders 4\", \"customers 2\"]}";

    private static boolean isRight(String reply, String... causes) {
        var question = new AccuracyCheck.Question(1, "", new TreeSet<>(List.of(causes)), true, true);
        return AccuracyCheck.read(reply).isRight(question);
    }

    private static String missing(String... causes) {
        return "{\"missing\": true, \"causes\": [" + String.join(", ", causes) + "]}";
    }

    @Test
    void acceptsOnlyTheExactCauses() {
        String filter = "orders.status = 'PAID' [orders 4]";
        String noMatch = "NO_MATCH drivers [customers 2, orders 4]";
        assertTrue(isRight(missing(NO_MATCH, FILTER), filter, noMatch));
        assertTrue(isRight("```json\n" + missing(FILTER) + "\n```", filter));
        assertTrue(isRight("{\"missing\": false, \"causes\": []}"));

        assertFalse(isRight(missing(FILTER), filter, noMatch), "one cause left out");
        assertFalse(isRight(missing(FILTER, NO_MATCH), filter), "one cause too many");
        assertFalse(isRight(missing(FILTER)), "not missing at all");
        assertFalse(isRight("{\"missing\": false, \"causes\": []}", filter));
        assertFalse(isRight("I cannot answer that.", filter), "unreadable");
        assertFalse(isRight("I cannot answer that."), "unreadable");
    }
}
