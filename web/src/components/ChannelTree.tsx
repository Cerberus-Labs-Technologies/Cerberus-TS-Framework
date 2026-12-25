import { useState, type ReactNode } from "react";
import { ChevronDownIcon, ChevronRightIcon } from "@radix-ui/react-icons";
import { cn } from "cn";
import type { Channel, Client } from "@/lib/api";

export function ChannelTree({
  channels,
  clients,
  selected,
  onSelect,
}: {
  channels: Channel[];
  clients: Client[];
  selected?: number;
  onSelect?: (id: number) => void;
}) {
  const [collapsed, setCollapsed] = useState<Set<number>>(new Set());
  const known = new Set(channels.map((channel) => channel.id));
  function rows(parent: number, ancestors = new Set<number>()): ReactNode {
    return channels
      .filter((channel) =>
        parent === 0
          ? channel.parentId === 0 || !known.has(channel.parentId)
          : channel.parentId === parent,
      )
      .map((channel) => {
        if (ancestors.has(channel.id)) return null;
        const children = channels.some(
          (child) => child.parentId === channel.id,
        );
        const users = clients.filter(
          (client) => client.channelId === channel.id,
        );
        const closed = collapsed.has(channel.id);
        const count = channel.clients ?? users.length;
        return (
          <li key={channel.id}>
            <div
              className={cn(
                "channel-row",
                count > 0 && "channel-row-occupied",
                selected === channel.id && "channel-row-selected",
              )}
            >
              <button
                className="tree-toggle"
                disabled={!children && users.length === 0}
                aria-label={`${channel.name} ${closed ? "aufklappen" : "zuklappen"}`}
                aria-expanded={children || users.length ? !closed : undefined}
                onClick={() =>
                  setCollapsed((previous) => {
                    const next = new Set(previous);
                    if (next.has(channel.id)) next.delete(channel.id);
                    else next.add(channel.id);
                    return next;
                  })
                }
              >
                {(children || users.length > 0) &&
                  (closed ? <ChevronRightIcon /> : <ChevronDownIcon />)}
              </button>
              <button
                className="channel-name"
                onClick={() => onSelect?.(channel.id)}
                aria-pressed={selected === channel.id}
              >
                <span className="truncate">{channel.name}</span>
              </button>
              {count > 0 && (
                <span className="channel-count">
                  {count}
                  <span className="sr-only"> verbunden</span>
                </span>
              )}
            </div>
            {!closed && (children || users.length > 0) && (
              <ul className="tree-children">
                {users.map((client) => (
                  <li key={`client-${client.id}`} className="tree-user">
                    <span className="client-initial" aria-hidden="true">
                      {client.nickname.slice(0, 1).toUpperCase()}
                    </span>
                    <span className="truncate">{client.nickname}</span>
                  </li>
                ))}
                {children &&
                  rows(channel.id, new Set([...ancestors, channel.id]))}
              </ul>
            )}
          </li>
        );
      });
  }
  return (
    <ul className="channel-tree" aria-label="Channelstruktur">
      {rows(0)}
    </ul>
  );
}
