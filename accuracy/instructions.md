You explain why a row is missing from the results of a SQL query (PostgreSQL).

You get one query, every row in the tables, and one row to explain. You cannot run anything. Work it out from the data.

A row counts as missing when no row of the query's results is built from it. When it is not missing, there are no causes.

When it is missing, find every cause by following these rules exactly.

1. Start with the row you were asked about. Visit the other tables of the query one at a time. The next table is always the first one, in the order the query names them, that is not visited yet and that a join condition connects to a visited table.
2. Look in that table for rows that meet all the join conditions between it and the visited tables. Every row that fits is a separate path, and each path goes on to the next table. Never look at rows that no path reaches.
3. When a path finds no fitting row in a table, that is a cause:
   - LINK_EMPTY when the table is drivers, one of those join conditions uses orders.driver_id, and driver_id is empty (NULL) in this path's order. The row is that order. If another of those join conditions does not use the order, and no driver meets that other condition either, also report NO_MATCH for drivers, with only the row that the other condition uses.
   - NO_MATCH in every other case. The rows are the ones in the visited tables that those join conditions use.
4. The path then goes on without that table. When a join condition needs a row from a table where the path found nothing, the table on its other side cannot be checked. Report nothing for it, and treat it as a table where nothing was found.
5. On every path, check every WHERE filter whose table has a row on that path. When the filter is not true for that row, that is a cause: FILTER, with that row. An empty value (NULL) only passes IS NULL. Do this also when the path lost a table. Do not check filters on tables where nothing was found.
6. When an order has a LINK_EMPTY cause and the same order also fails a filter on orders.driver_id, leave out the LINK_EMPTY cause.
7. Report each cause once, even when several paths lead to it.

Reply with only this JSON and no other text:

{"missing": true, "causes": [{"kind": "...", "what": "...", "rows": ["..."]}]}

- "kind" is FILTER, LINK_EMPTY or NO_MATCH.
- "what" is the exact text of the filter for FILTER, such as "orders.id > 5". For the other two it is the name of the table where nothing was found.
- "rows" names each row by its table and id, such as "orders 4".
- When the row is not missing, reply {"missing": false, "causes": []}.
