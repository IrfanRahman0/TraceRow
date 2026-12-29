# Accuracy

TraceRow and an AI model, Claude Opus 5.6, answered the same 100 random questions on 29 December 2026. An answer counts
as right only when it names every reason and nothing extra.

| Exactly the right reasons | Questions | TraceRow | Claude Opus 5.6 |
|---|---|---|---|
| Missing for one reason | 40 | 40 | 40 |
| Missing for several reasons | 40 | 40 | 40 |
| Not missing | 20 | 20 | 20 |
| **All** | **100** | **100** | **100** |

Please read the score with this in mind:

- This project wrote both the rules and the questions, so TraceRow should do very well here.
- The questions use small tables and only the kinds of query TraceRow supports.
- The AI model got the full rules and every row, and one try for each question. It could not run SQL. It ran through
  Claude Code, at high effort.
- The correct answers come from PostgreSQL, through a method that does not use TraceRow's own explanation code.

What is in this folder:

- `instructions.md`: the rules the AI model got.
- `practice/`: 10 questions used to try out the test first. They are not part of the score.
- `real/`: the 100 questions, the correct answers and every reply.

The program that asks and scores is `src/test/java/missingrow/AccuracyCheck.java`.
