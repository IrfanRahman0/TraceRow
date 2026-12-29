import type { Results } from './api';

export function ResultsTable({ columns, rows, more = false }: Pick<Results, 'columns' | 'rows'> & { more?: boolean }) {
  return (
    <>
      <div className="scroll">
        <table>
          <thead><tr>{columns.map((column, i) => <th key={i} scope="col">{column}</th>)}</tr></thead>
          <tbody>
            {rows.map((row, i) => (
              <tr key={i} className={row.picked ? 'picked' : undefined}>
                {row.cells.map((cell, j) => <td key={j}>{cell ?? <span className="empty">empty</span>}</td>)}
              </tr>
            ))}
            {rows.length === 0 && <tr><td colSpan={columns.length}>No rows</td></tr>}
          </tbody>
        </table>
      </div>
      {more && <p>Only the first {rows.length} rows are shown.</p>}
    </>
  );
}
