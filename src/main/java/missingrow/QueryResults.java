package missingrow;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * What a query returns.
 *
 * @param more true when there are more rows than are listed here
 */
record QueryResults(List<String> columns, List<Row> rows, boolean more) {
    static final int MAX_ROWS = 100;

    /**
     * @param picked true when this row comes from the row the visitor asked about
     * @param cells the values as text, with null for an empty one
     */
    record Row(boolean picked, List<String> cells) {}

    static QueryResults of(Connection db, WrittenQuery query, String table, long id) throws SQLException {
        var values = new ArrayList<Object>(List.of(id));
        var selected = new ArrayList<>(List.of(table + ".id = ?"));
        query.columns().forEach(shown -> selected.add(WrittenQuery.sqlName(shown.column())));
        String fromAndWhere = query.fromAndWhere(values);
        var order = new ArrayList<String>();
        query.orderBy().forEach(sort -> order.add(WrittenQuery.sqlName(sort.column()) + sort.direction()));
        // PostgreSQL may list rows that sort equally in any order. The ids make it the same every time.
        query.parts().tables().forEach(name -> order.add(name + ".id"));
        String sql = "SELECT " + String.join(", ", selected) + fromAndWhere
                + " ORDER BY " + String.join(", ", order) + " LIMIT " + (MAX_ROWS + 1);

        var rows = new ArrayList<Row>();
        try (var statement = db.prepareStatement(sql)) {
            Explainer.bind(statement, values);
            try (var result = statement.executeQuery()) {
                while (result.next()) {
                    var cells = new ArrayList<String>();
                    for (int i = 0; i < query.columns().size(); i++) {
                        cells.add(result.getString(i + 2)); // column 1 says whether this is the picked row
                    }
                    rows.add(new Row(result.getBoolean(1), cells));
                }
            }
        }
        boolean more = rows.size() > MAX_ROWS;
        return new QueryResults(query.columns().stream().map(WrittenQuery.Shown::title).toList(),
                List.copyOf(more ? rows.subList(0, MAX_ROWS) : rows), more);
    }

    /** The ids of the rows of this table that are in the results, each once. */
    static List<Long> rowsInResults(Connection db, WrittenQuery query, String table) throws SQLException {
        var values = new ArrayList<Object>();
        String sql = "SELECT DISTINCT " + table + ".id" + query.fromAndWhere(values)
                + " AND " + table + ".id IS NOT NULL ORDER BY 1";
        try (var statement = db.prepareStatement(sql)) {
            Explainer.bind(statement, values);
            try (var result = statement.executeQuery()) {
                var ids = new ArrayList<Long>();
                while (result.next()) {
                    ids.add(result.getLong(1));
                }
                return ids;
            }
        }
    }
}
