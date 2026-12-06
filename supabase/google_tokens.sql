-- Permanent Google Calendar connection for the web app: the long-lived refresh token is kept here,
-- readable only by the "google-auth" edge function (service role). Run once in the Supabase SQL editor.
create table if not exists public.google_tokens (
  user_id uuid primary key references auth.users(id) on delete cascade,
  refresh_token text not null,
  updated_at timestamptz not null default now()
);
alter table public.google_tokens enable row level security;
-- no policies and no grants on purpose: the browser can never read this table.
revoke all on public.google_tokens from anon, authenticated;
