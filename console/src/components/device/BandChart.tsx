import React, { useState } from 'react';

interface BandChartProps {
  supportedBands?: string[];
  operatorBands?: string[];
}

export const BandChart: React.FC<BandChartProps> = ({
  supportedBands = [],
  operatorBands = []
}) => {
  const [hoveredBand, setHoveredBand] = useState<{
    band: string;
    low: number;
    high: number;
    duplex: string;
    isOurs: boolean;
    x: number;
    y: number;
  } | null>(null);

  // Reference database of NR bands with downlink frequencies in MHz
  const allBands: [string, number, number, string][] = [
    ["n28", 758, 803, "FDD"],
    ["n5", 869, 894, "FDD"],
    ["n8", 925, 960, "FDD"],
    ["n3", 1805, 1880, "FDD"],
    ["n1", 2110, 2170, "FDD"],
    ["n66", 2110, 2200, "FDD"],
    ["n40", 2300, 2400, "TDD"],
    ["n41", 2496, 2690, "TDD"],
    ["n7", 2620, 2690, "FDD"],
    ["n78", 3300, 3800, "TDD"],
    ["n77", 3300, 4200, "TDD"]
  ];

  // Filter bands supported by this device
  const bands = allBands.filter(b => supportedBands.includes(b[0])).sort((a, b) => a[1] - b[1]);

  const f0 = Math.log(600);
  const f1 = Math.log(4500);
  const x0 = 40;
  const x1 = 980;

  const getX = (f: number) => {
    return x0 + (x1 - x0) * ((Math.log(f) - f0) / (f1 - f0));
  };

  const ticks = [700, 900, 1200, 1800, 2600, 3500];

  // Compute non-overlapping lanes for band bars
  const lanes: number[] = [];
  const placedBands = bands.map(([name, low, high, duplex]) => {
    const a = getX(low);
    const z = getX(high);
    let lane = 0;
    while (lanes[lane] !== undefined && lanes[lane] > a - 6) {
      lane++;
    }
    lanes[lane] = Math.max(z, a + 36);
    const y = 94 - lane * 28;
    const width = Math.max(34, z - a);
    const isOurs = operatorBands.includes(name);
    return { name, low, high, duplex, a, y, width, isOurs };
  });

  return (
    <div className="panel" style={{ padding: '18px 20px 10px', position: 'relative' }}>
      <div style={{ overflowX: 'auto' }}>
        <svg
          viewBox="0 0 1000 156"
          style={{ display: 'block', width: '100%', minWidth: 760, height: 'auto' }}
          role="img"
          aria-label="5G NR bands chart on log frequency axis"
        >
          {/* Axis line */}
          <line x1={x0} x2={x1} y1={122} y2={122} stroke="var(--line2)" />

          {/* Frequency ticks */}
          {ticks.map(f => {
            const x = getX(f);
            return (
              <g key={f}>
                <line x1={x} x2={x} y1={122} y2={128} stroke="var(--line2)" />
                <text
                  x={x}
                  y={143}
                  textAnchor="middle"
                  fill="var(--faint)"
                  fontFamily="var(--m)"
                  fontSize="10.5"
                >
                  {f >= 1000 ? `${f / 1000} GHz` : `${f} MHz`}
                </text>
              </g>
            );
          })}

          {/* Group headers */}
          <text x={x0} y={18} fill="var(--faint)" fontFamily="var(--m)" fontWeight="500" fontSize="10.5" letterSpacing="0.1em">
            LOW BAND
          </text>
          <text x={getX(1700)} y={18} fill="var(--faint)" fontFamily="var(--m)" fontWeight="500" fontSize="10.5" letterSpacing="0.1em">
            MID BAND
          </text>
          <text x={getX(3300)} y={18} fill="var(--faint)" fontFamily="var(--m)" fontWeight="500" fontSize="10.5" letterSpacing="0.1em">
            C-BAND
          </text>

          {/* Bands */}
          {placedBands.map(b => (
            <g
              key={b.name}
              style={{ cursor: 'pointer' }}
              onMouseEnter={e => {
                const rect = e.currentTarget.getBoundingClientRect();
                setHoveredBand({
                  band: b.name,
                  low: b.low,
                  high: b.high,
                  duplex: b.duplex,
                  isOurs: b.isOurs,
                  x: rect.left,
                  y: rect.top - 50
                });
              }}
              onMouseLeave={() => setHoveredBand(null)}
            >
              <rect
                x={b.a}
                y={b.y}
                width={b.width}
                height={22}
                rx={5}
                fill={b.isOurs ? "color-mix(in srgb, var(--ok) 30%, transparent)" : "color-mix(in srgb, var(--fg2) 22%, transparent)"}
                stroke={b.isOurs ? "var(--ok)" : "color-mix(in srgb, var(--fg2) 35%, transparent)"}
                strokeWidth={b.isOurs ? 1.8 : 1}
              />
              <text
                x={b.a + b.width / 2}
                y={b.y + 15}
                textAnchor="middle"
                fill={b.isOurs ? "var(--ok)" : "var(--fg2)"}
                fontFamily="var(--m)"
                fontWeight="600"
                fontSize="11"
              >
                {b.name}
              </text>
            </g>
          ))}
        </svg>
      </div>

      {/* Hover tooltip */}
      {hoveredBand && (
        <div
          style={{
            position: 'fixed',
            left: Math.max(16, hoveredBand.x),
            top: Math.max(10, hoveredBand.y),
            zIndex: 9999,
            pointerEvents: 'none',
            padding: '6px 12px',
            borderRadius: 7,
            background: 'var(--s3)',
            border: '1px solid var(--line2)',
            boxShadow: '0 8px 24px rgba(0,0,0,0.4)',
            fontSize: 12,
            color: 'var(--fg2)'
          }}
        >
          <b style={{ color: hoveredBand.isOurs ? 'var(--ok)' : 'var(--fg)', fontFamily: 'var(--m)' }}>
            {hoveredBand.band} {hoveredBand.isOurs && '· our 5G band'}
          </b>
          {' · '}{hoveredBand.duplex} · downlink {hoveredBand.low}–{hoveredBand.high} MHz
        </div>
      )}
    </div>
  );
};
