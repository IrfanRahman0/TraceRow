package missingrow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Starts the real website and asks it questions the way a browser does. */
class ApiTest {
    static final JsonMapper JSON = new JsonMapper();
    static final HttpClient BROWSER = HttpClient.newHttpClient();
    static final String BUSY = "TraceRow is busy right now. Try again in a moment.";
    static final String TOO_SLOW = "This question took too long to answer. Try a shorter query.";

    static ConfigurableApplicationContext website;

    static ConfigurableApplicationContext startWebsite(String... settings) {
        return SpringApplication.run(Website.class,
                Stream.concat(Stream.of("--server.port=0"), Stream.of(settings)).toArray(String[]::new));
    }

    @BeforeAll
    static void start() {
        website = startWebsite("--tracerow.questions-per-minute=10000", "--tracerow.updates-per-minute=10000");
    }

    @AfterAll
    static void stop() {
        if (website != null) {
            website.close();
        }
    }

    static HttpRequest.Builder request(ConfigurableApplicationContext site, String path) {
        return HttpRequest.newBuilder(
                URI.create("http://localhost:" + site.getEnvironment().getProperty("local.server.port") + path));
    }

    static HttpResponse<String> send(HttpRequest request) throws Exception {
        return BROWSER.send(request, BodyHandlers.ofString());
    }

    static HttpResponse<String> post(ConfigurableApplicationContext site, String path, String body) throws Exception {
        return send(request(site, path).header("Content-Type", "application/json")
                .POST(BodyPublishers.ofString(body)).build());
    }

    static String question(String query, String table, long id) {
        return JSON.writeValueAsString(Map.of("query", query, "table", table, "primaryKey", id));
    }

    static JsonNode explain(String query, String table, long id) throws Exception {
        var response = post(website, "/explain", question(query, table, id));
        assertEquals(200, response.statusCode(), response.body());
        return JSON.readTree(response.body());
    }

    static JsonNode results(String query, String table) throws Exception {
        var response = post(website, "/results", JSON.writeValueAsString(Map.of("query", query, "table", table)));
        assertEquals(200, response.statusCode(), response.body());
        return JSON.readTree(response.body());
    }

    /** A refused request has one plain message and nothing else. */
    static void assertRefused(int status, String message, HttpResponse<String> response) {
        assertEquals(status + " " + JSON.writeValueAsString(Map.of("message", message)),
                response.statusCode() + " " + response.body());
    }

    @Test
    void explainsMaria() throws Exception {
        JsonNode expected = JSON.readTree("""
                {
                  "status": "EXPLAINED",
                  "message": "Maria is missing because order 12 has no driver assigned.",
                  "causes": [{"reason": "LINK_EMPTY", "sentence": "Order 12 has no driver assigned.",
                              "highlights": [{"start": 95, "end": 113}]}],
                  "closing": null,
                  "steps": ["Found Maria in customers.", "Matched Maria to order 12.",
                            "Looked for a driver for order 12. None is assigned.",
                            "Checked the status of order 12. PAID passes the filter."],
                  "notes": [],
                  "results": {"columns": ["Customer name", "Driver name"], "more": false, "rows": [
                    {"picked": false, "cells": ["Alex", "Sam"]}, {"picked": false, "cells": ["Kevin", "Sam"]}]},
                  "suggestedFix": {
                    "summary": "Keep rows that have no matching driver.",
                    "query": "SELECT c.name, d.name\\nFROM customers c\\nJOIN orders o ON o.customer_id = c.id\\nLEFT JOIN drivers d ON d.id = o.driver_id\\nWHERE o.status = 'PAID'",
                    "lines": [{"text": "SELECT c.name, d.name", "change": "SAME"}, {"text": "FROM customers c", "change": "SAME"},
                              {"text": "JOIN orders o ON o.customer_id = c.id", "change": "SAME"},
                              {"text": "LEFT JOIN drivers d ON d.id = o.driver_id", "change": "CHANGED"},
                              {"text": "WHERE o.status = 'PAID'", "change": "SAME"}],
                    "otherNewRows": 2,
                    "results": {"columns": ["Customer name", "Driver name"], "more": false, "rows": [
                      {"picked": false, "cells": ["Alex", "Sam"]}, {"picked": true, "cells": ["Maria", null]},
                      {"picked": false, "cells": ["Lee", null]}, {"picked": false, "cells": ["Kevin", null]},
                      {"picked": false, "cells": ["Kevin", "Sam"]}]},
                    "rowsInResults": [1, 2, 5, 7]
                  }
                }
                """);
        assertEquals(expected, explain(ExplainerTest.EXAMPLE, "customers", 2));
    }

    @Test
    void sendsEveryCauseAndTheClosingLine() throws Exception {
        JsonNode answer = explain(ExplainerTest.EXAMPLE, "customers", 6);
        assertEquals("John is missing for 2 reasons:", answer.get("message").asString());
        assertEquals(List.of("Order 16 has no driver assigned.",
                        "Order 16 has status UNPAID, but the query only keeps PAID."),
                answer.get("causes").valueStream().map(cause -> cause.get("sentence").asString()).toList());
        assertEquals("Both must be solved.", answer.get("closing").asString());
    }

    @Test
    void showsTheResultsWhenTheRowIsNotMissing() throws Exception {
        JsonNode answer = explain(ExplainerTest.EXAMPLE, "customers", 7);
        assertEquals("NOT_MISSING", answer.get("status").asString());
        assertTrue(answer.get("results").get("rows").get(1).get("picked").asBoolean());
        assertTrue(answer.get("suggestedFix").isNull());
    }

    @Test
    void saysWhenThereIsNoSuchRow() throws Exception {
        JsonNode answer = explain(ExplainerTest.EXAMPLE, "customers", 99);
        assertEquals("ROW_NOT_FOUND", answer.get("status").asString());
        assertEquals("There is no customer with id 99.", answer.get("message").asString());
        assertTrue(answer.get("suggestedFix").isNull());
    }

    @Test
    void refusesAnUnsupportedQueryPolitely() throws Exception {
        JsonNode answer = explain("SELECT name, COUNT(*) FROM customers GROUP BY name", "customers", 2);
        assertEquals("UNSUPPORTED", answer.get("status").asString());
        assertEquals("This tool does not support GROUP BY yet.", answer.get("message").asString());
        assertTrue(answer.get("results").isNull());
        assertEquals("The query does not use the table \"drivers\".",
                explain("SELECT name FROM customers", "drivers", 1).get("message").asString());
    }

    @Test
    void listsWhichRowsAreInTheResults() throws Exception {
        assertEquals(JSON.readTree("{\"rowsInResults\": [1, 7], \"message\": null}"),
                results(ExplainerTest.EXAMPLE, "customers"));
        assertEquals(JSON.readTree("{\"rowsInResults\": null, \"message\": \"This tool does not support OR yet.\"}"),
                results("SELECT name FROM customers WHERE id = 1 OR id = 2", "customers"));
        assertEquals(JSON.readTree("{\"rowsInResults\": null, \"message\": \"The query does not use the table \\\"orders\\\".\"}"),
                results("SELECT name FROM customers", "orders"));
    }

    @Test
    void sendsTheSampleTables() throws Exception {
        var response = send(request(website, "/tables").build());
        assertEquals(200, response.statusCode());
        JsonNode tables = JSON.readTree(response.body());
        assertEquals(List.of("customers", "drivers", "orders"),
                tables.valueStream().map(table -> table.get("name").asString()).toList());
        assertEquals(JSON.readTree("{\"id\": 2, \"name\": \"Maria\", \"cells\": [\"2\", \"Maria\"]}"),
                tables.get(0).get("rows").get(1));
        assertEquals("order", tables.get(2).get("label").asString());
        assertEquals(JSON.readTree("[\"id\", \"customer_id\", \"driver_id\", \"status\"]"), tables.get(2).get("columns"));
        assertEquals(JSON.readTree("{\"id\": 12, \"name\": \"Order 12\", \"cells\": [\"12\", \"2\", null, \"PAID\"]}"),
                tables.get(2).get("rows").get(1));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            /explain | {"table": "customers", "primaryKey": 2}                          | Write a query first.
            /explain | {"query": null, "table": "customers", "primaryKey": 2}           | Write a query first.
            /explain | {"query": " ", "table": "customers", "primaryKey": 2}            | Write a query first.
            /explain | {"query": "SELECT 1", "primaryKey": 2}                           | Choose customers, drivers or orders.
            /explain | {"query": "SELECT 1", "table": "users", "primaryKey": 2}         | Choose customers, drivers or orders.
            /explain | {"query": "SELECT 1", "table": "customers"}                      | Choose which row is missing.
            /results | {"query": "SELECT 1", "table": "orders; DROP TABLE orders"}      | Choose customers, drivers or orders.
            /results | {"table": "orders"}                                              | Write a query first.
            /explain | {"query": "SELECT 1", "table": "customers", "primaryKey": "x"}   | This request could not be read.
            /explain | {"query": "SELECT 1", "table": "customers", "primaryKey": 2.5}   | This request could not be read.
            /explain | {"query": "SELECT 1", "table": "customers", "primaryKey": 99999999999999999999} | This request could not be read.
            /explain | {"query": {}, "table": "customers", "primaryKey": 2}             | This request could not be read.
            /explain | {"query": "SELECT                                                | This request could not be read.
            /explain | []                                                               | This request could not be read.
            /explain | null                                                             | This request could not be read.
            /explain | ``                                                               | This request could not be read.
            """)
    void refusesAWrongRequest(String path, String body, String message) throws Exception {
        assertRefused(400, message, post(website, path, body));
    }

    @Test
    void refusesOtherAddressesAndMethodsPlainly() throws Exception {
        assertRefused(404, "There is nothing at this address.", send(request(website, "/nothing").build()));
        assertRefused(405, "This request could not be read.", send(request(website, "/explain").build()));
        assertRefused(415, "This request could not be read.", send(request(website, "/explain")
                .header("Content-Type", "text/plain").POST(BodyPublishers.ofString("{}")).build()));
    }

    /** With and without the browser saying in advance how large the request is. */
    @Test
    void refusesALargeRequest() throws Exception {
        String large = question("x".repeat(50_000), "customers", 2);
        String message = "This request is too large.";
        assertRefused(413, message, post(website, "/explain", large));
        assertRefused(413, message, post(website, "/results", large));
        var body = BodyPublishers.ofInputStream(
                () -> new ByteArrayInputStream(large.getBytes(StandardCharsets.UTF_8)));
        assertRefused(413, message,
                send(request(website, "/explain").header("Content-Type", "application/json").POST(body).build()));
    }

    /** The longest query allowed still fits when every character takes the most room. */
    @Test
    void aQueryOfTheLongestLengthIsNotTooLarge() throws Exception {
        assertEquals("UNSUPPORTED", explain("\u20ac".repeat(5000), "customers", 2).get("status").asString());
        assertEquals("The query is too long. The limit is 5000 characters.",
                explain("x".repeat(5001), "customers", 2).get("message").asString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"\\ud800", "\\u0000", "\\ud83d\\ude00", "<script>alert(1)</script>", "''; DROP TABLE orders; --"})
    void oddTextIsOnlyEverAValue(String value) throws Exception {
        String body = "{\"query\": \"SELECT name FROM customers WHERE name = '" + value + "'\", \"table\": \"customers\", \"primaryKey\": 2}";
        var response = post(website, "/explain", body);
        assertEquals(200, response.statusCode(), response.body());
        assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("application/json"));
        assertEquals(8, results("SELECT id FROM orders", "orders").get("rowsInResults").size());
    }

    /** Eight orders and hundreds of failing filters would otherwise give thousands of lines. */
    @Test
    void shortensAVeryLongAnswer() throws Exception {
        String filters = IntStream.range(0, 300).mapToObj(i -> "id > " + (200 + i)).collect(Collectors.joining(" AND "));
        JsonNode answer = explain("SELECT id FROM orders WHERE " + filters, "orders", 11);
        assertEquals("Order 11 is missing for 300 reasons:", answer.get("message").asString());
        assertEquals(20, answer.get("causes").size());
        assertEquals(50, answer.get("steps").size());
        assertEquals(List.of("280 more reasons are not shown.", "251 more steps are not shown."),
                answer.get("notes").valueStream().map(JsonNode::asString).toList());
    }

    @Test
    void saysWhenItIsBusy() throws Exception {
        var connections = website.getBean(Connections.class);
        var waiting = new CountDownLatch(1);
        var inUse = new CountDownLatch(5);
        var visitors = IntStream.range(0, 5).mapToObj(i -> CompletableFuture.runAsync(() -> {
            try {
                connections.use(db -> {
                    inUse.countDown();
                    try {
                        return waiting.await(20, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                });
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }, command -> new Thread(command).start())).toList();
        inUse.await();
        try {
            assertRefused(503, BUSY, post(website, "/explain", question(ExplainerTest.EXAMPLE, "customers", 2)));
        } finally {
            waiting.countDown();
            visitors.forEach(CompletableFuture::join);
        }
        explain(ExplainerTest.EXAMPLE, "customers", 2);
    }

    /** A lock on the table makes every query wait, as a very slow query would. */
    @Test
    void saysWhenAQuestionTakesTooLong() throws Exception {
        try (var writable = website.getBean(SampleDatabase.class).connectWritable();
             var statement = writable.createStatement()) {
            writable.setAutoCommit(false);
            statement.execute("LOCK TABLE customers IN ACCESS EXCLUSIVE MODE");
            assertRefused(503, TOO_SLOW, post(website, "/explain", question(ExplainerTest.EXAMPLE, "customers", 2)));
            writable.rollback();
        }
    }

    @Test
    void tellsTheBrowserToLoadOnlyOurOwnFiles() throws Exception {
        var headers = send(request(website, "/tables").build()).headers();
        assertEquals("default-src 'self'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'; object-src 'none'",
                headers.firstValue("Content-Security-Policy").orElse(""));
        assertEquals("nosniff", headers.firstValue("X-Content-Type-Options").orElse(""));
        assertEquals("no-referrer", headers.firstValue("Referrer-Policy").orElse(""));
        assertTrue(headers.firstValue("Set-Cookie").isEmpty());
    }

    /** On Vercel the page does not come from Java, so vercel.json must give it the same protection. */
    @Test
    void vercelProtectsThePageInTheSameWay() throws Exception {
        var headers = send(request(website, "/").build()).headers();
        JsonNode rule = JSON.readTree(Files.readString(Path.of("vercel.json"))).at("/services/page/headers/0");
        assertEquals("/(.*)", rule.get("source").asString());
        assertEquals(3, rule.get("headers").size());
        for (JsonNode header : rule.get("headers")) {
            assertEquals(headers.firstValue(header.get("key").asString()).orElse(""), header.get("value").asString());
        }
    }

    /** Uses the real limits. Blocks and questions are counted separately. */
    @Test
    void refusesTooManyRequestsAndHidesUnexpectedProblems() throws Exception {
        String message = "You have asked a lot of questions. Try again in a minute.";
        try (var strict = startWebsite()) {
            String question = question(ExplainerTest.EXAMPLE, "customers", 2);
            for (int i = 0; i < 29; i++) {
                assertEquals(200, post(strict, "/explain", question).statusCode());
            }
            strict.getBean(SampleDatabase.class).close();
            var broken = post(strict, "/explain", question);
            assertRefused(500, "Something went wrong on our side. Try again.", broken);
            assertRefused(429, message, post(strict, "/explain", question));

            for (int i = 0; i < 120; i++) {
                assertFalse(post(strict, "/results", "{}").statusCode() == 429);
            }
            assertRefused(429, message, post(strict, "/results", "{}"));
            assertEquals(200, send(request(strict, "/tables").build()).statusCode());
        }
    }

    /** Each of these visitors starts sending a question and never finishes it. */
    @Test
    void unfinishedRequestsDoNotBlockOthers() throws Exception {
        int port = Integer.parseInt(website.getEnvironment().getProperty("local.server.port"));
        var unfinished = new ArrayList<Socket>();
        try {
            for (int i = 0; i < 250; i++) {
                var socket = new Socket("localhost", port);
                unfinished.add(socket);
                socket.getOutputStream().write(("POST /results HTTP/1.1\r\nHost: localhost\r\n"
                        + "Content-Type: application/json\r\nContent-Length: 1000\r\n\r\n{").getBytes(StandardCharsets.US_ASCII));
            }
            Thread.sleep(500); // time for all of them to reach the program
            assertEquals(200, send(request(website, "/tables").timeout(Duration.ofSeconds(12)).build()).statusCode());
        } finally {
            for (Socket socket : unfinished) {
                socket.close();
            }
        }
    }

    /** Sending one letter at a time would otherwise keep a request open for hours. */
    @Test
    void stopsWaitingForAVerySlowVisitor() throws Exception {
        try (var socket = new Socket("localhost", Integer.parseInt(website.getEnvironment().getProperty("local.server.port")))) {
            var out = socket.getOutputStream();
            out.write(("POST /results HTTP/1.1\r\nHost: localhost\r\nContent-Type: application/json\r\n"
                    + "Content-Length: 39000\r\n\r\n{").getBytes(StandardCharsets.US_ASCII));
            socket.setSoTimeout(500);
            long start = System.nanoTime();
            boolean closed = false;
            while (!closed && System.nanoTime() - start < Duration.ofSeconds(15).toNanos()) {
                try {
                    out.write(' ');
                    closed = socket.getInputStream().read(new byte[1000]) < 0;
                } catch (SocketTimeoutException e) {
                    // Nothing yet, so send the next letter.
                } catch (IOException e) {
                    closed = true;
                }
            }
            assertTrue(closed);
        }
    }

    /** Visitors leave all the time. That is not a problem to write down, and it would fill the log. */
    @Test
    void aVisitorWhoLeavesIsNotLogged() throws Exception {
        var log = (Logger) LoggerFactory.getLogger(Api.class);
        var written = new ListAppender<ILoggingEvent>();
        written.start();
        log.addAppender(written);
        try (var site = startWebsite()) {
            var socket = new Socket("localhost", Integer.parseInt(site.getEnvironment().getProperty("local.server.port")));
            socket.getOutputStream().write(("POST /results HTTP/1.1\r\nHost: localhost\r\n"
                    + "Content-Type: application/json\r\nContent-Length: 1000\r\n\r\n{").getBytes(StandardCharsets.US_ASCII));
            Thread.sleep(300);
            socket.close();
            Thread.sleep(300);
            // The same, but while the answer is being sent.
            assertNull(new Api.Problems().explain(new AsyncRequestNotUsableException("gone")));
        } finally {
            log.detachAppender(written);
        }
        assertEquals(List.of(), written.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
    }

    @Test
    void usesThePortItIsGiven() {
        try (var site = SpringApplication.run(Website.class, "--PORT=0")) {
            assertFalse(site.getEnvironment().getProperty("local.server.port").equals("8080"));
            assertEquals("localhost", site.getEnvironment().getProperty("server.address"));
        }
    }

    /** Anyone can send this header, so it must not give a visitor more questions. */
    @Test
    void ignoresAFakedAddress() throws Exception {
        try (var site = startWebsite("--tracerow.questions-per-minute=1")) {
            assertEquals(200, askFrom("203.0.113.1", site));
            assertEquals(429, askFrom("203.0.113.2", site));
        }
    }

    /** Vercel writes this header itself, so there it is the visitor's real address. */
    @Test
    void limitsEachVisitorBehindVercel() throws Exception {
        try (var site = startWebsite("--spring.profiles.active=vercel", "--tracerow.questions-per-minute=1")) {
            assertEquals(200, askFrom("203.0.113.1", site));
            assertEquals(200, askFrom("203.0.113.2", site));
            assertEquals(429, askFrom("203.0.113.1", site));
        }
    }

    private static int askFrom(String address, ConfigurableApplicationContext site) throws Exception {
        return send(request(site, "/explain").header("Content-Type", "application/json")
                .header("X-Forwarded-For", address)
                .POST(BodyPublishers.ofString(question(ExplainerTest.EXAMPLE, "customers", 2))).build()).statusCode();
    }
}
