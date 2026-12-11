begin;

create function public.get_film_merge_snapshots(p_first uuid, p_second uuid)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare
    actor uuid := auth.uid();
    result jsonb;
begin
    if actor is null then raise exception 'Sign in required' using errcode = '42501'; end if;
    if p_first is null or p_second is null or p_first = p_second then
        raise exception 'Two distinct films are required' using errcode = '22023';
    end if;
    select jsonb_build_object(
        'viewing_revision', coalesce((select h.revision from cinegraph_private.viewing_heads h where h.owner_id = actor), 0),
        'watchlist_revision', coalesce((select h.revision from cinegraph_private.watchlist_heads h where h.owner_id = actor), 0),
        'films', coalesce(jsonb_agg(jsonb_build_object(
            'film', to_jsonb(m),
            'is_watched', m.is_watched,
            'viewings', logs.items,
            'complete', logs.item_count <= 500
        ) order by m.id), '[]'::jsonb)
    ) into result
    from public.library_movies m
    cross join lateral (
        select coalesce(jsonb_agg(to_jsonb(page) order by page.id), '[]'::jsonb) as items, count(*) as item_count
        from (select l.* from public.movie_logs l where l.owner_id = actor and l.movie_id = m.id order by l.id limit 501) page
    ) logs
    where m.owner_id = actor and m.id in (p_first, p_second);
    if jsonb_array_length(result->'films') <> 2 then
        raise exception 'Films are unavailable' using errcode = 'P0002';
    end if;
    return result;
end;
$$;
revoke all on function public.get_film_merge_snapshots(uuid, uuid) from public, anon;
grant execute on function public.get_film_merge_snapshots(uuid, uuid) to authenticated;

commit;
