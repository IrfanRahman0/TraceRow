/** What the Java server sends. The page only shows it, and never works out an answer itself. */
export type SampleRow = { id: number; name: string; cells: (string | null)[] };
export type SampleTable = { name: string; label: string; columns: string[]; rows: SampleRow[] };
export type InResults = { rowsInResults: number[] | null; message: string | null };
export type Results = { columns: string[]; rows: { picked: boolean; cells: (string | null)[] }[]; more: boolean };
export type Place = { start: number; end: number };
export type Fix = {
  summary: string;
  query: string;
  lines: { text: string; change: 'SAME' | 'CHANGED' | 'REMOVED' }[];
  otherNewRows: number;
  results: Results;
  rowsInResults: number[];
};
export type Answer = {
  status: 'EXPLAINED' | 'NOT_MISSING' | 'ROW_NOT_FOUND' | 'UNSUPPORTED';
  message: string;
  causes: { sentence: string; highlights: Place[] }[];
  closing: string | null;
  steps: string[];
  notes: string[];
  results: Results | null;
  suggestedFix: Fix | null;
};

/** The message of every error thrown here can be shown to the visitor. */
async function ask<T>(path: string, question: object | null, signal: AbortSignal): Promise<T> {
  let response: Response;
  try {
    response = await fetch(path, {
      ...(question && { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(question) }),
      signal: AbortSignal.any([signal, AbortSignal.timeout(20_000)]),
    });
    if (response.ok) return await response.json() as T;
  } catch {
    throw new Error('TraceRow could not be reached. Your query is still here, so try again.');
  }
  const message = response.status === 500 ? null : await response.json().then(problem => problem.message, () => null);
  if (response.status === 429 && typeof message !== 'string') { // refused by the host, before Java saw it
    throw new Error('You have asked a lot of questions. Try again in a minute.');
  }
  throw new Error(typeof message === 'string' ? message
    : 'Something went wrong on our side. Your query is still here, so try again.');
}

export const getTables = (signal: AbortSignal) => ask<SampleTable[]>('/tables', null, signal);
export const getInResults = (query: string, table: string, signal: AbortSignal) =>
  ask<InResults>('/results', { query, table }, signal);
export const explain = (query: string, table: string, primaryKey: number, signal: AbortSignal) =>
  ask<Answer>('/explain', { query, table, primaryKey }, signal);
