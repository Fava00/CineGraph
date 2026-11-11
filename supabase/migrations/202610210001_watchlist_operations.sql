begin;

create table cinegraph_private.watchlist_heads (
    owner_id uuid primary key references auth.users(id) on delete cascade,
    revision bigint not null default 0
);

create table cinegraph_private.watchlist_receipts (
    owner_id uuid not null references auth.users(id) on delete cascade,
    operation_id uuid not null,
    request jsonb not null,
    response jsonb not null,
    primary key (owner_id, operation_id)
);

create table cinegraph_private.watchlist_changes (
    owner_id uuid not null references auth.users(id) on delete cascade,
    revision bigint not null,
    movie jsonb not null,
    primary key (owner_id, revision)
);

alter table cinegraph_private.watchlist_heads enable row level security;
alter table cinegraph_private.watchlist_receipts enable row level security;
alter table cinegraph_private.watchlist_changes enable row level security;
revoke all on cinegraph_private.watchlist_heads, cinegraph_private.watchlist_receipts, cinegraph_private.watchlist_changes from public, anon, authenticated;

create function public.apply_watchlist_change(
    p_operation_id uuid,
    p_movie_id uuid,
    p_expected_version bigint,
    p_in_watchlist boolean,
    p_title text,
    p_year integer default null,
    p_tmdb_id bigint default null,
    p_imdb_id text default null,
    p_letterboxd_uri text default null,
    p_added_date date default null
)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
    actor uuid := auth.uid();
    request jsonb;
    receipt cinegraph_private.watchlist_receipts%rowtype;
    movie public.library_movies%rowtype;
    head_revision bigint;
    response jsonb;
    outcome text := 'applied';
    changed boolean := false;
begin
    if actor is null then
        raise exception 'Sign in required' using errcode = '42501';
    end if;
    if p_operation_id is null or p_movie_id is null or p_expected_version is null or p_expected_version < 0
        or p_in_watchlist is null or p_title is null or length(btrim(p_title)) = 0 or length(p_title) > 1000
        or (p_tmdb_id is not null and p_tmdb_id <= 0)
        or (p_imdb_id is not null and p_imdb_id !~ '^tt[0-9]+$')
        or length(p_letterboxd_uri) > 2048 then
        raise exception 'Invalid watchlist operation' using errcode = '22023';
    end if;
    request := jsonb_build_object('movie_id', p_movie_id, 'expected_version', p_expected_version,
        'in_watchlist', p_in_watchlist, 'title', p_title, 'year', p_year, 'tmdb_id', p_tmdb_id,
        'imdb_id', p_imdb_id, 'letterboxd_uri', p_letterboxd_uri, 'added_date', p_added_date);

    insert into cinegraph_private.watchlist_heads(owner_id) values (actor) on conflict do nothing;
    select h.revision into head_revision from cinegraph_private.watchlist_heads h where h.owner_id = actor for update;
    select * into receipt from cinegraph_private.watchlist_receipts r where r.owner_id = actor and r.operation_id = p_operation_id;
    if found then
        if receipt.request <> request then
            raise exception 'Operation ID already used for another request' using errcode = '22023';
        end if;
        return receipt.response;
    end if;

    select * into movie from public.library_movies m where m.owner_id = actor and m.id = p_movie_id for update;
    if found then
        if movie.deleted_at is not null or movie.version <> p_expected_version then
            outcome := 'conflict';
        elsif movie.in_watchlist is distinct from p_in_watchlist then
            update public.library_movies m set in_watchlist = p_in_watchlist,
                added_date = case when p_in_watchlist then coalesce(p_added_date, m.added_date) else m.added_date end
            where m.owner_id = actor and m.id = p_movie_id returning * into movie;
            changed := true;
        end if;
    elsif p_expected_version <> 0 then
        outcome := 'conflict';
    else
        select * into movie from public.library_movies m where m.owner_id = actor and (
            (p_tmdb_id is not null and m.tmdb_id = p_tmdb_id)
            or (p_imdb_id is not null and m.imdb_id = p_imdb_id)
            or (p_letterboxd_uri is not null and m.letterboxd_uri = p_letterboxd_uri)
        ) order by m.id limit 1;
        if found then
            outcome := 'identity_conflict';
        else
            insert into public.library_movies(owner_id, id, import_title, import_year, tmdb_id, imdb_id, letterboxd_uri, in_watchlist, added_date)
            values (actor, p_movie_id, p_title, p_year, p_tmdb_id, p_imdb_id, p_letterboxd_uri, p_in_watchlist, p_added_date)
            returning * into movie;
            changed := true;
        end if;
    end if;

    if changed then
        head_revision := head_revision + 1;
        update cinegraph_private.watchlist_heads h set revision = head_revision where h.owner_id = actor;
        insert into cinegraph_private.watchlist_changes(owner_id, revision, movie) values (actor, head_revision, to_jsonb(movie));
    end if;
    response := jsonb_build_object('status', outcome, 'movie', case when movie.id is null then null else to_jsonb(movie) end, 'revision', head_revision);
    insert into cinegraph_private.watchlist_receipts(owner_id, operation_id, request, response)
    values (actor, p_operation_id, request, response);
    return response;
end;
$$;

create function public.pull_watchlist_changes(p_after_revision bigint default 0, p_limit integer default 200)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
    actor uuid := auth.uid();
    result jsonb;
begin
    if actor is null then
        raise exception 'Sign in required' using errcode = '42501';
    end if;
    if p_after_revision is null or p_after_revision < 0 or p_limit is null or p_limit < 1 or p_limit > 500 then
        raise exception 'Invalid change page' using errcode = '22023';
    end if;
    select jsonb_build_object('changes', coalesce(jsonb_agg(to_jsonb(page) order by page.revision), '[]'::jsonb),
        'next_revision', coalesce(max(page.revision), p_after_revision)) into result
    from (select c.revision, c.movie from cinegraph_private.watchlist_changes c
        where c.owner_id = actor and c.revision > p_after_revision order by c.revision limit p_limit) page;
    return result;
end;
$$;

revoke all on function public.apply_watchlist_change(uuid, uuid, bigint, boolean, text, integer, bigint, text, text, date) from public, anon, authenticated;
revoke all on function public.pull_watchlist_changes(bigint, integer) from public, anon, authenticated;
grant execute on function public.apply_watchlist_change(uuid, uuid, bigint, boolean, text, integer, bigint, text, text, date) to authenticated;
grant execute on function public.pull_watchlist_changes(bigint, integer) to authenticated;

commit;
