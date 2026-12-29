package missingrow;

import java.util.List;

/** The parts of a query the tool understands. Tables use their real names, never aliases. */
record ParsedQuery(List<String> tables, List<Join> joins, List<Filter> filters) {
    record ColumnRef(String table, String column) {}

    /** Something a row must pass to be in the results. */
    sealed interface Condition permits Join, Filter {}

    /** Two columns that must be equal. They are kept in alphabetical order, so a = b and b = a are the same join. */
    record Join(ColumnRef left, ColumnRef right) implements Condition {
        Join {
            if (left.toString().compareTo(right.toString()) > 0) {
                ColumnRef first = right;
                right = left;
                left = first;
            }
        }
    }

    /**
     * A column compared with a value, which is a Long or a String.
     * The value is null when the operator is IS NULL or IS NOT NULL.
     */
    record Filter(ColumnRef column, String operator, Object value) implements Condition {}
}
