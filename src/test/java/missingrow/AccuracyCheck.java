package missingrow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import missingrow.Explanation.Status;
import missingrow.RandomCheckTest.Shape;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Asks TraceRow and Claude the same questions and counts how often each one names exactly the right causes.
 * The correct answers come from PostgreSQL, through the separate method in RandomCheckTest.
 * It uses the Claude plan that Claude Code is signed in to, so its name keeps it out of the normal test run:
 * mvnw test -Dtest=AccuracyCheck -Daccuracy=practice (or real, or add -Dclaude=no to only make the questions)
 */
class AccuracyCheck {
    static final String MODEL = "claude-opus-5-6";
    static final String EFFORT = "high";
    static final JsonMapper JSON = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();

    /** @param causes the correct answer, or an empty set when the row is not missing */
    record Question(int number, String text, TreeSet<String> causes, boolean traceRowIsRight, boolean traceRowSawMissing) {
        boolean missing() {
            return !causes.isEmpty();
        }
    }

    /** @param causes null when the reply could not be read */
    record Reply(Boolean missing, TreeSet<String> causes) {
        boolean isRight(Question question) {
            return causes != null && missing == question.missing() && causes.equals(question.causes());
        }
    }

    @Test
    void compare() throws Exception {
        boolean real = System.getProperty("accuracy", "practice").equals("real");
        List<Question> questions = real ? questions(20270401, 40, 40, 20) : questions(7, 4, 4, 2);
        Path folder = Files.createDirectories(Path.of("accuracy", real ? "real" : "practice"));
        Files.writeString(folder.resolve("questions.json"), JSON.writeValueAsString(questions));
        if (System.getProperty("claude", "yes").equals("no")) {
            return;
        }

        // One try for each question. A reply that is already saved is kept, so a stopped run can go on.
        Path empty = Files.createTempDirectory("accuracy");
        var asked = new ArrayList<Callable<Void>>();
        for (Question question : questions) {
            Path saved = folder.resolve("claude-%03d.json".formatted(question.number()));
            if (!Files.exists(saved)) {
                asked.add(() -> {
                    askClaude(question.text(), saved, empty);
                    return null;
                });
            }
        }
        try (var several = Executors.newFixedThreadPool(3)) {
            for (var answer : several.invokeAll(asked)) {
                answer.get();
            }
        }
        writeScores(folder, questions);
    }

    private static List<Question> questions(long seed, int oneCause, int severalCauses, int notMissing) throws Exception {
        var random = new Random(seed);
        var questions = new ArrayList<Question>();
        var used = new HashSet<String>();
        int[] left = {notMissing, oneCause, severalCauses};
        try (var database = SampleDatabase.start();
             var writable = database.connectWritable();
             var db = database.connect()) {
            while (questions.size() < oneCause + severalCauses + notMissing) {
                RandomCheckTest.fillWithRandomRows(random, writable);
                Shape shape = RandomCheckTest.SHAPES.get(random.nextInt(RandomCheckTest.SHAPES.size()));
                List<String> filters = RandomCheckTest.randomFilters(random, shape);
                String table = shape.tables().get(random.nextInt(shape.tables().size()));
                int id = 1 + random.nextInt(9);
                if (!RandomCheckTest.exists(db, "SELECT 1 FROM " + table + " WHERE id = " + id)) {
                    continue;
                }
                String sql = RandomCheckTest.queryText(shape, filters);
                var causes = new TreeSet<String>();
                if (!RandomCheckTest.exists(db, sql + (filters.isEmpty() ? " WHERE " : " AND ") + table + ".id = " + id)) {
                    RandomCheckTest.findCauses(db, shape, filters, table, id, causes);
                    assertTrue(!causes.isEmpty(), "missing without a cause: " + sql);
                }
                int kind = Math.min(causes.size(), 2);
                String text = "Query:\n" + sql + "\n\n" + rows(db) + "Row to explain: " + table + " " + id + "\n";
                if (left[kind] == 0 || !used.add(text)) {
                    continue;
                }
                left[kind]--;
                Explanation answer = Explainer.explain(db, sql, table, id);
                var found = new TreeSet<>(answer.causes().stream().map(RandomCheckTest::asText).toList());
                boolean sawMissing = answer.status() == Status.EXPLAINED;
                assertTrue(sawMissing || answer.status() == Status.NOT_MISSING, sql);
                questions.add(new Question(questions.size() + 1, text, causes,
                        sawMissing != causes.isEmpty() && found.equals(causes), sawMissing));
            }
        }
        return questions;
    }

    private static String rows(Connection db) throws SQLException {
        var text = new StringBuilder();
        for (String table : List.of("customers (id, name)", "drivers (id, name)", "orders (id, customer_id, driver_id, status)")) {
            text.append(table).append(":\n");
            String name = table.substring(0, table.indexOf(' '));
            for (List<String> row : QueryResultsTest.fromPostgres(db, "SELECT * FROM " + name + " ORDER BY id")) {
                text.append(String.join(", ", row.stream().map(value -> value == null ? "NULL" : value).toList())).append('\n');
            }
            text.append('\n');
        }
        return text.toString();
    }

    /** A fresh Claude in an empty folder, with no tools, no memory and none of this project's files. */
    private static void askClaude(String question, Path saved, Path empty) throws Exception {
        Path input = Files.writeString(Files.createTempFile("question", ".txt"), question);
        Path output = Files.createTempFile("reply", ".json");
        var claude = new ProcessBuilder("claude", "--print", "--safe-mode", "--tools", "", "--strict-mcp-config",
                "--no-session-persistence", "--model", MODEL, "--effort", EFFORT, "--output-format", "json",
                "--system-prompt-file", Path.of("accuracy", "instructions.md").toAbsolutePath().toString())
                .directory(empty.toFile()).redirectInput(input.toFile()).redirectOutput(output.toFile())
                .redirectError(ProcessBuilder.Redirect.DISCARD);
        // Only the plan's own sign-in may be used, never a paid API key.
        claude.environment().keySet().removeIf(name -> name.startsWith("CLAUDE") || name.startsWith("ANTHROPIC"));
        Process running = claude.start();
        if (!running.waitFor(10, TimeUnit.MINUTES)) {
            running.destroyForcibly();
            throw new IOException("Claude did not answer in 10 minutes: " + saved);
        }
        String text = Files.readString(output);
        JsonNode reply;
        try {
            reply = JSON.readTree(text);
        } catch (RuntimeException e) {
            throw new IOException("Claude Code did not start properly: " + text, e);
        }
        // Not signed in, or the plan's limit was reached: that says nothing about the answer, so it is not scored.
        if (reply.path("is_error").asBoolean(true)) {
            throw new IOException("Claude Code could not ask: " + reply.path("result").asString(""));
        }
        assertEquals(1, reply.path("num_turns").asInt(), "Claude took more than one step");
        var kept = JSON.createObjectNode();
        kept.set("reply", reply.path("result"));
        kept.set("stop_reason", reply.path("stop_reason"));
        kept.set("duration_ms", reply.path("duration_ms"));
        kept.set("usage", reply.path("modelUsage"));
        Files.writeString(saved, JSON.writeValueAsString(kept));
    }

    static Reply read(String reply) {
        try {
            JsonNode answer = JSON.readTree(reply.substring(reply.indexOf('{'), reply.lastIndexOf('}') + 1));
            if (!answer.path("missing").isBoolean() || !answer.path("causes").isArray()) {
                return new Reply(null, null);
            }
            var causes = new TreeSet<String>();
            for (JsonNode cause : answer.path("causes")) {
                var rows = new TreeSet<String>();
                cause.path("rows").forEach(row -> rows.add(row.asString().strip()));
                String kind = cause.path("kind").asString();
                String what = cause.path("what").asString().strip().replaceAll("\\s+", " ");
                causes.add((kind.equals("FILTER") ? "" : kind + " ") + what + " " + rows);
            }
            return new Reply(answer.path("missing").asBoolean(), causes);
        } catch (RuntimeException e) {
            return new Reply(null, null);
        }
    }

    private static void writeScores(Path folder, List<Question> questions) throws IOException {
        var groups = List.of("Missing for one reason", "Missing for several reasons", "Not missing");
        int[][] right = new int[3][3];
        int unreadable = 0;
        int claudeMissing = 0;
        var wrong = new StringBuilder();
        for (Question question : questions) {
            int group = question.causes().isEmpty() ? 2 : question.causes().size() == 1 ? 0 : 1;
            Reply reply = read(JSON.readTree(Files.readString(
                    folder.resolve("claude-%03d.json".formatted(question.number())))).path("reply").asString(""));
            right[group][0]++;
            right[group][1] += question.traceRowIsRight() ? 1 : 0;
            right[group][2] += reply.isRight(question) ? 1 : 0;
            unreadable += reply.causes() == null ? 1 : 0;
            claudeMissing += reply.missing() != null && reply.missing() == question.missing() ? 1 : 0;
            if (!reply.isRight(question)) {
                wrong.append("- Question ").append(question.number()).append(": correct ").append(question.causes())
                        .append(", Claude ").append(reply.causes()).append('\n');
            }
        }
        long traceRowMissing = questions.stream().filter(q -> q.traceRowSawMissing() == q.missing()).count();
        var text = new StringBuilder("| Exactly the right causes | Questions | TraceRow | " + MODEL + " |\n|---|---|---|---|\n");
        for (int i = 0; i < 3; i++) {
            text.append("| %s | %d | %d | %d |\n".formatted(groups.get(i), right[i][0], right[i][1], right[i][2]));
        }
        text.append("| **All** | %d | %d | %d |\n".formatted(questions.size(), right[0][1] + right[1][1] + right[2][1],
                right[0][2] + right[1][2] + right[2][2]));
        text.append("\nRight about whether the row is missing: TraceRow %d, Claude %d. Replies that could not be read: %d.\n"
                .formatted(traceRowMissing, claudeMissing, unreadable));
        Files.writeString(folder.resolve("scores.md"), text + "\nWhat Claude got wrong:\n\n" + wrong);
        System.out.println(text);
    }
}
