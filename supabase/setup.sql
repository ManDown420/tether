-- Tether community leaderboard: run this once in Supabase (SQL Editor > New query > Run).
-- Safe to run again; it updates things in place.

create table if not exists public.scores (
  id bigint generated always as identity primary key,
  created_at timestamptz not null default now(),
  nickname text not null check (char_length(nickname) between 2 and 16),
  mode text not null check (mode in ('classic', 'ascent')),
  difficulty smallint not null check (difficulty between 0 and 2),
  platform text not null check (platform in ('web', 'android')),
  score integer not null check (score >= 0),
  meters integer not null check (meters >= 0),
  sparks integer not null default 0 check (sparks >= 0),
  best_combo integer not null default 0 check (best_combo >= 0),
  duration_s real not null check (duration_s > 0),
  seed bigint not null,
  version text,
  dev_tools boolean not null default false,
  ghost text check (ghost is null or char_length(ghost) <= 600000)
);

create index if not exists scores_board on public.scores (mode, difficulty, score desc);
create index if not exists scores_recent on public.scores (created_at);
create index if not exists scores_nick on public.scores (nickname, created_at);

-- Row level security: anyone may read; nobody may write directly.
grant usage on schema public to anon, authenticated;
grant select on public.scores to anon, authenticated;
alter table public.scores enable row level security;
drop policy if exists "anyone can read scores" on public.scores;
create policy "anyone can read scores" on public.scores
  for select to anon, authenticated using (true);

-- The only way in: this function checks each run before saving it.
create or replace function public.submit_score(
  p_nickname text, p_mode text, p_difficulty int, p_platform text,
  p_score int, p_meters int, p_sparks int, p_best_combo int, p_duration_s real,
  p_seed bigint, p_version text, p_dev_tools boolean, p_ghost text
) returns bigint
language plpgsql security definer set search_path = public as $$
declare
  new_id bigint;
  nick text := btrim(p_nickname);
begin
  if nick !~ '^[A-Za-z0-9 _.-]{2,16}$' then raise exception 'bad nickname'; end if;
  if p_duration_s > 3600 then raise exception 'run too long'; end if;
  -- nobody averages more than about 25 m/s of climbing
  if p_meters > p_duration_s * 25 + 20 then raise exception 'implausible height'; end if;
  -- score = height + sparks (at most 5x each with combos) + combo bonuses
  if p_score > p_meters + p_sparks * 30 + p_best_combo * p_best_combo * 20 + 1000 then
    raise exception 'implausible score';
  end if;
  if exists (select 1 from scores where nickname = nick and created_at > now() - interval '15 seconds') then
    raise exception 'too many submissions';
  end if;
  insert into scores (nickname, mode, difficulty, platform, score, meters, sparks, best_combo,
                      duration_s, seed, version, dev_tools, ghost)
  values (nick, p_mode, p_difficulty, p_platform, p_score, p_meters, p_sparks, p_best_combo,
          p_duration_s, p_seed, p_version, coalesce(p_dev_tools, false), p_ghost)
  returning id into new_id;
  return new_id;
end $$;

revoke all on function public.submit_score(text, text, int, text, int, int, int, int, real, bigint, text, boolean, text) from public;
grant execute on function public.submit_score(text, text, int, text, int, int, int, int, real, bigint, text, boolean, text) to anon, authenticated;

-- Leaderboard: each player's best run for a mode + difficulty since a given time.
create or replace function public.get_board(
  p_mode text, p_difficulty int, p_since timestamptz default '-infinity', p_limit int default 50
) returns table (
  id bigint, created_at timestamptz, nickname text, platform text, score int, meters int,
  sparks int, best_combo int, dev_tools boolean, has_ghost boolean
)
language sql stable set search_path = public as $$
  select * from (
    select distinct on (s.nickname)
      s.id, s.created_at, s.nickname, s.platform, s.score, s.meters,
      s.sparks, s.best_combo, s.dev_tools, s.ghost is not null
    from scores s
    where s.mode = p_mode and s.difficulty = p_difficulty and s.created_at >= p_since
    order by s.nickname, s.score desc
  ) best
  order by best.score desc
  limit least(greatest(p_limit, 1), 100);
$$;

grant execute on function public.get_board(text, int, timestamptz, int) to anon, authenticated;
