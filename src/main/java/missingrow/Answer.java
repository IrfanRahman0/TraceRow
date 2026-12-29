package missingrow;

import java.util.ArrayList;
import java.util.List;
import missingrow.Explanation.Reason;
import missingrow.WrittenQuery.Span;

/**
 * What the website sends for one question.
 *
 * @param results what the query returns now, or null when it could not be run
 * @param suggestedFix null when none was found or none is needed
 */
record Answer(Explanation.Status status, String message, List<ShownCause> causes, String closing, List<String> steps,
        List<String> notes, QueryResults results, SuggestedFix suggestedFix) {
    static final int MAX_CAUSES = 20;
    static final int MAX_STEPS = 50;
    static final int MAX_NOTES = 20;

    record ShownCause(Reason reason, String sentence, List<Span> highlights) {}

    /** Shortens long lists, and adds a note about what was left out. */
    static Answer of(Explanation found, WrittenQuery query, QueryResults results, SuggestedFix fix) {
        var causes = found.causes().stream().limit(MAX_CAUSES).map(cause -> new ShownCause(
                cause.reason(), Wording.capitalize(cause.sentence()) + ".", query.highlights(cause))).toList();
        var notes = new ArrayList<>(found.notes().stream().limit(MAX_NOTES).toList());
        addLeftOut(notes, found.causes().size() - MAX_CAUSES, "reason");
        addLeftOut(notes, found.steps().size() - MAX_STEPS, "step");
        addLeftOut(notes, found.notes().size() - MAX_NOTES, "note");
        return new Answer(found.status(), found.message(), causes, found.closing(),
                found.steps().stream().limit(MAX_STEPS).toList(), notes, results, fix);
    }

    private static void addLeftOut(List<String> notes, int count, String what) {
        if (count == 1) {
            notes.add("1 more " + what + " is not shown.");
        } else if (count > 1) {
            notes.add(count + " more " + what + "s are not shown.");
        }
    }
}
