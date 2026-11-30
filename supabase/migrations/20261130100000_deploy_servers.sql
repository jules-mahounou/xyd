-- Serveurs de déploiement (FTP) : le site, l'admin, les APK et les fichiers de mise à jour sont envoyés
-- sur TOUS les serveurs actifs. Chaque serveur peut être le secours d'un autre : l'app essaie les domaines
-- dans cet ordre et prend celui qui a la version la plus récente.
-- Mots de passe FTP dans le coffre-fort Supabase (vault), jamais en clair.
-- Rejoué à chaque déploiement : idempotent.

create table if not exists public.deploy_servers (
  id            uuid primary key default gen_random_uuid(),
  name          text not null,
  public_url    text not null,                  -- https://xydhub.tech (sans / final)
  host          text not null,
  port          int not null default 21,
  username      text not null,
  password_vault uuid,
  remote_dir    text not null default '',        -- vide = dossier d'arrivée de la connexion FTP
  protocol      text not null default 'ftp' check (protocol in ('ftp', 'ftps')),
  active        boolean not null default true,
  priority      int not null default 1,
  fallback_of   uuid references public.deploy_servers(id) on delete set null,
  last_deploy_at timestamptz,
  last_status   text,
  created_at    timestamptz not null default now()
);
alter table public.deploy_servers enable row level security;
drop policy if exists deploy_servers_admin_read on public.deploy_servers;
create policy deploy_servers_admin_read on public.deploy_servers for select to authenticated using (public.is_admin());

-- Création / modification (mot de passe vide = inchangé).
create or replace function public.admin_save_deploy_server(
  p_id uuid, p_name text, p_public_url text, p_host text, p_port int, p_username text, p_password text,
  p_remote_dir text, p_protocol text, p_active boolean, p_priority int, p_fallback_of uuid)
returns uuid language plpgsql security definer set search_path = '' as $$
declare r public.deploy_servers; v_url text := rtrim(btrim(p_public_url), '/');
begin
  if not public.is_admin() then raise exception 'Réservé aux administrateurs'; end if;
  if v_url !~ '^https?://[^/]+' then raise exception 'Adresse publique invalide (ex. https://xydhub.tech)'; end if;
  if p_fallback_of is not null and p_fallback_of = p_id then raise exception 'Un serveur ne peut pas être son propre secours'; end if;
  if p_id is null then
    insert into public.deploy_servers (name, public_url, host, port, username, remote_dir, protocol, active, priority, fallback_of)
    values (btrim(p_name), v_url, btrim(p_host), coalesce(p_port, 21), btrim(p_username), coalesce(btrim(p_remote_dir), ''),
            coalesce(p_protocol, 'ftp'), coalesce(p_active, true), coalesce(p_priority, 1), p_fallback_of)
    returning * into r;
  else
    update public.deploy_servers set name = btrim(p_name), public_url = v_url, host = btrim(p_host), port = coalesce(p_port, 21),
      username = btrim(p_username), remote_dir = coalesce(btrim(p_remote_dir), ''), protocol = coalesce(p_protocol, 'ftp'),
      active = coalesce(p_active, true), priority = coalesce(p_priority, 1), fallback_of = p_fallback_of
    where id = p_id returning * into r;
  end if;
  if r.id is null then raise exception 'Serveur introuvable'; end if;
  if coalesce(p_password, '') <> '' then
    if r.password_vault is null then
      update public.deploy_servers set password_vault = vault.create_secret(p_password, 'xyd_ftp_' || r.id, 'xyd ftp password') where id = r.id;
    else
      perform vault.update_secret(r.password_vault, p_password);
    end if;
  end if;
  return r.id;
end; $$;

create or replace function public.admin_delete_deploy_server(p_id uuid)
returns void language plpgsql security definer set search_path = '' as $$
declare r public.deploy_servers;
begin
  if not public.is_admin() then raise exception 'Réservé aux administrateurs'; end if;
  delete from public.deploy_servers where id = p_id returning * into r;
  if r.password_vault is not null then delete from vault.secrets where id = r.password_vault; end if;
end; $$;

-- Pour les workflows GitHub (clé service) : serveurs actifs avec mot de passe.
create or replace function public.deploy_servers_credentials()
returns table (id uuid, name text, public_url text, host text, port int, username text, password text,
               remote_dir text, protocol text, priority int, fallback_of uuid)
language sql security definer set search_path = '' as $$
  select s.id, s.name, s.public_url, s.host, s.port, s.username,
         (select decrypted_secret from vault.decrypted_secrets where id = s.password_vault),
         s.remote_dir, s.protocol, s.priority, s.fallback_of
    from public.deploy_servers s where s.active order by s.priority, s.created_at;
$$;

-- Résultat du dernier déploiement (écrit par les workflows).
create or replace function public.deploy_server_report(p_id uuid, p_status text)
returns void language sql security definer set search_path = '' as $$
  update public.deploy_servers set last_deploy_at = now(), last_status = left(p_status, 300) where id = p_id;
$$;

-- Pour l'app (sans connexion) : domaines actifs, avec l'ordre de secours.
create or replace function public.public_mirrors()
returns jsonb language sql stable security definer set search_path = '' as $$
  select coalesce(jsonb_agg(jsonb_build_object('id', id, 'url', public_url, 'priority', priority, 'fallback_of', fallback_of)
                            order by priority, created_at), '[]'::jsonb)
    from public.deploy_servers where active;
$$;

revoke all on function public.admin_save_deploy_server(uuid, text, text, text, int, text, text, text, text, boolean, int, uuid) from public, anon;
revoke all on function public.admin_delete_deploy_server(uuid) from public, anon;
revoke all on function public.deploy_servers_credentials() from public, anon, authenticated;
revoke all on function public.deploy_server_report(uuid, text) from public, anon, authenticated;
grant execute on function public.admin_save_deploy_server(uuid, text, text, text, int, text, text, text, text, boolean, int, uuid) to authenticated;
grant execute on function public.admin_delete_deploy_server(uuid) to authenticated;
grant execute on function public.deploy_servers_credentials() to service_role;
grant execute on function public.deploy_server_report(uuid, text) to service_role;
grant execute on function public.public_mirrors() to anon, authenticated;
