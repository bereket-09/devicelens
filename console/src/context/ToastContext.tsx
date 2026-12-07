import React, { createContext, useContext, useState, useCallback } from 'react';

export interface ToastMessage {
  id: string;
  type: 'info' | 'success' | 'warn' | 'error';
  title: string;
  message?: string;
}

interface ToastContextType {
  toasts: ToastMessage[];
  addToast: (msg: Omit<ToastMessage, 'id'>) => void;
  removeToast: (id: string) => void;
}

const ToastContext = createContext<ToastContextType | undefined>(undefined);

export const ToastProvider: React.FC<{ children: React.ReactNode }> = ({ children }) => {
  const [toasts, setToasts] = useState<ToastMessage[]>([]);

  const removeToast = useCallback((id: string) => {
    setToasts(prev => prev.filter(t => t.id !== id));
  }, []);

  const addToast = useCallback((msg: Omit<ToastMessage, 'id'>) => {
    const id = `toast-${Date.now()}-${Math.random().toString(36).substring(2, 6)}`;
    const newToast: ToastMessage = { ...msg, id };
    setToasts(prev => [...prev, newToast]);
    setTimeout(() => {
      removeToast(id);
    }, 4500);
  }, [removeToast]);

  return (
    <ToastContext.Provider value={{ toasts, addToast, removeToast }}>
      {children}
      <div style={{
        position: 'fixed',
        bottom: 24,
        right: 24,
        zIndex: 9999,
        display: 'flex',
        flexDirection: 'column',
        gap: 8,
        pointerEvents: 'none'
      }}>
        {toasts.map(t => {
          const borderColor = t.type === 'success' ? 'var(--ok)' :
                              t.type === 'error' ? 'var(--bad)' :
                              t.type === 'warn' ? 'var(--warn)' : 'var(--acc2)';
          return (
            <div
              key={t.id}
              role="status"
              style={{
                pointerEvents: 'auto',
                minWidth: 280,
                maxWidth: 420,
                background: 'var(--s1)',
                border: `1px solid ${borderColor}`,
                borderRadius: 8,
                padding: '10px 14px',
                boxShadow: '0 8px 24px rgba(0,0,0,0.3)',
                display: 'flex',
                alignItems: 'flex-start',
                justifyContent: 'space-between',
                gap: 12,
                animation: 'rise 0.25s var(--ease)'
              }}
            >
              <div>
                <div style={{ fontWeight: 600, fontSize: 13, color: 'var(--fg)' }}>{t.title}</div>
                {t.message && (
                  <div style={{ fontSize: 12, color: 'var(--mut)', marginTop: 2 }}>{t.message}</div>
                )}
              </div>
              <button
                onClick={() => removeToast(t.id)}
                style={{
                  background: 'none',
                  border: 0,
                  color: 'var(--faint)',
                  cursor: 'pointer',
                  padding: 2,
                  fontSize: 16,
                  lineHeight: 1
                }}
                aria-label="Dismiss notification"
              >
                ✕
              </button>
            </div>
          );
        })}
      </div>
    </ToastContext.Provider>
  );
};

export const useToast = () => {
  const ctx = useContext(ToastContext);
  if (!ctx) throw new Error("useToast must be used within a ToastProvider");
  return ctx;
};
