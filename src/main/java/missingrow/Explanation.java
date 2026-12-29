package missingrow;

import java.util.List;
import missingrow.ParsedQuery.Condition;

/**
 * The answer.
 *
 * @param message the whole answer when there is one cause, or a heading for the list of causes
 * @param closing what has to be solved when there are several causes, or null when that is not certain
 * @param steps how the causes were found
 * @param notes what could not be checked
 */
record Explanation(
        Status status, String message, List<Cause> causes, String closing, List<String> steps, List<String> notes) {
    enum Status { EXPLAINED, NOT_MISSING, ROW_NOT_FOUND, UNSUPPORTED }

    enum Reason {
        /** The column that should point to the next table is empty. */
        LINK_EMPTY,
        /** The next table has no row that fits. */
        NO_MATCH,
        /** The value does not pass a WHERE filter. */
        FILTER_FAILED,
        /** The filtered column is empty, and the filter needs a value. */
        FILTER_EMPTY
    }

    record RowRef(String table, long id) {}

    /**
     * One problem that keeps the row out of the results.
     *
     * @param rows where the trail stopped. More than one means nothing fits them together.
     * @param missingTable the table where nothing was found, or null for a filter
     * @param conditions the parts of the query that were not met
     */
    record Cause(Reason reason, List<RowRef> rows, String missingTable, List<Condition> conditions, String sentence) {}

    /** An answer that needs no steps or causes. */
    static Explanation of(Status status, String message) {
        return new Explanation(status, message, List.of(), null, List.of(), List.of());
    }
}
