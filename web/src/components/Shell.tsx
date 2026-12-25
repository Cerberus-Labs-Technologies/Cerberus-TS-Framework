import type { CSSProperties, ReactNode } from "react";

/** The double C on its tile. Colours follow the ground it sits on. */
export function Mark() {
  return (
    <span className="mark">
      <svg viewBox="0 0 40 40" aria-hidden="true">
        <rect width="40" height="40" rx="10" />
        <path d="M27 12H18a8 8 0 0 0 0 16h9M25 16h-7a4 4 0 0 0 0 8h7" />
      </svg>
      <span className="mark-name">Cerberus TS</span>
    </span>
  );
}

/** Slanted bands from the top right corner, parallel to the edge of the folder tab. */
export function Bands({ arriving = false }: { arriving?: boolean }) {
  return (
    <div
      className="bands"
      data-arriving={arriving || undefined}
      aria-hidden="true"
    >
      <i />
      <i />
      <i />
    </div>
  );
}

/**
 * The index card every page lies on. `position` runs from 0 to 1 and places the
 * tab along the top edge like the next tab in a register.
 */
export function Folder({
  tab,
  position = 0,
  className = "",
  children,
}: {
  tab: ReactNode;
  position?: number;
  className?: string;
  children: ReactNode;
}) {
  const at = Math.min(1, Math.max(0, position));
  return (
    <div
      className={`folder ${className}`}
      data-first={at === 0 || undefined}
      style={{ "--tab-before": at, "--tab-after": 1 - at } as CSSProperties}
    >
      <div className="folder-edge">
        <div className="folder-tab">{tab}</div>
      </div>
      <div className="folder-sheet">{children}</div>
    </div>
  );
}
