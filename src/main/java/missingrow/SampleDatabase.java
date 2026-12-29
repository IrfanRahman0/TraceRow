package missingrow;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

/** A real PostgreSQL database that starts by itself and holds the sample data. */
final class SampleDatabase implements AutoCloseable {
    /** The database user for everything except loading the data. */
    private static final String READER = "reader";

    /**
     * What the reader may do: read the sample tables, for a short time.
     * transaction_timeout needs PostgreSQL 17 or newer.
     */
    private static final String CREATE_READER = """
            CREATE ROLE reader LOGIN;
            GRANT SELECT ON customers, drivers, orders TO reader;
            REVOKE TEMPORARY ON DATABASE postgres FROM PUBLIC;
            ALTER ROLE reader SET default_transaction_read_only = on;
            ALTER ROLE reader SET statement_timeout = '2s';
            ALTER ROLE reader SET transaction_timeout = '5s';
            """;

    private final EmbeddedPostgres postgres;

    private SampleDatabase(EmbeddedPostgres postgres) {
        this.postgres = postgres;
    }

    static SampleDatabase start() throws IOException, SQLException {
        return start(null);
    }

    /** @param folder keeps the database for the next start, which is then faster. Null for a new one that is deleted. */
    static SampleDatabase start(Path folder) throws IOException, SQLException {
        String sampleData;
        try (var file = SampleDatabase.class.getResourceAsStream("/sample.sql")) {
            sampleData = new String(file.readAllBytes(), StandardCharsets.UTF_8);
        }
        var database = new SampleDatabase(startPostgres(folder));
        try (var connection = database.connectWritable();
             var statement = connection.createStatement()) {
            if (!isLoaded(statement)) {
                statement.execute(sampleData);
                statement.execute(CREATE_READER);
            }
            return database;
        } catch (SQLException e) {
            database.close();
            throw e;
        }
    }

    /** The reader is created last, so when it exists everything does. */
    private static boolean isLoaded(Statement statement) throws SQLException {
        try (var reader = statement.executeQuery("SELECT 1 FROM pg_roles WHERE rolname = '" + READER + "'")) {
            return reader.next();
        }
    }

    private static EmbeddedPostgres startPostgres(Path folder) throws IOException {
        try {
            // The same text order on every computer. Otherwise name > 'alex' depends on the computer's language.
            var builder = EmbeddedPostgres.builder().setLocaleConfig("locale", "C");
            if (folder != null) {
                builder.setOverrideWorkingDirectory(folder.resolve("programs").toFile())
                        .setDataDirectory(folder.resolve("data")).setCleanDataDirectory(false);
            }
            return builder.start();
        } catch (IllegalStateException e) { // how the library reports most start problems
            throw new IOException("PostgreSQL could not start: " + e.getMessage(), e);
        }
    }

    /** The normal way in, as a user that may only read the sample tables. */
    Connection connect() throws SQLException {
        return postgres.getDatabase(READER, "postgres").getConnection();
    }

    /** Only for loading data, here and in tests. */
    Connection connectWritable() throws SQLException {
        return postgres.getPostgresDatabase().getConnection();
    }

    @Override
    public void close() throws IOException {
        postgres.close();
    }
}
