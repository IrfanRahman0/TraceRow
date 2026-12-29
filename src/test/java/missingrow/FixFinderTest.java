package missingrow;

import static missingrow.SuggestedFix.Change.CHANGED;
import static missingrow.SuggestedFix.Change.REMOVED;
import static missingrow.SuggestedFix.Change.SAME;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import missingrow.QueryResults.Row;
import missingrow.SuggestedFix.Line;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class FixFinderTest {
    static final String WITH_ORDERS = "SELECT c.name, o.id FROM customers c JOIN orders o ON o.customer_id = c.id";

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

    static SuggestedFix fix(String sql, String table, long id) throws SQLException {
        return FixFinder.find(connection, QueryParser.parseWritten(sql), table, id);
    }

    static void assertFix(String summary, int otherNewRows, SuggestedFix actual) {
        assertNotNull(actual);
        assertEquals(summary, actual.summary());
        assertEquals(otherNewRows, actual.otherNewRows());
    }

    @Test
    void keepsMariaWithoutADriver() throws Exception {
        SuggestedFix fix = fix(ExplainerTest.EXAMPLE, "customers", 2);
        assertFix("Keep rows that have no matching driver.", 2, fix);
        assertEquals(List.of(
                new Line("SELECT c.name, d.name", SAME),
                new Line("FROM customers c", SAME),
                new Line("JOIN orders o ON o.customer_id = c.id", SAME),
                new Line("LEFT JOIN drivers d ON d.id = o.driver_id", CHANGED),
                new Line("WHERE o.status = 'PAID'", SAME)), fix.lines());
        assertEquals("""
                SELECT c.name, d.name
                FROM customers c
                JOIN orders o ON o.customer_id = c.id
                LEFT JOIN drivers d ON d.id = o.driver_id
                WHERE o.status = 'PAID'""", fix.query());
        assertEquals(List.of("Alex", "Maria", "Lee", "Kevin", "Kevin"),
                fix.results().rows().stream().map(row -> row.cells().get(0)).toList());
        assertEquals(List.of(false, true, false, false, false), fix.results().rows().stream().map(Row::picked).toList());
        assertEquals(List.of(1L, 2L, 5L, 7L), fix.rowsInResults());
    }

    @Test
    void combinesTwoChangesWhenOneIsNotEnough() throws Exception {
        SuggestedFix fix = fix(ExplainerTest.EXAMPLE, "customers", 6);
        assertFix("Keep rows that have no matching driver and stop filtering on the order's status.", 5, fix);
        assertEquals(new Line("WHERE o.status = 'PAID'", REMOVED), fix.lines().get(4));
        assertEquals("""
                SELECT c.name, d.name
                FROM customers c
                JOIN orders o ON o.customer_id = c.id
                LEFT JOIN drivers d ON d.id = o.driver_id""", fix.query());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', nullValues = "none", textBlock = """
            none                       | 3 | 0 | Keep rows that have no matching order.
            WHERE o.status = 'UNPAID'  | 1 | 4 | Stop filtering on the order's status.
            WHERE o.driver_id IS NULL  | 4 | 3 | Stop filtering on the order's driver.
            WHERE o.id > 13            | 2 | 2 | Stop filtering on the order's id.
            """)
    void fixesTheOtherExamples(String where, long customer, int otherNewRows, String summary) throws Exception {
        assertFix(summary, otherNewRows, fix(WITH_ORDERS + (where == null ? "" : " " + where), "customers", customer));
    }

    /** Nina has no order, so a filter on the order would remove her again. */
    @Test
    void removesAFilterThatWouldUndoALeftJoin() throws Exception {
        assertFix("Keep rows that have no matching order and stop filtering on the order's status.", 3,
                fix(WITH_ORDERS + " WHERE o.status = 'PAID'", "customers", 3));
    }

    @Test
    void listsThreeChangesInOneSentence() throws Exception {
        assertEquals("Keep rows that have no matching order, keep rows that have no matching driver"
                + " and stop filtering on the order's status.", fix(ExplainerTest.EXAMPLE, "customers", 3).summary());
    }

    @Test
    void theNextFilterStartsWithWhereWhenTheFirstIsRemoved() throws Exception {
        SuggestedFix fix = fix("SELECT id FROM orders WHERE status = 'PAID' AND id > 1 AND driver_id = 1 ORDER BY id;",
                "orders", 13);
        assertEquals(List.of(new Line("SELECT id", SAME), new Line("FROM orders", SAME),
                new Line("WHERE status = 'PAID'", REMOVED), new Line("WHERE id > 1", SAME),
                new Line("AND driver_id = 1", SAME), new Line("ORDER BY id", SAME)), fix.lines());
        assertEquals("SELECT id\nFROM orders\nWHERE id > 1\nAND driver_id = 1\nORDER BY id", fix.query());
    }

    @Test
    void saysWhichFilterWhenAColumnKeepsAnother() throws Exception {
        assertEquals("Stop filtering on the order's id (id > 13).",
                fix("SELECT id FROM orders WHERE id > 13 AND id < 17", "orders", 12).summary());
    }

    @Test
    void removesAFilterEverywhereItIsWritten() throws Exception {
        SuggestedFix fix = fix("SELECT id FROM orders WHERE status != 'PAID' AND status <> 'PAID'", "orders", 12);
        assertEquals("Stop filtering on the order's status.", fix.summary());
        assertEquals("SELECT id\nFROM orders", fix.query());
    }

    /** The visitor's own words are kept, but comments and odd spacing are not. */
    @Test
    void writesTheQueryNeatly() throws Exception {
        SuggestedFix fix = fix("""
                select "c".name   AS on, d.* -- don't
                from customers AS "c" INNER JOIN /* x */ orders ON ((customer_id=c.id))

                JOIN drivers d ON (d.id = /* */ driver_id)
                """
                + "WHERE ((c.name <> 'it''s  -- me') AND (status = 'x'))", "customers", 1);
        assertEquals("""
                select "c".name AS on, d.*
                from customers AS "c"
                JOIN orders ON ((customer_id=c.id))
                JOIN drivers d ON (d.id = driver_id)
                WHERE c.name <> 'it''s  -- me'""", fix.query());
        assertEquals(List.of(List.of("Alex", "1", "Sam"), List.of("Omar", "1", "Sam"), List.of("Lee", "1", "Sam"),
                List.of("Kevin", "1", "Sam")), QueryResultsTest.fromPostgres(connection, fix.query() + " ORDER BY c.id"));
    }

    /** An order that is not linked to Nina can never show her, whatever is changed. */
    @Test
    void suggestsNothingWhenNoChangeWorks() throws Exception {
        assertNull(fix("SELECT c.name FROM orders o JOIN customers c ON c.id = o.customer_id", "customers", 3));
    }

    /** Sixty filters can be combined in more ways than could ever be tried. */
    @Test
    void givesUpAfterOneHundredTries() throws Exception {
        String filters = IntStream.range(0, 60).mapToObj(i -> "o.id <> " + (200 + i)).collect(Collectors.joining(" AND "));
        String sql = "SELECT c.name FROM orders o JOIN customers c ON c.id = o.customer_id WHERE " + filters;
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> assertNull(fix(sql, "customers", 3)));

        assertNotNull(fix(manyFilters(99), "orders", 11));
        assertNull(fix(manyFilters(100), "orders", 11));
    }

    /** 120 filters. Only the one after this many others removes order 11. */
    private static String manyFilters(int before) {
        return "SELECT id FROM orders WHERE " + IntStream.range(0, 120)
                .mapToObj(i -> i == before ? "id <> 11" : "id <> " + (200 + i)).collect(Collectors.joining(" AND "));
    }

    @Test
    void neverListsAnIdForARowThatWasNotFound() throws Exception {
        assertEquals(List.of(11L, 12L, 13L, 14L, 15L, 16L, 17L, 18L),
                fix(WITH_ORDERS, "customers", 3).results().rows().stream().map(row -> row.cells().get(1))
                        .filter(id -> id != null).map(Long::valueOf).toList());
        var changed = QueryParser.parseWritten(WITH_ORDERS).changed(Set.of("orders"), Set.of());
        assertEquals(List.of(11L, 12L, 13L, 14L, 15L, 16L, 17L, 18L),
                QueryResults.rowsInResults(connection, changed, "orders"));
    }
}
