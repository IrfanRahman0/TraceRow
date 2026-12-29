package missingrow;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The only tables a query may use, and the words used to describe their rows. */
final class SampleTables {
    /**
     * @param label the word for one row, such as "order"
     * @param nameColumn the column that names a row, or null when rows are known by id
     * @param columns each column, in table order, and what it holds: Long.class or String.class
     */
    record Table(String name, String label, String nameColumn, Map<String, Class<?>> columns) {}

    static final List<Table> TABLES = List.of(
            new Table("customers", "customer", "name", columns("id", Long.class, "name", String.class)),
            new Table("drivers", "driver", "name", columns("id", Long.class, "name", String.class)),
            new Table("orders", "order", null, columns(
                    "id", Long.class,
                    "customer_id", Long.class,
                    "driver_id", Long.class,
                    "status", String.class)));

    private SampleTables() {}

    /** Map.of would lose the order, and a star in a query shows the columns in table order. */
    private static Map<String, Class<?>> columns(Object... namesAndTypes) {
        var columns = new LinkedHashMap<String, Class<?>>();
        for (int i = 0; i < namesAndTypes.length; i += 2) {
            columns.put((String) namesAndTypes[i], (Class<?>) namesAndTypes[i + 1]);
        }
        return Collections.unmodifiableMap(columns);
    }

    /** Returns null when there is no such table. */
    static Table find(String name) {
        return TABLES.stream().filter(table -> table.name().equals(name)).findFirst().orElse(null);
    }
}
