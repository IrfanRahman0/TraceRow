package missingrow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MainTest {
    record Result(int exitCode, String out, String err) {}

    static Result run(String... args) {
        var out = new ByteArrayOutputStream();
        var err = new ByteArrayOutputStream();
        int exitCode = Main.run(args, new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        return new Result(exitCode, text(out), text(err));
    }

    static String text(ByteArrayOutputStream bytes) {
        return bytes.toString(StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    @Test
    void printsTheMariaExplanation() {
        assertEquals(new Result(0, """
                Maria is missing because order 12 has no driver assigned.

                How we found it:
                  1. Found Maria in customers.
                  2. Matched Maria to order 12.
                  3. Looked for a driver for order 12. None is assigned.
                  4. Checked the status of order 12. PAID passes the filter.
                """, ""), run("examples/maria.sql", "customers", "2"));
    }

    @Test
    void printsTheOmarExplanation() {
        assertEquals(new Result(0, """
                Omar is missing because order 13 has status UNPAID, but the query only keeps PAID.

                How we found it:
                  1. Found Omar in customers.
                  2. Matched Omar to order 13.
                  3. Matched order 13 to Sam.
                  4. Checked the status of order 13. It is UNPAID, so the filter removes it.
                """, ""), run("examples/maria.sql", "customers", "4"));
    }

    @Test
    void printsTheLeeExplanation() {
        assertEquals(new Result(0, """
                Lee is missing for 2 reasons:
                  - Order 14 has no driver assigned.
                  - Order 15 has status UNPAID, but the query only keeps PAID.

                Lee needs only one order without problems.

                How we found it:
                  1. Found Lee in customers.
                  2. Matched Lee to order 14.
                  3. Matched Lee to order 15.
                  4. Looked for a driver for order 14. None is assigned.
                  5. Matched order 15 to Sam.
                  6. Checked the status of order 14. PAID passes the filter.
                  7. Checked the status of order 15. It is UNPAID, so the filter removes it.
                """, ""), run("examples/maria.sql", "customers", "5"));
    }

    @Test
    void printsTheJohnExplanation() {
        assertEquals(new Result(0, """
                John is missing for 2 reasons:
                  - Order 16 has no driver assigned.
                  - Order 16 has status UNPAID, but the query only keeps PAID.

                Both must be solved.

                How we found it:
                  1. Found John in customers.
                  2. Matched John to order 16.
                  3. Looked for a driver for order 16. None is assigned.
                  4. Checked the status of order 16. It is UNPAID, so the filter removes it.
                """, ""), run("examples/maria.sql", "customers", "6"));
    }

    @Test
    void printsNotesLast(@TempDir Path folder) throws Exception {
        Path file = folder.resolve("query.sql");
        Files.writeString(file, """
                SELECT o.id FROM orders o JOIN drivers d ON d.id = o.driver_id WHERE d.name = 'Sam'
                """);
        assertEquals(new Result(0, """
                Order 12 is missing because order 12 has no driver assigned.

                How we found it:
                  1. Found order 12 in orders.
                  2. Looked for a driver for order 12. None is assigned.

                Note: The filter on the driver's name was not checked, because no driver was found.
                """, ""), run(file.toString(), "orders", "12"));
    }

    @Test
    void printsOnlyTheAnswerWhenThereAreNoSteps() {
        assertEquals(new Result(0, "Alex is not missing. The query already returns this row.\n", ""),
                run("examples/maria.sql", "customers", "1"));
    }

    @Test
    void readsFilesThatStartWithAnInvisibleMarker(@TempDir Path folder) throws Exception {
        Path file = folder.resolve("query.sql");
        Files.writeString(file, "\uFEFFSELECT name FROM customers");
        assertEquals(new Result(0, "Alex is not missing. The query already returns this row.\n", ""),
                run(file.toString(), "customers", "1"));
    }

    @Test
    void explainsHowToRunIt() {
        assertBadInput("Usage: <query file> <table> <id>");
    }

    @Test
    void reportsAMissingFile() {
        assertBadInput("Could not read the file nope.sql", "nope.sql", "customers", "2");
    }

    @Test
    void reportsAnIdThatIsNotANumber() {
        assertBadInput("The id must be a whole number", "examples/maria.sql", "customers", "two");
    }

    /** Points the database library at a file where it needs a folder, so PostgreSQL cannot start. */
    @Test
    void reportsADatabaseThatCannotStart(@TempDir Path folder) throws Exception {
        Path file = Files.createFile(folder.resolve("not-a-folder"));
        System.setProperty("ot.epg.working-dir", file.toString());
        try {
            assertBadInput("The sample database had a problem", "examples/maria.sql", "customers", "2");
        } finally {
            System.clearProperty("ot.epg.working-dir");
        }
    }

    static void assertBadInput(String expected, String... args) {
        Result result = run(args);
        assertEquals(1, result.exitCode());
        assertEquals("", result.out());
        assertTrue(result.err().contains(expected), result.err());
    }
}
