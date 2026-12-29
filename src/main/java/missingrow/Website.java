package missingrow;

import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

/** Starts the website: the sample database, the limits, and the web server. */
@SpringBootApplication
class Website {
    public static void main(String[] args) {
        var website = SpringApplication.run(Website.class, args);
        System.out.println("TraceRow is running at http://localhost:"
                + website.getEnvironment().getProperty("local.server.port") + " (press Ctrl+C to stop)");
    }

    @Bean
    SampleDatabase database(@Value("${tracerow.database-folder:#{null}}") Path folder) throws IOException, SQLException {
        return SampleDatabase.start(folder);
    }

    @Bean
    Connections connections(SampleDatabase database) {
        return new Connections(database, 5, Duration.ofSeconds(3));
    }

    @Bean
    RateLimiter questions(@Value("${tracerow.questions-per-minute}") int limit) {
        return new RateLimiter(limit, System::nanoTime);
    }

    @Bean
    RateLimiter updates(@Value("${tracerow.updates-per-minute}") int limit) {
        return new RateLimiter(limit, System::nanoTime);
    }

    /** Tells the browser to load only our own files, and to tell other sites nothing about the visit. */
    @Bean
    Filter protection() {
        return (request, response, next) -> {
            var headers = (HttpServletResponse) response;
            headers.setHeader("Content-Security-Policy", "default-src 'self'; base-uri 'none'; form-action 'self'; "
                    + "frame-ancestors 'none'; object-src 'none'");
            headers.setHeader("X-Content-Type-Options", "nosniff");
            headers.setHeader("Referrer-Policy", "no-referrer");
            next.doFilter(request, response);
        };
    }
}
