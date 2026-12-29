# TraceRow

Find out why a row is missing from your SQL results: pick who should be there, and get the reason in plain English with a fix that has been tested.

**[Try it live](https://tracerow.vercel.app)**. No account needed. After a quiet spell, the first answer can take about 10 seconds.

![TraceRow on a computer, with the query beside the blocks that show who is missing](docs/screenshots/desktop.png)

<p>
  <img src="docs/screenshots/reasons.png" width="300" alt="An answer on a phone: John is missing for 2 reasons">
  <img src="docs/screenshots/fix.png" width="300" alt="The suggested fix on a phone, with the steps that led to it">
</p>

The people and orders in these pictures are made up.

## What it does

- Explains a missing row in one sentence, such as "Maria is missing because order 12 has no driver assigned."
- Finds every reason, not only the first one, and highlights each one in the query.
- Suggests the smallest change that brings the row back, and shows the new results.
- Seven examples to try, or write your own query.
- Says so when it does not support a query, instead of guessing.
- Works on phones and with a keyboard, and also in a terminal.

## How it works

The engine is Java 21 with Spring Boot, JSqlParser and PostgreSQL. The website is React, TypeScript and Vite. No AI is used to find the reasons.

- **Read the query.** A parser splits it into tables, joins and filters (`QueryParser.java`).
- **Follow the row.** Start at the missing row and move from table to table. When nothing is found, note it and keep checking everything else that can be checked (`Explainer.java`).
- **PostgreSQL decides.** Java only chooses what to look up. The database does the matching, so the answers follow its own rules.
- **Every fix is tested.** A fix is shown only after the new query has run and the missing row really came back (`FixFinder.java`).
- **Safe to type into.** A visitor's text is never sent to the database. TraceRow builds its own SQL from known names and passes every value separately. The database user can only read, and there are limits on time, rows and questions a minute.
- **Checked against PostgreSQL.** One test asks 12,000 questions about random queries and data, and compares the reasons with what PostgreSQL finds.
- **Compared with an AI model.** On 100 random questions, TraceRow and Claude Opus 5.6 both named exactly the right reasons every time. This project wrote the questions, so read [how it was measured](accuracy).
- **Tested on every push.** GitHub Actions runs the Java tests, tests the site in a browser at computer and phone size, and starts the container.

It reads one `SELECT` with `JOIN ... ON`, `WHERE` conditions joined by `AND`, and `ORDER BY`. It does not support `OR`, `IN`, `LIKE`, subqueries, `LEFT JOIN`, `GROUP BY`, `LIMIT` or functions, and it works on the [sample tables](src/main/resources/sample.sql), not on your own database.

## Run it

You need a Java development kit (JDK) 21 or newer, and [Node.js](https://nodejs.org) 22.12 or newer. PostgreSQL is downloaded the first time.

Build the page, then start the website:

```
cd site
npm ci
npm run build
cd ..
./mvnw -q compile exec:java "-Dexec.mainClass=missingrow.Website"
```

Open http://localhost:8080.

Or ask in the terminal. This asks about customer 2, who is Maria:

```
./mvnw -q compile exec:java "-Dexec.args=examples/maria.sql customers 2"
```

Run the Java tests, then the browser tests:

```
./mvnw test
./mvnw test "-Dtest=BrowserCheck"
```

On Windows, use `.\mvnw.cmd` instead of `./mvnw`. It has not been tried on a Mac.
