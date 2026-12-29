package missingrow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.TreeSet;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SampleDatabaseTest {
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

    @Test
    void loadsTheSampleData() throws Exception {
        try (var connection = database.connect();
             var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT name FROM customers WHERE id = 2")) {
            assertTrue(rows.next());
            assertEquals("Maria", rows.getString("name"));
        }
    }

    @Test
    void closingStopsTheDatabase() throws Exception {
        var other = SampleDatabase.start();
        other.connect().close();
        other.close();
        assertThrows(SQLException.class, other::connect);
    }

    /** The Dockerfile prepares the database once, so that the website starts faster later. */
    @Test
    void usesAPreparedDatabaseAgain(@TempDir Path folder) throws Exception {
        SampleDatabase.start(folder).close();
        var created = Files.getLastModifiedTime(folder.resolve("data/PG_VERSION"));
        try (var again = SampleDatabase.start(folder);
             var connection = again.connect();
             var statement = connection.createStatement()) {
            assertEquals(created, Files.getLastModifiedTime(folder.resolve("data/PG_VERSION")));
            try (var rows = statement.executeQuery("SELECT count(*) FROM customers")) {
                rows.next();
                assertEquals(7, rows.getInt(1));
            }
            assertThrows(SQLException.class, () -> statement.execute("DELETE FROM orders"));
        }
    }

    /** The query reader keeps its own copy of this list, so check it against the real one. */
    @Test
    void reservedWordsMatchPostgres() throws Exception {
        var words = new TreeSet<String>();
        try (var connection = database.connect();
             var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT word FROM pg_get_keywords() WHERE catcode IN ('R', 'T')")) {
            while (rows.next()) {
                words.add(rows.getString("word"));
            }
        }
        assertEquals(words, new TreeSet<>(QueryParser.RESERVED_WORDS));
    }

    /** Text must sort the same way on every computer, or name > 'alex' would depend on where it runs. */
    @Test
    void sortsTextTheSameEverywhere() throws Exception {
        try (var connection = database.connect();
             var statement = connection.createStatement();
             var row = statement.executeQuery("SELECT datcollate, pg_encoding_to_char(encoding), 'Alex' > 'alex' "
                     + "FROM pg_database WHERE datname = current_database()")) {
            assertTrue(row.next());
            assertEquals("C, UTF8, false", row.getString(1) + ", " + row.getString(2) + ", " + row.getBoolean(3));
        }
    }

    /** The README and the examples rely on these people. */
    @Test
    void hasEveryoneTheExamplesNeed() throws Exception {
        try (var connection = database.connect();
             var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT string_agg(name, ', ' ORDER BY id) FROM customers")) {
            assertTrue(rows.next());
            assertEquals("Alex, Maria, Nina, Omar, Lee, John, Kevin", rows.getString(1));
        }
    }

    @Test
    void normalConnectionCannotChangeData() throws Exception {
        try (var connection = database.connect();
             var statement = connection.createStatement()) {
            var error = assertThrows(SQLException.class,
                    () -> statement.executeUpdate("INSERT INTO drivers VALUES (9, 'Test')"));
            // 25006 is PostgreSQL's code for "this connection is read-only".
            assertEquals("25006", error.getSQLState());
        }
    }

    /** Even with read-only mode switched off, this user has no permission to change or read anything else. */
    @ParameterizedTest
    @ValueSource(strings = {
        "INSERT INTO drivers VALUES (9, 'Test')",
        "UPDATE customers SET name = 'Test'",
        "DELETE FROM orders",
        "TRUNCATE orders",
        "DROP TABLE orders",
        "ALTER TABLE orders ADD COLUMN test INT",
        "CREATE TABLE test (id INT)",
        "CREATE TEMPORARY TABLE test (id INT)",
        "CREATE SCHEMA test",
        "SELECT * FROM private_notes",
        "SELECT * FROM pg_authid",
        "SELECT pg_read_file('postgresql.conf')",
        "COPY customers TO PROGRAM 'cat'",
        "SET ROLE postgres"
    })
    void normalUserMayOnlyReadTheSampleTables(String sql) throws Exception {
        try (var writable = database.connectWritable(); var statement = writable.createStatement()) {
            statement.execute("CREATE TABLE IF NOT EXISTS private_notes (note TEXT)");
        }
        try (var connection = database.connect(); var statement = connection.createStatement()) {
            statement.execute("SET default_transaction_read_only = off");
            var error = assertThrows(SQLException.class, () -> statement.execute(sql));
            // 42501 is PostgreSQL's code for "no permission".
            assertEquals("42501", error.getSQLState(), error.getMessage());
        }
    }

    @Test
    void stopsASlowQueryAfterTwoSeconds() throws Exception {
        try (var connection = database.connect(); var statement = connection.createStatement()) {
            var error = assertThrows(SQLException.class, () -> statement.execute("SELECT pg_sleep(4)"));
            assertEquals("57014", error.getSQLState(), error.getMessage()); // the query was cancelled
        }
    }
}
