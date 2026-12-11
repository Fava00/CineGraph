begin;

create table cinegraph_private.people_friendships (
    first_owner uuid not null references auth.users(id) on delete cascade,
    second_owner uuid not null references auth.users(id) on delete cascade,
    status text not null check (status in ('none', 'pending', 'friends')),
    requester uuid,
    revision uuid not null default gen_random_uuid(),
    primary key (first_owner, second_owner),
    check (first_owner < second_owner),
    check (
        (status = 'pending' and requester is not null and requester in (first_owner, second_owner))
        or (status <> 'pending' and requester is null)
    )
);
alter table cinegraph_private.people_friendships enable row level security;
revoke all on cinegraph_private.people_friendships from public, anon, authenticated;
create index people_friendships_second_owner on cinegraph_private.people_friendships (second_owner, first_owner)
where status <> 'none';

create function cinegraph_private.people_actor()
returns uuid language plpgsql stable set search_path = '' as $$
declare actor uuid := auth.uid();
begin
    if actor is null or not exists (
        select 1 from public.profiles p where p.owner_id = actor and p.username is not null and p.deleted_at is null
    ) then
        raise exception 'Profile setup required' using errcode = '42501';
    end if;
    return actor;
end;
$$;

create function cinegraph_private.people_connection(p_actor uuid, p_target uuid)
returns jsonb language sql stable set search_path = '' as $$
    select coalesce((
        select jsonb_build_object(
            'state', case when f.status <> 'pending' then f.status
                when f.requester = p_actor then 'sent' else 'incoming' end,
            'revision', f.revision
        )
        from cinegraph_private.people_friendships f
        where f.first_owner = least(p_actor, p_target) and f.second_owner = greatest(p_actor, p_target)
    ), '{"state":"none","revision":null}'::jsonb);
$$;

create function cinegraph_private.people_current_rating(p_owner uuid, p_movie uuid)
returns numeric language sql stable set search_path = '' as $$
    select l.rating from public.movie_logs l
    where l.owner_id = p_owner and l.movie_id = p_movie and l.deleted_at is null and l.rating is not null
    order by coalesce(l.watched_date, l.rated_date) desc nulls last,
        (l.source_type = 'MANUAL_RATING') desc,
        case when l.source_type = 'MANUAL_RATING' then l.created_at end desc nulls last,
        l.id desc
    limit 1;
$$;

create function public.change_people_connection(p_owner_id uuid, p_action text, p_expected_revision uuid)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare
    actor uuid := cinegraph_private.people_actor();
    first_id uuid := least(actor, p_owner_id);
    second_id uuid := greatest(actor, p_owner_id);
    existing cinegraph_private.people_friendships%rowtype;
    next_status text;
begin
    if p_owner_id is null or p_owner_id = actor or p_action is null
        or p_action not in ('send', 'accept', 'decline', 'cancel', 'remove') then
        raise exception 'Invalid friendship action' using errcode = '22023';
    end if;
    if not exists (
        select 1 from public.profiles p where p.owner_id = p_owner_id and p.username is not null and p.deleted_at is null
    ) then
        return null;
    end if;

    perform pg_advisory_xact_lock(hashtextextended('cinegraph:people:' || first_id::text || ':' || second_id::text, 0));
    select * into existing from cinegraph_private.people_friendships f
    where f.first_owner = first_id and f.second_owner = second_id;
    if existing.revision is distinct from p_expected_revision then
        return cinegraph_private.people_connection(actor, p_owner_id) || '{"applied":false}';
    end if;

    next_status := case
        when p_action = 'send' and coalesce(existing.status, 'none') = 'none' then 'pending'
        when p_action = 'accept' and existing.status = 'pending' and existing.requester = p_owner_id then 'friends'
        when p_action = 'decline' and existing.status = 'pending' and existing.requester = p_owner_id then 'none'
        when p_action = 'cancel' and existing.status = 'pending' and existing.requester = actor then 'none'
        when p_action = 'remove' and existing.status = 'friends' then 'none'
    end;
    if next_status is null then
        return cinegraph_private.people_connection(actor, p_owner_id) || '{"applied":false}';
    end if;

    insert into cinegraph_private.people_friendships (first_owner, second_owner, status, requester)
    values (first_id, second_id, next_status, case when next_status = 'pending' then actor end)
    on conflict (first_owner, second_owner) do update
    set status = excluded.status, requester = excluded.requester, revision = excluded.revision;

    return cinegraph_private.people_connection(actor, p_owner_id) || '{"applied":true}';
end;
$$;

create function public.list_people_connections()
returns table (owner_id uuid, username text, avatar_id text, relationship jsonb)
language plpgsql stable security definer set search_path = '' as $$
declare actor uuid := cinegraph_private.people_actor();
begin
    return query
    select p.owner_id, p.username, p.avatar_id, jsonb_build_object(
        'state', case when f.status = 'friends' then 'friends' when f.requester = actor then 'sent' else 'incoming' end,
        'revision', f.revision
    )
    from cinegraph_private.people_friendships f
    join public.profiles p on p.owner_id = case when f.first_owner = actor then f.second_owner else f.first_owner end
    where (f.first_owner = actor or f.second_owner = actor) and f.status <> 'none'
      and p.username is not null and p.deleted_at is null
    order by p.username collate "C";
end;
$$;

create function public.get_people_connection(p_owner_id uuid)
returns jsonb language plpgsql stable security definer set search_path = '' as $$
declare actor uuid := cinegraph_private.people_actor();
begin
    if not exists (
        select 1 from public.profiles p where p.owner_id = p_owner_id and p.username is not null and p.deleted_at is null
    ) then return null; end if;
    return cinegraph_private.people_connection(actor, p_owner_id);
end;
$$;

create or replace function public.get_people_profile(p_owner_id uuid)
returns jsonb language plpgsql stable security definer set search_path = '' as $$
declare
    actor uuid := cinegraph_private.people_actor();
    target public.profiles%rowtype;
    relation jsonb;
    stats jsonb;
begin
    select * into target from public.profiles p
    where p.owner_id = p_owner_id and p.username is not null and p.deleted_at is null;
    if not found then return null; end if;
    relation := cinegraph_private.people_connection(actor, p_owner_id);

    if target.visibility = 'public' or actor = target.owner_id or relation->>'state' = 'friends' then
        with movies as (
            select m.id, m.tmdb_id, m.is_watched
            from public.library_movies m
            where m.owner_id = p_owner_id and m.deleted_at is null
        ), watch_time as (
            select count(*) as viewings, count(c.runtime_minutes) as known_viewings,
                sum(c.runtime_minutes) as minutes
            from public.movie_logs l
            join movies m on m.id = l.movie_id
            left join public.movie_catalog c on c.tmdb_id = m.tmdb_id and c.runtime_minutes > 0
            where l.owner_id = p_owner_id and l.deleted_at is null
              and (l.watched_date is not null or upper(l.source_type) not in ('RATINGS', 'MANUAL_RATING'))
        )
        select jsonb_build_object(
            'films_watched', (select count(*) from movies where is_watched),
            'average_rating', (select round(avg(cinegraph_private.people_current_rating(p_owner_id, id)), 2) from movies),
            'known_watch_minutes', case when t.viewings = 0 then 0 else t.minutes end,
            'viewings_without_runtime', t.viewings - t.known_viewings
        ) into stats from watch_time t;
    end if;

    return jsonb_build_object('owner_id', target.owner_id, 'username', target.username,
        'avatar_id', target.avatar_id, 'stats', stats, 'relationship', relation);
end;
$$;

create function public.get_friend_library(
    p_owner_id uuid, p_collection text, p_after uuid default null
)
returns table (movie_id uuid, title text, year integer, rating numeric)
language plpgsql stable security definer set search_path = '' as $$
declare actor uuid := cinegraph_private.people_actor();
begin
    if p_collection is null or p_collection not in ('watched', 'ratings', 'watchlist') then
        raise exception 'Invalid library collection' using errcode = '22023';
    end if;
    if cinegraph_private.people_connection(actor, p_owner_id)->>'state' <> 'friends' or not exists (
        select 1 from public.profiles p where p.owner_id = p_owner_id and p.username is not null and p.deleted_at is null
    ) then
        raise exception 'Only current friends can view this library' using errcode = '42501';
    end if;
    return query
    select m.id, coalesce(c.title, m.import_title), coalesce(extract(year from c.release_date)::integer, m.import_year), current_rating.value
    from public.library_movies m
    left join public.movie_catalog c on c.tmdb_id = m.tmdb_id
    cross join lateral (select cinegraph_private.people_current_rating(p_owner_id, m.id) as value) current_rating
    where m.owner_id = p_owner_id and m.deleted_at is null and (p_after is null or m.id > p_after)
      and case p_collection when 'watched' then m.is_watched when 'watchlist' then m.in_watchlist
          else current_rating.value is not null end
    order by m.id
    limit 30;
end;
$$;

revoke all on function cinegraph_private.people_actor(), cinegraph_private.people_connection(uuid,uuid),
    cinegraph_private.people_current_rating(uuid,uuid) from public, anon, authenticated;
revoke all on function public.change_people_connection(uuid,text,uuid), public.list_people_connections(),
    public.get_people_connection(uuid), public.get_friend_library(uuid,text,uuid) from public, anon, authenticated;
grant execute on function public.change_people_connection(uuid,text,uuid), public.list_people_connections(),
    public.get_people_connection(uuid), public.get_friend_library(uuid,text,uuid) to authenticated;

commit;
