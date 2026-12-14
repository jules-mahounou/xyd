-- Signalement d'une vidéo depuis le lecteur : nouveau type « video » + vidéo concernée et moment.
alter table public.user_requests drop constraint if exists user_requests_kind_check;
alter table public.user_requests add constraint user_requests_kind_check
  check (kind in ('request', 'feedback', 'bug', 'other', 'video'));
alter table public.user_requests add column if not exists media_id text;
alter table public.user_requests add column if not exists position_ms bigint;
