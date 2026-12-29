package missingrow;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/** Allows each visitor a number of requests in any 60 seconds. */
final class RateLimiter {
    private static final long MINUTE = Duration.ofMinutes(1).toNanos();

    private final int limit;
    private final LongSupplier clock;

    /** When each visitor's recent requests were allowed, oldest first. */
    private final Map<String, Deque<Long>> recent = new HashMap<>();
    private long lastCleanUp;

    /** @param clock the time in nanoseconds, normally System::nanoTime */
    RateLimiter(int limit, LongSupplier clock) {
        this.limit = limit;
        this.clock = clock;
        this.lastCleanUp = clock.getAsLong();
    }

    synchronized boolean allows(String visitor) {
        long now = clock.getAsLong();
        if (now - lastCleanUp >= MINUTE) {
            recent.values().removeIf(times -> now - times.getLast() >= MINUTE);
            lastCleanUp = now;
        }
        var times = recent.computeIfAbsent(visitor, name -> new ArrayDeque<>());
        while (!times.isEmpty() && now - times.getFirst() >= MINUTE) {
            times.removeFirst();
        }
        if (times.size() >= limit) {
            return false;
        }
        times.addLast(now);
        return true;
    }

    synchronized int visitors() {
        return recent.size();
    }
}
