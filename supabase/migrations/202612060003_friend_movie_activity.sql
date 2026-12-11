begin;

create function cinegraph_private.people_current_rating(p_owner uuid, p_movies uuid[])
returns numeric language sql stable set search_path = '' as $$
    select l.rating from public.movie_logs l
    where l.owner_id = p_owner and l.movie_id = any(p_movies) and l.deleted_at is null and l.rating is not null
    order by coalesce(l.watched_date, l.rated_date) desc nulls last,
        (l.source_type = 'MANUAL_RATING') desc,
        case when l.source_type = 'MANUAL_RATING' then l.created_at end desc nulls last,
        l.id desc
    limit 1;
$$;

create or replace function cinegraph_private.people_current_rating(p_owner uuid, p_movie uuid)
returns numeric language sql stable set search_path = '' as $$
    select cinegraph_private.people_current_rating(p_owner, array[p_movie]);
$$;

create function public.get_friend_movie_activity(p_tmdb_id bigint)
returns table (owner_id uuid, username text, avatar_id text, watched boolean, in_watchlist boolean, rating numeric)
language plpgsql stable security definer set search_path = '' as $$
declare actor uuid := cinegraph_private.people_actor();
begin
    if p_tmdb_id is null or p_tmdb_id not between 1 and 2147483647 then
        raise exception 'Invalid TMDB film' using errcode = '22023';
    end if;
    return query
    with friends as materialized (
        select p.owner_id, p.username, p.avatar_id
        from cinegraph_private.people_friendships f
        join public.profiles p on p.owner_id = case when f.first_owner = actor then f.second_owner else f.first_owner end
        where (f.first_owner = actor or f.second_owner = actor) and f.status = 'friends'
            and p.username is not null and p.deleted_at is null
            and not cinegraph_private.people_has_block(actor, p.owner_id)
            and not cinegraph_private.people_has_block(p.owner_id, actor)
    ),
    activity as materialized (
        select f.owner_id, f.username, f.avatar_id, bool_or(m.is_watched) as watched,
            bool_or(m.in_watchlist) as in_watchlist,
            cinegraph_private.people_current_rating(f.owner_id, array_agg(m.id)) as rating
        from friends f
        join public.library_movies m on m.owner_id = f.owner_id and m.tmdb_id = p_tmdb_id and m.deleted_at is null
        group by f.owner_id, f.username, f.avatar_id
    )
    select a.owner_id, a.username, a.avatar_id, a.watched, a.in_watchlist, a.rating
    from activity a where a.watched or a.in_watchlist or a.rating is not null
    order by a.username collate "C";
end;
$$;

revoke all on function cinegraph_private.people_current_rating(uuid,uuid[]),
    public.get_friend_movie_activity(bigint) from public, anon, authenticated;
grant execute on function public.get_friend_movie_activity(bigint) to authenticated;

commit;
