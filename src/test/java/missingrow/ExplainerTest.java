package missingrow;

import static missingrow.Explanation.Reason.FILTER_EMPTY;
import static missingrow.Explanation.Reason.FILTER_FAILED;
import static missingrow.Explanation.Reason.LINK_EMPTY;
import static missingrow.Explanation.Reason.NO_MATCH;
import static missingrow.Explanation.Status.EXPLAINED;
import static missingrow.Explanation.Status.NOT_MISSING;
import static missingrow.Explanation.Status.ROW_NOT_FOUND;
import static missingrow.Explanation.Status.UNSUPPORTED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.sql.Connection;
import java.util.List;
import missingrow.Explanation.Cause;
import missingrow.Explanation.RowRef;
import missingrow.Explanation.Status;
import missingrow.ParsedQuery.ColumnRef;
import missingrow.ParsedQuery.Filter;
import missingrow.ParsedQuery.Join;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ExplainerTest {
    static final String EXAMPLE = """
            SELECT c.name, d.name
            FROM customers c
            JOIN orders o ON o.customer_id = c.id
            JOIN drivers d ON d.id = o.driver_id
            WHERE o.status = 'PAID'
            """;

    static final Join CUSTOMER_JOIN =
            new Join(new ColumnRef("orders", "customer_id"), new ColumnRef("customers", "id"));
    static final Join DRIVER_JOIN = new Join(new ColumnRef("drivers", "id"), new ColumnRef("orders", "driver_id"));
    static final Filter PAID = new Filter(new ColumnRef("orders", "status"), "=", "PAID");

    static SampleDatabase database;
    static Connection connection;

    @BeforeAll
    static void start() throws Exception {
        database = SampleDatabase.start();
        try (var writable = database.connectWritable(); var statement = writable.createStatement()) {
            statement.execute("""
                    INSERT INTO customers VALUES (106, 'Kim'), (107, 'Robin'), (108, 'Robin'), (109, '');
                    INSERT INTO drivers VALUES (102, 'Robin');
                    INSERT INTO orders VALUES (116, 106, NULL, 'PAID'), (117, 106, NULL, 'PAID');
                    """);
        }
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

    static Explanation explain(String sql, String table, long id) throws Exception {
        return Explainer.explain(connection, sql, table, id);
    }

    static void assertAnswer(Status status, String message, Explanation actual) {
        assertEquals(message, actual.message());
        assertEquals(status, actual.status());
    }

    /** Checks an answer with several reasons. */
    static void assertReasons(String message, List<String> reasons, String closing, Explanation actual) {
        assertAnswer(EXPLAINED, message, actual);
        assertEquals(reasons, actual.causes().stream().map(Cause::sentence).toList());
        assertEquals(closing, actual.closing());
    }

    @Test
    void explainsMaria() throws Exception {
        var answer = explain(EXAMPLE, "customers", 2);
        assertAnswer(EXPLAINED, "Maria is missing because order 12 has no driver assigned.", answer);
        assertEquals(List.of(
                "Found Maria in customers.",
                "Matched Maria to order 12.",
                "Looked for a driver for order 12. None is assigned.",
                "Checked the status of order 12. PAID passes the filter."), answer.steps());
        assertEquals(List.of(new Cause(LINK_EMPTY, List.of(new RowRef("orders", 12)), "drivers",
                List.of(DRIVER_JOIN), "order 12 has no driver assigned")), answer.causes());
        assertEquals(List.of(), answer.notes());
        assertNull(answer.closing());
    }

    @Test
    void sameAnswerWhenJoinsAreReordered() throws Exception {
        assertEquals(explain(EXAMPLE, "customers", 2), explain("""
                SELECT c.name, d.name
                FROM drivers d
                JOIN orders o ON o.driver_id = d.id
                JOIN customers c ON c.id = o.customer_id
                WHERE o.status = 'PAID'
                """, "customers", 2));
    }

    @Test
    void explainsCustomerWithNoOrders() throws Exception {
        var answer = explain(EXAMPLE, "customers", 3);
        assertAnswer(EXPLAINED, "Nina is missing because Nina has no matching order.", answer);
        assertEquals(List.of("Found Nina in customers.", "Looked for an order for Nina. None matches."), answer.steps());
        assertEquals(List.of(new Cause(NO_MATCH, List.of(new RowRef("customers", 3)), "orders",
                List.of(CUSTOMER_JOIN), "Nina has no matching order")), answer.causes());
        assertEquals(List.of(
                "No driver was looked up, because no order was found.",
                "The filter on the order's status was not checked, because no order was found."), answer.notes());
    }

    @Test
    void explainsEachOrderSeparately() throws Exception {
        var answer = explain(EXAMPLE, "customers", 106);
        assertReasons("Kim is missing for 2 reasons:",
                List.of("order 116 has no driver assigned", "order 117 has no driver assigned"),
                "Kim needs only one order without problems.", answer);
        assertEquals(List.of(
                "Found Kim in customers.",
                "Matched Kim to order 116.",
                "Matched Kim to order 117.",
                "Looked for a driver for order 116. None is assigned.",
                "Looked for a driver for order 117. None is assigned.",
                "Checked the status of order 116. PAID passes the filter.",
                "Checked the status of order 117. PAID passes the filter."), answer.steps());
    }

    @Test
    void explainsAMissingOrder() throws Exception {
        assertAnswer(EXPLAINED, "Order 12 is missing because order 12 has no driver assigned.",
                explain(EXAMPLE, "orders", 12));
    }

    /** Kim has two orders, but the driver is looked up from Kim, so there is one reason, not two. */
    @Test
    void doesNotRepeatTheSameReason() throws Exception {
        var answer = explain("""
                SELECT c.name FROM customers c
                JOIN orders o ON o.customer_id = c.id
                JOIN drivers d ON d.id = c.id
                """, "customers", 106);
        assertAnswer(EXPLAINED, "Kim is missing because Kim has no matching driver.", answer);
        assertEquals(1, answer.causes().size());
    }

    /** Order 13 does have a driver, so blaming the order alone would be wrong. */
    @Test
    void saysWhenTwoRowsMustMatchTogether() throws Exception {
        var answer = explain("""
                SELECT c.name FROM customers c
                JOIN orders o ON o.customer_id = c.id
                JOIN drivers d ON d.id = o.driver_id AND d.id = c.id
                """, "customers", 4);
        assertAnswer(EXPLAINED, "Omar is missing because no driver matches both order 13 and Omar.", answer);
        assertEquals(List.of(new Cause(NO_MATCH,
                List.of(new RowRef("orders", 13), new RowRef("customers", 4)), "drivers",
                List.of(DRIVER_JOIN, new Join(new ColumnRef("drivers", "id"), new ColumnRef("customers", "id"))),
                "no driver matches both order 13 and Omar")), answer.causes());
    }

    @Test
    void leavesOutTheFilterNoteWhenThereAreNoFilters() throws Exception {
        var answer = explain("SELECT o.id FROM orders o JOIN drivers d ON d.id = o.driver_id", "orders", 12);
        assertEquals(EXPLAINED, answer.status());
        assertEquals(List.of(), answer.notes());
    }

    @Test
    void alexIsNotMissing() throws Exception {
        assertAnswer(NOT_MISSING, "Alex is not missing. The query already returns this row.",
                explain(EXAMPLE, "customers", 1));
    }

    /** Kevin has one order without a driver and one good order. The good one is enough. */
    @Test
    void kevinIsNotMissing() throws Exception {
        assertAnswer(NOT_MISSING, "Kevin is not missing. The query already returns this row.",
                explain(EXAMPLE, "customers", 7));
    }

    @Test
    void sortingDoesNotChangeTheAnswer() throws Exception {
        assertEquals(explain(EXAMPLE, "customers", 2), explain(EXAMPLE + " ORDER BY c.name", "customers", 2));
    }

    @Test
    void usesIsNullWhenCheckingTheQuery() throws Exception {
        assertEquals(NOT_MISSING, explain("SELECT id FROM orders WHERE driver_id IS NULL", "orders", 12).status());
        assertAnswer(EXPLAINED, "Order 11 is missing because order 11 has a driver assigned, "
                + "but the query only keeps orders without one.",
                explain("SELECT id FROM orders WHERE driver_id IS NULL", "orders", 11));
        assertAnswer(EXPLAINED, "Order 12 is missing because order 12 has no driver assigned, "
                + "but the query only keeps orders with one.",
                explain("SELECT id FROM orders WHERE driver_id IS NOT NULL", "orders", 12));
    }

    @Test
    void unknownCustomer() throws Exception {
        assertAnswer(ROW_NOT_FOUND, "There is no customer with id 99.", explain(EXAMPLE, "customers", 99));
    }

    @Test
    void explainsAFilter() throws Exception {
        var answer = explain(EXAMPLE, "customers", 4);
        assertAnswer(EXPLAINED,
                "Omar is missing because order 13 has status UNPAID, but the query only keeps PAID.", answer);
        assertEquals(List.of(
                "Found Omar in customers.",
                "Matched Omar to order 13.",
                "Matched order 13 to Sam.",
                "Checked the status of order 13. It is UNPAID, so the filter removes it."), answer.steps());
        assertEquals(List.of(new Cause(FILTER_FAILED, List.of(new RowRef("orders", 13)), null, List.of(PAID),
                "order 13 has status UNPAID, but the query only keeps PAID")), answer.causes());
        assertEquals(List.of(), answer.notes());
    }

    @Test
    void showsWhichFiltersPassed() throws Exception {
        var answer = explain("SELECT id FROM orders WHERE status = 'PAID' AND id > 12 AND driver_id IS NULL", "orders", 12);
        assertAnswer(EXPLAINED,
                "Order 12 is missing because order 12 has id 12, but the query only keeps ids above 12.", answer);
        assertEquals(List.of(
                "Found order 12 in orders.",
                "Checked the status of order 12. PAID passes the filter.",
                "Checked the id of order 12. It is 12, so the filter removes it.",
                "Checked the driver of order 12. None is assigned, so it passes the filter."), answer.steps());
    }

    /** In SQL, an empty value is neither equal to 1 nor different from 1, so both filters remove the row. */
    @Test
    void explainsAFilterOnAnEmptyValue() throws Exception {
        for (String filter : List.of("driver_id = 1", "driver_id <> 1", "driver_id IS NOT NULL")) {
            var answer = explain("SELECT id FROM orders WHERE " + filter, "orders", 12);
            assertEquals(EXPLAINED, answer.status());
            assertEquals(FILTER_EMPTY, answer.causes().get(0).reason(), filter);
            assertEquals("Checked the driver of order 12. None is assigned, so the filter removes it.",
                    answer.steps().get(1));
        }
    }

    @Test
    void explainsAFilterOnTheMissingRowItself() throws Exception {
        assertAnswer(EXPLAINED, "Alex is missing because customer 1 has the name Alex, but the query only keeps Maria.",
                explain(EXAMPLE + " AND c.name = 'Maria'", "customers", 1));
    }

    @Test
    void doesNotGiveHalfAnAnswer() throws Exception {
        var answer = explain(EXAMPLE, "customers", 5);
        assertReasons("Lee is missing for 2 reasons:", List.of("order 14 has no driver assigned",
                "order 15 has status UNPAID, but the query only keeps PAID"),
                "Lee needs only one order without problems.", answer);
        assertEquals(List.of(LINK_EMPTY, FILTER_FAILED), answer.causes().stream().map(Cause::reason).toList());
    }

    /** Solving one order would not be enough here, because Lee's own name is also a problem. */
    @Test
    void reportsAProblemOnTheMissingRowOnce() throws Exception {
        assertReasons("Lee is missing for 3 reasons:", List.of("order 14 has no driver assigned",
                "customer 5 has the name Lee, but the query only keeps Alex",
                "order 15 has status UNPAID, but the query only keeps PAID"),
                null, explain(EXAMPLE + " AND c.name = 'Alex'", "customers", 5));
    }

    @Test
    void saysWhenThreeProblemsMustAllBeSolved() throws Exception {
        assertReasons("John is missing for 3 reasons:", List.of("order 16 has no driver assigned",
                "order 16 has status UNPAID, but the query only keeps PAID",
                "customer 6 has the name John, but the query only keeps Alex"),
                "All of these must be solved.", explain(EXAMPLE + " AND c.name = 'Alex'", "customers", 6));
    }

    /** With a filter that could not be checked, "both must be solved" might not be the whole story. */
    @Test
    void saysWhichFilterWasNotChecked() throws Exception {
        var answer = explain(EXAMPLE + " AND d.name = 'Sam'", "customers", 6);
        assertReasons("John is missing for 2 reasons:", List.of("order 16 has no driver assigned",
                "order 16 has status UNPAID, but the query only keeps PAID"), null, answer);
        assertEquals(List.of("The filter on the driver's name was not checked, because no driver was found."),
                answer.notes());
    }

    /** Order 15 does have a driver, so the note must say it is about order 14. */
    @Test
    void saysWhichRowANoteIsAboutWhenThereAreSeveral() throws Exception {
        var answer = explain(EXAMPLE + " AND d.name = 'Sam'", "customers", 5);
        assertEquals(List.of(
                "The filter on the driver's name was not checked for order 14, because no driver was found."),
                answer.notes());
        assertNull(answer.closing());
    }

    /** The driver is looked up from Nina, so it can be checked even though Nina has no order. */
    @Test
    void keepsLookingAfterALostTable() throws Exception {
        var answer = explain("""
                SELECT c.name FROM customers c
                JOIN orders o ON o.customer_id = c.id
                JOIN drivers d ON d.id = c.id
                """, "customers", 3);
        assertReasons("Nina is missing for 2 reasons:",
                List.of("Nina has no matching order", "Nina has no matching driver"), "Both must be solved.", answer);
        assertEquals(List.of(), answer.notes());
    }

    /** The driver is the same for both orders, so an order without problems is not what is needed. */
    @Test
    void doesNotBlameOrdersForAProblemElsewhere() throws Exception {
        assertReasons("Sam is missing for 2 reasons:", List.of(
                "driver 1 has id 1, but the query only keeps ids above 5",
                "driver 1 has the name Sam, but the query only keeps Robin"), null,
                explain("SELECT d.id FROM drivers d JOIN orders o ON o.driver_id = d.id WHERE d.id > 5 AND d.name = 'Robin'",
                        "drivers", 1));
    }

    /** Order 16 has no driver, but there is no driver for John either, and that must not stay hidden. */
    @Test
    void checksTheOtherJoinsWhenOneIsEmpty() throws Exception {
        assertReasons("John is missing for 3 reasons:", List.of("order 16 has no driver assigned",
                "John has no matching driver", "order 16 has status UNPAID, but the query only keeps PAID"),
                "All of these must be solved.", explain("""
                        SELECT c.name FROM customers c
                        JOIN orders o ON o.customer_id = c.id
                        JOIN drivers d ON d.id = o.driver_id AND d.id = c.id
                        WHERE o.status = 'PAID'
                        """, "customers", 6));
    }

    /** Every order of Lee's belongs to Lee, so no order could ever get through. */
    @Test
    void doesNotPromiseAnOrderThatCannotExist() throws Exception {
        for (String filters : List.of(
                "o.customer_id = 1", "o.customer_id <> 5", "o.status = 'PAID' AND o.status = 'UNPAID'",
                "o.status IS NULL", "o.id < 5")) {
            var answer = explain("SELECT c.name FROM customers c JOIN orders o ON o.customer_id = c.id WHERE " + filters,
                    "customers", 5);
            assertEquals(2, answer.causes().size(), filters);
            assertNull(answer.closing(), filters);
        }
        assertNull(explain("SELECT id FROM orders WHERE id > 20 AND id < 5", "orders", 12).closing());
    }

    @Test
    void countsAnEmptyDriverOnce() throws Exception {
        var answer = explain("""
                SELECT c.name FROM customers c
                JOIN orders o ON o.customer_id = c.id
                JOIN drivers d ON d.id = o.driver_id
                WHERE o.driver_id = 1
                """, "customers", 2);
        assertAnswer(EXPLAINED,
                "Maria is missing because order 12 has no driver assigned, but the query only keeps driver 1.", answer);
        assertEquals(List.of(new Filter(new ColumnRef("orders", "driver_id"), "=", 1L), DRIVER_JOIN),
                answer.causes().get(0).conditions());
    }

    @Test
    void saysWhichFilterAStepIsAboutWhenAColumnHasSeveral() throws Exception {
        assertEquals(List.of(
                "Found order 12 in orders.",
                "Checked the id of order 12 (id > 5). 12 passes the filter.",
                "Checked the id of order 12 (id < 10). It is 12, so the filter removes it."),
                explain("SELECT id FROM orders WHERE id > 5 AND id < 10", "orders", 12).steps());
    }

    /** Order 13 does have a customer, so "has no matching customer" would sound wrong. */
    @Test
    void saysWhenOneRowMustMatchInTwoWays() throws Exception {
        assertAnswer(EXPLAINED,
                "Order 13 is missing because order 13 has no customer that matches all its join conditions.",
                explain("SELECT o.id FROM orders o JOIN customers c ON c.id = o.customer_id AND c.id = o.driver_id",
                        "orders", 13));
    }

    @Test
    void rejectsOr() throws Exception {
        assertAnswer(UNSUPPORTED, "This tool does not support OR yet.",
                explain("SELECT name FROM customers WHERE id = 1 OR id = 2", "customers", 2));
    }

    @Test
    void tableNotInQuery() throws Exception {
        assertAnswer(UNSUPPORTED, "The query does not use the table \"drivers\".",
                explain("SELECT name FROM customers WHERE id = 1", "drivers", 1));
    }

    /** Order 12 does have a customer. The query just looks for one through the empty driver column. */
    @Test
    void doesNotSayACustomerIsMissingWhenTheDriverIs() throws Exception {
        var answer = explain("SELECT o.id FROM orders o JOIN customers c ON c.id = o.driver_id", "orders", 12);
        assertAnswer(EXPLAINED, "Order 12 is missing because order 12 has no driver assigned, "
                + "and this query uses the driver to look for a customer.", answer);
        assertEquals("Looked for a customer using the driver of order 12. None is assigned.", answer.steps().get(1));
    }

    @Test
    void tellsApartRowsWithTheSameName() throws Exception {
        assertAnswer(EXPLAINED, "Customer Robin (id 108) is missing because customer Robin (id 108) has no matching order.",
                explain(EXAMPLE, "customers", 108));
        var answer = explain("""
                SELECT d.name FROM drivers d
                JOIN customers c ON c.name = d.name
                JOIN orders o ON o.customer_id = c.id
                """, "drivers", 102);
        assertReasons("Driver Robin (id 102) is missing for 2 reasons:",
                List.of("customer Robin (id 107) has no matching order", "customer Robin (id 108) has no matching order"),
                "Driver Robin (id 102) needs only one customer without problems.", answer);
    }

    @Test
    void usesTheIdWhenTheNameIsEmpty() throws Exception {
        assertAnswer(EXPLAINED, "Customer 109 is missing because customer 109 has no matching order.",
                explain(EXAMPLE, "customers", 109));
    }

    @Test
    void acceptsTheTableNameInAnyCase() throws Exception {
        assertEquals(explain(EXAMPLE, "customers", 2), explain(EXAMPLE, "Customers", 2));
    }

    /** Values reach PostgreSQL as data, so SQL hidden in them does nothing. */
    @Test
    void quotedTextIsNeverRunAsSql() throws Exception {
        assertAnswer(EXPLAINED, "Alex is missing because customer 1 has the name Alex, "
                + "but the query only keeps x' OR '1'='1.",
                explain("SELECT name FROM customers WHERE name = 'x'' OR ''1''=''1'", "customers", 1));
    }
}
