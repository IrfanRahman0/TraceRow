package missingrow;

import static org.junit.jupiter.api.Assertions.assertEquals;

import missingrow.ParsedQuery.ColumnRef;
import missingrow.ParsedQuery.Filter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class WordingTest {
    /** Columns: table, row id, column, its value, operator, the filter's value, the sentence. "-" means empty. */
    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            orders    | 13 | status      | UNPAID | =           | PAID | order 13 has status UNPAID, but the query only keeps PAID
            orders    | 12 | status      | PAID   | <>          | PAID | order 12 has status PAID, but the query leaves out PAID
            orders    | 12 | status      | PAID   | !=          | PAID | order 12 has status PAID, but the query leaves out PAID
            orders    | 12 | status      | OPEN   | >           | PAID | order 12 has status OPEN, but the query only keeps statuses after PAID
            orders    | 12 | status      | OPEN   | >=          | PAID | order 12 has status OPEN, but the query only keeps statuses from PAID onwards
            orders    | 12 | status      | PAID   | <           | OPEN | order 12 has status PAID, but the query only keeps statuses before OPEN
            orders    | 12 | status      | PAID   | <=          | OPEN | order 12 has status PAID, but the query only keeps statuses up to OPEN
            orders    | 12 | status      | PAID   | IS NULL     | -    | order 12 has status PAID, but the query only keeps orders without a status
            orders    | 12 | id          | 12     | =           | 5    | order 12 has id 12, but the query only keeps id 5
            orders    | 12 | id          | 12     | >           | 12   | order 12 has id 12, but the query only keeps ids above 12
            orders    | 12 | id          | 12     | >=          | 13   | order 12 has id 12, but the query only keeps ids of 13 or more
            orders    | 12 | id          | 12     | <           | 12   | order 12 has id 12, but the query only keeps ids below 12
            orders    | 12 | id          | 12     | <=          | 11   | order 12 has id 12, but the query only keeps ids of 11 or less
            orders    | 12 | id          | 12     | <>          | 12   | order 12 has id 12, but the query leaves out id 12
            orders    | 12 | customer_id | 2      | =           | 1    | order 12 has customer 2, but the query only keeps customer 1
            orders    | 12 | driver_id   | -      | =           | 1    | order 12 has no driver assigned, but the query only keeps driver 1
            orders    | 12 | driver_id   | -      | >           | 3    | order 12 has no driver assigned, but the query only keeps driver ids above 3
            orders    | 12 | driver_id   | -      | <>          | 1    | order 12 has no driver assigned, but the query only keeps orders with a driver other than driver 1
            orders    | 12 | driver_id   | -      | IS NOT NULL | -    | order 12 has no driver assigned, but the query only keeps orders with one
            orders    | 11 | driver_id   | 1      | IS NULL     | -    | order 11 has a driver assigned, but the query only keeps orders without one
            customers | 2  | name        | Maria  | =           | Alex | customer 2 has the name Maria, but the query only keeps Alex
            """)
    void explainsAFailedFilter(String table, long id, String column, String actual, String operator, String wanted,
            String sentence) {
        assertEquals(sentence, Wording.failedFilter(SampleTables.find(table), id, value(column, actual),
                new Filter(new ColumnRef(table, column), operator, value(column, wanted))));
    }

    static Object value(String column, String text) {
        if (text.equals("-")) {
            return null;
        }
        return column.endsWith("id") ? (Object) Long.valueOf(text) : text;
    }

    /** Copied text often holds characters nobody can see. Shown as they are, both values would look the same. */
    @Test
    void showsInvisibleCharactersAndShortensLongText() {
        assertEquals("order 12 has status PAID, but the query only keeps \"PAID<U+00A0>\"", keeps("PAID\u00A0"));
        assertEquals("order 12 has status PAID, but the query only keeps \"PA<U+200B>ID\"", keeps("PA\u200BID"));
        assertEquals("order 12 has status PAID, but the query only keeps \"PAID<U+000A>Note: x\"", keeps("PAID\nNote: x"));
        assertEquals("order 12 has status PAID, but the query only keeps \"<U+001B>[31m\"", keeps("\u001B[31m"));
        assertEquals("order 12 has status PAID, but the query only keeps \"" + "x".repeat(60) + "...\"", keeps("x".repeat(61)));
        assertEquals("order 12 has status PAID, but the query only keeps José O'Neil", keeps("José O'Neil"));
    }

    static String keeps(String wanted) {
        return Wording.failedFilter(SampleTables.find("orders"), 12, "PAID",
                new Filter(new ColumnRef("orders", "status"), "=", wanted));
    }

    /** Without the quotes this would read "has status PAID, but the query only keeps PAID". */
    @Test
    void showsSpacesAndEmptyText() {
        var orders = SampleTables.find("orders");
        var status = new ColumnRef("orders", "status");
        assertEquals("order 12 has status \"PAID \", but the query only keeps PAID",
                Wording.failedFilter(orders, 12, "PAID ", new Filter(status, "=", "PAID")));
        assertEquals("order 12 has an empty status, but the query only keeps PAID",
                Wording.failedFilter(orders, 12, "", new Filter(status, "=", "PAID")));
        assertEquals("order 12 has status PAID, but the query only keeps an empty status",
                Wording.failedFilter(orders, 12, "PAID", new Filter(status, "=", "")));
    }
}
