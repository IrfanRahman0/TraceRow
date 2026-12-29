package missingrow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeSet;
import missingrow.Explanation.Cause;
import missingrow.Explanation.Reason;
import missingrow.Explanation.RowRef;
import missingrow.Explanation.Status;
import missingrow.ParsedQuery.Filter;
import org.junit.jupiter.api.Test;

/**
 * Asks about every row, for many random queries on random data, and compares each answer with PostgreSQL.
 * PostgreSQL finds the expected causes in its own way: one LEFT JOIN query, where a lost table shows up as NULL.
 * The seed is fixed, so every run checks the same cases and a failure can be repeated.
 */
class RandomCheckTest {
    static final long SEED = 20261228;
    static final int ROUNDS = 10;
    static final int QUERIES_PER_SHAPE = 6;
    static final int HIGHEST_ID = 10; // one more than any row has, so unknown rows are checked too

    /** @param from the FROM part of the query, which uses these tables and joins */
    record Shape(String from, List<String> tables, List<String> joins) {}

    static final String ORDER_CUSTOMER = "orders.customer_id = customers.id";
    static final String ORDER_DRIVER = "drivers.id = orders.driver_id";
    static final String SAME_NAME = "drivers.name = customers.name";
    static final String SAME_ID = "drivers.id = customers.id";

    static final List<Shape> SHAPES = List.of(
            new Shape("orders", List.of("orders"), List.of()),
            new Shape("customers JOIN orders ON " + ORDER_CUSTOMER,
                    List.of("customers", "orders"), List.of(ORDER_CUSTOMER)),
            new Shape("orders JOIN drivers ON " + ORDER_DRIVER,
                    List.of("orders", "drivers"), List.of(ORDER_DRIVER)),
            new Shape("customers JOIN orders ON " + ORDER_CUSTOMER + " JOIN drivers ON " + ORDER_DRIVER,
                    List.of("customers", "orders", "drivers"), List.of(ORDER_CUSTOMER, ORDER_DRIVER)),
            new Shape("drivers JOIN orders ON " + ORDER_DRIVER + " JOIN customers ON " + ORDER_CUSTOMER,
                    List.of("drivers", "orders", "customers"), List.of(ORDER_DRIVER, ORDER_CUSTOMER)),
            new Shape("customers JOIN orders ON " + ORDER_CUSTOMER + " JOIN drivers ON " + SAME_ID,
                    List.of("customers", "orders", "drivers"), List.of(ORDER_CUSTOMER, SAME_ID)),
            new Shape("customers JOIN drivers ON " + SAME_NAME + " JOIN orders ON " + ORDER_DRIVER,
                    List.of("customers", "drivers", "orders"), List.of(SAME_NAME, ORDER_DRIVER)),
            new Shape("customers JOIN orders ON " + ORDER_CUSTOMER + " JOIN drivers ON " + ORDER_DRIVER + " AND " + SAME_ID,
                    List.of("customers", "orders", "drivers"), List.of(ORDER_CUSTOMER, ORDER_DRIVER, SAME_ID)));

    static final List<String> FILTERS = List.of(
            "orders.status = 'PAID'", "orders.status <> 'PAID'", "orders.status > 'PAID'", "orders.status IS NULL",
            "orders.id > 5", "orders.id <= 3", "orders.customer_id < 4",
            "orders.driver_id = 1", "orders.driver_id <> 2", "orders.driver_id IS NULL", "orders.driver_id IS NOT NULL",
            "customers.name = 'A'", "customers.name <> 'B'", "customers.id >= 2",
            "drivers.name = 'C'", "drivers.id < 3", "drivers.name IS NOT NULL");

    final Random random = new Random(SEED);

    static int noFix;
    static int severalChanges;

    @Test
    void agreesWithPostgres() throws Exception {
        int explained = 0;
        int severalCauses = 0;
        int rowsShown = 0;
        try (var database = SampleDatabase.start();
             var writable = database.connectWritable();
             var connection = database.connect()) {
            for (int round = 0; round < ROUNDS; round++) {
                fillWithRandomRows(random, writable);
                for (Shape shape : SHAPES) {
                    for (int i = 0; i < QUERIES_PER_SHAPE; i++) {
                        List<String> filters = randomFilters(random, shape);
                        rowsShown += checkResults(connection, shape, filters);
                        for (String table : shape.tables()) {
                            for (int id = 1; id <= HIGHEST_ID; id++) {
                                Explanation answer = check(connection, shape, filters, table, id);
                                explained += answer.status() == Status.EXPLAINED ? 1 : 0;
                                severalCauses += answer.causes().size() > 1 ? 1 : 0;
                            }
                        }
                    }
                }
            }
        }
        // Without these, a mistake in this test could make it check almost nothing and still pass.
        assertTrue(explained > 1000, "explained only " + explained);
        assertTrue(severalCauses > 1000, "several causes only " + severalCauses);
        assertTrue(rowsShown > 1000, "rows shown only " + rowsShown);
        assertTrue(severalChanges > 1000, "fixes with several changes only " + severalChanges);
        assertTrue(noFix > 100, "without a fix only " + noFix);
        assertTrue(explained - noFix > 1000, "fixes only " + (explained - noFix));
    }

    /** The results must be what PostgreSQL returns for the original text. Returns how many rows there are. */
    private static int checkResults(Connection db, Shape shape, List<String> filters) throws SQLException {
        String sql = queryText(shape, filters);
        var written = QueryParser.parseWritten(sql);
        // Without ORDER BY the rows may come in any order, so both lists are sorted here.
        var expected = new ArrayList<>(QueryResultsTest.fromPostgres(db, sql).stream().map(List::toString).toList());
        expected.sort(null);
        for (String table : shape.tables()) {
            List<Long> ids = QueryResults.rowsInResults(db, written, table);
            var expectedIds = QueryResultsTest.fromPostgres(db, sql.replace("*", "DISTINCT " + table + ".id"));
            assertEquals(new TreeSet<>(expectedIds.stream().map(row -> Long.valueOf(row.get(0))).toList()),
                    new TreeSet<>(ids), table + ", " + sql);
            assertEquals(expectedIds.size(), ids.size(), "the same row twice: " + table + ", " + sql);

            int picked = 1;
            QueryResults results = QueryResults.of(db, written, table, picked);
            var actual = new ArrayList<>(results.rows().stream().map(row -> row.cells().toString()).toList());
            actual.sort(null);
            assertEquals(expected, actual, sql);
            assertEquals(ids.contains((long) picked), results.rows().stream().anyMatch(QueryResults.Row::picked), sql);
        }
        return expected.size();
    }

    /** The suggested query, run as plain text, must return the row, and no smaller change may do the same. */
    private static void checkFix(Connection db, Shape shape, List<String> filters, String table, int id, String about)
            throws SQLException {
        String sql = queryText(shape, filters);
        SuggestedFix fix = FixFinder.find(db, QueryParser.parseWritten(sql), table, id);
        List<String> joined = shape.tables().subList(1, shape.tables().size());
        if (fix == null) {
            noFix++;
            // Both kinds of change only add rows, so when all of them together do not help, nothing does.
            assertFalse(returnsRow(db, shape, filters, joined, filters, table, id), "a fix exists: " + about);
            return;
        }
        String select = "SELECT " + table + ".id, * FROM";
        assertTrue(fix.query().startsWith("SELECT *\nFROM"), about);
        var after = QueryResultsTest.fromPostgres(db, fix.query().replace("SELECT *\nFROM", select));
        var picked = after.stream().filter(row -> String.valueOf(id).equals(row.get(0))).toList();
        assertFalse(picked.isEmpty(), "the fix does not work: " + fix.query() + ", " + about);
        int before = QueryResultsTest.fromPostgres(db, sql).size();
        assertEquals(after.size() - picked.size() - before, fix.otherNewRows(), about);

        var expected = new ArrayList<>(after.stream().map(row -> row.subList(1, row.size()).toString()).toList());
        var shown = new ArrayList<>(fix.results().rows().stream().map(row -> row.cells().toString()).toList());
        expected.sort(null);
        shown.sort(null);
        assertEquals(expected, shown, about);
        assertEquals(new TreeSet<>(after.stream().map(row -> row.get(0)).filter(value -> value != null).map(Long::valueOf).toList()),
                new TreeSet<>(fix.rowsInResults()), about);

        // If a smaller change worked, then so would this one with a single change taken back.
        List<String> left = joined.stream().filter(name -> fix.query().contains("LEFT JOIN " + name)).toList();
        List<String> removed = fix.lines().stream().filter(line -> line.change() == SuggestedFix.Change.REMOVED)
                .map(line -> line.text().replaceFirst("^(WHERE|AND) ", "")).toList();
        int size = left.size() + removed.size();
        severalChanges += size > 1 ? 1 : 0;
        for (List<String> fewerLeft : subsets(joined)) {
            for (List<String> fewerRemoved : subsets(filters)) {
                if (fewerLeft.size() + fewerRemoved.size() == size - 1) {
                    assertFalse(returnsRow(db, shape, filters, fewerLeft, fewerRemoved, table, id),
                            "a smaller fix exists: " + fewerLeft + fewerRemoved + ", " + about);
                }
            }
        }
    }

    private static boolean returnsRow(Connection db, Shape shape, List<String> filters, List<String> leftJoined,
            List<String> removed, String table, int id) throws SQLException {
        String from = shape.from();
        for (String name : leftJoined) {
            from = from.replace("JOIN " + name, "LEFT JOIN " + name);
        }
        var conditions = new ArrayList<>(filters);
        conditions.removeAll(removed);
        conditions.add(table + ".id = " + id);
        return exists(db, "SELECT 1 FROM " + from + " WHERE " + String.join(" AND ", conditions));
    }

    private static List<List<String>> subsets(List<String> items) {
        var subsets = new ArrayList<List<String>>(List.of(List.of()));
        for (String item : items) {
            for (List<String> subset : List.copyOf(subsets)) {
                var larger = new ArrayList<>(subset);
                larger.add(item);
                subsets.add(larger);
            }
        }
        return subsets;
    }

    static String queryText(Shape shape, List<String> filters) {
        return "SELECT * FROM " + shape.from() + (filters.isEmpty() ? "" : " WHERE " + String.join(" AND ", filters));
    }

    /** Every highlight must be the exact text of a join or filter that failed. */
    private static void checkHighlights(String sql, Shape shape, Explanation answer) {
        var written = QueryParser.parseWritten(sql);
        for (Cause cause : answer.causes()) {
            List<String> texts = written.highlights(cause).stream()
                    .map(place -> sql.substring(place.start(), place.end())).toList();
            assertEquals(cause.conditions().size(), texts.size(), cause + ", " + sql);
            if (cause.missingTable() == null) {
                String filter = asText(cause);
                assertTrue(texts.contains(filter.substring(0, filter.indexOf(" ["))), cause + ", " + texts + ", " + sql);
            } else {
                for (String text : texts) {
                    assertTrue(shape.joins().contains(text) && tablesIn(text).contains(cause.missingTable()),
                            cause + ", " + texts + ", " + sql);
                }
            }
        }
    }

    private static Explanation check(Connection db, Shape shape, List<String> filters, String table, int id)
            throws SQLException {
        String sql = queryText(shape, filters);
        String about = "seed " + SEED + ", " + table + " " + id + ", " + sql;
        Explanation answer = Explainer.explain(db, sql, table, id);

        // The original text runs here, so a query that was read wrongly is noticed as well.
        String thisRow = table + ".id = " + id;
        Status expected = !exists(db, "SELECT 1 FROM " + table + " WHERE " + thisRow) ? Status.ROW_NOT_FOUND
                : exists(db, sql + (filters.isEmpty() ? " WHERE " : " AND ") + thisRow) ? Status.NOT_MISSING
                : Status.EXPLAINED;
        assertEquals(expected, answer.status(), about);

        if (expected == Status.EXPLAINED) {
            var causes = new TreeSet<String>();
            boolean everythingChecked = findCauses(db, shape, filters, table, id, causes);
            assertEquals(causes, new TreeSet<>(answer.causes().stream().map(RandomCheckTest::asText).toList()), about);
            assertEquals(causes.size(), answer.causes().size(), "the same cause twice: " + about);
            assertEquals(everythingChecked, answer.notes().isEmpty(), "notes: " + about);
            if (!everythingChecked) {
                assertNull(answer.closing(), about);
            }
            checkHighlights(sql, shape, answer);
            checkFix(db, shape, filters, table, id, about);
        }
        return answer;
    }

    /** Adds the expected causes. Returns false when a join or filter needs a row that was not found. */
    static boolean findCauses(
            Connection db, Shape shape, List<String> filters, String start, int id, TreeSet<String> causes)
            throws SQLException {
        Map<String, List<String>> joinsTo = joinsInOrder(shape, start);
        var from = new StringBuilder(start);
        joinsTo.forEach((table, joins) -> from.append(" LEFT JOIN ").append(table).append(" ON ")
                .append(String.join(" AND ", joins)));
        var columns = new ArrayList<String>();
        shape.tables().forEach(table -> columns.add(table + ".id AS " + table));
        if (shape.tables().contains("orders")) {
            columns.add("orders.driver_id AS order_driver");
        }
        for (int i = 0; i < filters.size(); i++) {
            columns.add("(" + filters.get(i) + ") IS TRUE AS filter" + i);
        }

        boolean everythingChecked = true;
        String sql = "SELECT " + String.join(", ", columns) + " FROM " + from + " WHERE " + start + ".id = " + id;
        try (var statement = db.createStatement(); var row = statement.executeQuery(sql)) {
            while (row.next()) {
                for (var entry : joinsTo.entrySet()) {
                    String table = entry.getKey();
                    if (row.getObject(table) != null) {
                        continue;
                    }
                    var stoppedAt = new TreeSet<String>();
                    boolean needsLostTable = false;
                    for (String join : entry.getValue()) {
                        String other = tablesIn(join).stream().filter(name -> !name.equals(table)).findFirst().orElseThrow();
                        stoppedAt.add(other + " " + row.getObject(other));
                        needsLostTable |= row.getObject(other) == null;
                    }
                    if (needsLostTable) {
                        everythingChecked = false;
                    } else if (table.equals("drivers") && entry.getValue().contains(ORDER_DRIVER)
                            && row.getObject("order_driver") == null) {
                        causes.add("LINK_EMPTY drivers [orders " + row.getObject("orders") + "]");
                        // The other join needs no order, so it can still fail on its own.
                        if (entry.getValue().contains(SAME_ID) && !exists(db,
                                "SELECT 1 FROM drivers WHERE id = " + row.getObject("customers"))) {
                            causes.add("NO_MATCH drivers [customers " + row.getObject("customers") + "]");
                        }
                    } else {
                        causes.add("NO_MATCH " + table + " " + stoppedAt);
                    }
                }
                for (int i = 0; i < filters.size(); i++) {
                    String table = tablesIn(filters.get(i)).get(0);
                    if (row.getObject(table) == null) {
                        everythingChecked = false;
                    } else if (!row.getBoolean("filter" + i)) {
                        causes.add(filters.get(i) + " [" + table + " " + row.getObject(table) + "]");
                    }
                }
            }
        }
        // An empty driver that also fails a filter is one problem, told by the filter.
        causes.removeIf(cause -> cause.startsWith("LINK_EMPTY") && causes.stream().anyMatch(other ->
                other.startsWith("orders.driver_id") && other.endsWith(cause.substring(cause.indexOf(" [")))));
        return everythingChecked;
    }

    /** Each table after the first, with the joins that connect it to the tables before it. */
    private static Map<String, List<String>> joinsInOrder(Shape shape, String start) {
        var joinsTo = new LinkedHashMap<String, List<String>>();
        var reached = new ArrayList<>(List.of(start));
        while (reached.size() < shape.tables().size()) {
            for (String table : shape.tables()) {
                List<String> joins = shape.joins().stream().filter(join -> tablesIn(join).contains(table)
                        && tablesIn(join).stream().allMatch(name -> name.equals(table) || reached.contains(name))).toList();
                if (!reached.contains(table) && !joins.isEmpty()) {
                    joinsTo.put(table, joins);
                    reached.add(table);
                    break;
                }
            }
        }
        return joinsTo;
    }

    private static List<String> tablesIn(String condition) {
        return SampleTables.TABLES.stream().map(SampleTables.Table::name)
                .filter(name -> condition.contains(name + ".")).toList();
    }

    static String asText(Cause cause) {
        var rows = new TreeSet<String>();
        for (RowRef row : cause.rows()) {
            rows.add(row.table() + " " + row.id());
        }
        if (cause.reason() == Reason.LINK_EMPTY || cause.reason() == Reason.NO_MATCH) {
            return cause.reason() + " " + cause.missingTable() + " " + rows;
        }
        Filter filter = (Filter) cause.conditions().get(0);
        String value = filter.value() == null ? ""
                : filter.value() instanceof String ? " '" + filter.value() + "'" : " " + filter.value();
        return filter.column().table() + "." + filter.column().column() + " " + filter.operator() + value + " " + rows;
    }

    static List<String> randomFilters(Random random, Shape shape) {
        var possible = new ArrayList<>(FILTERS.stream()
                .filter(filter -> shape.tables().containsAll(tablesIn(filter))).toList());
        var chosen = new ArrayList<String>();
        for (int count = random.nextInt(4); count > 0; count--) {
            chosen.add(possible.remove(random.nextInt(possible.size())));
        }
        return chosen;
    }

    static void fillWithRandomRows(Random random, Connection db) throws SQLException {
        try (var statement = db.createStatement()) {
            statement.execute("TRUNCATE orders, drivers, customers");
            for (int id = 1; id <= 6; id++) {
                statement.execute("INSERT INTO customers VALUES (" + id + ", '" + "ABCD".charAt(random.nextInt(4)) + "')");
            }
            for (int id = 1; id <= 4; id++) {
                statement.execute("INSERT INTO drivers VALUES (" + id + ", '" + "ABCDEF".charAt(random.nextInt(6)) + "')");
            }
            for (int id = 1; id <= 9; id++) {
                String driver = random.nextInt(3) == 0 ? "NULL" : String.valueOf(1 + random.nextInt(4));
                String status = random.nextBoolean() ? "PAID" : "UNPAID";
                statement.execute("INSERT INTO orders VALUES (" + id + ", " + (1 + random.nextInt(6)) + ", " + driver
                        + ", '" + status + "')");
            }
        }
    }

    static boolean exists(Connection db, String sql) throws SQLException {
        try (var statement = db.createStatement(); var row = statement.executeQuery(sql)) {
            return row.next();
        }
    }
}
