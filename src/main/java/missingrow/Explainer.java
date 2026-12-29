package missingrow;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import missingrow.Explanation.Cause;
import missingrow.Explanation.Reason;
import missingrow.Explanation.RowRef;
import missingrow.Explanation.Status;
import missingrow.ParsedQuery.ColumnRef;
import missingrow.ParsedQuery.Condition;
import missingrow.ParsedQuery.Filter;
import missingrow.ParsedQuery.Join;

/**
 * Follows a missing row through a query's joins and filters to find where it gets lost.
 * This class decides what to look up; PostgreSQL does all the matching.
 * Only checked names from SampleTables are written into SQL. Values are always bound with "?".
 */
final class Explainer {
    /** @param describe how the row is written in sentences, such as "Maria" or "order 12" */
    private record Row(SampleTables.Table table, long id, String describe, Map<String, Object> values) {}

    /** A column in the next table that must equal a column of a row already found. */
    private record Link(String nextColumn, Row from, String fromColumn, Join join) {
        Object value() {
            return from.values().get(fromColumn);
        }
    }

    /** One way through the tables: the row found in each table, and the tables where nothing was found. */
    private record Path(Map<String, Row> found, Map<String, Lost> lost) {
        Path withFound(String table, Row row) {
            var more = new HashMap<>(found);
            more.put(table, row);
            return new Path(more, lost);
        }

        Path withLost(String table, Lost reason) {
            var more = new HashMap<>(lost);
            more.put(table, reason);
            return new Path(found, more);
        }
    }

    /**
     * Why a path has no row for a table.
     *
     * @param who the row or rows where the trail stopped
     * @param label what could not be found there, such as "driver"
     */
    private record Lost(String who, String label) {}

    private final Connection db;
    private final WrittenQuery written;
    private final ParsedQuery query;

    /** Names used by more than one row, so a name alone would not say which row is meant. */
    private final Set<String> sharedNames;

    // Sets, because separate paths can stop at the same row for the same reason.
    private final Set<String> steps = new LinkedHashSet<>();
    private final Set<Cause> causes = new LinkedHashSet<>();
    private final Set<String> notes = new LinkedHashSet<>();

    private Explainer(Connection db, WrittenQuery written) throws SQLException {
        this.db = db;
        this.written = written;
        this.query = written.parts();
        this.sharedNames = findSharedNames(db);
    }

    static Explanation explain(Connection db, String sql, String anyCaseTable, long id) throws SQLException {
        String table = anyCaseTable.toLowerCase(Locale.ROOT);
        WrittenQuery query;
        try {
            query = QueryParser.parseWritten(sql);
        } catch (QueryParser.UnsupportedQueryException e) {
            return Explanation.of(Status.UNSUPPORTED, e.getMessage());
        }
        if (!query.parts().tables().contains(table)) {
            return Explanation.of(Status.UNSUPPORTED, notUsed(table));
        }
        return new Explainer(db, query).explain(SampleTables.find(table), id);
    }

    static String notUsed(String table) {
        return "The query does not use the table \"" + table + "\".";
    }

    private Explanation explain(SampleTables.Table table, long id) throws SQLException {
        List<Row> found = findRows(table, List.of("id"), List.of(id));
        if (found.isEmpty()) {
            return Explanation.of(Status.ROW_NOT_FOUND, "There is no " + table.label() + " with id " + id + ".");
        }
        Row missing = found.get(0);
        if (queryReturns(missing)) {
            return Explanation.of(Status.NOT_MISSING,
                    Wording.capitalize(missing.describe()) + " is not missing. The query already returns this row.");
        }
        steps.add("Found " + missing.describe() + " in " + table.name() + ".");
        List<Path> paths = followJoins(missing);
        for (Path path : paths) {
            boolean passesFilters = checkFilters(path);
            if (passesFilters && path.lost().isEmpty()) {
                throw new IllegalStateException("The steps and the full query disagree about " + missing.describe());
            }
            addNotes(path, paths.size() > 1);
        }
        mergeEmptyValues();
        String message = Wording.capitalize(missing.describe()) + " is missing " + (causes.size() == 1
                ? "because " + causes.iterator().next().sentence() + "."
                : "for " + causes.size() + " reasons:");
        return new Explanation(Status.EXPLAINED, message, List.copyOf(causes), closing(missing, paths.size()),
                List.copyOf(steps), List.copyOf(notes));
    }

    /** Says what has to be solved, but only when that is certain. */
    private String closing(Row missing, int pathCount) {
        if (causes.size() == 1 || !notes.isEmpty() || mayBeUnsolvable()) {
            return null;
        }
        if (pathCount == 1) {
            return causes.size() == 2 ? "Both must be solved." : "All of these must be solved.";
        }
        // With every problem on the orders themselves, each order is a separate chance to get through.
        var rows = new HashSet<RowRef>();
        causes.forEach(cause -> rows.addAll(cause.rows()));
        List<String> tables = rows.stream().map(RowRef::table).distinct().toList();
        if (tables.size() > 1 || rows.size() == 1) {
            return null;
        }
        return Wording.capitalize(missing.describe()) + " needs only one " + SampleTables.find(tables.get(0)).label()
                + " without problems.";
    }

    /**
     * True when solving every problem may be impossible, so the closing line could promise too much.
     * An id never changes, and most columns cannot be empty. A filtered column with another filter or a join
     * may clash with it: Lee's orders always belong to Lee, so "customer_id = 1" is never true for them.
     */
    private boolean mayBeUnsolvable() {
        var filtered = new HashSet<ColumnRef>();
        for (Filter filter : query.filters()) {
            if (filter.column().column().equals("id") || filter.operator().equals("IS NULL")
                    || !filtered.add(filter.column())) {
                return true;
            }
        }
        return query.joins().stream().anyMatch(join -> filtered.contains(join.left()) || filtered.contains(join.right()));
    }

    /** An empty column that stops a join and also fails a filter is one problem. The filter says more about it. */
    private void mergeEmptyValues() {
        for (Cause link : List.copyOf(causes)) {
            if (link.reason() != Reason.LINK_EMPTY) {
                continue;
            }
            Join join = (Join) link.conditions().get(0);
            var merged = new LinkedHashSet<Cause>();
            boolean found = false;
            for (Cause cause : causes) {
                if (cause.reason() == Reason.FILTER_EMPTY && cause.rows().equals(link.rows())
                        && ((Filter) cause.conditions().get(0)).column().equals(emptyColumn(join, link))) {
                    var conditions = new ArrayList<>(cause.conditions());
                    conditions.add(join);
                    cause = new Cause(cause.reason(), cause.rows(), null, List.copyOf(conditions), cause.sentence());
                    found = true;
                }
                merged.add(cause);
            }
            if (found) {
                merged.remove(link);
                causes.clear();
                causes.addAll(merged);
            }
        }
    }

    private static ColumnRef emptyColumn(Join join, Cause link) {
        return join.left().table().equals(link.missingTable()) ? join.right() : join.left();
    }

    /** Lists every join and filter that could not be checked, because it needs a row that was not found. */
    private void addNotes(Path path, boolean severalPaths) {
        for (String name : query.tables()) {
            Lost lost = path.lost().get(name);
            String label = SampleTables.find(name).label();
            if (lost != null && !lost.label().equals(label)) {
                notes.add("No " + label + " was looked up" + forWhom(lost, severalPaths)
                        + ", because no " + lost.label() + " was found.");
            }
        }
        for (Filter filter : query.filters()) {
            Lost lost = path.lost().get(filter.column().table());
            if (lost != null) {
                notes.add(Wording.uncheckedFilter(SampleTables.find(filter.column().table()), filter,
                        forWhom(lost, severalPaths), lost.label()));
            }
        }
    }

    private static String forWhom(Lost lost, boolean severalPaths) {
        return severalPaths ? " for " + lost.who() : "";
    }

    /** Runs the whole query, limited to one row. */
    private boolean queryReturns(Row row) throws SQLException {
        var values = new ArrayList<Object>();
        String sql = "SELECT EXISTS (SELECT 1" + written.fromAndWhere(values) + " AND " + row.table().name() + ".id = ?)";
        values.add(row.id());
        return isTrue(sql, values);
    }

    private boolean isTrue(String sql, List<Object> values) throws SQLException {
        try (var statement = db.prepareStatement(sql)) {
            bind(statement, values);
            try (var result = statement.executeQuery()) {
                result.next();
                return result.getBoolean(1);
            }
        }
    }

    /** Checks every filter it can, even after one fails, and records what happened. */
    private boolean checkFilters(Path path) throws SQLException {
        boolean passesAll = true;
        for (Filter filter : query.filters()) {
            Row row = path.found().get(filter.column().table());
            if (row == null) {
                continue;
            }
            Object actual = row.values().get(filter.column().column());
            var values = new ArrayList<Object>();
            // IS TRUE, because comparing an empty value gives neither true nor false.
            String sql = "SELECT (" + WrittenQuery.filterSql(filter, values) + ") IS TRUE FROM " + row.table().name() + " WHERE id = ?";
            values.add(row.id());
            boolean passes = isTrue(sql, values);
            steps.add(Wording.checkedFilter(row.describe(), actual, filter, passes, sharesColumn(filter)));
            if (!passes) {
                passesAll = false;
                addCause(actual == null ? Reason.FILTER_EMPTY : Reason.FILTER_FAILED, List.of(row), null, List.of(filter),
                        Wording.failedFilter(row.table(), row.id(), actual, filter));
            }
        }
        return passesAll;
    }

    private boolean sharesColumn(Filter filter) {
        return query.filters().stream().anyMatch(
                other -> !other.equals(filter) && other.column().equals(filter.column()));
    }

    /** Adds one table at a time, and keeps going when a table is lost. */
    private List<Path> followJoins(Row start) throws SQLException {
        // shortcut: no limit on the number of paths, add one if tables grow beyond the small sample data
        List<Path> paths = List.of(new Path(Map.of(start.table().name(), start), Map.of()));
        var joined = new HashSet<>(Set.of(start.table().name()));
        while (joined.size() < query.tables().size()) {
            SampleTables.Table next = nextTable(joined);
            var longerPaths = new ArrayList<Path>();
            for (Path path : paths) {
                longerPaths.addAll(follow(path, next));
            }
            paths = longerPaths;
            joined.add(next.name());
        }
        return paths;
    }

    /** The first table in the query that is not joined yet but is linked to one that is. */
    private SampleTables.Table nextTable(Set<String> joined) {
        for (String name : query.tables()) {
            if (joined.contains(name)) {
                continue;
            }
            for (Join join : query.joins()) {
                String left = join.left().table();
                String right = join.right().table();
                if (left.equals(name) && joined.contains(right) || right.equals(name) && joined.contains(left)) {
                    return SampleTables.find(name);
                }
            }
        }
        throw new IllegalStateException("QueryParser accepted tables that are not connected");
    }

    /** Continues a path with each row of the next table that fits, or without one, and records what happened. */
    private List<Path> follow(Path path, SampleTables.Table next) throws SQLException {
        Lost before = lostLink(next, path);
        if (before != null) {
            return List.of(path.withLost(next.name(), before));
        }
        List<Link> links = linksTo(next, path.found());
        List<Link> empty = links.stream().filter(link -> link.value() == null).toList();
        if (!empty.isEmpty()) {
            empty.forEach(link -> recordEmptyLink(link, next));
            links = links.stream().filter(link -> link.value() != null).toList();
        }
        List<Row> fromRows = links.stream().map(Link::from).distinct().toList();
        // The other joins to this table can still fail on their own.
        List<Row> matches = links.isEmpty() ? List.of() : findRows(next,
                links.stream().map(Link::nextColumn).toList(), links.stream().map(Link::value).toList());
        if (matches.isEmpty() && !links.isEmpty()) {
            recordNoMatch(fromRows, next, List.copyOf(new LinkedHashSet<>(links.stream().map(Link::join).toList())));
        }
        if (!empty.isEmpty() || matches.isEmpty()) {
            String who = empty.isEmpty() ? describeAll(fromRows) : empty.get(0).from().describe();
            return List.of(path.withLost(next.name(), new Lost(who, next.label())));
        }
        for (Row match : matches) {
            steps.add("Matched " + describeAll(fromRows) + " to " + match.describe() + ".");
        }
        return matches.stream().map(match -> path.withFound(next.name(), match)).toList();
    }

    /** Finding this table may need a table that is already lost. Returns null when it does not. */
    private Lost lostLink(SampleTables.Table next, Path path) {
        for (Join join : query.joins()) {
            String left = join.left().table();
            String right = join.right().table();
            String other = left.equals(next.name()) ? right : right.equals(next.name()) ? left : null;
            if (other != null && path.lost().containsKey(other)) {
                return path.lost().get(other);
            }
        }
        return null;
    }

    private List<Link> linksTo(SampleTables.Table next, Map<String, Row> path) {
        var links = new ArrayList<Link>();
        for (Join join : query.joins()) {
            addLink(links, join, join.left(), join.right(), next, path);
            addLink(links, join, join.right(), join.left(), next, path);
        }
        return links;
    }

    private static void addLink(
            List<Link> links, Join join, ColumnRef to, ColumnRef from, SampleTables.Table next, Map<String, Row> path) {
        if (to.table().equals(next.name()) && path.containsKey(from.table())) {
            links.add(new Link(to.column(), path.get(from.table()), from.column(), join));
        }
    }

    private void recordEmptyLink(Link link, SampleTables.Table next) {
        String who = link.from().describe();
        String label = next.label();
        // The empty column says what is not assigned: driver_id means a driver, whatever table the query joins to it.
        String empty = link.fromColumn().replaceFirst("_id$", "");
        String sentence = who + " has no " + empty + " assigned";
        if (empty.equals(label)) {
            steps.add("Looked for " + Wording.withArticle(label) + " for " + who + ". None is assigned.");
        } else {
            steps.add("Looked for " + Wording.withArticle(label) + " using the " + empty + " of " + who + ". None is assigned.");
            sentence += ", and this query uses the " + empty + " to look for " + Wording.withArticle(label);
        }
        addCause(Reason.LINK_EMPTY, List.of(link.from()), next.name(), List.of(link.join()), sentence);
    }

    private void recordNoMatch(List<Row> rows, SampleTables.Table next, List<Condition> joins) {
        String who = describeAll(rows);
        steps.add("Looked for " + Wording.withArticle(next.label()) + " for " + who + ". None matches.");
        String sentence = rows.size() > 1 ? "no " + next.label() + " matches both " + who
                : joins.size() > 1 ? who + " has no " + next.label() + " that matches all its join conditions"
                : who + " has no matching " + next.label();
        addCause(Reason.NO_MATCH, rows, next.name(), joins, sentence);
    }

    private void addCause(
            Reason reason, List<Row> rows, String missingTable, List<Condition> conditions, String sentence) {
        causes.add(new Cause(reason, rows.stream().map(row -> new RowRef(row.table().name(), row.id())).toList(),
                missingTable, conditions, sentence));
    }

    private List<Row> findRows(SampleTables.Table table, List<String> columns, List<?> values) throws SQLException {
        String sql = "SELECT * FROM " + table.name() + " WHERE " + String.join(" = ? AND ", columns) + " = ? ORDER BY id";
        try (var statement = db.prepareStatement(sql)) {
            bind(statement, values);
            try (var result = statement.executeQuery()) {
                var rows = new ArrayList<Row>();
                while (result.next()) {
                    var row = new LinkedHashMap<String, Object>();
                    for (String column : table.columns().keySet()) {
                        row.put(column, result.getObject(column));
                    }
                    long id = ((Number) row.get("id")).longValue();
                    rows.add(new Row(table, id, describe(table, id, row), row));
                }
                return rows;
            }
        }
    }

    /** "Maria", or "order 12" when there is no name, or "customer Maria (id 2)" when the name is shared. */
    private String describe(SampleTables.Table table, long id, Map<String, Object> values) {
        String name = table.nameColumn() == null ? "" : (String) values.get(table.nameColumn());
        if (name.isBlank()) {
            return table.label() + " " + id;
        }
        return sharedNames.contains(name) ? table.label() + " " + name + " (id " + id + ")" : name;
    }

    private static Set<String> findSharedNames(Connection db) throws SQLException {
        var everyName = SampleTables.TABLES.stream()
                .filter(table -> table.nameColumn() != null)
                .map(table -> "SELECT " + table.nameColumn() + " AS name FROM " + table.name())
                .toList();
        String sql = "SELECT name FROM (" + String.join(" UNION ALL ", everyName)
                + ") AS names GROUP BY name HAVING count(*) > 1";
        try (var statement = db.prepareStatement(sql); var result = statement.executeQuery()) {
            var names = new HashSet<String>();
            while (result.next()) {
                names.add(result.getString("name"));
            }
            return names;
        }
    }

    static void bind(PreparedStatement statement, List<?> values) throws SQLException {
        for (int i = 0; i < values.size(); i++) {
            statement.setObject(i + 1, values.get(i));
        }
    }

    private static String describeAll(List<Row> rows) {
        return String.join(" and ", rows.stream().map(Row::describe).toList());
    }
}
