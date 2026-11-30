import { useEffect, useRef, useState, type FormEvent } from "react";
import { ImagePlus } from "lucide-react";

import { ImageSorter, moveItem } from "@/components/posts/ImageSorter";
import { Button } from "@/components/ui/button";
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Textarea } from "@/components/ui/textarea";
import { api, MAX_POST_IMAGES, type Post } from "@/lib/api";

const ACCEPT = "image/png,image/jpeg,image/webp,image/gif";

/** Imagem na edição: uma que já está no post (id) ou uma nova (arquivo escolhido agora). */
type Item = { key: string; url: string; id?: number; file?: File };

/**
 * Editar uma publicação. Post avulso: título, texto e imagens (mudar a ordem, tirar e incluir, de 1 a 6).
 * Post de projeto: as imagens vêm das tarefas, então só dá para mudar a ordem.
 */
export function EditPostDialog({
  post,
  open,
  onOpenChange,
  onSaved,
}: {
  post: Post;
  open: boolean;
  onOpenChange: (open: boolean) => void;
  onSaved: (post: Post) => void;
}) {
  const standalone = post.kind === "STANDALONE";
  const [items, setItems] = useState<Item[]>([]);
  const [title, setTitle] = useState("");
  const [subtitle, setSubtitle] = useState("");
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const input = useRef<HTMLInputElement>(null);
  const itemsRef = useRef<Item[]>([]);
  itemsRef.current = items;

  useEffect(() => {
    if (open) {
      setItems(post.images.map((image) => ({ key: `i${image.id}`, url: image.url, id: image.id })));
      setTitle(post.title ?? "");
      setSubtitle(post.subtitle ?? "");
      setError(null);
    } else {
      itemsRef.current.forEach((item) => item.file && URL.revokeObjectURL(item.url));
    }
  }, [open, post]);

  const add = (files: FileList | null) => {
    if (!files) return;
    const room = MAX_POST_IMAGES - items.length;
    const chosen = Array.from(files).slice(0, Math.max(0, room));
    setItems((current) => [
      ...current,
      ...chosen.map((file) => ({
        key: `n${file.name}-${file.size}-${Math.random()}`,
        url: URL.createObjectURL(file),
        file,
      })),
    ]);
    if (input.current) input.current.value = "";
  };

  const remove = (index: number) =>
    setItems((current) => {
      const item = current[index];
      if (item?.file) URL.revokeObjectURL(item.url);
      return current.filter((_, position) => position !== index);
    });

  const imagesChanged =
    items.length !== post.images.length ||
    items.some((item, index) => item.id !== post.images[index]?.id);

  const submit = async (event: FormEvent) => {
    event.preventDefault();
    if (items.length === 0) {
      setError("A publicação precisa ter pelo menos uma imagem.");
      return;
    }
    setSaving(true);
    setError(null);
    try {
      let saved = post;
      if (
        standalone &&
        (title.trim() !== (post.title ?? "") || subtitle.trim() !== (post.subtitle ?? ""))
      ) {
        saved = await api.updatePost(post.id, { title: title.trim(), subtitle: subtitle.trim() });
      }
      if (imagesChanged) {
        const files: File[] = [];
        const order = items.map((item) => {
          if (item.file) {
            files.push(item.file);
            return `n${files.length - 1}`;
          }
          return String(item.id);
        });
        saved = await api.updatePostImages(post.id, order, files);
      }
      onSaved(saved);
      onOpenChange(false);
    } catch (e) {
      setError(e instanceof Error ? e.message : "Não foi possível salvar.");
    } finally {
      setSaving(false);
    }
  };

  const full = items.length >= MAX_POST_IMAGES;

  return (
    <Dialog open={open} onOpenChange={(next) => !saving && onOpenChange(next)}>
      <DialogContent className="max-h-[90vh] overflow-y-auto border-border bg-card">
        <form onSubmit={submit} className="space-y-4">
          <DialogHeader>
            <DialogTitle>Editar publicação</DialogTitle>
            <DialogDescription>
              {standalone
                ? "Arraste as imagens (ou use as setas) para mudar a ordem. A primeira é a capa."
                : "As imagens vêm das tarefas do projeto: aqui dá para mudar a ordem."}
            </DialogDescription>
          </DialogHeader>

          <ImageSorter
            items={items.map((item, index) => ({
              key: item.key,
              url: item.url,
              label: `Imagem ${index + 1}`,
            }))}
            onMove={(from, to) => setItems((current) => moveItem(current, from, to))}
            onRemove={remove}
            removable={standalone && items.length > 1}
          >
            {standalone && !full && (
              <li>
                <label
                  htmlFor="edit-post-image"
                  className="flex aspect-square cursor-pointer flex-col items-center justify-center gap-1 rounded-xl border border-dashed border-border bg-white/5 text-xs text-muted-foreground hover:bg-white/10"
                >
                  <ImagePlus className="size-5" />
                  Adicionar
                </label>
              </li>
            )}
          </ImageSorter>
          {standalone && (
            <input
              ref={input}
              id="edit-post-image"
              type="file"
              accept={ACCEPT}
              multiple
              className="sr-only"
              disabled={full}
              onChange={(e) => add(e.target.files)}
            />
          )}
          <p className="text-xs text-muted-foreground">
            {items.length}/{MAX_POST_IMAGES} imagens
          </p>

          {standalone && (
            <>
              <div className="space-y-2">
                <Label htmlFor="edit-post-title">Título (opcional)</Label>
                <Input
                  id="edit-post-title"
                  value={title}
                  maxLength={150}
                  onChange={(e) => setTitle(e.target.value)}
                />
              </div>
              <div className="space-y-2">
                <Label htmlFor="edit-post-subtitle">Texto (opcional)</Label>
                <Textarea
                  id="edit-post-subtitle"
                  value={subtitle}
                  maxLength={2000}
                  rows={3}
                  onChange={(e) => setSubtitle(e.target.value)}
                />
              </div>
            </>
          )}

          {error && (
            <p role="alert" className="text-sm text-destructive">
              {error}
            </p>
          )}
          <DialogFooter>
            <Button
              type="button"
              variant="outline"
              onClick={() => onOpenChange(false)}
              disabled={saving}
            >
              Cancelar
            </Button>
            <Button
              type="submit"
              disabled={saving}
              className="gradient-primary text-primary-foreground"
            >
              {saving ? "Salvando..." : "Salvar"}
            </Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}
