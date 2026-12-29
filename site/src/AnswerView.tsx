import { useState } from 'react';
import type { Answer, Fix } from './api';
import { ResultsTable } from './ResultsTable';

type Props = {
  answer: Answer;
  /** How the picked row is written inside a sentence, such as "Maria" or "order 12". */
  who: string;
  fixed: boolean;
  onShowFixed: (fixed: boolean) => void;
};

function SuggestedFix({ fix, who, fixed, onShowFixed }: Omit<Props, 'answer'> & { fix: Fix }) {
  const [copyLabel, setCopyLabel] = useState('Copy the query');
  const copy = async () => {
    try {
      await navigator.clipboard.writeText(fix.query);
      setCopyLabel('Copied');
    } catch {
      setCopyLabel('Select the text to copy it');
    }
    setTimeout(() => setCopyLabel('Copy the query'), 1500);
  };
  const others = fix.otherNewRows;
  return (
    <>
      <p>{fix.summary}</p>
      <pre className="sql">
        {fix.lines.map((line, i) => (
          <span key={i}>
            {line.change === 'REMOVED' ? <del>{line.text}</del> : line.change === 'CHANGED' ? <ins>{line.text}</ins> : line.text}
            {'\n'}
          </span>
        ))}
      </pre>
      <p>Tested: {who} now appears{others > 0 && `, along with ${others} other new row${others === 1 ? '' : 's'}`}.</p>
      <div className="buttons">
        <button type="button" onClick={() => onShowFixed(!fixed)}>
          {fixed ? 'Back to the current results' : 'See the new results'}
        </button>
        <button type="button" onClick={copy}>{copyLabel}</button>
      </div>
    </>
  );
}

/** The part of the answer that screen readers read out as soon as it arrives. */
export function Reasons({ answer }: { answer: Answer }) {
  return (
    <>
      <h2>{answer.message}</h2>
      {answer.status === 'UNSUPPORTED' && (
        <p className="reasons">TraceRow reads one SELECT, with JOIN … ON and WHERE conditions joined by AND.</p>
      )}
      {answer.causes.length > 1 && (
        <ul className="reasons">{answer.causes.map((cause, i) => <li key={i}>{cause.sentence}</li>)}</ul>
      )}
      {answer.closing && <p className="reasons closing">{answer.closing}</p>}
    </>
  );
}

/** The fix, the steps and the results. */
export function Details({ answer, who, fixed, onShowFixed }: Props) {
  const fix = answer.suggestedFix;
  const results = fixed && fix ? fix.results : answer.results;
  return (
    <div className="more">
      {answer.status === 'EXPLAINED' && (
        <section>
          <h3>Suggested fix</h3>
          {fix ? <SuggestedFix {...{ fix, who, fixed, onShowFixed }} />
            : <p>We found no simple change to the joins or filters that brings this row back.</p>}
        </section>
      )}
      {answer.steps.length > 0 && (
        <section>
          <h3>How we found it</h3>
          <ol>{answer.steps.map((step, i) => <li key={i}>{step}</li>)}</ol>
          {answer.notes.length > 0 && <ul>{answer.notes.map((note, i) => <li key={i}>{note}</li>)}</ul>}
        </section>
      )}
      {results && (
        <section className="wide" id="results">
          <h3>{fixed ? 'Results after the fix' : 'What the query returns now'}</h3>
          <ResultsTable {...results} />
        </section>
      )}
    </div>
  );
}
