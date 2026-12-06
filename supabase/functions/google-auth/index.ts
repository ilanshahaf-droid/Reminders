// Supabase Edge Function "google-auth": keeps the user's Google refresh token and hands out fresh access tokens,
// so the web diary stays connected to Google Calendar permanently.
//   POST { action: "exchange", code }  -> stores the refresh token, returns { access_token, expires_in }
//   POST { action: "refresh" }         -> returns a new { access_token, expires_in }  (401 {error:"revoked"} if Google no longer honours it)
//   POST { action: "disconnect" }      -> revokes and deletes the refresh token
// Secrets to set: GOOGLE_CLIENT_ID, GOOGLE_CLIENT_SECRET  (SUPABASE_URL / SUPABASE_SERVICE_ROLE_KEY exist automatically).
import { createClient } from "https://esm.sh/@supabase/supabase-js@2";

const cors = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};
const json = (b: unknown, status = 200) =>
  new Response(JSON.stringify(b), { status, headers: { ...cors, "Content-Type": "application/json" } });

Deno.serve(async (req) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: cors });
  try {
    const sb = createClient(Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!);
    const jwt = (req.headers.get("Authorization") || "").replace(/^Bearer\s+/i, "");
    const { data: u, error: ue } = await sb.auth.getUser(jwt);
    if (ue || !u?.user) return json({ error: "not_signed_in" }, 401);
    const uid = u.user.id;
    const cid = Deno.env.get("GOOGLE_CLIENT_ID"), secret = Deno.env.get("GOOGLE_CLIENT_SECRET");
    if (!cid || !secret) return json({ error: "server_not_configured" }, 500);
    const body = await req.json().catch(() => ({}));
    const token = async (params: Record<string, string>) => {
      const r = await fetch("https://oauth2.googleapis.com/token", {
        method: "POST", headers: { "Content-Type": "application/x-www-form-urlencoded" },
        body: new URLSearchParams({ client_id: cid, client_secret: secret, ...params }),
      });
      return { status: r.status, j: await r.json() };
    };

    if (body.action === "exchange") {
      const { status, j } = await token({ code: String(body.code || ""), grant_type: "authorization_code", redirect_uri: "postmessage" });
      if (status !== 200) return json({ error: j.error || "exchange_failed", detail: j.error_description }, 400);
      if (j.refresh_token) {
        await sb.from("google_tokens").upsert({ user_id: uid, refresh_token: j.refresh_token, updated_at: new Date().toISOString() });
      } else {
        const { data } = await sb.from("google_tokens").select("user_id").eq("user_id", uid).maybeSingle();
        if (!data) return json({ error: "no_refresh_token" }, 409);
      }
      return json({ access_token: j.access_token, expires_in: j.expires_in });
    }

    const { data: row } = await sb.from("google_tokens").select("refresh_token").eq("user_id", uid).maybeSingle();
    if (body.action === "refresh") {
      if (!row) return json({ error: "not_connected" }, 404);
      const { status, j } = await token({ refresh_token: row.refresh_token, grant_type: "refresh_token" });
      if (status === 200) return json({ access_token: j.access_token, expires_in: j.expires_in });
      if (j.error === "invalid_grant") { await sb.from("google_tokens").delete().eq("user_id", uid); return json({ error: "revoked" }, 401); }
      return json({ error: j.error || "refresh_failed" }, 502);   // temporary problem: keep the stored token
    }
    if (body.action === "disconnect") {
      if (row) {
        await fetch("https://oauth2.googleapis.com/revoke?token=" + encodeURIComponent(row.refresh_token), { method: "POST" }).catch(() => {});
        await sb.from("google_tokens").delete().eq("user_id", uid);
      }
      return json({ ok: true });
    }
    return json({ error: "bad_action" }, 400);
  } catch (e) {
    return json({ error: "server_error", detail: String(e) }, 500);
  }
});
