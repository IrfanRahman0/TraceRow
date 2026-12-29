package missingrow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import missingrow.ParsedQuery.ColumnRef;
import missingrow.ParsedQuery.Filter;
import missingrow.ParsedQuery.Join;
import missingrow.QueryParser.UnsupportedQueryException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class QueryParserTest {
    static final ParsedQuery EXAMPLE = new ParsedQuery(
            List.of("customers", "orders", "drivers"),
            List.of(new Join(new ColumnRef("orders", "customer_id"), new ColumnRef("customers", "id")),
                    new Join(new ColumnRef("drivers", "id"), new ColumnRef("orders", "driver_id"))),
            List.of(new Filter(new ColumnRef("orders", "status"), "=", "PAID")));

    @Test
    void readsTheExampleQuery() {
        assertEquals(EXAMPLE, QueryParser.parse("""
                SELECT c.name, d.name
                FROM customers c
                JOIN orders o ON o.customer_id = c.id
                JOIN drivers d ON d.id = o.driver_id
                WHERE o.status = 'PAID';
                """));
    }

    @Test
    void acceptsAColumnWithoutItsTableWhenOnlyOneTableHasIt() {
        assertEquals(EXAMPLE, QueryParser.parse("""
                SELECT c.name, d.name
                FROM customers c
                JOIN orders o ON customer_id = c.id
                JOIN drivers d ON d.id = driver_id
                WHERE status = 'PAID'
                """));
    }

    @Test
    void acceptsUpperCaseNamesAndATrailingSemicolon() {
        assertEquals(EXAMPLE, QueryParser.parse("""
                select * FROM CUSTOMERS C
                INNER JOIN Orders AS O ON (O.CUSTOMER_ID = C.ID)
                JOIN DRIVERS ON DRIVERS.ID = O.DRIVER_ID
                WHERE (O.STATUS = 'PAID');
                """));
    }

    @Test
    void readsSeveralFiltersInOrder() {
        var query = QueryParser.parse("SELECT id FROM orders WHERE id >= 11 AND status <> 'it''s late' AND driver_id < 5");
        assertEquals(List.of(
                new Filter(new ColumnRef("orders", "id"), ">=", 11L),
                new Filter(new ColumnRef("orders", "status"), "<>", "it's late"),
                new Filter(new ColumnRef("orders", "driver_id"), "<", 5L)), query.filters());
    }

    /** Sorting changes the order of the results, never which rows are in them. */
    @ParameterizedTest
    @ValueSource(strings = {
        "ORDER BY c.name",
        "ORDER BY c.name DESC, o.id ASC NULLS LAST",
        "ORDER BY status",
        "ORDER BY customer",
        "ORDER BY o.driver_id NULLS FIRST;"
    })
    void acceptsOrderByAndIgnoresIt(String orderBy) {
        assertEquals(EXAMPLE, QueryParser.parse("""
                SELECT c.name AS customer, d.name
                FROM customers c
                JOIN orders o ON o.customer_id = c.id
                JOIN drivers d ON d.id = o.driver_id
                WHERE o.status = 'PAID'
                """ + orderBy));
    }

    /** The star stands for the columns of customers, so "id" can only mean the customer's id. */
    @Test
    void sortsByAColumnFromAStar() {
        var query = QueryParser.parse(
                "SELECT c.* FROM customers c JOIN orders o ON o.customer_id = c.id ORDER BY id");
        assertEquals(List.of("customers", "orders"), query.tables());
    }

    /** Without a limit, thousands of brackets keep the parser busy for many seconds. */
    @Test
    void refusesTooManyBracketsQuickly() {
        String sql = "SELECT id FROM orders WHERE " + "(".repeat(2000) + "id = 1" + ")".repeat(2000);
        var error = assertTimeoutPreemptively(Duration.ofSeconds(2),
                () -> assertThrows(UnsupportedQueryException.class, () -> QueryParser.parse(sql)));
        assertTrue(error.getMessage().contains("brackets"), error.getMessage());
        assertEquals(1, QueryParser.parse("SELECT id FROM orders WHERE (((id = 1)))").filters().size());
    }

    @Test
    void readsIsNullAndIsNotNull() {
        var query = QueryParser.parse("SELECT id FROM orders WHERE driver_id IS NULL AND (status IS NOT NULL)");
        assertEquals(List.of(
                new Filter(new ColumnRef("orders", "driver_id"), "IS NULL", null),
                new Filter(new ColumnRef("orders", "status"), "IS NOT NULL", null)), query.filters());
    }

    @Test
    void readsBothWaysToWriteNotEqualAsTheSame() {
        assertEquals(QueryParser.parse("SELECT id FROM orders WHERE id <> 1"),
                QueryParser.parse("SELECT id FROM orders WHERE id != 1"));
    }

    /** JSqlParser treats blank lines as the end of a query. PostgreSQL does not. */
    @Test
    void acceptsBlankLinesInsideTheQuery() {
        var query = QueryParser.parse("SELECT name\n\n\n\nFROM customers\n\n\n\nWHERE name = 'a\n\n\n\nb'");
        assertEquals(List.of(new Filter(new ColumnRef("customers", "name"), "=", "a\n\n\n\nb")), query.filters());
    }

    /** An apostrophe in a comment or a quoted name must not be mistaken for the start of a value. */
    @ParameterizedTest
    @ValueSource(strings = {
        "SELECT name FROM customers -- don't\nWHERE name = 'a\n\nb'",
        "SELECT name FROM customers /* it's */ WHERE name = 'a\n\nb'",
        "SELECT name -- don't\n\n\n\nFROM customers\n\n\nWHERE name = 'a\n\nb'",
        "SELECT name FROM customers WHERE name = 'a\n\nb' -- it's /* fine"
    })
    void keepsValuesExactlyAsWritten(String sql) {
        assertEquals(List.of(new Filter(new ColumnRef("customers", "name"), "=", "a\n\nb")),
                QueryParser.parse(sql).filters());
    }

    /** JSqlParser silently drops everything after some typing mistakes, including the WHERE. */
    @ParameterizedTest
    @ValueSource(strings = {
        "SELECT name FROM customers /* WHERE id = 1",
        "SELECT name FROM customers /* a /* b */ WHERE id = 1",
        "SELECT name FROM customers // WHERE id = 1",
        "SELECT name FROM customers WHERE id = 1 // AND name = 'x'",
        "SELECT name FROM customers \" WHERE id = 1",
        "SELECT name FROM customers ' WHERE id = 1",
        "SELECT name FROM customers ` WHERE id = 1",
        "SELECT name FROM customers $$ WHERE id = 1",
        "SELECT name FROM customers \u0001 WHERE id = 1",
        "SELECT name FROM customers \"\n\" WHERE id = 1",
        "SELECT name FROM customers WHERE name = 'a\u0000b'"
    })
    void neverDropsPartOfTheQuery(String sql) {
        assertThrows(UnsupportedQueryException.class, () -> QueryParser.parse(sql));
    }

    /** Turning thousands of nested sums back into text needs more memory than a thread has. */
    @Test
    void refusesALongSumWithoutCrashing() throws Exception {
        for (String sql : List.of("SELECT 1" + "*1".repeat(2400) + " FROM orders",
                "SELECT id FROM orders WHERE id = 1" + "*1".repeat(2400))) {
            var problem = new AtomicReference<Throwable>();
            // A small thread, so that it runs out every time and not only on a slow day.
            var thread = new Thread(null, () -> QueryParser.parse(sql), "small", 200_000);
            thread.setUncaughtExceptionHandler((which, thrown) -> problem.set(thrown));
            thread.start();
            thread.join();
            assertInstanceOf(QueryParser.UnsupportedQueryException.class, problem.get());
        }
    }

    /** PostgreSQL refuses these, so an answer about their results would be made up. */
    @ParameterizedTest
    @ValueSource(strings = {
        "SELECT order.id FROM orders order",
        "SELECT name FROM customers user",
        "SELECT name FROM customers AS end",
        "SELECT id AS n'PAID' FROM orders",
        "SELECT name FROM customers 'c'",
        "SELECT c.name FROM customers c JOIN orders 'o' ON customer_id = c.id",
        "SELECT name FROM customers \"\"",
        "SELECT name FROM customers WHERE \"customers.id\" = 1",
        "SELECT name FROM customers 1c",
        "SELECT * AS x FROM customers",
        "SELECT customers.* AS x FROM customers",
        "SELECT id AS x(a) FROM customers",
        "SELECT id 'x' FROM customers",
        "SEL name FROM customers",
        "SELECT name FROM customers\n/\n",
        "SELECT name FROM customers WHERE id = 1\ngo\n",
        "SELECT name FROM customers ORDER BY name NULLS",
        "SELECT name FROM customers WHERE id < = 1",
        "SELECT name FROM customers WHERE id =< 1",
        "SELECT name FROM customers \u00c9 WHERE \u00e9.id = 1"
    })
    void refusesSqlThatPostgresRefuses(String sql) {
        assertThrows(UnsupportedQueryException.class, () -> QueryParser.parse(sql));
    }

    @Test
    void acceptsAReservedWordInDoubleQuotes() {
        assertEquals(List.of("orders"), QueryParser.parse("SELECT \"select\".id FROM orders \"select\"").tables());
    }

    @Test
    void doesNotClaimThatAPublicTableIsMissing() {
        var error = assertThrows(UnsupportedQueryException.class,
                () -> QueryParser.parse("SELECT name FROM public.customers"));
        assertEquals("Write the table name on its own, without anything in front: \"public.customers\"", error.getMessage());
    }

    @Test
    void rejectsAVeryLongQueryInsteadOfCrashing() {
        var error = assertThrows(UnsupportedQueryException.class,
                () -> QueryParser.parse("SELECT name FROM customers WHERE id = 1" + " AND id = 1".repeat(5000)));
        assertEquals("The query is too long. The limit is 5000 characters.", error.getMessage());
    }

    @Test
    void saysExactlyWhatIsNotSupported() {
        var error = assertThrows(UnsupportedQueryException.class,
                () -> QueryParser.parse("SELECT name FROM customers WHERE id = 1 OR id = 2"));
        assertEquals("This tool does not support OR yet.", error.getMessage());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            SELECT c.name FROM customers c JOIN orders o ON o.customer_id = c.id OR o.id = c.id | support OR
            SELECT name FROM customers WHERE (id = 1 OR id = 2) AND name = 'Alex'               | support OR
            SELECT x.name FROM (SELECT name FROM customers) x                                   | subqueries
            SELECT name FROM customers WHERE id IN (SELECT customer_id FROM orders)             | subqueries
            SELECT name FROM customers WHERE id = (SELECT customer_id FROM orders)              | subqueries
            SELECT c.name FROM customers c LEFT JOIN orders o ON o.customer_id = c.id           | LEFT JOIN
            SELECT c.name FROM customers c RIGHT JOIN orders o ON o.customer_id = c.id          | RIGHT JOIN
            SELECT c.name FROM customers c FULL JOIN orders o ON o.customer_id = c.id           | FULL JOIN
            SELECT status FROM orders GROUP BY status                                           | GROUP BY
            SELECT COUNT(*) FROM customers                                                      | functions
            SELECT upper(name) FROM customers                                                   | functions
            SELECT name FROM customers LIMIT 1                                                  | LIMIT
            SELECT name FROM customers OFFSET 1                                                 | OFFSET
            SELECT c.*, o.id FROM customers c JOIN orders o ON o.customer_id = c.id ORDER BY id | ORDER BY
            SELECT *, id AS name FROM customers ORDER BY name                                   | ORDER BY
            SELECT name AS desc FROM customers ORDER BY desc                                    | reserved word
            SELECT name FROM customers ORDER BY age                                             | "age"
            SELECT name FROM customers ORDER BY 1                                               | ORDER BY
            SELECT name FROM customers ORDER BY upper(name)                                     | ORDER BY
            SELECT name FROM customers ORDER BY name LIMIT 1                                    | LIMIT
            SELECT id, name AS id FROM customers ORDER BY id                                    | ORDER BY
            SELECT DISTINCT name FROM customers                                                 | DISTINCT
            SELECT a.name FROM customers a JOIN customers b ON a.id = b.id                      | same table twice
            SELECT c.name FROM customers c, orders o WHERE o.status = 'PAID'                    | JOIN ... ON
            SELECT c.name FROM customers c CROSS JOIN orders o                                  | JOIN ... ON
            SELECT c.name FROM customers c JOIN orders o USING (id)                             | JOIN ... ON
            SELECT c.name FROM customers c JOIN orders o ON o.customer_id = c.id JOIN drivers d ON o.customer_id = c.id | not connected
            SELECT c.name FROM customers c JOIN orders o ON o.status = 'PAID'                   | two columns
            SELECT c.name FROM customers c JOIN orders o ON o.customer_id > c.id                | two columns
            SELECT c.name FROM customers c JOIN orders o ON o.id = o.customer_id                | two different tables
            SELECT c.name FROM customers c JOIN orders o ON o.status = c.id                     | text with a number
            SELECT c.name FROM customers c JOIN orders o ON o.driver_id = d.id JOIN drivers d ON d.id = o.driver_id | "d"
            SELECT name FROM users                                                              | "users"
            SELECT name FROM private.customers                                                  | "private.customers"
            SELECT c.age FROM customers c                                                       | "age"
            SELECT name FROM customers WHERE age = 3                                            | "age"
            SELECT customers.name FROM customers c                                              | "customers"
            SELECT c.name FROM customers c JOIN orders c ON c.id = c.id                         | "c"
            SELECT c.name FROM customers c JOIN orders o ON o.customer_id = c.id WHERE id = 1   | more than one table
            SELECT o.id FROM orders o WHERE o.status = 5                                        | status holds text
            SELECT o.id FROM orders o WHERE o.id = 'x'                                          | id holds numbers
            SELECT o.id FROM orders o WHERE o.id = 99999999999999999999                         | too large
            SELECT o.id FROM orders o WHERE (o.driver_id = 1) IS NULL                           | compare a column with a value
            SELECT o.id FROM orders o WHERE o.driver_id IS TRUE                                 | compare a column with a value
            SELECT o.id FROM orders o WHERE o.id = 11 && o.status = 'PAID'                      | support &&
            SELECT o.id FROM orders o WHERE o.id = o.customer_id                                | compare a column with a value
            SELECT o.id FROM orders o WHERE NOT o.id = 1                                        | compare a column with a value
            SELECT o.id FROM orders o WHERE o.driver_id = NULL                                  | compare a column with a value
            DELETE FROM orders                                                                  | one SELECT
            SELECT name FROM customers; DROP TABLE customers                                    | one SELECT
            SELECT name FROM customers UNION SELECT name FROM drivers                           | one SELECT
            SELEC name                                                                          | could not read
            ``                                                                                  | could not read
            """)
    void rejectsUnsupportedQueries(String sql, String expected) {
        var error = assertThrows(UnsupportedQueryException.class, () -> QueryParser.parse(sql));
        assertTrue(error.getMessage().contains(expected), error.getMessage());
    }

    /** PostgreSQL cannot return thousands of columns. */
    @Test
    void refusesTooManyColumns() {
        QueryParser.parse("SELECT " + "name, ".repeat(99) + "name FROM customers");
        for (String columns : List.of("name, ".repeat(100) + "name", "*, ".repeat(1600) + "*")) {
            var error = assertThrows(UnsupportedQueryException.class,
                    () -> QueryParser.parse("SELECT " + columns + " FROM customers"));
            assertEquals("The query shows too many columns. The limit is 100.", error.getMessage());
        }
    }

    /** SQL features the parser has no specific message for must still be refused. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            WITH x AS (SELECT 1) SELECT name FROM customers
            SELECT name FROM customers FOR UPDATE
            SELECT name FROM customers TABLESAMPLE SYSTEM (1)
            SELECT name INTO copied FROM customers
            SELECT name FROM customers HAVING name = 'Alex'
            SELECT name FROM customers FETCH FIRST 1 ROWS ONLY
            SELECT name FROM ONLY customers
            SELECT x.id FROM customers AS x(id, name)
            SELECT c.name FROM customers c NATURAL JOIN orders o
            SELECT TOP 1 name FROM customers
            """)
    void neverIgnoresSqlItDoesNotKnow(String sql) {
        assertThrows(UnsupportedQueryException.class, () -> QueryParser.parse(sql));
    }
}
