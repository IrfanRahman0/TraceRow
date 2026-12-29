package missingrow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import missingrow.Connections.BusyException;
import missingrow.Connections.TooSlowException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ConnectionsTest {
    static SampleDatabase database;

    @BeforeAll
    static void start() throws Exception {
        database = SampleDatabase.start();
    }

    @AfterAll
    static void stop() throws Exception {
        if (database != null) {
            database.close();
        }
    }

    static int sleep(Connection db, double seconds) throws SQLException {
        try (var statement = db.createStatement()) {
            statement.execute("SELECT pg_sleep(" + seconds + ")");
            return 1;
        }
    }

    @Test
    void refusesWhenEveryConnectionStaysInUse() throws Exception {
        var connections = new Connections(database, 2, Duration.ofMillis(200));
        var inUse = new CountDownLatch(2);
        var done = new CountDownLatch(1);
        try (var visitors = Executors.newFixedThreadPool(2)) {
            for (int i = 0; i < 2; i++) {
                visitors.submit(() -> connections.use(db -> {
                    inUse.countDown();
                    try {
                        return done.await(20, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                }));
            }
            inUse.await();
            try {
                assertThrows(BusyException.class, () -> connections.use(db -> 1));
            } finally {
                done.countDown();
            }
        }
        assertEquals("free", connections.use(db -> "free"));
    }

    @Test
    void aFailedQuestionGivesItsPlaceBack() throws Exception {
        var connections = new Connections(database, 1, Duration.ofMillis(200));
        assertThrows(IllegalStateException.class, () -> connections.use(db -> {
            throw new IllegalStateException("test");
        }));
        assertThrows(TooSlowException.class, () -> connections.use(db -> sleep(db, 4)));
        assertEquals("free", connections.use(db -> "free"));
    }

    /** Each part is quick enough, but together they take longer than the five seconds for one question. */
    @Test
    void stopsAQuestionThatIsSlowInTotal() {
        var connections = new Connections(database, 1, Duration.ofMillis(200));
        assertTimeoutPreemptively(Duration.ofSeconds(8), () -> assertThrows(TooSlowException.class,
                () -> connections.use(db -> {
                    for (int i = 0; i < 10; i++) {
                        sleep(db, 1.5);
                    }
                    return 1;
                })));
    }

    /** PostgreSQL then closes the connection, and Java only notices at the next step. */
    @Test
    void stopsAQuestionThatRunsOutOfTimeBetweenTwoSteps() {
        var connections = new Connections(database, 1, Duration.ofMillis(200));
        assertThrows(TooSlowException.class, () -> connections.use(db -> {
            sleep(db, 0);
            try {
                Thread.sleep(5600);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return sleep(db, 0);
        }));
    }

    @Test
    void aLostConnectionIsNotCalledSlow() {
        var connections = new Connections(database, 1, Duration.ofMillis(200));
        assertThrows(SQLException.class, () -> connections.use(db -> {
            throw new SQLException("test", "08006");
        }));
    }
}
