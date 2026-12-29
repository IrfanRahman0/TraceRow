package missingrow;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** Gives each question its own database connection, and never opens too many at once. */
final class Connections {
    interface Work<T> {
        T with(Connection db) throws SQLException;
    }

    /** Every connection stayed in use for as long as a visitor should wait. */
    static final class BusyException extends RuntimeException {}

    /** PostgreSQL stopped the question because it took too long. */
    static final class TooSlowException extends RuntimeException {}

    /** PostgreSQL's codes for a query, and for a whole question, that took too long. */
    private static final Set<String> TOO_SLOW = Set.of("57014", "25P04");

    /** How long SampleDatabase lets one question take. */
    private static final Duration LONGEST_QUESTION = Duration.ofSeconds(5);

    private final SampleDatabase database;
    private final Semaphore places;
    private final Duration longestWait;

    /** @param most how many connections may be open at once */
    Connections(SampleDatabase database, int most, Duration longestWait) {
        this.database = database;
        this.places = new Semaphore(most, true);
        this.longestWait = longestWait;
    }

    <T> T use(Work<T> work) throws SQLException {
        try {
            if (!places.tryAcquire(longestWait.toMillis(), TimeUnit.MILLISECONDS)) {
                throw new BusyException();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusyException();
        }
        // shortcut: a new connection takes about 30 ms, reuse them if the website gets many visitors
        long start = System.nanoTime();
        try (var db = database.connect()) {
            db.setAutoCommit(false); // makes the question one transaction, which PostgreSQL limits to five seconds
            return work.with(db);
        } catch (SQLException e) {
            // When time runs out between two steps, Java may only notice that the connection is gone (codes 08...).
            boolean lost = e.getSQLState() != null && e.getSQLState().startsWith("08");
            boolean outOfTime = System.nanoTime() - start >= LONGEST_QUESTION.toNanos();
            if (TOO_SLOW.contains(e.getSQLState()) || lost && outOfTime) {
                throw new TooSlowException();
            }
            throw e;
        } finally {
            places.release();
        }
    }
}
