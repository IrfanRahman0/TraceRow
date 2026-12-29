package missingrow;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * Starts the real website and runs the browser tests in site/tests against it.
 * It needs Node and the built page, so its name keeps it out of the normal test run. Run it with:
 * mvnw test -Dtest=BrowserCheck
 */
class BrowserCheck {
    @Test
    void thePageWorksInABrowser() throws Exception {
        var report = Path.of("target", "browser-tests.txt");
        try (var website = ApiTest.startWebsite(
                "--tracerow.questions-per-minute=10000", "--tracerow.updates-per-minute=10000")) {
            var tests = new ProcessBuilder("node", "node_modules/@playwright/test/cli.js", "test")
                    .directory(Path.of("site").toFile()).redirectErrorStream(true).redirectOutput(report.toFile());
            tests.environment().put("TRACEROW_URL",
                    "http://localhost:" + website.getEnvironment().getProperty("local.server.port"));
            int exitCode = tests.start().waitFor();
            assertEquals(0, exitCode, () -> "the browser tests failed:\n" + read(report));
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
