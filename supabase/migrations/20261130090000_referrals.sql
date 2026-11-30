-- Parrainage : chaque utilisateur a un code ; un nouvel inscrit peut indiquer le code de son parrain.
-- Le bonus (minutes de vidéo en plus par jour, sur les stockages gratuits uniquement) n'est JAMAIS
-- automatique : l'admin analyse les parrainages et les valide en une fois dans l'interface.
-- Rejoué à chaque déploiement : idempotent.

alter table public.profiles add column if not exists invite_code text;
alter table public.profiles add column if not exists referred_by uuid references auth.users(id) on delete set null;
alter table public.profiles add column if not exists referred_at timestamptz;
create unique index if not exists profiles_invite_code_idx on public.profiles (invite_code) where invite_code is not null;
create index if not exists profiles_referred_by_idx on public.profiles (referred_by) where referred_by is not null;

-- Bonus attribués par l'admin : un par filleul.
create table if not exists public.referral_rewards (
  referee_id  uuid primary key references auth.users(id) on delete cascade,
  referrer_id uuid not null references auth.users(id) on delete cascade,
  status      text not null default 'granted' check (status in ('granted', 'revoked')),
  granted_at  timestamptz not null default now(),
  granted_by  uuid,
  note        text
);
create index if not exists referral_rewards_referrer_idx on public.referral_rewards (referrer_id) where status = 'granted';
alter table public.referral_rewards enable row level security;
drop policy if exists referral_rewards_admin on public.referral_rewards;
create policy referral_rewards_admin on public.referral_rewards for all to authenticated
  using (public.is_admin()) with check (public.is_admin());

-- Réglages (modifiables dans l'admin).
insert into public.app_settings (key, value)
values ('referral', '{"minutes_per_friend": 30, "max_minutes": 120, "min_account_hours": 24, "burst_per_day": 5, "claim_days": 7}')
on conflict (key) do nothing;

-- ---------- codes ----------
create or replace function public.referral_new_code()
returns text language plpgsql volatile set search_path = '' as $$
declare v text; chars text := 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';
begin
  loop
    v := '';
    for i in 1..6 loop v := v || substr(chars, 1 + floor(random() * length(chars))::int, 1); end loop;
    exit when not exists (select 1 from public.profiles where invite_code = v);
  end loop;
  return v;
end; $$;

-- Bonus quotidien actuel d'un utilisateur (minutes), plafonné.
create or replace function public.referral_bonus(p_user uuid)
returns numeric language sql stable security definer set search_path = '' as $$
  select least(
    coalesce((s.value->>'max_minutes')::numeric, 120),
    coalesce((s.value->>'minutes_per_friend')::numeric, 30)
      * (select count(*) from public.referral_rewards r where r.referrer_id = p_user and r.status = 'granted'))
  from public.app_settings s where s.key = 'referral';
$$;
revoke all on function public.referral_bonus(uuid) from public, anon, authenticated;

-- Mon parrainage : mon code (créé au besoin), mes filleuls, mon bonus, et si je peux encore saisir un code.
create or replace function public.my_referral()
returns jsonb language plpgsql volatile security definer set search_path = '' as $$
declare v_uid uuid := auth.uid(); p public.profiles; s jsonb;
begin
  if v_uid is null then raise exception 'Non connecté'; end if;
  select * into p from public.profiles where user_id = v_uid;
  if p.user_id is null then raise exception 'Profil introuvable'; end if;
  if p.invite_code is null then
    update public.profiles set invite_code = public.referral_new_code() where user_id = v_uid returning * into p;
  end if;
  select value into s from public.app_settings where key = 'referral';
  return jsonb_build_object(
    'code', p.invite_code,
    'invited', (select count(*) from public.profiles where referred_by = v_uid),
    'granted', (select count(*) from public.referral_rewards where referrer_id = v_uid and status = 'granted'),
    'bonus_minutes', coalesce(public.referral_bonus(v_uid), 0),
    'per_friend', coalesce((s->>'minutes_per_friend')::int, 30),
    'max_minutes', coalesce((s->>'max_minutes')::int, 120),
    'referred', p.referred_by is not null,
    -- Lien à partager : domaine choisi dans l'admin, sinon le premier serveur actif, sinon xydhub.tech.
    'link', rtrim(coalesce(nullif(s->>'invite_url', ''),
                           (select public_url from public.deploy_servers where active order by priority, created_at limit 1),
                           'https://xydhub.tech'), '/') || '/?invite=' || p.invite_code,
    'can_claim', p.referred_by is null and p.created_at > now() - make_interval(days => coalesce((s->>'claim_days')::int, 7))
  );
end; $$;
revoke all on function public.my_referral() from public, anon;
grant execute on function public.my_referral() to authenticated;

-- Saisie du code de son parrain (à l'inscription, ou dans les jours qui suivent).
create or replace function public.claim_referral(p_code text)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare v_uid uuid := auth.uid(); me public.profiles; v_ref uuid; s jsonb;
begin
  if v_uid is null then raise exception 'Non connecté'; end if;
  select * into me from public.profiles where user_id = v_uid;
  select value into s from public.app_settings where key = 'referral';
  if me.referred_by is not null then raise exception 'Tu as déjà indiqué un code d''invitation'; end if;
  if me.created_at < now() - make_interval(days => coalesce((s->>'claim_days')::int, 7)) then
    raise exception 'Le code d''invitation se saisit dans les premiers jours après l''inscription';
  end if;
  select user_id into v_ref from public.profiles where invite_code = upper(btrim(p_code));
  if v_ref is null then raise exception 'Code d''invitation inconnu'; end if;
  if v_ref = v_uid then raise exception 'Tu ne peux pas utiliser ton propre code'; end if;
  update public.profiles set referred_by = v_ref, referred_at = now() where user_id = v_uid;
  return jsonb_build_object('ok', true, 'referrer', (select coalesce(nullif(name, ''), split_part(email, '@', 1)) from public.profiles where user_id = v_ref));
end; $$;
revoke all on function public.claim_referral(text) from public, anon;
grant execute on function public.claim_referral(text) to authenticated;

-- ---------- admin ----------
-- Tous les parrainages, avec activité du filleul, signaux d'alerte et éligibilité.
create or replace function public.admin_referrals()
returns jsonb language plpgsql stable security definer set search_path = '' as $$
declare s jsonb; v_min_h int; v_burst int;
begin
  if not public.is_admin() then raise exception 'Réservé aux administrateurs'; end if;
  select value into s from public.app_settings where key = 'referral';
  v_min_h := coalesce((s->>'min_account_hours')::int, 24);
  v_burst := coalesce((s->>'burst_per_day')::int, 5);
  return coalesce((
    select jsonb_agg(x order by (x->>'granted')::boolean, x->>'referred_at' desc) from (
      select jsonb_build_object(
        'referee_id', f.user_id,
        'referee', coalesce(nullif(f.name, ''), split_part(f.email, '@', 1)), 'referee_email', f.email,
        'referee_created', f.created_at, 'referee_status', f.status,
        'referrer_id', p.user_id,
        'referrer', coalesce(nullif(p.name, ''), split_part(p.email, '@', 1)), 'referrer_email', p.email,
        'referrer_status', p.status,
        'referred_at', f.referred_at,
        'downloads', act.n, 'minutes', act.m,
        'granted', coalesce(r.status = 'granted', false), 'revoked', coalesce(r.status = 'revoked', false), 'granted_at', r.granted_at,
        'referrer_bonus', coalesce(public.referral_bonus(p.user_id), 0),
        'flags', to_jsonb(array_remove(array[
          case when f.created_at > now() - make_interval(hours => v_min_h) then 'recent' end,
          case when act.n = 0 then 'inactive' end,
          case when f.status <> 'active' or p.status <> 'active' then 'blocked' end,
          case when coalesce(public.referral_bonus(p.user_id), 0) >= coalesce((s->>'max_minutes')::numeric, 120) then 'cap' end,
          case when burst.n >= v_burst then 'burst' end,
          case when lower(split_part(f.email, '@', 1)) like lower(split_part(p.email, '@', 1)) || '%'
                 or lower(split_part(p.email, '@', 1)) like lower(split_part(f.email, '@', 1)) || '%' then 'similar_email' end
        ], null))
      ) as x
      from public.profiles f
      join public.profiles p on p.user_id = f.referred_by
      left join public.referral_rewards r on r.referee_id = f.user_id
      left join lateral (select count(*) as n, coalesce(round(sum(minutes)), 0) as m from public.download_grants g where g.user_id = f.user_id) act on true
      left join lateral (select count(*) as n from public.profiles o
                          where o.referred_by = p.user_id and o.referred_at > f.referred_at - interval '24 hours'
                            and o.referred_at < f.referred_at + interval '24 hours') burst on true
      where f.referred_by is not null
    ) t
  ), '[]'::jsonb);
end; $$;
revoke all on function public.admin_referrals() from public, anon;
grant execute on function public.admin_referrals() to authenticated;

-- Validation en lot. Sans p_force : seuls les parrainages sans alerte bloquante passent,
-- et jamais au-delà du plafond du parrain (contrôlé un par un, dans l'ordre).
create or replace function public.admin_grant_referrals(p_referees uuid[], p_force boolean default false)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare v_ok int := 0; v_skip int := 0; v_id uuid; x jsonb; s jsonb; v_flags jsonb;
begin
  if not public.is_admin() then raise exception 'Réservé aux administrateurs'; end if;
  select value into s from public.app_settings where key = 'referral';
  foreach v_id in array coalesce(p_referees, '{}') loop
    select e into x from jsonb_array_elements(public.admin_referrals()) e where (e->>'referee_id')::uuid = v_id;
    if x is null or (x->>'granted')::boolean then v_skip := v_skip + 1; continue; end if;
    v_flags := x->'flags';
    -- Le plafond et les comptes bloqués ne se contournent jamais ; le reste, seulement si forcé.
    if v_flags ? 'cap' or v_flags ? 'blocked'
       or (not p_force and jsonb_array_length(v_flags) > 0) then
      v_skip := v_skip + 1; continue;
    end if;
    insert into public.referral_rewards (referee_id, referrer_id, status, granted_at, granted_by)
    values (v_id, (x->>'referrer_id')::uuid, 'granted', now(), auth.uid())
    on conflict (referee_id) do update set status = 'granted', granted_at = now(), granted_by = auth.uid();
    v_ok := v_ok + 1;
  end loop;
  return jsonb_build_object('granted', v_ok, 'skipped', v_skip);
end; $$;
revoke all on function public.admin_grant_referrals(uuid[], boolean) from public, anon;
grant execute on function public.admin_grant_referrals(uuid[], boolean) to authenticated;

create or replace function public.admin_revoke_referral(p_referee uuid)
returns void language plpgsql security definer set search_path = '' as $$
begin
  if not public.is_admin() then raise exception 'Réservé aux administrateurs'; end if;
  update public.referral_rewards set status = 'revoked' where referee_id = p_referee;
end; $$;
revoke all on function public.admin_revoke_referral(uuid) from public, anon;
grant execute on function public.admin_revoke_referral(uuid) to authenticated;
