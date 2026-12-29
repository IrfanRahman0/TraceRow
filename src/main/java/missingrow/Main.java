package missingrow;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.sql.SQLException;

/** The terminal program: reads a query file, a table and a row id, then prints why that row is missing. */
final class Main {
    private Main() {}

    public static void main(String[] args) {
        int exitCode = run(args, System.out, System.err);
        if (exitCode != 0) {
            System.exit(exitCode);
        }
    }

    /** Returns 0 when it gives an answer, and 1 for bad input or a database problem. */
    static int run(String[] args, PrintStream out, PrintStream err) {
        if (args.length != 3) {
            err.println("Usage: <query file> <table> <id>");
            err.println("Example: examples/maria.sql customers 2");
            return 1;
        }
        String sql;
        try {
            sql = Files.readString(Path.of(args[0]));
        } catch (IOException | InvalidPathException e) {
            err.println("Could not read the file " + args[0] + ". Check the name, and that it is saved as UTF-8 text.");
            return 1;
        }
        if (sql.startsWith("\uFEFF")) {
            sql = sql.substring(1); // some Windows programs put this invisible marker at the start of a file
        }
        long id;
        try {
            id = Long.parseLong(args[2]);
        } catch (NumberFormatException e) {
            err.println("The id must be a whole number, but it was: " + args[2]);
            return 1;
        }
        try (var database = SampleDatabase.start(); var connection = database.connect()) {
            print(Explainer.explain(connection, sql, args[1], id), out);
            return 0;
        } catch (IOException | SQLException e) {
            err.println("The sample database had a problem. " + e.getMessage());
            return 1;
        }
    }

    private static void print(Explanation answer, PrintStream out) {
        out.println(answer.message());
        if (answer.causes().size() > 1) {
            for (var cause : answer.causes()) {
                out.println("  - " + Wording.capitalize(cause.sentence()) + ".");
            }
        }
        if (answer.closing() != null) {
            out.println();
            out.println(answer.closing());
        }
        if (!answer.steps().isEmpty()) {
            out.println();
            out.println("How we found it:");
            int number = 1;
            for (String step : answer.steps()) {
                out.println("  " + number++ + ". " + step);
            }
        }
        if (!answer.notes().isEmpty()) {
            out.println();
            for (String note : answer.notes()) {
                out.println("Note: " + note);
            }
        }
    }
}
