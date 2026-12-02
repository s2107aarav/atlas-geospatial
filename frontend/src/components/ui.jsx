/**
 * Shared atoms — the only sanctioned chrome in the workbench.
 * Atlas surfaces, restrained radii, sentence-case text, tabular numerals for figures.
 * Status is a colored dot + text (D-badge grammar), never a neon chip.
 */

const DOT = {
  gray: 'bg-tactical-muted',
  blue: 'bg-tactical-accent',
  green: 'bg-tactical-success',
  amber: 'bg-tactical-warning',
  red: 'bg-tactical-danger',
};

export function Card({ title, description, action, children, className = '' }) {
  return (
    <section className={`workspace-card bg-tactical-panel border border-tactical-border rounded p-5 ${className}`}>
      {(title || action) && (
        <div className="flex items-center justify-between mb-1">
          {title && <h2 className="text-sm font-semibold text-tactical-text">{title}</h2>}
          {action}
        </div>
      )}
      {description && <p className="text-xs text-tactical-muted mb-3">{description}</p>}
      {children}
    </section>
  );
}

export function SectionTitle({ children }) {
  return (
    <h3 className="text-xs font-semibold text-tactical-muted mb-2">{children}</h3>
  );
}

export function Badge({ tone = 'gray', children, title }) {
  return (
    <span
      title={title}
      className="inline-flex items-center gap-1.5 text-[11px] px-2 py-0.5 rounded border border-tactical-border bg-tactical-dark text-tactical-text"
    >
      <span className={`w-1.5 h-1.5 rounded-full ${DOT[tone] || DOT.gray}`} aria-hidden="true" />
      {children}
    </span>
  );
}

const BTN = 'inline-flex items-center justify-center h-8 px-3 text-[13px] rounded border transition-colors disabled:opacity-50 disabled:cursor-not-allowed';

export function Button({ variant = 'secondary', className = '', ...props }) {
  const styles =
    variant === 'primary'
      ? 'bg-tactical-accent border-tactical-accent text-white hover:opacity-90'
      : variant === 'danger'
        ? 'border-tactical-danger/50 text-tactical-danger hover:bg-tactical-danger/10'
        : 'border-tactical-border text-tactical-text hover:bg-black/5';
  return <button className={`${BTN} ${styles} ${className}`} {...props} />;
}

export function Field({ label, children, hint }) {
  return (
    <label className="block">
      <span className="block text-xs text-tactical-text mb-1">{label}</span>
      {children}
      {hint && <span className="block text-[11px] text-tactical-muted mt-1">{hint}</span>}
    </label>
  );
}

export const inputCls =
  'w-full h-8 bg-tactical-panel border border-tactical-border rounded px-2 text-[13px] text-tactical-text';

export function EmptyState({ children }) {
  return (
    <p className="text-xs text-tactical-muted italic py-2">{children}</p>
  );
}
