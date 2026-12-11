begin;

create index profiles_people_username_prefix on public.profiles (username text_pattern_ops)
where deleted_at is null and username is not null;

create function public.search_people(p_prefix text)
returns table (owner_id uuid, username text, avatar_id text)
language plpgsql stable security definer set search_path = '' as $$
declare
    actor uuid := auth.uid();
    prefix text := lower(btrim(p_prefix));
begin
    if actor is null or not exists (
        select 1 from public.profiles p where p.owner_id = actor and p.username is not null and p.deleted_at is null
    ) then
        raise exception 'Profile setup required' using errcode = '42501';
    end if;
    if prefix is null or char_length(prefix) not between 1 and 20 or prefix !~ '^[a-z0-9_.]+$' then
        return;
    end if;

    return query
    select p.owner_id, p.username, p.avatar_id
    from public.profiles p
    where p.owner_id <> actor and p.deleted_at is null and p.username is not null
      and p.username like replace(prefix, '_', chr(92) || '_') || '%' escape chr(92)
    order by (p.username = prefix) desc, p.username collate "C"
    limit 25;
end;
$$;

create function public.get_people_profile(p_owner_id uuid)
returns jsonb language plpgsql stable security definer set search_path = '' as $$
declare
    actor uuid := auth.uid();
    target public.profiles%rowtype;
    stats jsonb;
begin
    if actor is null or not exists (
        select 1 from public.profiles p where p.owner_id = actor and p.username is not null and p.deleted_at is null
    ) then
        raise exception 'Profile setup required' using errcode = '42501';
    end if;

    select * into target from public.profiles p
    where p.owner_id = p_owner_id and p.username is not null and p.deleted_at is null;
    if not found then return null; end if;

    if target.visibility = 'public' or actor = target.owner_id then
        with movies as (
            select m.id, m.tmdb_id, m.is_watched
            from public.library_movies m
            where m.owner_id = p_owner_id and m.deleted_at is null
        ), logs as (
            select l.id, l.movie_id, l.watched_date, l.rated_date, l.rating, l.source_type, l.created_at, m.tmdb_id
            from public.movie_logs l
            join movies m on m.id = l.movie_id
            where l.owner_id = p_owner_id and l.deleted_at is null
        ), ratings as (
            select distinct on (l.movie_id) l.rating
            from logs l where l.rating is not null
            order by l.movie_id, coalesce(l.watched_date, l.rated_date) desc nulls last,
                (l.source_type = 'MANUAL_RATING') desc,
                case when l.source_type = 'MANUAL_RATING' then l.created_at end desc nulls last,
                l.id desc
        ), watch_time as (
            select count(*) as viewings, count(c.runtime_minutes) as known_viewings,
                sum(c.runtime_minutes) as minutes
            from logs l
            left join public.movie_catalog c on c.tmdb_id = l.tmdb_id and c.runtime_minutes > 0
            where l.watched_date is not null or upper(l.source_type) not in ('RATINGS', 'MANUAL_RATING')
        )
        select jsonb_build_object(
            'films_watched', (select count(*) from movies where is_watched),
            'average_rating', (select round(avg(rating), 2) from ratings),
            'known_watch_minutes', case when t.viewings = 0 then 0 else t.minutes end,
            'viewings_without_runtime', t.viewings - t.known_viewings
        ) into stats from watch_time t;
    end if;

    return jsonb_build_object('owner_id', target.owner_id, 'username', target.username,
        'avatar_id', target.avatar_id, 'stats', stats);
end;
$$;

revoke all on function public.search_people(text), public.get_people_profile(uuid) from public, anon, authenticated;
grant execute on function public.search_people(text), public.get_people_profile(uuid) to authenticated;

commit;
