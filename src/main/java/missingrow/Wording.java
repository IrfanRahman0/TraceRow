package missingrow;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import missingrow.ParsedQuery.ColumnRef;
import missingrow.ParsedQuery.Filter;

/** Turns a checked filter into plain English. */
final class Wording {
    private static final int MAX_SHOWN = 60;

    private Wording() {}

    /** Example: "order 13 has status UNPAID, but the query only keeps PAID" */
    static String failedFilter(SampleTables.Table table, long id, Object actual, Filter filter) {
        return table.label() + " " + id + " has " + has(table, actual, filter)
                + ", but the query " + keeps(table, actual, filter);
    }

    /**
     * Example: "Checked the status of order 12. PAID passes the filter."
     *
     * @param nameFilter true when several filters use this column, so the step must say which one it means
     */
    static String checkedFilter(String who, Object actual, Filter filter, boolean passes, boolean nameFilter) {
        String column = filter.column().column();
        String checked = "Checked the " + noun(column) + " of " + who + (nameFilter ? " (" + asSql(filter) + ")" : "") + ". ";
        if (actual == null) {
            return checked + "None is assigned, so " + (passes ? "it passes the filter." : "the filter removes it.");
        }
        String value = isLink(column) ? noun(column) + " " + actual : show(actual);
        return checked + (passes && !isLink(column)
                ? value + " passes the filter."
                : "It is " + value + ", so " + (passes ? "it passes the filter." : "the filter removes it."));
    }

    /** The heading for a column in the results, such as "Order customer id". */
    static String columnTitle(ColumnRef ref) {
        return capitalize(SampleTables.find(ref.table()).label() + " " + ref.column().replace('_', ' '));
    }

    static String withArticle(String word) {
        return ("aeiou".indexOf(word.charAt(0)) >= 0 ? "an " : "a ") + word;
    }

    static String capitalize(String text) {
        return text.isEmpty() ? text : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    /** Example: "The filter on the driver's name was not checked, because no driver was found." */
    static String uncheckedFilter(SampleTables.Table table, Filter filter, String forWhom, String notFound) {
        return "The filter on the " + table.label() + "'s " + noun(filter.column().column()) + " was not checked"
                + forWhom + ", because no " + notFound + " was found.";
    }

    /** Example: "Keep rows that have no matching driver and stop filtering on the order's status." */
    static String fix(ParsedQuery query, Set<String> leftJoined, Set<Filter> removed) {
        var changes = new LinkedHashSet<String>(); // two filters on one column are one change to the reader
        for (String table : query.tables()) {
            if (leftJoined.contains(table)) {
                changes.add("keep rows that have no matching " + SampleTables.find(table).label());
            }
        }
        for (Filter filter : query.filters()) {
            if (removed.contains(filter)) {
                boolean anotherStays = query.filters().stream()
                        .anyMatch(other -> other.column().equals(filter.column()) && !removed.contains(other));
                changes.add("stop filtering on the " + SampleTables.find(filter.column().table()).label() + "'s "
                        + noun(filter.column().column()) + (anotherStays ? " (" + asSql(filter) + ")" : ""));
            }
        }
        var list = List.copyOf(changes);
        int last = list.size() - 1;
        return capitalize((last == 0 ? "" : String.join(", ", list.subList(0, last)) + " and ") + list.get(last)) + ".";
    }

    private static String asSql(Filter filter) {
        return filter.column().column() + " " + filter.operator() + (filter.value() == null ? "" : " " + show(filter.value()));
    }

    private static String has(SampleTables.Table table, Object actual, Filter filter) {
        String column = filter.column().column();
        if (actual == null) {
            return "no " + noun(column) + (isLink(column) ? " assigned" : "");
        }
        if (isLink(column) && filter.operator().equals("IS NULL")) {
            return withArticle(noun(column)) + " assigned";
        }
        if (actual.equals("")) {
            return "an empty " + column;
        }
        return (column.equals(table.nameColumn()) ? "the " : "") + noun(column) + " " + show(actual);
    }

    private static String keeps(SampleTables.Table table, Object actual, Filter filter) {
        String column = filter.column().column();
        String one = isLink(column) ? "one" : withArticle(column);
        return switch (filter.operator()) {
            case "=" -> "only keeps " + wanted(filter);
            case "<>", "!=" -> actual != null
                    ? "leaves out " + wanted(filter)
                    : "only keeps " + table.name() + " with " + withArticle(noun(column)) + " other than " + wanted(filter);
            case "IS NULL" -> "only keeps " + table.name() + " without " + one;
            case "IS NOT NULL" -> "only keeps " + table.name() + " with " + one;
            default -> "only keeps " + plural(column) + " " + range(filter);
        };
    }

    private static String range(Filter filter) {
        String value = show(filter.value());
        boolean number = filter.value() instanceof Long;
        return switch (filter.operator()) {
            case ">" -> (number ? "above " : "after ") + value;
            case ">=" -> number ? "of " + value + " or more" : "from " + value + " onwards";
            case "<" -> (number ? "below " : "before ") + value;
            case "<=" -> number ? "of " + value + " or less" : "up to " + value;
            default -> throw new IllegalArgumentException("Unknown operator " + filter.operator());
        };
    }

    /** "PAID", but "id 5" and "driver 1", because a number alone does not say what it is. */
    private static String wanted(Filter filter) {
        String column = filter.column().column();
        if ("".equals(filter.value())) {
            return "an empty " + column;
        }
        return (filter.value() instanceof Long ? noun(column) + " " : "") + show(filter.value());
    }

    /** A column such as driver_id points to another table, so it reads as "driver". */
    private static String noun(String column) {
        return column.replaceFirst("_id$", "");
    }

    private static boolean isLink(String column) {
        return column.endsWith("_id");
    }

    private static String plural(String column) {
        return column.replace('_', ' ') + (column.endsWith("s") ? "es" : "s");
    }

    /**
     * Shows a value so that two different values never look the same: characters nobody can see get a
     * visible code, and quotes are added when the text itself would not make its limits clear.
     */
    private static String show(Object value) {
        String text = value.toString();
        var shown = new StringBuilder();
        text.codePoints().limit(MAX_SHOWN).forEach(character -> {
            if (isInvisible(character)) {
                shown.append(String.format("<U+%04X>", character));
            } else {
                shown.appendCodePoint(character);
            }
        });
        if (text.codePointCount(0, text.length()) > MAX_SHOWN) {
            shown.append("...");
        }
        boolean clear = shown.toString().equals(text) && text.equals(text.strip()) && !text.isEmpty();
        return clear ? text : "\"" + shown + "\"";
    }

    private static boolean isInvisible(int character) {
        return character != ' ' && switch (Character.getType(character)) {
            case Character.CONTROL, Character.FORMAT, Character.SPACE_SEPARATOR, Character.LINE_SEPARATOR,
                    Character.PARAGRAPH_SEPARATOR, Character.SURROGATE, Character.PRIVATE_USE, Character.UNASSIGNED -> true;
            default -> false;
        };
    }
}
