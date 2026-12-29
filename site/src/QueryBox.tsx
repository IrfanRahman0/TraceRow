import type { Place } from './api';
import { EXAMPLES } from './examples';

/** Splits the text into plain and marked pieces. Places can overlap or repeat when two reasons share a condition. */
function pieces(text: string, places: Place[]) {
  const all: { text: string; marked: boolean }[] = [];
  let at = 0;
  for (const { start, end } of [...places].sort((a, b) => a.start - b.start)) {
    if (end <= at) continue;
    all.push({ text: text.slice(at, start), marked: false }, { text: text.slice(Math.max(at, start), end), marked: true });
    at = end;
  }
  return [...all, { text: text.slice(at), marked: false }];
}

/** The marks are drawn on a copy of the text behind the box, because a text box cannot color parts of its text. */
export function QueryBox({ value, places, onChange }: { value: string; places: Place[]; onChange: (value: string) => void }) {
  return (
    <div className="box">
      {/* Never seen. It keeps room for the longest example at any width, so the page stays still when switching. */}
      <pre aria-hidden="true" className="room">{EXAMPLES[0].query}{'\n'}</pre>
      <pre aria-hidden="true">
        {pieces(value, places).map((piece, i) => piece.marked ? <mark key={i}>{piece.text}</mark> : piece.text)}{'\n'}
      </pre>
      <textarea aria-label="SQL query" value={value} onChange={event => onChange(event.target.value)}
        spellCheck={false} autoCapitalize="off" autoComplete="off" />
    </div>
  );
}
