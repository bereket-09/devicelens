import React from 'react';
import { Evidence } from '../../types/contracts';

interface BadgeProps {
  evidence?: Evidence | string;
  label?: string;
  size?: 'sm' | 'md';
}

export const EvidenceBadge: React.FC<BadgeProps> = ({ evidence = 'spec', label, size = 'md' }) => {
  const norm = (evidence || 'unknown').toLowerCase();
  
  let className = 'ev-b ev-spec';
  let defaultLabel = 'SPECIFICATION';
  
  if (norm === 'confirmed') {
    className = 'ev-b ev-conf';
    defaultLabel = 'CONFIRMED (GSMA)';
  } else if (norm === 'observed') {
    className = 'ev-b ev-obs';
    defaultLabel = 'OBSERVED';
  } else if (norm === 'inferred') {
    className = 'ev-b ev-inferred';
    defaultLabel = 'INFERRED';
  } else if (norm === 'unknown') {
    className = 'ev-b ev-unk';
    defaultLabel = 'UNKNOWN';
  }

  const displayText = label || defaultLabel;

  return (
    <span className={className} style={{ height: size === 'sm' ? 20 : 24, fontSize: size === 'sm' ? 11 : 12 }}>
      <em></em>
      <span>{displayText}</span>
    </span>
  );
};
