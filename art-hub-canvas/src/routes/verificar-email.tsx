import { useEffect, useRef, useState } from "react";
import { createFileRoute, Link } from "@tanstack/react-router";
import { CheckCircle2, XCircle } from "lucide-react";

import { AuthCard } from "@/components/layout/AuthCard";
import { Button } from "@/components/ui/button";
import { api } from "@/lib/api";
import { useAuth } from "@/lib/AuthContext";

export const Route = createFileRoute("/verificar-email")({
  head: () => ({ meta: [{ title: "Confirmar e-mail — WorkAt" }] }),
  validateSearch: (search: Record<string, unknown>): { token?: string } =>
    typeof search["token"] === "string" ? { token: search["token"] } : {},
  component: VerifyEmailPage,
});

/** Página do link de confirmação de e-mail. */
function VerifyEmailPage() {
  const { token } = Route.useSearch();
  const { user, updateUser } = useAuth();
  const [state, setState] = useState<{ ok: boolean; message: string } | null>(null);
  const sent = useRef(false);

  useEffect(() => {
    if (sent.current) return;
    sent.current = true;
    if (!token) {
      setState({ ok: false, message: "Link incompleto. Abra o link do e-mail de novo." });
      return;
    }
    api
      .verifyEmail(token)
      .then((result) => {
        setState({ ok: true, message: result.message });
        if (user) updateUser({ emailVerified: true });
      })
      .catch((e: unknown) =>
        setState({
          ok: false,
          message: e instanceof Error ? e.message : "Não foi possível confirmar o e-mail.",
        }),
      );
  }, [token, user, updateUser]);

  return (
    <AuthCard title="Confirmar e-mail">
      {state === null ? (
        <p className="text-sm text-muted-foreground">Confirmando...</p>
      ) : (
        <div className="space-y-4 text-center">
          {state.ok ? (
            <CheckCircle2 className="mx-auto size-10 text-emerald-400" />
          ) : (
            <XCircle className="mx-auto size-10 text-destructive" />
          )}
          <p className="text-sm">{state.message}</p>
          <Button asChild className="w-full">
            <Link to={user ? "/publicacoes" : "/login"}>
              {user ? "Ir para o início" : "Entrar"}
            </Link>
          </Button>
        </div>
      )}
    </AuthCard>
  );
}
