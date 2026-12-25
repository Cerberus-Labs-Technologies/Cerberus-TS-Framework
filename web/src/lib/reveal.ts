import { useEffect, type RefObject } from "react";

/** Where list and editor are stacked, a selection would otherwise open below the fold. */
export function useRevealEditor(
  editor: RefObject<HTMLElement | null>,
  selection: number | string | undefined,
) {
  useEffect(() => {
    if (selection == null || !matchMedia("(max-width: 1279px)").matches) return;
    editor.current?.scrollIntoView({
      block: "start",
      behavior: matchMedia("(prefers-reduced-motion: reduce)").matches
        ? "auto"
        : "smooth",
    });
  }, [editor, selection]);
}
