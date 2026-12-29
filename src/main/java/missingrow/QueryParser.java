package missingrow;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import missingrow.ParsedQuery.ColumnRef;
import missingrow.ParsedQuery.Condition;
import missingrow.ParsedQuery.Filter;
import missingrow.ParsedQuery.Join;
import missingrow.WrittenQuery.JoinedTable;
import missingrow.WrittenQuery.Shown;
import missingrow.WrittenQuery.Sort;
import missingrow.WrittenQuery.Span;
import missingrow.WrittenQuery.Text;
import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.expression.Alias;
import net.sf.jsqlparser.expression.BinaryExpression;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.conditional.OrExpression;
import net.sf.jsqlparser.expression.operators.relational.IsNullExpression;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.AllColumns;
import net.sf.jsqlparser.statement.select.AllTableColumns;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.OrderByElement;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectItem;

/** Turns SQL text into a ParsedQuery, or explains why it cannot. */
final class QueryParser {
    static final class UnsupportedQueryException extends RuntimeException {
        UnsupportedQueryException(String message) {
            super(message);
        }
    }

    private static final Set<String> CONDITION_STARTS = Set.of("ON", "WHERE", "AND");
    private static final Set<String> CONDITION_ENDS = Set.of("JOIN", "INNER", "ORDER", ";");

    private static final Set<String> CLAUSE_STARTS = Set.of("SELECT", "FROM", "JOIN", "WHERE", "ORDER");

    private static final Set<String> COMPARISONS = Set.of("=", "<>", "!=", "<", "<=", ">", ">=");

    /** Words PostgreSQL does not allow as a table's short name unless they are in double quotes. */
    static final Set<String> RESERVED_WORDS = Set.of("""
            all analyse analyze and any array as asc asymmetric authorization binary both case cast check
            collate collation column concurrently constraint create cross current_catalog current_date
            current_role current_schema current_time current_timestamp current_user default deferrable desc
            distinct do else end except false fetch for foreign freeze from full grant group having ilike in
            initially inner intersect into is isnull join lateral leading left like limit localtime
            localtimestamp natural not notnull null offset on only or order outer overlaps placing primary
            references returning right select session_user similar some symmetric system_user table tablesample
            then to trailing true union unique user using variadic verbose when where window with
            """.strip().split("\\s+"));

    /** Very long queries make JSqlParser run out of memory for nested calls and crash. */
    private static final int MAX_LENGTH = 5000;

    /** Far more than a real query needs. Thousands of nested brackets keep JSqlParser busy for many seconds. */
    private static final int MAX_NESTED_BRACKETS = 20;

    /** Far more than anyone can read on a screen. PostgreSQL itself stops at 1,664. */
    private static final int MAX_COLUMNS = 100;

    /** Spaces, line breaks and comments. They mean nothing to PostgreSQL. */
    private static final String GAP = "[ \\t\\r\\n]+|--[^\\r\\n]*|/\\*(?s:.*?)\\*/";

    /** Quoted text, names, whole numbers and the symbols this tool knows. */
    private static final String PIECE = "'[^'\\x00]*'|\"[A-Za-z_][A-Za-z0-9_]*\"|[A-Za-z_][A-Za-z0-9_]*"
            + "|[0-9]+(?![A-Za-z0-9_])|<=|>=|<>|!=|&&|[.,()*;=<>]";

    private static final Pattern NEXT = Pattern.compile("(?<gap>" + GAP + ")|" + PIECE);

    /** The name each table goes by in the query, in the order they appear. */
    private final Map<String, SampleTables.Table> tables = new LinkedHashMap<>();
    private final List<Join> joins = new ArrayList<>();
    private final List<Filter> filters = new ArrayList<>();
    private final List<Shown> shown = new ArrayList<>();
    private final List<Sort> sorts = new ArrayList<>();
    private final List<JoinedTable> joinedTables = new ArrayList<>();

    /** One word, value or symbol, and where it is in the visitor's text. */
    private record Piece(String text, Span place) {}

    private QueryParser() {}

    static ParsedQuery parse(String sql) {
        return parseWritten(sql).parts();
    }

    static WrittenQuery parseWritten(String sql) {
        if (sql.length() > MAX_LENGTH) {
            throw new UnsupportedQueryException("The query is too long. The limit is " + MAX_LENGTH + " characters.");
        }
        var pieces = new ArrayList<Piece>();
        String tidied = tidy(sql, pieces);
        var parser = new QueryParser();
        ParsedQuery parts;
        try {
            parts = parser.read(onlySelect(tidied), tidied);
        } catch (StackOverflowError e) { // JSqlParser calls itself once for every part of a long sum
            throw unreadable();
        }
        List<Span> places = findPlaces(pieces);
        return new WrittenQuery(parts, List.copyOf(parser.shown), List.copyOf(parser.sorts), List.copyOf(parser.joinedTables),
                byCondition(parts, places), textOf(pieces, places.subList(parts.joins().size(), places.size())));
    }

    private static PlainSelect onlySelect(String sql) {
        List<Statement> statements;
        try {
            // Use parseStatements, not parse: parse silently drops anything after the first statement.
            statements = CCJSqlParserUtil.parseStatements(sql);
        } catch (JSQLParserException e) {
            throw unreadable();
        }
        if (statements == null || statements.isEmpty()) {
            throw new UnsupportedQueryException("This tool could not read the query because it is empty.");
        }
        if (statements.size() > 1 || !(statements.get(0) instanceof PlainSelect select)) {
            throw new UnsupportedQueryException("This tool accepts exactly one SELECT statement.");
        }
        return select;
    }

    private static UnsupportedQueryException unreadable() {
        return new UnsupportedQueryException("This tool could not read the query. "
                + "It may have a typing mistake, or use SQL this tool does not know.");
    }

    /**
     * Checks the text piece by piece and turns every gap into one space.
     * JSqlParser needs this: it silently drops the rest of a query after some mistakes, such as an
     * unfinished comment, and it treats blank lines as the end of a query.
     *
     * @param pieces receives every piece except the gaps
     */
    private static String tidy(String sql, List<Piece> pieces) {
        var tidied = new StringBuilder();
        String previous = "";
        int openBrackets = 0;
        Matcher next = NEXT.matcher(sql);
        for (int position = 0; position < sql.length(); position = next.end()) {
            next.region(position, sql.length());
            // A comment inside a comment is refused, because its end is easy to misjudge.
            if (!next.lookingAt() || next.group().startsWith("/*") && next.group().indexOf("/*", 2) > 0) {
                throw cannotRead(sql, position);
            }
            if (next.group("gap") != null) {
                tidied.append(' ');
                continue;
            }
            String piece = next.group();
            // JSqlParser reads "< =" as "<=" and "SEL" as "SELECT". PostgreSQL does not.
            boolean splitOperator = COMPARISONS.contains(piece) && COMPARISONS.contains(previous);
            if (splitOperator || previous.isEmpty() && piece.equalsIgnoreCase("SEL")) {
                throw cannotRead(sql, position);
            }
            openBrackets += piece.equals("(") ? 1 : piece.equals(")") ? -1 : 0;
            if (openBrackets > MAX_NESTED_BRACKETS) {
                throw new UnsupportedQueryException("The query has too many brackets inside each other. The limit is "
                        + MAX_NESTED_BRACKETS + ".");
            }
            tidied.append(piece);
            pieces.add(new Piece(piece, new Span(next.start(), next.end())));
            previous = piece;
        }
        return tidied.toString();
    }

    /**
     * Finds where each condition is in the visitor's text, from its first to its last piece.
     * Only for a query that was accepted: there, every condition starts after ON, WHERE or AND.
     */
    private static List<Span> findPlaces(List<Piece> pieces) {
        var places = new ArrayList<Span>();
        boolean inCondition = false;
        Span place = null;
        String previous = "";
        for (Piece piece : pieces) {
            // The word after AS is always a name, even when it is "on".
            String word = previous.equals("AS") ? "" : piece.text().toUpperCase(Locale.ROOT);
            previous = word;
            if (CONDITION_STARTS.contains(word) || CONDITION_ENDS.contains(word)) {
                if (place != null) {
                    places.add(place);
                }
                place = null;
                inCondition = CONDITION_STARTS.contains(word);
            } else if (inCondition && !word.equals("(") && !word.equals(")")) {
                place = new Span(place == null ? piece.place().start() : place.start(), piece.place().end());
            }
        }
        if (place != null) {
            places.add(place);
        }
        return places;
    }

    private static Map<Condition, List<Span>> byCondition(ParsedQuery parts, List<Span> places) {
        var conditions = new ArrayList<Condition>(parts.joins());
        conditions.addAll(parts.filters());
        if (places.size() != conditions.size()) {
            throw new IllegalStateException("Found " + places.size() + " conditions in the text, but read " + conditions.size());
        }
        var found = new HashMap<Condition, List<Span>>();
        for (int i = 0; i < places.size(); i++) {
            found.computeIfAbsent(conditions.get(i), condition -> new ArrayList<>()).add(places.get(i));
        }
        return found;
    }

    /** Splits the query into the lines a suggested fix is written with. */
    private static Text textOf(List<Piece> pieces, List<Span> filters) {
        var clauses = new HashMap<String, List<String>>();
        String clause = null;
        int start = 0;
        for (int i = 0; i <= pieces.size(); i++) {
            boolean isName = i > 0 && pieces.get(i - 1).text().equalsIgnoreCase("AS");
            String word = i == pieces.size() ? ";" : isName ? "" : pieces.get(i).text().toUpperCase(Locale.ROOT);
            if (CLAUSE_STARTS.contains(word) || word.equals("INNER") || word.equals(";")) {
                if (clause != null) {
                    // JOIN itself is left out, because a fix may turn it into LEFT JOIN.
                    int from = clause.equals("JOIN") ? start + 1 : start;
                    clauses.computeIfAbsent(clause, name -> new ArrayList<>()).add(neatly(pieces.subList(from, i)));
                }
                clause = CLAUSE_STARTS.contains(word) ? word : null;
                start = i;
            }
        }
        var filterTexts = filters.stream().map(filter -> neatly(pieces.stream().filter(piece ->
                piece.place().start() >= filter.start() && piece.place().end() <= filter.end()).toList())).toList();
        return new Text(clauses.get("SELECT").get(0), clauses.get("FROM").get(0),
                List.copyOf(clauses.getOrDefault("JOIN", List.of())), filterTexts,
                clauses.containsKey("ORDER") ? clauses.get("ORDER").get(0) : null);
    }

    /** One space where the visitor had a gap of any kind, and none where there was no gap. */
    private static String neatly(List<Piece> pieces) {
        var text = new StringBuilder();
        for (int i = 0; i < pieces.size(); i++) {
            if (i > 0 && pieces.get(i - 1).place().end() < pieces.get(i).place().start()) {
                text.append(' ');
            }
            text.append(pieces.get(i).text());
        }
        return text.toString();
    }

    private static UnsupportedQueryException cannotRead(String sql, int position) {
        String rest = sql.substring(position, Math.min(sql.length(), position + 20)).replaceAll("\\p{Cntrl}", " ");
        return new UnsupportedQueryException("This tool could not read the query from this point on: " + rest);
    }

    private ParsedQuery read(PlainSelect select, String original) {
        rejectKnownExtras(select);

        // Holds only the parts read below. If it does not match the original text at the end,
        // the query has something this class does not know, or JSqlParser silently dropped a part.
        var understood = new PlainSelect();
        understood.setSelectItems(select.getSelectItems());
        understood.setFromItem(addTable(select.getFromItem()));
        if (select.getJoins() != null) {
            var understoodJoins = new ArrayList<net.sf.jsqlparser.statement.select.Join>();
            for (var join : select.getJoins()) {
                understoodJoins.add(readJoin(join));
            }
            understood.setJoins(understoodJoins);
        }
        if (select.getWhere() != null) {
            for (Expression condition : splitByAnd(select.getWhere())) {
                filters.add(readFilter(condition));
            }
            understood.setWhere(select.getWhere());
        }
        for (var item : select.getSelectItems()) {
            checkSelected(item.getExpression());
            if (item.getAlias() != null) {
                if (!(item.getExpression() instanceof Column)) {
                    throw new UnsupportedQueryException("Only a column can be renamed. This tool cannot use: " + item);
                }
                // After AS, PostgreSQL allows any word as the new name of a column.
                checkNewName(item.getAlias(), !item.getAlias().isUseAs());
            }
            addShown(item);
            if (shown.size() > MAX_COLUMNS) {
                throw new UnsupportedQueryException("The query shows too many columns. The limit is " + MAX_COLUMNS + ".");
            }
        }
        if (select.getOrderByElements() != null) {
            understood.setOrderByElements(select.getOrderByElements().stream()
                    .map(element -> readOrderBy(element, select.getSelectItems())).toList());
        }
        if (!sameText(understood.toString(), original)) {
            throw new UnsupportedQueryException("This query uses something this tool does not support yet.");
        }
        checkConnected();
        return new ParsedQuery(tableNames(), List.copyOf(joins), List.copyOf(filters));
    }

    /** Spaces, upper and lower case, and a final semicolon do not count. */
    private static boolean sameText(String understood, String original) {
        String text = original.replace(" ", "");
        text = text.endsWith(";") ? text.substring(0, text.length() - 1) : text;
        return understood.replace(" ", "").equalsIgnoreCase(text);
    }

    private static void rejectKnownExtras(PlainSelect select) {
        rejectIf(select.getDistinct() != null, "DISTINCT");
        rejectIf(select.getGroupBy() != null, "GROUP BY");
        rejectIf(select.getLimit() != null, "LIMIT");
        rejectIf(select.getOffset() != null, "OFFSET");
    }

    private static void rejectIf(boolean found, String feature) {
        if (found) {
            throw new UnsupportedQueryException("This tool does not support " + feature + " yet.");
        }
    }

    private Table addTable(FromItem item) {
        rejectIf(item instanceof Select, "subqueries");
        if (!(item instanceof Table table)) {
            throw new UnsupportedQueryException("The query must read from one of the sample tables.");
        }
        String written = table.getFullyQualifiedName().replace("\"", "");
        if (table.getSchemaName() != null) {
            throw new UnsupportedQueryException(
                    "Write the table name on its own, without anything in front: \"" + written + "\"");
        }
        SampleTables.Table known = SampleTables.find(plainName(table.getName()));
        if (known == null) {
            throw new UnsupportedQueryException("There is no table \"" + written + "\" in the sample database.");
        }
        if (tables.containsValue(known)) {
            throw new UnsupportedQueryException("This tool does not support using the same table twice yet.");
        }
        Alias alias = table.getAlias();
        if (alias != null) {
            checkNewName(alias, true);
        }
        String usedName = alias == null ? known.name() : plainName(alias.getName());
        if (tables.putIfAbsent(usedName, known) != null) {
            throw new UnsupportedQueryException("Two tables are both called \"" + usedName + "\" in this query.");
        }
        var understood = new Table(table.getName());
        if (alias != null) {
            understood.setAlias(new Alias(alias.getName(), alias.isUseAs()));
        }
        return understood;
    }

    private static void checkNewName(Alias alias, boolean refuseReserved) {
        String name = alias.getName();
        boolean isText = name.contains("'") && !name.startsWith("\""); // such as 'x' or n'x'
        if (isText || alias.getAliasColumns() != null) {
            throw new UnsupportedQueryException("This tool cannot use the name:" + alias);
        }
        if (refuseReserved) {
            rejectReserved(name);
        }
    }

    private static void rejectReserved(String name) {
        if (RESERVED_WORDS.contains(name.toLowerCase(Locale.ROOT))) {
            throw new UnsupportedQueryException(
                    "\"" + name + "\" is a reserved word in SQL, so it cannot be used as a name here.");
        }
    }

    private net.sf.jsqlparser.statement.select.Join readJoin(net.sf.jsqlparser.statement.select.Join join) {
        rejectIf(join.isLeft(), "LEFT JOIN");
        rejectIf(join.isRight(), "RIGHT JOIN");
        rejectIf(join.isFull(), "FULL JOIN");
        if (join.getOnExpressions().size() != 1) {
            throw new UnsupportedQueryException("Every extra table must be linked with JOIN ... ON.");
        }
        var understood = new net.sf.jsqlparser.statement.select.Join();
        understood.setInner(join.isInner());
        understood.setFromItem(addTable(join.getFromItem()));
        Expression on = join.getOnExpressions().iterator().next();
        List<Join> conditions = splitByAnd(on).stream().map(this::readJoinCondition).toList();
        joins.addAll(conditions);
        joinedTables.add(new JoinedTable(tableNames().get(tables.size() - 1), conditions, false));
        understood.setOnExpressions(List.of(on));
        return understood;
    }

    private static List<Expression> splitByAnd(Expression expression) {
        if (expression instanceof ParenthesedExpressionList<?> group && group.size() == 1) {
            return splitByAnd(group.get(0));
        }
        rejectIf(expression instanceof OrExpression, "OR");
        if (expression instanceof AndExpression and) {
            rejectIf(and.isUseOperator(), "&&");
            var parts = new ArrayList<>(splitByAnd(and.getLeftExpression()));
            parts.addAll(splitByAnd(and.getRightExpression()));
            return parts;
        }
        rejectIf(containsSelect(expression), "subqueries");
        return List.of(expression);
    }

    private static boolean containsSelect(Expression expression) {
        String withoutText = expression.toString().replaceAll("'[^']*'|\"[^\"]*\"", "");
        return withoutText.matches("(?is).*\\bSELECT\\b.*");
    }

    private Join readJoinCondition(Expression condition) {
        if (!(condition instanceof BinaryExpression comparison
                && isPlainComparison(comparison)
                && comparison.getStringExpression().equals("=")
                && comparison.getLeftExpression() instanceof Column left
                && comparison.getRightExpression() instanceof Column right)) {
            throw new UnsupportedQueryException(
                    "ON must compare two columns with =. This tool cannot use: " + condition);
        }
        ColumnRef leftRef = resolve(left);
        ColumnRef rightRef = resolve(right);
        if (leftRef.table().equals(rightRef.table())) {
            throw new UnsupportedQueryException("ON must link two different tables. This tool cannot use: " + condition);
        }
        if (typeOf(leftRef) != typeOf(rightRef)) {
            throw new UnsupportedQueryException("ON cannot compare text with a number: " + condition);
        }
        return new Join(leftRef, rightRef);
    }

    private Filter readFilter(Expression condition) {
        if (condition instanceof IsNullExpression isNull && isNull.getLeftExpression() instanceof Column column) {
            String operator = isNull.isNot() ? "IS NOT NULL" : "IS NULL";
            if (condition.toString().equals(column + " " + operator)) {
                return new Filter(resolve(column), operator, null);
            }
        }
        if (!(condition instanceof BinaryExpression comparison
                && isPlainComparison(comparison)
                && comparison.getLeftExpression() instanceof Column column)) {
            throw notAFilter(condition);
        }
        ColumnRef ref = resolve(column);
        Object value = readValue(comparison.getRightExpression(), condition);
        if (typeOf(ref) != value.getClass()) {
            throw new UnsupportedQueryException(typeOf(ref) == String.class
                    ? ref.column() + " holds text, so compare it with text in single quotes."
                    : ref.column() + " holds numbers, so compare it with a number.");
        }
        String operator = comparison.getStringExpression();
        return new Filter(ref, operator.equals("!=") ? "<>" : operator, value);
    }

    private static Object readValue(Expression value, Expression condition) {
        if (value instanceof LongValue number) {
            try {
                return number.getBigIntegerValue().longValueExact();
            } catch (ArithmeticException e) {
                throw new UnsupportedQueryException("The number " + number + " is too large.");
            }
        }
        if (value instanceof StringValue text && text.getPrefix() == null && "'".equals(text.getQuoteStr())) {
            return text.getValue().replace("''", "'");
        }
        throw notAFilter(condition);
    }

    private static UnsupportedQueryException notAFilter(Expression condition) {
        return new UnsupportedQueryException(
                "WHERE must compare a column with a value, such as status = 'PAID'. This tool cannot use: " + condition);
    }

    /** True when the condition is only "left operator right", with no extra database-specific syntax. */
    private static boolean isPlainComparison(BinaryExpression comparison) {
        String operator = comparison.getStringExpression();
        String plain = comparison.getLeftExpression() + " " + operator + " " + comparison.getRightExpression();
        return COMPARISONS.contains(operator) && plain.equals(comparison.toString());
    }

    private void checkSelected(Expression selected) {
        rejectIf(containsSelect(selected), "subqueries");
        rejectIf(selected instanceof Function, "functions");
        if (selected instanceof Column column) {
            resolve(column);
        } else if (selected instanceof AllTableColumns all && all.toString().equals(all.getTable() + ".*")) {
            findTable(all.getTable().getFullyQualifiedName());
        } else if (!(selected instanceof AllColumns && selected.toString().equals("*"))) {
            throw new UnsupportedQueryException("SELECT must list columns only. This tool cannot use: " + selected);
        }
    }

    /** Adds the columns this item shows. A star shows every column of one table or of all tables. */
    private void addShown(SelectItem<?> item) {
        if (item.getExpression() instanceof Column column) {
            ColumnRef ref = resolve(column);
            shown.add(new Shown(ref, item.getAlias() == null ? Wording.columnTitle(ref)
                    : Wording.capitalize(plainName(item.getAlias().getName()))));
            return;
        }
        for (SampleTables.Table table : starTables(item)) {
            for (String name : table.columns().keySet()) {
                var ref = new ColumnRef(table.name(), name);
                shown.add(new Shown(ref, Wording.columnTitle(ref)));
            }
        }
    }

    private Collection<SampleTables.Table> starTables(SelectItem<?> star) {
        return star.getExpression() instanceof AllTableColumns all
                ? List.of(findTable(all.getTable().getFullyQualifiedName())) : tables.values();
    }

    /** Sorting never changes which rows appear. This checks that PostgreSQL would accept it, and keeps it. */
    private OrderByElement readOrderBy(OrderByElement element, List<SelectItem<?>> selected) {
        if (!(element.getExpression() instanceof Column column)) {
            throw new UnsupportedQueryException("ORDER BY must list columns only. This tool cannot use: " + element);
        }
        rejectReserved(column.toString());
        // A name on its own means a selected column first, by its new name if it has one.
        String name = plainName(column.toString());
        var meant = new HashSet<ColumnRef>();
        for (SelectItem<?> item : selected) {
            if (item.getExpression() instanceof Column candidate) {
                String shown = item.getAlias() == null ? candidate.getColumnName() : item.getAlias().getName();
                if (plainName(shown).equals(name)) {
                    meant.add(resolve(candidate));
                }
                continue;
            }
            // Only a star is left.
            for (SampleTables.Table table : starTables(item)) {
                if (table.columns().containsKey(name)) {
                    meant.add(new ColumnRef(table.name(), name));
                }
            }
        }
        if (meant.size() > 1) {
            throw new UnsupportedQueryException("ORDER BY " + column + " could mean more than one selected column.");
        }
        ColumnRef sorted = meant.isEmpty() ? resolve(column) : meant.iterator().next();
        sorts.add(new Sort(sorted, (element.isAsc() ? "" : " DESC") + (element.getNullOrdering() == null ? ""
                : element.getNullOrdering() == OrderByElement.NullOrdering.NULLS_FIRST ? " NULLS FIRST" : " NULLS LAST")));
        var understood = new OrderByElement();
        understood.setExpression(column);
        understood.setAsc(element.isAsc());
        understood.setAscDescPresent(element.isAscDescPresent());
        understood.setNullOrdering(element.getNullOrdering());
        return understood;
    }

    /** Finds which table a column belongs to, using only the tables read so far, as SQL does. */
    private ColumnRef resolve(Column column) {
        String name = plainName(column.getColumnName());
        Table owner = column.getTable();
        String written = owner == null ? column.getColumnName()
                : owner.getFullyQualifiedName() + "." + column.getColumnName();
        if (!written.equals(column.toString())) {
            throw new UnsupportedQueryException("This tool cannot use the column: " + column);
        }
        if (owner != null) {
            SampleTables.Table table = findTable(owner.getFullyQualifiedName());
            if (!table.columns().containsKey(name)) {
                throw new UnsupportedQueryException("There is no column \"" + name + "\" in " + table.name() + ".");
            }
            return new ColumnRef(table.name(), name);
        }
        var matches = tables.values().stream().filter(table -> table.columns().containsKey(name)).toList();
        if (matches.isEmpty()) {
            throw new UnsupportedQueryException("There is no column \"" + name + "\" in the tables this query uses.");
        }
        if (matches.size() > 1) {
            throw new UnsupportedQueryException("The column \"" + name
                    + "\" is in more than one table. Write the table's name in front of it.");
        }
        return new ColumnRef(matches.get(0).name(), name);
    }

    private SampleTables.Table findTable(String usedName) {
        SampleTables.Table table = tables.get(plainName(usedName));
        if (table == null) {
            throw new UnsupportedQueryException(
                    "The query uses \"" + usedName + "\" but no table goes by that name at that point.");
        }
        return table;
    }

    private static Class<?> typeOf(ColumnRef ref) {
        return SampleTables.find(ref.table()).columns().get(ref.column());
    }

    /** PostgreSQL ignores upper and lower case in names unless they are in double quotes. */
    private static String plainName(String name) {
        return name.length() > 1 && name.startsWith("\"") && name.endsWith("\"")
                ? name.substring(1, name.length() - 1)
                : name.toLowerCase(Locale.ROOT);
    }

    private void checkConnected() {
        var names = tableNames();
        var reached = new HashSet<>(Set.of(names.get(0)));
        boolean grew = true;
        while (grew) {
            grew = false;
            for (Join join : joins) {
                if (reached.contains(join.left().table()) || reached.contains(join.right().table())) {
                    grew |= reached.add(join.left().table()) | reached.add(join.right().table());
                }
            }
        }
        for (String name : names) {
            if (!reached.contains(name)) {
                throw new UnsupportedQueryException("The table " + name + " is not connected to the others by its ON.");
            }
        }
    }

    private List<String> tableNames() {
        return tables.values().stream().map(SampleTables.Table::name).toList();
    }
}
