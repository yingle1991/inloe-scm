import {
  createContext, useCallback, useContext, useEffect, useRef, useState,
  type ButtonHTMLAttributes, type ReactNode,
} from 'react';
import { IconClose, IconInbox } from './icons';

/* ---------------- Toast ---------------- */
type ToastKind = 'ok' | 'bad';
interface ToastItem { id: number; msg: string; kind: ToastKind; }
const ToastCtx = createContext<(msg: string, kind?: ToastKind) => void>(() => {});
export const useToast = () => useContext(ToastCtx);

export function ToastProvider({ children }: { children: ReactNode }) {
  const [items, setItems] = useState<ToastItem[]>([]);
  const seq = useRef(0);
  const push = useCallback((msg: string, kind: ToastKind = 'ok') => {
    const id = ++seq.current;
    setItems((prev) => [...prev, { id, msg, kind }]);
    window.setTimeout(() => setItems((prev) => prev.filter((t) => t.id !== id)), 3600);
  }, []);
  return (
    <ToastCtx.Provider value={push}>
      {children}
      <div className="toast-stack">
        {items.map((t) => (
          <div key={t.id} className={`toast ${t.kind}`}>{t.msg}</div>
        ))}
      </div>
    </ToastCtx.Provider>
  );
}

/* ---------------- Modal ---------------- */
export function Modal({ open, title, onClose, children, width }: {
  open: boolean; title: ReactNode; onClose: () => void; children: ReactNode; width?: number;
}) {
  useEffect(() => {
    if (!open) return;
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') onClose(); };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [open, onClose]);
  if (!open) return null;
  return (
    <div className="modal-mask" onClick={(e) => { if (e.target === e.currentTarget) onClose(); }}>
      <div className="modal" style={width ? { maxWidth: width } : undefined} role="dialog" aria-modal="true">
        <div className="modal-head">
          <h3>{title}</h3>
          <button className="btn ghost sm" onClick={onClose} aria-label="关闭"><IconClose size={16} /></button>
        </div>
        <div className="modal-body">{children}</div>
      </div>
    </div>
  );
}

/* ---------------- Confirm ---------------- */
interface ConfirmOpts { title?: string; message: string; danger?: boolean; confirmText?: string; }
const ConfirmCtx = createContext<(opts: ConfirmOpts) => Promise<boolean>>(async () => false);
export const useConfirm = () => useContext(ConfirmCtx);

export function ConfirmProvider({ children }: { children: ReactNode }) {
  const [opts, setOpts] = useState<ConfirmOpts | null>(null);
  const resolver = useRef<((v: boolean) => void) | null>(null);
  const confirm = useCallback((o: ConfirmOpts) => {
    setOpts(o);
    return new Promise<boolean>((resolve) => { resolver.current = resolve; });
  }, []);
  const done = (v: boolean) => {
    resolver.current?.(v);
    resolver.current = null;
    setOpts(null);
  };
  return (
    <ConfirmCtx.Provider value={confirm}>
      {children}
      <Modal open={opts !== null} title={opts?.title || '请确认'} onClose={() => done(false)} width={460}>
        <p style={{ margin: 0, lineHeight: 1.8, color: 'var(--text-dim)' }}>{opts?.message}</p>
        <div style={{ display: 'flex', justifyContent: 'flex-end', gap: 10, marginTop: 22 }}>
          <button className="btn" onClick={() => done(false)}>取消</button>
          <button className={`btn ${opts?.danger ? 'danger' : 'primary'}`} onClick={() => done(true)}>
            {opts?.confirmText || '确认'}
          </button>
        </div>
      </Modal>
    </ConfirmCtx.Provider>
  );
}

/* ---------------- 基础原语 ---------------- */
type BtnProps = ButtonHTMLAttributes<HTMLButtonElement> & {
  variant?: 'primary' | 'danger' | 'ghost' | 'default';
  size?: 'sm' | 'md';
  block?: boolean;
  icon?: ReactNode;
};
export function Button({ variant = 'default', size = 'md', block, icon, className = '', children, ...rest }: BtnProps) {
  const cls = ['btn', variant !== 'default' ? variant : '', size === 'sm' ? 'sm' : '', block ? 'block' : '', className].filter(Boolean).join(' ');
  return <button className={cls} {...rest}>{icon}{children}</button>;
}

export function Card({ title, icon, desc, hover, className = '', children }: {
  title?: ReactNode; icon?: ReactNode; desc?: ReactNode; hover?: boolean; className?: string; children: ReactNode;
}) {
  return (
    <div className={`card ${hover ? 'hover' : ''} ${className}`}>
      {title && <h2 className="card-title">{icon && <span className="ico">{icon}</span>}{title}</h2>}
      {desc && <p className="card-desc">{desc}</p>}
      {children}
    </div>
  );
}

export function Status({ value, kind }: { value: string; kind?: string }) {
  return <span className={`st ${kind || value}`}>{value}</span>;
}

export function Empty({ text, icon }: { text: string; icon?: ReactNode }) {
  return <div className="empty">{icon || <IconInbox size={34} />}<div>{text}</div></div>;
}

export function PageHead({ title, desc, children }: { title: string; desc?: string; children?: ReactNode }) {
  return (
    <div className="page-head" style={{ display: 'flex', alignItems: 'flex-start', gap: 16 }}>
      <div style={{ flex: 1 }}>
        <h1>{title}</h1>
        {desc && <p>{desc}</p>}
      </div>
      {children}
    </div>
  );
}

export function Stat({ label, value, unit, sub, tone, icon }: {
  label: string; value: ReactNode; unit?: string; sub?: ReactNode; tone?: 'accent' | 'ok' | 'warn'; icon?: ReactNode;
}) {
  return (
    <div className={`stat ${tone || ''}`}>
      <div className="stat-label">{icon}{label}</div>
      <div className="stat-value">{value}{unit && <small>{unit}</small>}</div>
      {sub && <div className="stat-sub">{sub}</div>}
    </div>
  );
}

export function Field({ label, children }: { label: string; children: ReactNode }) {
  return <div className="field"><label>{label}</label>{children}</div>;
}