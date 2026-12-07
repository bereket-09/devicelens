import React from 'react';

/** "1–25 of 1,234 · Previous / Next" for offset-paged lists (page is 0-based). */
export const Pager: React.FC<{ page: number; size: number; total: number; loading?: boolean; onPage: (p: number) => void }> = ({ page, size, total, loading, onPage }) => {
  if (total <= size && page === 0) return null;
  const last = Math.max(0, Math.ceil(total / size) - 1);
  return (
    <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginTop: 10, fontSize: 12, color: 'var(--mut)' }}>
      <span>{total ? `${(page * size + 1).toLocaleString()}–${Math.min(total, (page + 1) * size).toLocaleString()} of ${total.toLocaleString()}` : 'Nothing to show'}</span>
      <span style={{ display: 'flex', gap: 6, alignItems: 'center' }}>
        <button className="btn sm" disabled={page === 0 || loading} onClick={() => onPage(0)}>First</button>
        <button className="btn sm" disabled={page === 0 || loading} onClick={() => onPage(page - 1)}>Previous</button>
        <span style={{ padding: '0 4px' }}>Page {page + 1} of {last + 1}</span>
        <button className="btn sm" disabled={page >= last || loading} onClick={() => onPage(page + 1)}>Next</button>
      </span>
    </div>
  );
};
