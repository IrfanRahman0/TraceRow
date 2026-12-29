package missingrow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import missingrow.QueryResults.Row;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class QueryResultsTest {
    static SampleDatabase database;
    static Connection connection;

    @BeforeAll
    static void start() throws Exception {
        database = SampleDatabase.start();
        connection = database.connect();
    }

    @AfterAll
    static void stop() throws Exception {
        if (connection != null) {
            connection.close();
        }
        if (database != null) {
            database.close();
        }
    }

    static QueryResults results(String sql, String table, long id) throws SQLException {
        return QueryResults.of(connection, QueryParser.parseWritten(sql), table, id);
    }

    /** The cells PostgreSQL gives for the visitor's own text. */
    static List<List<String>> fromPostgres(Connection db, String sql) throws SQLException {
        try (var statement = db.createStatement(); var result = statement.executeQuery(sql)) {
            var rows = new ArrayList<List<String>>();
            while (result.next()) {
                var cells = new ArrayList<String>();
                for (int i = 1; i <= result.getMetaData().getColumnCount(); i++) {
                    cells.add(result.getString(i));
                }
                rows.add(cells);
            }
            return rows;
        }
    }

    @Test
    void showsWhatTheExampleReturns() throws Exception {
        var expected = new QueryResults(List.of("Customer name", "Driver name"),
                List.of(new Row(true, List.of("Alex", "Sam")), new Row(false, List.of("Kevin", "Sam"))), false);
        assertEquals(expected, results(ExplainerTest.EXAMPLE, "customers", 1));
    }

    @Test
    void marksNothingWhenTheRowIsMissing() throws Exception {
        assertTrue(results(ExplainerTest.EXAMPLE, "customers", 2).rows().stream().noneMatch(Row::picked));
    }

    @Test
    void namesColumnsInPlainWordsUnlessTheyWereRenamed() throws Exception {
        assertEquals(List.of("Order id", "Order customer id", "Order driver id", "Order status", "Who"),
                results("SELECT o.*, c.name AS who FROM orders o JOIN customers c ON c.id = o.customer_id",
                        "orders", 11).columns());
    }

    @Test
    void leavesAnEmptyValueEmpty() throws Exception {
        assertEquals(List.of(new Row(true, Arrays.asList("12", null))),
                results("SELECT id, driver_id FROM orders WHERE id = 12", "orders", 12).rows());
    }

    /** Every query lists rows in one possible order only, so the lists must be exactly equal. */
    @ParameterizedTest
    @ValueSource(strings = {
        "SELECT * FROM orders ORDER BY id",
        "SELECT * FROM drivers d JOIN orders o ON o.driver_id = d.id ORDER BY o.id DESC",
        "SELECT o.*, c.* FROM customers c JOIN orders o ON o.customer_id = c.id ORDER BY o.id",
        "SELECT driver_id, id FROM orders ORDER BY driver_id, id DESC",
        "SELECT driver_id, id FROM orders ORDER BY driver_id DESC, id",
        "SELECT driver_id, id FROM orders ORDER BY driver_id NULLS FIRST, id ASC",
        "SELECT driver_id, id FROM orders ORDER BY driver_id DESC NULLS LAST, id",
        "SELECT status AS id, orders.id AS nr FROM orders ORDER BY id DESC, nr",
        "SELECT name FROM customers WHERE name <> 'it''s' AND id >= 3 ORDER BY customers.name;"
    })
    void matchesPostgres(String sql) throws Exception {
        List<List<String>> actual = results(sql, tableOf(sql), 1)
                .rows().stream().map(Row::cells).toList();
        assertFalse(actual.isEmpty());
        assertEquals(fromPostgres(connection, sql), actual);
    }

    private static String tableOf(String sql) {
        return QueryParser.parse(sql).tables().get(0);
    }

    @Test
    void stopsAtOneHundredRows() throws Exception {
        try (var large = SampleDatabase.start(); var writable = large.connectWritable();
             var statement = writable.createStatement()) {
            var query = QueryParser.parseWritten("SELECT name FROM drivers");
            statement.execute("INSERT INTO drivers SELECT n, 'Driver ' || n FROM generate_series(2, 100) AS n");
            var exactly = QueryResults.of(writable, query, "drivers", 1);
            assertEquals(100, exactly.rows().size());
            assertFalse(exactly.more());

            statement.execute("INSERT INTO drivers VALUES (101, 'One more')");
            var tooMany = QueryResults.of(writable, query, "drivers", 1);
            assertEquals(100, tooMany.rows().size());
            assertTrue(tooMany.more());
        }
    }

    @Test
    void listsEachRowInTheResultsOnce() throws Exception {
        var example = QueryParser.parseWritten(ExplainerTest.EXAMPLE);
        assertEquals(List.of(1L, 7L), QueryResults.rowsInResults(connection, example, "customers"));
        assertEquals(List.of(11L, 18L), QueryResults.rowsInResults(connection, example, "orders"));
        assertEquals(List.of(1L), QueryResults.rowsInResults(connection, example, "drivers"));
    }
}
