-- Version de l'app installée par chaque utilisateur (envoyée par l'app au lancement, à partir de 2.1.77).
alter table public.profiles add column if not exists app_version_code int;
alter table public.profiles add column if not exists app_version_name text;
alter table public.profiles add column if not exists app_seen_at timestamptz;

create or replace function public.report_app_version(p_code int, p_name text)
returns void language sql security definer set search_path = '' as $$
  update public.profiles
     set app_version_code = p_code, app_version_name = left(p_name, 40), app_seen_at = now()
   where user_id = auth.uid();
$$;
revoke all on function public.report_app_version(int, text) from public, anon;
grant execute on function public.report_app_version(int, text) to authenticated;
