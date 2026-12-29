import { useEffect, useLayoutEffect, useRef, useState } from 'react';
import { explain, getInResults, getTables, type Answer, type SampleTable } from './api';
import { Details, Reasons } from './AnswerView';
import { Blocks } from './Blocks';
import { EXAMPLES } from './examples';
import { QueryBox } from './QueryBox';
import { ResultsTable } from './ResultsTable';

const capitalize = (text: string) => text.charAt(0).toUpperCase() + text.slice(1);
const messageOf = (error: unknown) => error instanceof Error ? error.message : String(error);

function scrollTo(element: Element | null, block: ScrollLogicalPosition) {
  const calm = matchMedia('(prefers-reduced-motion: reduce)').matches;
  element?.scrollIntoView({ block, behavior: calm ? 'auto' : 'smooth' });
}

/** What the blocks show. The ids are null when the server could not say which rows are in the results. */
type Picture = { table: SampleTable; ids: number[] | null; pick: number; sentence: string };

export function App() {
  const [tables, setTables] = useState<SampleTable[]>([]);
  const [startProblem, setStartProblem] = useState<string | null>(null);
  const [attempt, setAttempt] = useState(0);
  const [slow, setSlow] = useState(false);
  const ready = tables.length > 0;

  const [query, setQuery] = useState<string>(EXAMPLES[0].query);
  const [pick, setPick] = useState<{ table: string; id: number }>({ table: 'customers', id: EXAMPLES[0].customer });

  // The rows in the results, and the question they belong to.
  const [blocks, setBlocks] = useState<{ query: string; table: string; ids: number[] | null; message: string | null; failed: boolean } | null>(null);
  // What the blocks showed before the last change. It stays until the new rows arrive, so everything moves at once.
  const [lastPicture, setLastPicture] = useState<Picture | null>(null);
  const [answer, setAnswer] = useState<Answer | null>(null);
  const [problem, setProblem] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [fixed, setFixed] = useState(false);

  const isTyping = useRef(false);
  const asked = useRef<AbortController | null>(null);
  const main = useRef<HTMLElement>(null);

  useEffect(() => {
    const stop = new AbortController();
    getTables(stop.signal).then(
      loaded => { setTables(loaded); setStartProblem(null); },
      () => { if (!stop.signal.aborted) setStartProblem('TraceRow could not be reached.'); });
    return () => stop.abort();
  }, [attempt]);

  // The host may have to start the server first, which takes a while.
  useEffect(() => {
    const timer = setTimeout(() => setSlow(true), 1500);
    return () => clearTimeout(timer);
  }, []);

  // Keeps the blocks up to date, but waits until typing stops. It also waits for the tables,
  // because two requests at once can make the host start two copies of a sleeping server.
  useEffect(() => {
    if (!ready) return;
    const stop = new AbortController();
    const timer = setTimeout(() => {
      getInResults(query, pick.table, stop.signal).then(
        ({ rowsInResults, message }) => setBlocks({ query, table: pick.table, ids: rowsInResults, message, failed: false }),
        error => { if (!stop.signal.aborted) setBlocks({ query, table: pick.table, ids: null, message: messageOf(error), failed: true }); });
    }, isTyping.current ? 500 : 0);
    isTyping.current = false;
    return () => { clearTimeout(timer); stop.abort(); };
  }, [query, pick.table, attempt, ready]);

  // Brings a new answer into view when it is off the screen.
  useLayoutEffect(() => {
    if (!main.current || !(answer || problem)) return;
    const { top } = main.current.getBoundingClientRect();
    if (top > innerHeight * .6 || top < 0) scrollTo(main.current, 'start');
  }, [answer, problem]);

  // The server works again, so load the blocks if they could not be loaded before. Only once for each answer.
  useEffect(() => { if (answer && blocks?.failed) setAttempt(attempt + 1); }, [answer]);

  /** An answer belongs to one query and one row, so any change removes it and drops one that is still on its way. */
  function clear() {
    asked.current?.abort();
    setAnswer(null);
    setProblem(null);
    setBusy(false);
    setFixed(false);
  }

  function change(newQuery: string, newPick: typeof pick) {
    clear();
    setLastPicture(picture);
    setQuery(newQuery);
    setPick(newPick);
  }

  function findOut() {
    if (busy || !picked) return;
    clear();
    const request = asked.current = new AbortController();
    setBusy(true);
    const finish = (show: () => void) => {
      if (request.signal.aborted) return; // the question has changed since
      show();
      setBusy(false);
    };
    explain(query, pick.table, pick.id, request.signal).then(
      found => finish(() => setAnswer(found)),
      error => finish(() => setProblem(messageOf(error))));
  }

  function showFixed(show: boolean) {
    setFixed(show);
    requestAnimationFrame(() => scrollTo(document.getElementById('results'), 'nearest'));
  }

  const table = tables.find(({ name }) => name === pick.table);
  const picked = table?.rows.find(({ id }) => id === pick.id);
  const who = !table || !picked ? '' : table.name === 'orders' ? `order ${picked.id}` : picked.name;
  const ids = fixed && answer?.suggestedFix ? answer.suggestedFix.rowsInResults : blocks?.ids ?? null;

  const sentence = !blocks || !picked ? ''
    : fixed ? `${picked.name} is in the results after the fix.`
    : blocks.message ?? (ids?.includes(pick.id) ? `${picked.name} is in the results, so its block sits in place.`
      : `${picked.name} is missing, so its block floats above an empty spot.`);
  const isCurrent = blocks?.query === query && blocks.table === pick.table && table;
  const picture: Picture | null = isCurrent ? { table, ids, pick: pick.id, sentence } : lastPicture;

  return (
    <>
      <div className="wide-page">
        <div className="intro">
          <header>
            <span>TraceRow</span>
          </header>
          <h1>Why is a row missing from your SQL results?</h1>
        </div>
        <p className="lead">Pick someone who should be there. You get the reason in plain English and a fix that has been tested.</p>

        <div className="two">
          <div className="panel query">
            <h2>Pick an example or write your own query</h2>
            <div className="pills">
              {EXAMPLES.map(example => (
                <button key={example.name} type="button"
                  aria-pressed={query === example.query && pick.table === 'customers' && pick.id === example.customer}
                  onClick={() => change(example.query, { table: 'customers', id: example.customer })}>{example.name}</button>
              ))}
            </div>
            <QueryBox value={query} places={answer?.causes.flatMap(cause => cause.highlights) ?? []}
              onChange={text => { isTyping.current = true; change(text, pick); }} />
            <p className="hint">Tables you can use: customers, orders and drivers.</p>
          </div>

          <div className="scene">
            <h2>Each block is one {(picture?.table.name ?? pick.table).slice(0, -1)}</h2>
            <div className="picture">
              <Blocks key={picture?.table.name} rows={picture?.table.rows ?? []} inResults={picture?.ids ?? null} pick={picture?.pick ?? 0} />
            </div>
            <p role="status">
              {picture?.sentence ?? (slow && !ready && !startProblem && 'TraceRow is starting up. This can take about 10 seconds.')}
            </p>
            <ul className={picture?.ids ? 'key' : 'key unknown'}>
              <li><i className="in" />In the results</li>
              <li><i className="out" />Not in the results</li>
              <li><i className="pick" />Your pick</li>
            </ul>
          </div>
        </div>

        <div className="panel who">
          <div>
            <div className="bar">
              <h2>Who should be in the results?</h2>
              <div className="tabs">
                {['customers', 'orders', 'drivers'].map(name => (
                  <button key={name} type="button" aria-pressed={name === pick.table}
                    onClick={() => change(query, { table: name, id: tables.find(t => t.name === name)?.rows[0]?.id ?? 1 })}>
                    {capitalize(name)}
                  </button>
                ))}
              </div>
            </div>
            {startProblem ? (
              <div className="pills" role="alert">
                {startProblem} <button type="button" onClick={() => setAttempt(attempt + 1)}>Try again</button>
              </div>
            ) : (
              <div className="pills">
                {table?.rows.map(row => (
                  <button key={row.id} type="button" aria-pressed={row.id === pick.id}
                    onClick={() => change(query, { ...pick, id: row.id })}>{row.name}</button>
                ))}
              </div>
            )}
          </div>
          <button type="button" className="go" aria-disabled={busy || !picked} onClick={findOut}>{busy ? 'Checking…' : 'Find out why'}</button>
        </div>
      </div>

      <main ref={main} className={answer || problem ? 'wide-page answered' : 'wide-page'}>
        {/* Always on the page, because screen readers only read out changes inside something that was already there. */}
        <div aria-live="polite">
          {problem && <h2 className="problem">{problem}</h2>}
          {answer && <Reasons answer={answer} />}
        </div>
        {answer && <Details {...{ answer, who, fixed }} onShowFixed={showFixed} />}
      </main>

      <footer className="wide-page">
        <details>
          <summary>See the sample data</summary>
          <div className="sample">
            {tables.map(({ name, columns, rows }) => (
              <div key={name}>
                <h3>{capitalize(name)}</h3>
                <ResultsTable columns={columns} rows={rows.map(row => ({ picked: false, cells: row.cells }))} />
              </div>
            ))}
          </div>
        </details>
      </footer>
    </>
  );
}
