import { useEffect, useId, useRef, type ReactNode } from "react";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Skeleton } from "@/components/ui/skeleton";

export function InlineError({
  message,
  retry,
}: {
  message?: string;
  retry?: () => void;
}) {
  if (!message) return null;
  return (
    <div className="inline-error" role="alert">
      <p>{message}</p>
      {retry && (
        <Button variant="outline" onClick={retry}>
          Abruf wiederholen
        </Button>
      )}
    </div>
  );
}
export function Empty({
  title,
  children,
}: {
  title: string;
  children: ReactNode;
}) {
  return (
    <div className="empty-state">
      <h3>{title}</h3>
      <p>{children}</p>
    </div>
  );
}
export function LoadingRows() {
  return (
    <div
      className="space-y-3 py-2"
      role="status"
      aria-label="Daten werden geladen"
    >
      {[0, 1, 2, 3].map((value) => (
        <Skeleton key={value} className="h-11 w-full" />
      ))}
    </div>
  );
}
/** Takes the focus, because the control that led here has left the page. Give each message its own key. */
export function DoneNotice({ children }: { children: ReactNode }) {
  const notice = useRef<HTMLParagraphElement>(null);
  useEffect(() => notice.current?.focus(), []);
  return (
    <p ref={notice} tabIndex={-1} role="status" className="notice notice-done">
      {children}
    </p>
  );
}
export function SearchRow({
  label,
  placeholder,
  value,
  onChange,
  shown,
  total,
  one,
  many,
}: {
  label: string;
  placeholder: string;
  value: string;
  onChange: (value: string) => void;
  shown?: number;
  total?: number;
  one: string;
  many: string;
}) {
  const id = useId();
  return (
    <div className="search-row">
      <div className="search-field">
        <Label htmlFor={id}>{label}</Label>
        <Input
          id={id}
          type="search"
          value={value}
          onChange={(event) => onChange(event.target.value)}
          placeholder={placeholder}
        />
      </div>
      {shown !== undefined && total !== undefined && (
        <p className="text-muted-foreground" role="status">
          {value ? `${shown} von ` : ""}
          {total} {total === 1 && !value ? one : many}
        </p>
      )}
    </div>
  );
}
