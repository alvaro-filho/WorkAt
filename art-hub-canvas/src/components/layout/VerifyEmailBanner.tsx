import { useState } from "react";
import { MailWarning } from "lucide-react";

import { api } from "@/lib/api";
import { useAuth } from "@/lib/AuthContext";

/** Aviso no topo para quem ainda não confirmou o e-mail: sem confirmar, não publica, não comenta e não se candidata. */
export function VerifyEmailBanner() {
  const { user } = useAuth();
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState<string | null>(null);
  if (!user || user.emailVerified !== false) return null;

  const resend = async () => {
    setBusy(true);
    try {
      setMessage((await api.resendVerification()).message);
    } catch (e) {
      setMessage(e instanceof Error ? e.message : "Não foi possível reenviar agora.");
    } finally {
      setBusy(false);
    }
  };

  return (
    <div
      role="status"
      className="flex flex-wrap items-center gap-x-3 gap-y-1 border-b border-amber-500/30 bg-amber-500/10 px-4 py-2.5 text-sm"
    >
      <MailWarning className="size-4 shrink-0 text-amber-300" aria-hidden="true" />
      <span className="min-w-0 flex-1">
        Confirme seu e-mail para publicar, comentar e se candidatar. Mandamos um link para{" "}
        <strong>{user.email}</strong> (confira o spam).
        {message && <span className="block text-xs text-muted-foreground">{message}</span>}
      </span>
      <button
        type="button"
        onClick={() => void resend()}
        disabled={busy}
        className="shrink-0 rounded-full border border-amber-500/50 px-3 py-1 text-xs font-semibold text-amber-200 hover:bg-amber-500/10 disabled:opacity-50"
      >
        {busy ? "Enviando..." : "Reenviar e-mail"}
      </button>
    </div>
  );
}
