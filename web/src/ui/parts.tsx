import type { ComponentChildren } from "preact";
import { useLayoutEffect, useRef } from "preact/hooks";
import icons from "../generated/icons.json";
import { t } from "../i18n.ts";
import type { Key } from "../i18n.ts";
import { isWide } from "../model.ts";
import type { Point } from "../model.ts";

export type IconName = keyof typeof icons;

export function Icon({ name, className = "" }: { name: IconName; className?: string }) {
  const { paths, mirrored } = icons[name] as { paths: { d: string; stroke?: string; evenOdd: boolean }[]; mirrored: boolean };
  return (
    <svg class={`icon ${mirrored ? "mirrored" : ""} ${className}`} viewBox="0 0 24 24" aria-hidden="true">
      {paths.map((path) => (
        <path
          d={path.d}
          fill={path.stroke === undefined ? "currentColor" : "none"}
          fill-rule={path.evenOdd ? "evenodd" : "nonzero"}
          stroke={path.stroke === undefined ? "none" : "currentColor"}
          stroke-width={path.stroke}
          stroke-linecap="round"
          stroke-linejoin="round"
        />
      ))}
    </svg>
  );
}

type IconButtonProps = {
  icon: IconName;
  label: Key;
  onClick: (event: MouseEvent) => void;
  className?: string;
  disabled?: boolean;
};

export function IconButton({ icon, label, onClick, className = "", disabled }: IconButtonProps) {
  return (
    <button type="button" class={`icon-button ${className}`} aria-label={t(label)} title={t(label)} disabled={disabled} onClick={onClick}>
      <Icon name={icon} />
    </button>
  );
}

type DialogProps = {
  /** A menu opens at the pointer on big screens. On phones, menus and sheets slide up from the bottom. */
  kind: "menu" | "sheet" | "alert";
  label: string;
  at?: Point;
  className?: string;
  onClose: () => void;
  children: ComponentChildren;
};

export function Dialog({ kind, label, at, className = "", onClose, children }: DialogProps) {
  const ref = useRef<HTMLDialogElement>(null);
  useLayoutEffect(() => {
    const dialog = ref.current!;
    dialog.showModal();
    if (kind === "menu" && at !== undefined && isWide()) {
      const { width, height } = dialog.getBoundingClientRect();
      dialog.style.left = `${Math.max(8, Math.min(at.x, window.innerWidth - width - 8))}px`;
      dialog.style.top = `${Math.max(8, Math.min(at.y, window.innerHeight - height - 8))}px`;
    }
    return () => dialog.close();
  }, []);
  return (
    <dialog
      ref={ref}
      class={`${kind} ${className}`}
      aria-label={label}
      onCancel={(event) => {
        event.preventDefault();
        onClose();
      }}
      // Only a press that starts outside closes it, not one that ends there while selecting text.
      onPointerDown={(event) => event.target === ref.current && onClose()}
      onKeyDown={(event) => event.stopPropagation()}
    >
      <div class="dialog-body">{children}</div>
    </dialog>
  );
}

export type Action = { icon: IconName; label: Key; danger?: boolean; onClick: () => void };

export function Menu({ label, at, groups, onClose }: { label: string; at: Point; groups: Action[][]; onClose: () => void }) {
  return (
    <Dialog kind="menu" label={label} at={at} onClose={onClose}>
      {groups.map((group) => (
        <Card>
          {group.map((action) => (
            <button
              type="button"
              class={`line ${action.danger ? "danger" : ""}`}
              onClick={() => {
                onClose();
                action.onClick();
              }}
            >
              <Icon name={action.icon} />
              {t(action.label)}
            </button>
          ))}
        </Card>
      ))}
    </Dialog>
  );
}

export function Card({ children }: { children: ComponentChildren }) {
  return <div class="card">{children}</div>;
}

export function Option({ label, selected, onClick }: { label: string; selected: boolean; onClick: () => void }) {
  return (
    <button type="button" class="line" role="radio" aria-checked={selected} onClick={onClick}>
      <span class="grow">{label}</span>
      {selected && <Icon name="check" />}
    </button>
  );
}

type SettingProps = { title: string; value: string; warning?: boolean; onClick?: () => void };

export function Setting({ title, value, warning, onClick }: SettingProps) {
  const content = (
    <>
      <span class="grow">
        <span class="title">{title}</span>
        <span class={warning ? "value danger" : "value"}>{value}</span>
      </span>
      {onClick && <Icon name="chevron" className="small" />}
    </>
  );
  return onClick ? (
    <button type="button" class="line setting" onClick={onClick}>
      {content}
    </button>
  ) : (
    <div class="line setting">{content}</div>
  );
}
