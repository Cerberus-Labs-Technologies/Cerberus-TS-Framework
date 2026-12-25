import type { ReactNode } from "react";
import { Button } from "@/components/ui/button";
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
