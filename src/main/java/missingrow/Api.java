package missingrow;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import missingrow.Explanation.Status;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.json.JsonMapper;

/** The three requests the page can make. Every request is checked and limited before the engine sees it. */
@RestController
class Api {
    /** More than the longest allowed query needs, even when every character takes the most room. */
    private static final int MAX_BYTES = 40_000;

    /** How long a visitor may take to send a question. */
    private static final Duration LONGEST_READ = Duration.ofSeconds(5);

    private static final String UNREADABLE = "This request could not be read.";

    /** Refuses values of the wrong kind instead of guessing, such as 2.5 for a row's id. */
    private static final JsonMapper JSON = JsonMapper.builder()
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .build();

    record Question(String query, String table, Long primaryKey) {}

    /** @param rowsInResults null when the query cannot be used, and then the message says why */
    record InResults(List<Long> rowsInResults, String message) {}

    record SampleTable(String name, String label, List<String> columns, List<SampleRow> rows) {}

    record SampleRow(long id, String name, List<String> cells) {}

    record Problem(String message) {}

    /** The request cannot be answered as it is. The message is shown to the visitor. */
    private static final class RefusedException extends RuntimeException {
        private final HttpStatus status;

        RefusedException(HttpStatus status, String message) {
            super(message);
            this.status = status;
        }
    }

    private final Connections connections;
    private final RateLimiter questions;
    private final RateLimiter updates;
    private final List<SampleTable> tables;

    Api(Connections connections, RateLimiter questions, RateLimiter updates) throws SQLException {
        this.connections = connections;
        this.questions = questions;
        this.updates = updates;
        this.tables = connections.use(Api::readTables); // the data never changes, so it is read only once
    }

    @GetMapping("/tables")
    List<SampleTable> tables() {
        return tables;
    }

    /** Which rows of a table are in the results. The page asks this while the visitor edits the query. */
    @PostMapping(path = "/results", consumes = MediaType.APPLICATION_JSON_VALUE)
    InResults results(HttpServletRequest request) throws SQLException {
        Question question = read(request, updates);
        WrittenQuery query;
        try {
            query = QueryParser.parseWritten(question.query());
        } catch (QueryParser.UnsupportedQueryException e) {
            return new InResults(null, e.getMessage());
        }
        if (!query.parts().tables().contains(question.table())) {
            return new InResults(null, Explainer.notUsed(question.table()));
        }
        return new InResults(connections.use(db -> QueryResults.rowsInResults(db, query, question.table())), null);
    }

    @PostMapping(path = "/explain", consumes = MediaType.APPLICATION_JSON_VALUE)
    Answer explain(HttpServletRequest request) throws SQLException {
        Question question = read(request, questions);
        if (question.primaryKey() == null) {
            throw new RefusedException(HttpStatus.BAD_REQUEST, "Choose which row is missing.");
        }
        String table = question.table();
        long id = question.primaryKey();
        return connections.use(db -> {
            Explanation found = Explainer.explain(db, question.query(), table, id);
            if (found.status() == Status.UNSUPPORTED) {
                return Answer.of(found, null, null, null);
            }
            WrittenQuery query = QueryParser.parseWritten(question.query());
            SuggestedFix fix = found.status() == Status.EXPLAINED ? FixFinder.find(db, query, table, id) : null;
            return Answer.of(found, query, QueryResults.of(db, query, table, id), fix);
        });
    }

    /** Checks everything about a request except the query itself, which the engine checks. */
    private static Question read(HttpServletRequest request, RateLimiter limiter) {
        // On Vercel this is the visitor's address too, see application-vercel.properties.
        // shortcut: each running copy of the website counts for itself, share the counts if Vercel often runs several
        if (!limiter.allows(request.getRemoteAddr())) {
            throw new RefusedException(HttpStatus.TOO_MANY_REQUESTS,
                    "You have asked a lot of questions. Try again in a minute.");
        }
        // Not every request says how large it is, so never read more than one byte too many.
        byte[] body;
        try {
            body = request.getContentLengthLong() > MAX_BYTES ? null : readInTime(request.getInputStream());
        } catch (IOException e) { // the visitor left, or stopped sending
            throw new RefusedException(HttpStatus.BAD_REQUEST, UNREADABLE);
        }
        if (body == null || body.length > MAX_BYTES) {
            throw new RefusedException(HttpStatus.CONTENT_TOO_LARGE, "This request is too large.");
        }
        Question question;
        try {
            question = JSON.readValue(body, Question.class);
        } catch (JacksonException e) {
            question = null;
        }
        if (question == null) {
            throw new RefusedException(HttpStatus.BAD_REQUEST, UNREADABLE);
        }
        if (question.query() == null || question.query().isBlank()) {
            throw new RefusedException(HttpStatus.BAD_REQUEST, "Write a query first.");
        }
        // The table's name becomes part of SQL, so only a known name may pass.
        if (question.table() == null || SampleTables.find(question.table()) == null) {
            throw new RefusedException(HttpStatus.BAD_REQUEST, "Choose customers, drivers or orders.");
        }
        return question;
    }

    /** Reads at most one byte more than allowed. A single wait for more is limited in application.properties. */
    private static byte[] readInTime(InputStream input) throws IOException {
        long start = System.nanoTime();
        var body = new byte[MAX_BYTES + 1];
        int length = 0;
        while (length < body.length) {
            int more = input.read(body, length, body.length - length);
            if (more < 0) {
                break;
            }
            length += more;
            if (System.nanoTime() - start > LONGEST_READ.toNanos()) {
                throw new IOException("the request took too long to arrive");
            }
        }
        return Arrays.copyOf(body, length);
    }

    private static List<SampleTable> readTables(Connection db) throws SQLException {
        var tables = new ArrayList<SampleTable>();
        for (SampleTables.Table table : SampleTables.TABLES) {
            var columns = List.copyOf(table.columns().keySet());
            var rows = new ArrayList<SampleRow>();
            String sql = "SELECT " + String.join(", ", columns) + " FROM " + table.name() + " ORDER BY id";
            try (var statement = db.prepareStatement(sql); var result = statement.executeQuery()) {
                while (result.next()) {
                    var cells = new ArrayList<String>();
                    for (String column : columns) {
                        cells.add(result.getString(column));
                    }
                    String name = table.nameColumn() == null
                            ? Wording.capitalize(table.label()) + " " + result.getLong("id") : result.getString(table.nameColumn());
                    rows.add(new SampleRow(result.getLong("id"), name, cells));
                }
            }
            tables.add(new SampleTable(table.name(), table.label(), columns, rows));
        }
        return List.copyOf(tables);
    }

    /** Turns every problem into one plain message. Technical details only go to the log. */
    @RestControllerAdvice
    static class Problems {
        @ExceptionHandler
        ResponseEntity<Problem> explain(Exception problem) {
            return switch (problem) {
                case RefusedException refused -> answer(refused.status, refused.getMessage());
                case AsyncRequestNotUsableException left -> null; // the visitor left, so there is no one to tell
                case Connections.BusyException busy -> answer(HttpStatus.SERVICE_UNAVAILABLE,
                        "TraceRow is busy right now. Try again in a moment.");
                case Connections.TooSlowException slow -> answer(HttpStatus.SERVICE_UNAVAILABLE,
                        "This question took too long to answer. Try a shorter query.");
                case ErrorResponse web when web.getStatusCode().is4xxClientError() -> answer(web.getStatusCode(),
                        web.getStatusCode().value() == 404 ? "There is nothing at this address." : UNREADABLE);
                default -> {
                    LoggerFactory.getLogger(Api.class).error("A request failed", problem);
                    yield answer(HttpStatus.INTERNAL_SERVER_ERROR, "Something went wrong on our side. Try again.");
                }
            };
        }

        private static ResponseEntity<Problem> answer(HttpStatusCode status, String message) {
            return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(new Problem(message));
        }
    }
}
