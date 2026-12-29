package missingrow;

import java.util.List;

/**
 * A changed query that brings the missing row back. It was run in PostgreSQL before being suggested.
 *
 * @param summary what changes, such as "Keep rows that have no matching driver."
 * @param query the changed query, ready to copy
 * @param lines the query line by line, including the lines that were removed
 * @param otherNewRows how many more rows the change brings in, besides the ones for the missing row
 * @param rowsInResults the ids in the missing row's table that the changed query returns
 */
record SuggestedFix(String summary, String query, List<Line> lines, int otherNewRows, QueryResults results,
        List<Long> rowsInResults) {
    enum Change { SAME, CHANGED, REMOVED }

    record Line(String text, Change change) {}
}
