begin;

create or replace function public.append_viewing(
    p_operation_id uuid, p_movie_id uuid, p_title text,
    p_year integer default null, p_tmdb_id bigint default null,
    p_imdb_id text default null, p_letterboxd_uri text default null,
    p_log_id uuid default null, p_watched_date date default null,
    p_logged_date date default null, p_is_rewatch boolean default false,
    p_source_type text default 'MANUAL'
) returns jsonb language plpgsql security definer set search_path='' as $$
declare
    actor uuid := auth.uid();
    request jsonb;
    receipt cinegraph_private.viewing_receipts%rowtype;
    movie public.library_movies%rowtype;
    viewing public.movie_logs%rowtype;
    head bigint;
    watch_head bigint;
    matches integer;
    outcome text := 'applied';
    movie_changed boolean := false;
    log_changed boolean := false;
    response jsonb;
begin
    if actor is null then raise exception 'Sign in required' using errcode='42501'; end if;
    if p_operation_id is null or p_movie_id is null or p_title is null or length(btrim(p_title))=0 or length(p_title)>1000
       or (p_tmdb_id is not null and p_tmdb_id<=0) or (p_imdb_id is not null and p_imdb_id !~ '^tt[0-9]+$')
       or length(p_letterboxd_uri)>2048 or p_source_type is null or length(btrim(p_source_type))=0 or length(p_source_type)>100
       or p_is_rewatch is null or (p_log_id is not null and p_watched_date is null and upper(p_source_type) in ('RATINGS','MANUAL_RATING')) then
        raise exception 'Invalid viewing addition' using errcode='22023';
    end if;
    request := jsonb_build_object('movie_id',p_movie_id,'title',p_title,'year',p_year,'tmdb_id',p_tmdb_id,
        'imdb_id',p_imdb_id,'letterboxd_uri',p_letterboxd_uri,'log_id',p_log_id,'watched_date',p_watched_date,
        'logged_date',p_logged_date,'is_rewatch',p_is_rewatch,'source_type',p_source_type);
    insert into cinegraph_private.watchlist_heads(owner_id) values(actor) on conflict do nothing;
    select revision into watch_head from cinegraph_private.watchlist_heads where owner_id=actor for update;
    insert into cinegraph_private.viewing_heads(owner_id) values(actor) on conflict do nothing;
    select revision into head from cinegraph_private.viewing_heads where owner_id=actor for update;
    select * into receipt from cinegraph_private.viewing_receipts where owner_id=actor and operation_id=p_operation_id;
    if found then
        if receipt.request<>request then raise exception 'Operation identity reused' using errcode='22023'; end if;
        return receipt.response;
    end if;
    select * into movie from public.library_movies where owner_id=actor and id=p_movie_id;
    if not found then
        select count(*) into matches from public.library_movies m where m.owner_id=actor and
            ((p_tmdb_id is not null and m.tmdb_id=p_tmdb_id) or (p_imdb_id is not null and m.imdb_id=p_imdb_id)
            or (p_letterboxd_uri is not null and m.letterboxd_uri=p_letterboxd_uri));
        if matches>1 then outcome := 'identity_conflict';
        elsif matches=1 then
            select * into movie from public.library_movies m where m.owner_id=actor and
                ((p_tmdb_id is not null and m.tmdb_id=p_tmdb_id) or (p_imdb_id is not null and m.imdb_id=p_imdb_id)
                or (p_letterboxd_uri is not null and m.letterboxd_uri=p_letterboxd_uri));
            if (p_tmdb_id is not null and movie.tmdb_id is not null and p_tmdb_id<>movie.tmdb_id)
                or (p_imdb_id is not null and movie.imdb_id is not null and p_imdb_id<>movie.imdb_id)
                or (p_letterboxd_uri is not null and movie.letterboxd_uri is not null and p_letterboxd_uri<>movie.letterboxd_uri) then
                outcome := 'identity_conflict';
            end if;
        end if;
    end if;
    if outcome='applied' and movie.id is not null and (
        (p_tmdb_id is not null and movie.tmdb_id is not null and p_tmdb_id<>movie.tmdb_id)
        or (p_imdb_id is not null and movie.imdb_id is not null and p_imdb_id<>movie.imdb_id)
        or (p_letterboxd_uri is not null and movie.letterboxd_uri is not null and p_letterboxd_uri<>movie.letterboxd_uri)
        or exists(select 1 from public.library_movies m where m.owner_id=actor and m.id<>movie.id and
            ((p_tmdb_id is not null and m.tmdb_id=p_tmdb_id) or (p_imdb_id is not null and m.imdb_id=p_imdb_id)
            or (p_letterboxd_uri is not null and m.letterboxd_uri=p_letterboxd_uri)))
    ) then outcome := 'identity_conflict'; end if;
    if outcome='applied' and movie.deleted_at is not null then outcome := 'conflict'; end if;
    if outcome='applied' and p_log_id is not null then
        select * into viewing from public.movie_logs where owner_id=actor and id=p_log_id;
        if found and (viewing.deleted_at is not null or viewing.movie_id is distinct from coalesce(movie.id,p_movie_id)
            or viewing.watched_date is distinct from p_watched_date or viewing.logged_date is distinct from p_logged_date
            or viewing.is_rewatch is distinct from p_is_rewatch or viewing.source_type is distinct from p_source_type) then
            outcome := 'conflict';
        end if;
    end if;
    if outcome='applied' then
        if movie.id is null then
            insert into public.library_movies(owner_id,id,import_title,import_year,tmdb_id,imdb_id,letterboxd_uri,is_watched)
            values(actor,p_movie_id,p_title,p_year,p_tmdb_id,p_imdb_id,p_letterboxd_uri,true) returning * into movie;
            movie_changed := true;
        elsif not movie.is_watched or (movie.tmdb_id is null and p_tmdb_id is not null)
            or (movie.imdb_id is null and p_imdb_id is not null) or (movie.letterboxd_uri is null and p_letterboxd_uri is not null) then
            update public.library_movies set is_watched=true,tmdb_id=coalesce(tmdb_id,p_tmdb_id),
                imdb_id=coalesce(imdb_id,p_imdb_id),letterboxd_uri=coalesce(letterboxd_uri,p_letterboxd_uri) where owner_id=actor and id=movie.id returning * into movie;
            movie_changed := true;
        end if;
        if p_log_id is not null and viewing.id is null then
            insert into public.movie_logs(owner_id,id,movie_id,watched_date,logged_date,is_rewatch,source_type)
            values(actor,p_log_id,movie.id,p_watched_date,p_logged_date,p_is_rewatch,p_source_type) returning * into viewing;
            log_changed := true;
        end if;
        if movie_changed then
            watch_head := watch_head+1;
            update cinegraph_private.watchlist_heads set revision=watch_head where owner_id=actor;
            insert into cinegraph_private.watchlist_changes(owner_id,revision,movie) values(actor,watch_head,to_jsonb(movie));
        end if;
        if movie_changed or log_changed then
            head := head+1;
            update cinegraph_private.viewing_heads set revision=head where owner_id=actor;
            insert into cinegraph_private.viewing_changes(owner_id,revision,movie,log)
            values(actor,head,to_jsonb(movie),case when viewing.id is null then null else to_jsonb(viewing) end);
        end if;
    end if;
    response := jsonb_build_object('status',outcome,'movie',case when movie.id is null then null else to_jsonb(movie) end,
        'log',case when viewing.id is null then null else to_jsonb(viewing) end,'revision',head);
    insert into cinegraph_private.viewing_receipts(owner_id,operation_id,request,response) values(actor,p_operation_id,request,response);
    return response;
end;
$$;


do $$
declare candidate record; movie public.library_movies%rowtype; watch_revision bigint; viewing_revision bigint;
begin
    for candidate in
        select owner_id,(response->'movie'->>'id')::uuid as movie_id,
            min((request->>'tmdb_id')::bigint) as tmdb_id,min(request->>'imdb_id') as imdb_id
        from cinegraph_private.viewing_receipts
        where response->>'status'='applied' and response->'movie'->>'id' is not null
        group by owner_id,response->'movie'->>'id'
        having count(distinct request->>'tmdb_id')<=1 and count(distinct request->>'imdb_id')<=1
        order by owner_id,response->'movie'->>'id'
    loop
        perform 1 from cinegraph_private.watchlist_heads where owner_id=candidate.owner_id for update;
        perform 1 from cinegraph_private.viewing_heads where owner_id=candidate.owner_id for update;
        select * into movie from public.library_movies where owner_id=candidate.owner_id and id=candidate.movie_id for update;
        if not found or movie.deleted_at is not null then continue; end if;
        if (candidate.tmdb_id is not null and candidate.tmdb_id<=0)
            or (movie.tmdb_id is not null and candidate.tmdb_id is not null and movie.tmdb_id<>candidate.tmdb_id)
            or (movie.imdb_id is not null and candidate.imdb_id is not null and movie.imdb_id<>candidate.imdb_id)
            or exists(select 1 from public.library_movies m where m.owner_id=candidate.owner_id and m.id<>movie.id
                and ((candidate.tmdb_id is not null and m.tmdb_id=candidate.tmdb_id)
                or (candidate.imdb_id is not null and m.imdb_id=candidate.imdb_id))) then continue; end if;
        if (movie.tmdb_id is null and candidate.tmdb_id is not null) or (movie.imdb_id is null and candidate.imdb_id is not null) then
            update public.library_movies set tmdb_id=coalesce(tmdb_id,candidate.tmdb_id),imdb_id=coalesce(imdb_id,candidate.imdb_id)
            where owner_id=candidate.owner_id and id=candidate.movie_id returning * into movie;
            update cinegraph_private.watchlist_heads set revision=revision+1 where owner_id=candidate.owner_id returning revision into watch_revision;
            update cinegraph_private.viewing_heads set revision=revision+1 where owner_id=candidate.owner_id returning revision into viewing_revision;
            insert into cinegraph_private.watchlist_changes(owner_id,revision,movie) values(candidate.owner_id,watch_revision,to_jsonb(movie));
            insert into cinegraph_private.viewing_changes(owner_id,revision,movie) values(candidate.owner_id,viewing_revision,to_jsonb(movie));
        end if;
    end loop;
end;
$$;

commit;
