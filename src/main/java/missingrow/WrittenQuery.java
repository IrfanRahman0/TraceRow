package missingrow;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import missingrow.Explanation.Cause;
import missingrow.ParsedQuery.ColumnRef;
import missingrow.ParsedQuery.Condition;
import missingrow.ParsedQuery.Filter;
import missingrow.ParsedQuery.Join;

/**
 * A query together with what never changes an answer: the columns it shows, how it sorts, and its own text.
 *
 * @param joinedTables every table after the first, in the order they are joined
 * @param places where each condition is in the text. A condition written twice has two places.
 */
record WrittenQuery(ParsedQuery parts, List<Shown> columns, List<Sort> orderBy, List<JoinedTable> joinedTables,
        Map<Condition, List<Span>> places, Text text) {
    /** @param keepsAll true for LEFT JOIN, which keeps rows that have no match in this table */
    record JoinedTable(String table, List<Join> on, boolean keepsAll) {}

    /**
     * The visitor's own words, without comments and extra spaces.
     *
     * @param joins what follows each JOIN
     * @param filters each filter, without WHERE or AND
     * @param orderBy null when the query does not sort
     */
    record Text(String select, String from, List<String> joins, List<String> filters, String orderBy) {}

    /** @param title the heading for this column in the results */
    record Shown(ColumnRef column, String title) {}

    /** @param direction what follows the column in ORDER BY, such as " DESC NULLS LAST", or nothing */
    record Sort(ColumnRef column, String direction) {}

    /** From the first character up to, but not including, the end. */
    record Span(int start, int end) {}

    /** The same query with LEFT JOIN for some tables and without some filters. Places and text stay the original's. */
    WrittenQuery changed(Set<String> leftJoined, Set<Filter> removed) {
        var filters = parts.filters().stream().filter(filter -> !removed.contains(filter)).toList();
        var joined = joinedTables.stream()
                .map(join -> leftJoined.contains(join.table()) ? new JoinedTable(join.table(), join.on(), true) : join).toList();
        return new WrittenQuery(new ParsedQuery(parts.tables(), parts.joins(), filters), columns, orderBy, joined, places, text);
    }

    /** The part of the query that decides which rows are in the results. Adds its values to the values to bind. */
    String fromAndWhere(List<Object> values) {
        var sql = new StringBuilder(" FROM " + parts.tables().get(0));
        for (JoinedTable joined : joinedTables) {
            sql.append(joined.keepsAll() ? " LEFT JOIN " : " JOIN ").append(joined.table()).append(" ON ")
                    .append(joined.on().stream().map(join -> sqlName(join.left()) + " = " + sqlName(join.right()))
                            .collect(Collectors.joining(" AND ")));
        }
        sql.append(" WHERE TRUE");
        parts.filters().forEach(filter -> sql.append(" AND ").append(filterSql(filter, values)));
        return sql.toString();
    }

    /** Returns the filter as SQL and adds its value, if it has one, to the values to bind. */
    static String filterSql(Filter filter, List<Object> values) {
        if (filter.value() == null) {
            return sqlName(filter.column()) + " " + filter.operator();
        }
        values.add(filter.value());
        return sqlName(filter.column()) + " " + filter.operator() + " ?";
    }

    static String sqlName(ColumnRef ref) {
        return ref.table() + "." + ref.column();
    }

    /** The parts of the text to highlight for this cause, in the order they appear. */
    List<Span> highlights(Cause cause) {
        return cause.conditions().stream()
                .flatMap(condition -> places.get(condition).stream())
                .distinct()
                .sorted(Comparator.comparingInt(Span::start))
                .toList();
    }
}
