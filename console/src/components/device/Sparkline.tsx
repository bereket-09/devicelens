import React from 'react';

interface SparklineProps {
  data?: number[];
  width?: number;
  height?: number;
}

export const Sparkline: React.FC<SparklineProps> = ({
  data = [241, 243, 247, 246, 251, 255, 254, 259, 262, 266, 265, 270, 274, 279, 281, 285, 284, 289, 293, 296, 299, 303, 306, 309, 313, 317],
  width = 300,
  height = 70
}) => {
  if (data.length < 2) return null;

  const p = 6;
  const mn = Math.min(...data) - 4;
  const mx = Math.max(...data) + 4;

  const pts = data.map((n, i) => [
    p + ((width - 2 * p) * i) / (data.length - 1),
    height - p - ((height - 2 * p) * (n - mn)) / (mx - mn)
  ]);

  const linePath = "M" + pts.map(pt => pt.map(n => n.toFixed(1)).join(" ")).join("L");
  const areaPath = linePath + `L${width - p} ${height - p}L${p} ${height - p}Z`;
  const lastPt = pts[pts.length - 1];

  return (
    <svg viewBox={`0 0 ${width} ${height}`} width="100%" height={height} role="img" aria-label="Trend sparkline">
      <path d={areaPath} fill="var(--accw)" />
      <path d={linePath} fill="none" stroke="var(--acc2)" strokeWidth="2" strokeLinejoin="round" />
      <circle cx={lastPt[0]} cy={lastPt[1]} r={3.5} fill="var(--acc2)" />
    </svg>
  );
};
