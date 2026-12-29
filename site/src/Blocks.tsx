import type { SampleRow } from './api';

// Half the width and height of a block's top, how thick a block is, and how high a missing pick floats (also in style.css).
const W = 74, H = 37, THICK = 22, FLOAT = 96;

type Point = [number, number];
const Shape = ({ points, look }: { points: Point[]; look: string }) => <polygon className={look} points={points.join(' ')} />;

const Name = ({ x, y, name }: { x: number; y: number; name: string }) => (
  <text transform={`matrix(.894 .447 -.894 .447 ${x} ${y})`} textAnchor="middle" dominantBaseline="central"
    fontSize={name.length > 7 ? 17 : 22}>{name}</text>
);

const Block = ({ x, y, name }: { x: number; y: number; name: string }) => (
  <g className="bob">
    <Shape look="left" points={[[x - W, y], [x, y + H], [x, y + H + THICK], [x - W, y + THICK]]} />
    <Shape look="right" points={[[x + W, y], [x, y + H], [x, y + H + THICK], [x + W, y + THICK]]} />
    <Shape look="top" points={[[x, y - H], [x + W, y], [x, y + H], [x - W, y]]} />
    <Name x={x} y={y} name={name} />
  </g>
);

/**
 * Every row has its own spot. A row in the results is a solid block, and a missing pick floats above its spot.
 * When the results are not known (null), only the faded spots are left, because anything else would be a guess.
 * Every block is always drawn, even when it cannot be seen, so that style.css can move it from one state to the next.
 */
export function Blocks({ rows, inResults, pick }: { rows: SampleRow[]; inResults: number[] | null; pick: number }) {
  const spots = rows.map((row, i) => {
    const column = i % 3, line = Math.floor(i / 3), solid = inResults?.includes(row.id);
    const look = [solid && 'in', inResults && row.id === pick && 'pick'].filter(Boolean).join(' ');
    return { ...row, x: (column - line) * (W + 7), y: (column + line) * (H + 3.5), look };
  }).sort((a, b) => a.y - b.y); // the ones in front are drawn last
  const ground = THICK + H;

  return (
    <svg viewBox="-250 -150 500 335" aria-hidden="true" className={inResults ? undefined : 'unknown'}>
      {spots.map(({ id, x, y, name, look }) => (
        <g key={id} className={`ground ${look}`}>
          <Shape look="spot" points={[[x, y - H + THICK], [x + W, y + THICK], [x, y + ground], [x - W, y + THICK]]} />
          <path className="spot" d={`M${x - W} ${y + THICK}v${-FLOAT}M${x + W} ${y + THICK}v${-FLOAT}M${x} ${y + ground}v${-FLOAT}`} />
          <Name x={x} y={y + THICK} name={name} />
        </g>
      ))}
      {spots.map(({ id, x, y, name, look }) => (
        <g key={id} className={`block ${look}`}><Block x={x} y={y} name={name} /></g>
      ))}
    </svg>
  );
}
