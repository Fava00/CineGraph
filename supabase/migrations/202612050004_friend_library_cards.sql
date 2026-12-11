begin;

create function public.get_friend_library_cards(
    p_owner_id uuid, p_collection text, p_after uuid default null
)
returns table (
    movie_id uuid, title text, year integer, rating numeric,
    tmdb_id bigint, imdb_id text, poster_path text, runtime_minutes integer
)
language sql stable security definer set search_path = '' as $$
    select page.movie_id, page.title, page.year, page.rating,
        m.tmdb_id, m.imdb_id, c.poster_path, nullif(c.runtime_minutes, 0)
    from public.get_friend_library(p_owner_id, p_collection, p_after) page
    join public.library_movies m on m.owner_id = p_owner_id and m.id = page.movie_id
    left join public.movie_catalog c on c.tmdb_id = m.tmdb_id
    order by page.movie_id;
$$;

revoke all on function public.get_friend_library_cards(uuid,text,uuid) from public, anon, authenticated;
grant execute on function public.get_friend_library_cards(uuid,text,uuid) to authenticated;

commit;
