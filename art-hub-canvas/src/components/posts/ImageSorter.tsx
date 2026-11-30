import { useState, type DragEvent, type ReactNode } from "react";
import { ChevronLeft, ChevronRight, X } from "lucide-react";

import { ArtImage } from "@/components/art/ArtPieces";

export type SortableImage = {
  key: string;
  /** Prévia: blob: (arquivo novo, mostrado direto) ou /api/... (imagem já publicada, buscada com o token). */
  url: string;
  label: string;
};

/**
 * Miniaturas que mudam de ordem: arrastar (computador) ou as setas (celular e teclado). A primeira é a capa.
 * removable = mostra o X para tirar a imagem; children = um último quadrado (ex.: "Adicionar").
 */
export function ImageSorter({
  items,
  onMove,
  onRemove,
  removable = true,
  children,
}: {
  items: SortableImage[];
  onMove: (from: number, to: number) => void;
  onRemove?: (index: number) => void;
  removable?: boolean;
  children?: ReactNode;
}) {
  const [dragging, setDragging] = useState<number | null>(null);
  const [over, setOver] = useState<number | null>(null);

  const drop = (event: DragEvent, to: number) => {
    event.preventDefault();
    if (dragging !== null && dragging !== to) onMove(dragging, to);
    setDragging(null);
    setOver(null);
  };

  return (
    <ul className="grid grid-cols-3 gap-2" aria-label="Imagens, na ordem em que aparecem">
      {items.map((item, index) => (
        <li
          key={item.key}
          draggable
          onDragStart={(event) => {
            setDragging(index);
            event.dataTransfer.effectAllowed = "move";
          }}
          onDragOver={(event) => {
            event.preventDefault();
            setOver(index);
          }}
          onDragLeave={() => setOver((current) => (current === index ? null : current))}
          onDrop={(event) => drop(event, index)}
          onDragEnd={() => {
            setDragging(null);
            setOver(null);
          }}
          className={`group relative aspect-square cursor-grab overflow-hidden rounded-xl border bg-black/40 active:cursor-grabbing ${
            over === index && dragging !== index
              ? "border-primary ring-2 ring-primary/60"
              : "border-border"
          } ${dragging === index ? "opacity-50" : ""}`}
        >
          {item.url.startsWith("/api/") ? (
            <ArtImage
              src={item.url}
              title={item.label}
              className="pointer-events-none size-full object-cover"
            />
          ) : (
            <img
              src={item.url}
              alt={item.label}
              className="pointer-events-none size-full object-cover"
            />
          )}
          {index === 0 && (
            <span className="absolute top-1 left-1 rounded-full bg-black/70 px-2 py-0.5 text-[10px] font-semibold text-white">
              Capa
            </span>
          )}
          {removable && onRemove && (
            <button
              type="button"
              onClick={() => onRemove(index)}
              aria-label={`Tirar a ${item.label.toLowerCase()}`}
              className="absolute top-1 right-1 rounded-full bg-black/70 p-1 text-white hover:bg-black"
            >
              <X className="size-4" />
            </button>
          )}
          <div className="absolute inset-x-1 bottom-1 flex justify-between">
            <button
              type="button"
              disabled={index === 0}
              onClick={() => onMove(index, index - 1)}
              aria-label={`Mover a ${item.label.toLowerCase()} para antes`}
              className="rounded-full bg-black/70 p-1 text-white hover:bg-black disabled:invisible"
            >
              <ChevronLeft className="size-4" />
            </button>
            <button
              type="button"
              disabled={index === items.length - 1}
              onClick={() => onMove(index, index + 1)}
              aria-label={`Mover a ${item.label.toLowerCase()} para depois`}
              className="rounded-full bg-black/70 p-1 text-white hover:bg-black disabled:invisible"
            >
              <ChevronRight className="size-4" />
            </button>
          </div>
        </li>
      ))}
      {children}
    </ul>
  );
}

/** Move um item de uma posição para outra (sem mexer no array original). */
export function moveItem<T>(list: T[], from: number, to: number): T[] {
  if (to < 0 || to >= list.length || from === to) return list;
  const next = [...list];
  const [item] = next.splice(from, 1);
  next.splice(to, 0, item as T);
  return next;
}
