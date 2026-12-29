package missingrow;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import missingrow.ParsedQuery.Filter;
import missingrow.SuggestedFix.Change;
import missingrow.SuggestedFix.Line;

/**
 * Looks for the smallest change to a query that brings a missing row back.
 * A change turns a JOIN into a LEFT JOIN or removes a filter. PostgreSQL runs every changed query,
 * and only one that returns the row is suggested.
 */
final class FixFinder {
    static final int MAX_TRIES = 100;

    private FixFinder() {}

    /** Only for a row that exists and is missing. Returns null when no simple change brings it back. */
    static SuggestedFix find(Connection db, WrittenQuery query, String table, long id) throws SQLException {
        // Each is a table to LEFT JOIN or a filter to remove. A set, because a filter can be written twice.
        var changes = new LinkedHashSet<Object>(query.parts().tables().subList(1, query.parts().tables().size()));
        changes.addAll(query.parts().filters());
        var options = List.copyOf(changes);

        int tries = 0;
        for (int size = 1; size <= options.size(); size++) {
            int[] chosen = first(size);
            do {
                if (++tries > MAX_TRIES) {
                    return null;
                }
                var leftJoined = new HashSet<String>();
                var removed = new HashSet<Filter>();
                for (int option : chosen) {
                    if (options.get(option) instanceof Filter filter) {
                        removed.add(filter);
                    } else {
                        leftJoined.add((String) options.get(option));
                    }
                }
                WrittenQuery changed = query.changed(leftJoined, removed);
                Counts after = count(db, changed, table, id);
                if (after.picked() > 0) {
                    // Both kinds of change only ever add rows, so everything returned before is still there.
                    int otherNewRows = after.all() - after.picked() - count(db, query, table, id).all();
                    List<Line> lines = lines(query, leftJoined, removed);
                    return new SuggestedFix(Wording.fix(query.parts(), leftJoined, removed), join(lines), lines, otherNewRows,
                            QueryResults.of(db, changed, table, id), QueryResults.rowsInResults(db, changed, table));
                }
            } while (next(chosen, options.size()));
        }
        return null;
    }

    private static int[] first(int size) {
        int[] chosen = new int[size];
        for (int i = 0; i < size; i++) {
            chosen[i] = i;
        }
        return chosen;
    }

    /** Moves on to the next combination of the same size. Returns false after the last one. */
    private static boolean next(int[] chosen, int optionCount) {
        for (int i = 0; i < chosen.length; i++) {
            int limit = i + 1 < chosen.length ? chosen[i + 1] : optionCount;
            if (chosen[i] + 1 < limit) {
                chosen[i]++;
                return true;
            }
            chosen[i] = i;
        }
        return false;
    }

    /** @param picked how many of the rows come from the missing row */
    private record Counts(int all, int picked) {}

    private static Counts count(Connection db, WrittenQuery query, String table, long id) throws SQLException {
        var values = new ArrayList<Object>(List.of(id));
        String sql = "SELECT count(*), count(*) FILTER (WHERE " + table + ".id = ?)" + query.fromAndWhere(values);
        try (var statement = db.prepareStatement(sql)) {
            Explainer.bind(statement, values);
            try (var result = statement.executeQuery()) {
                result.next();
                return new Counts(result.getInt(1), result.getInt(2));
            }
        }
    }

    private static List<Line> lines(WrittenQuery query, Set<String> leftJoined, Set<Filter> removed) {
        var lines = new ArrayList<Line>();
        lines.add(new Line(query.text().select(), Change.SAME));
        lines.add(new Line(query.text().from(), Change.SAME));
        for (int i = 0; i < query.joinedTables().size(); i++) {
            boolean left = leftJoined.contains(query.joinedTables().get(i).table());
            lines.add(new Line((left ? "LEFT JOIN " : "JOIN ") + query.text().joins().get(i), left ? Change.CHANGED : Change.SAME));
        }
        boolean isFirstKept = true;
        for (int i = 0; i < query.parts().filters().size(); i++) {
            boolean isRemoved = removed.contains(query.parts().filters().get(i));
            boolean startsWhere = isRemoved ? i == 0 : isFirstKept;
            lines.add(new Line((startsWhere ? "WHERE " : "AND ") + query.text().filters().get(i),
                    isRemoved ? Change.REMOVED : Change.SAME));
            isFirstKept &= isRemoved;
        }
        if (query.text().orderBy() != null) {
            lines.add(new Line(query.text().orderBy(), Change.SAME));
        }
        return List.copyOf(lines);
    }

    private static String join(List<Line> lines) {
        return String.join("\n", lines.stream().filter(line -> line.change() != Change.REMOVED).map(Line::text).toList());
    }
}
