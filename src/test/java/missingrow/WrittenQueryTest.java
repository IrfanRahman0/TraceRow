package missingrow;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.sql.Connection;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Checks that each cause points at the right part of the text the visitor wrote. */
class WrittenQueryTest {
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

    /** The highlighted pieces of text for each cause. */
    static List<List<String>> highlighted(String sql, String table, long id) throws Exception {
        var written = QueryParser.parseWritten(sql);
        return Explainer.explain(connection, sql, table, id).causes().stream()
                .map(cause -> written.highlights(cause).stream()
                        .map(place -> sql.substring(place.start(), place.end())).toList())
                .toList();
    }

    @Test
    void highlightsTheJoinThatFoundNothing() throws Exception {
        assertEquals(List.of(List.of("d.id = o.driver_id")), highlighted(ExplainerTest.EXAMPLE, "customers", 2));
    }

    @Test
    void highlightsEachCauseSeparately() throws Exception {
        assertEquals(List.of(List.of("d.id = o.driver_id"), List.of("o.status = 'PAID'")),
                highlighted(ExplainerTest.EXAMPLE, "customers", 6));
    }

    /** Brackets, comments, blank lines and a column called "where" must not move a highlight. */
    @Test
    void findsConditionsInUntidyText() throws Exception {
        String sql = """
                select c.name AS "where", d.name AS "and" -- where o.status = 'PAID' and
                FROM customers c

                INNER JOIN orders o ON ((O.customer_id=c.id))
                /* on */ JOIN drivers d ON (d.id
                    = o.driver_id)
                WHERE ( (o.id > 0 ) and (o.Status /* and */ = 'PAID') )ORDER BY c.name;
                """;
        assertEquals(List.of(List.of("d.id\n    = o.driver_id"), List.of("o.Status /* and */ = 'PAID'")),
                highlighted(sql, "customers", 6));
        assertEquals(List.of(List.of("O.customer_id=c.id")), highlighted(sql, "customers", 3));
    }

    /** The place is counted in characters of the text, including an emoji, which counts as two. */
    @Test
    void countsCharactersTheWayABrowserDoes() throws Exception {
        String sql = "SELECT name /* \uD83D\uDE00 */ FROM customers WHERE name = 'Zo\u00eb' AND name <> '\uD83D\uDE00'";
        assertEquals(List.of(List.of("name = 'Zo\u00eb'")), highlighted(sql, "customers", 1));
    }

    @Test
    void doesNotMistakeTextInQuotesForTheEndOfACondition() throws Exception {
        assertEquals(List.of(List.of("name = 'a AND b ORDER BY c'")),
                highlighted("SELECT name FROM customers WHERE id > 0 AND name = 'a AND b ORDER BY c'", "customers", 1));
    }

    @Test
    void highlightsAConditionEveryTimeItIsWritten() throws Exception {
        String sql = "SELECT id FROM orders WHERE status != 'PAID' AND id > 0 AND status <> 'PAID'";
        assertEquals(List.of(List.of("status != 'PAID'", "status <> 'PAID'")), highlighted(sql, "orders", 11));
    }

    @Test
    void highlightsEveryJoinThatFailedTogether() throws Exception {
        String sql = "SELECT c.name FROM customers c JOIN orders o ON o.customer_id = c.id"
                + " JOIN drivers d ON d.id = o.driver_id AND d.id = c.id";
        assertEquals(List.of(List.of("d.id = o.driver_id", "d.id = c.id")), highlighted(sql, "customers", 4));
    }

    /** SQL allows these words as a column's new name, so they do not always start or end a condition. */
    @Test
    void doesNotMistakeAColumnCalledOnForAJoin() throws Exception {
        assertEquals(List.of(List.of("name = 'Maria'")),
                highlighted("SELECT name AS on, id AS order FROM customers WHERE name = 'Maria'", "customers", 1));
    }

    @Test
    void highlightsIsNull() throws Exception {
        assertEquals(List.of(List.of("driver_id IS  NULL")),
                highlighted("SELECT id FROM orders WHERE driver_id IS  NULL ORDER BY id", "orders", 11));
    }
}
