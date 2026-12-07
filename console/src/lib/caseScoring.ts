// Mirror of platform/devicelens-core CaseScoring, so the rule engine can show worked examples as you drag.
export interface Combo { name: string; types: string[]; bonus: number }
export interface ScoringConfig { windowDays: number; threshold: number; maxPerType: number; points: Record<string, number>; combos: Combo[] }

export const SUPERSEDES: Record<string, string[]> = {
  SIM_HOPPING: ['DEVICE_CHANGE', 'NEW_SIM_IN_DEVICE'],
  SIM_BOX_SUSPECT: ['IMEI_SHARED', 'NEW_SIM_IN_DEVICE'],
  IOT_SIM_IN_HANDSET: ['NEW_SIM_IN_DEVICE']
};

/** Score for signals all inside one window: [type, how many times]. */
export function scoreOf(c: ScoringConfig, signals: [string, number][]): number {
  const present = new Set(signals.filter(([, n]) => n > 0).map(([t]) => t));
  const superseded = new Set<string>();
  Object.entries(SUPERSEDES).forEach(([s, parts]) => { if (present.has(s)) parts.forEach((p) => superseded.add(p)); });
  let score = 0;
  for (const [t, n] of signals) {
    if (n <= 0 || superseded.has(t)) continue;
    const p = c.points[t] || 0;
    const k = Math.min(n, c.maxPerType);
    score += p + Math.floor(p / 2) * (k - 1);
  }
  for (const combo of c.combos) if (combo.types.length && combo.types.every((t) => present.has(t))) score += combo.bonus;
  return score;
}

export const EXAMPLES: { label: string; signals: [string, number][] }[] = [
  { label: 'One SIM swap', signals: [['SIM_SWAP', 1]] },
  { label: 'SIM swap, then a new phone', signals: [['SIM_SWAP', 1], ['DEVICE_CHANGE', 1]] },
  { label: 'Three SIM swaps', signals: [['SIM_SWAP', 3]] },
  { label: 'SIM hopping across phones', signals: [['SIM_HOPPING', 1], ['DEVICE_CHANGE', 3]] },
  { label: 'Hopping twice, plus an IoT SIM', signals: [['SIM_HOPPING', 2], ['IOT_SIM_IN_HANDSET', 1]] },
  { label: 'Black-listed device', signals: [['BLOCKED_DEVICE', 1]] }
];
