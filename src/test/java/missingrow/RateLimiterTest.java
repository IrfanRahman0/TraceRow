package missingrow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class RateLimiterTest {
    long now;
    final RateLimiter limiter = new RateLimiter(3, () -> now);

    void wait(int seconds) {
        now += Duration.ofSeconds(seconds).toNanos();
    }

    @Test
    void refusesOneMoreThanTheLimit() {
        for (int i = 0; i < 3; i++) {
            assertTrue(limiter.allows("a"));
        }
        assertFalse(limiter.allows("a"));
    }

    @Test
    void countsEachVisitorSeparately() {
        for (int i = 0; i < 4; i++) {
            limiter.allows("a");
        }
        assertTrue(limiter.allows("b"));
    }

    /** Counting per clock minute would allow twice the limit around the full minute. */
    @Test
    void looksAtTheLastSixtySeconds() {
        limiter.allows("a");
        wait(50);
        limiter.allows("a");
        limiter.allows("a");
        wait(9);
        assertFalse(limiter.allows("a"));
        wait(1);
        assertTrue(limiter.allows("a"));
        assertFalse(limiter.allows("a"));
    }

    /** Otherwise someone who keeps trying would be locked out for good. */
    @Test
    void doesNotCountRefusedRequests() {
        for (int i = 0; i < 100; i++) {
            limiter.allows("a");
        }
        wait(60);
        assertTrue(limiter.allows("a"));
    }

    @Test
    void forgetsVisitorsWhoLeft() {
        for (int i = 0; i < 1000; i++) {
            limiter.allows("visitor " + i);
        }
        assertEquals(1000, limiter.visitors());
        wait(60);
        limiter.allows("a");
        assertEquals(1, limiter.visitors());
    }
}
