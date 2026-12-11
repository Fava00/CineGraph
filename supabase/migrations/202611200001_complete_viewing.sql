begin;

create function public.append_complete_viewing(
    p_details jsonb, p_operation_id uuid, p_movie_id uuid, p_title text,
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
    rating_value numeric; rating_day date; creation_time timestamptz; review_text text;
begin
    if actor is null then raise exception 'Sign in required' using errcode='42501'; end if;
    if p_operation_id is null or p_movie_id is null or p_title is null or length(btrim(p_title))=0 or length(p_title)>1000
       or (p_tmdb_id is not null and p_tmdb_id<=0) or (p_imdb_id is not null and p_imdb_id !~ '^tt[0-9]+$')
       or length(p_letterboxd_uri)>2048 or p_source_type is null or length(btrim(p_source_type))=0 or length(p_source_type)>100
       or p_is_rewatch is null or (p_log_id is not null and p_watched_date is null and upper(p_source_type) in ('RATINGS','MANUAL_RATING')) then
        raise exception 'Invalid viewing addition' using errcode='22023';
    end if;
    if p_log_id is null or jsonb_typeof(p_details) is distinct from 'object'
       or not (p_details ?& array['rating','rated_date','review','created_at'])
       or p_details - array['rating','rated_date','review','created_at'] <> '{}'::jsonb
       or jsonb_typeof(p_details->'rating') not in ('number','null')
       or jsonb_typeof(p_details->'review') not in ('string','null')
       or jsonb_typeof(p_details->'rated_date') not in ('string','null')
       or jsonb_typeof(p_details->'created_at') not in ('string','null')
       or length(p_details->>'review') > 100000 then
        raise exception 'Invalid viewing details' using errcode='22023';
    end if;
    rating_value := (p_details->>'rating')::numeric;
    rating_day := (p_details->>'rated_date')::date;
    creation_time := (p_details->>'created_at')::timestamptz;
    review_text := p_details->>'review';
    if rating_value < 0.5 or rating_value > 5 or rating_value*2 <> trunc(rating_value*2)
       or not isfinite(rating_day) or not isfinite(creation_time) then
        raise exception 'Invalid viewing details' using errcode='22023';
    end if;
    request := jsonb_build_object('details',p_details,'movie_id',p_movie_id,'title',p_title,'year',p_year,'tmdb_id',p_tmdb_id,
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
    if outcome='applied' and exists(select 1 from cinegraph_private.viewing_log_aliases where owner_id=actor and retired_id=p_log_id) then
        select l.* into viewing from public.movie_logs l join cinegraph_private.viewing_log_aliases a
        on a.owner_id=l.owner_id and a.canonical_id=l.id where a.owner_id=actor and a.retired_id=p_log_id;
        outcome := 'conflict';
    end if;
    if outcome='applied' and p_log_id is not null then
        select * into viewing from public.movie_logs where owner_id=actor and id=p_log_id;
        if found and (viewing.deleted_at is not null or viewing.movie_id is distinct from coalesce(movie.id,p_movie_id)
            or viewing.watched_date is distinct from p_watched_date or viewing.logged_date is distinct from p_logged_date
            or viewing.is_rewatch is distinct from p_is_rewatch or viewing.source_type is distinct from p_source_type
            or viewing.rating is distinct from rating_value or viewing.rated_date is distinct from rating_day
            or viewing.review is distinct from review_text or viewing.created_at is distinct from creation_time) then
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
            insert into public.movie_logs(owner_id,id,movie_id,watched_date,logged_date,is_rewatch,source_type,rating,rated_date,review,created_at)
            values(actor,p_log_id,movie.id,p_watched_date,p_logged_date,p_is_rewatch,p_source_type,rating_value,rating_day,review_text,creation_time) returning * into viewing;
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
revoke all on function public.append_complete_viewing(jsonb,uuid,uuid,text,integer,bigint,text,text,uuid,date,date,boolean,text) from public,anon;
grant execute on function public.append_complete_viewing(jsonb,uuid,uuid,text,integer,bigint,text,text,uuid,date,date,boolean,text) to authenticated;

create or replace function public.pull_viewing_additions(p_after_revision bigint default 0,p_limit integer default 100)
returns jsonb language plpgsql security definer set search_path='' as $$
declare actor uuid := auth.uid(); result jsonb;
begin
    if actor is null then raise exception 'Sign in required' using errcode='42501'; end if;
    if p_after_revision is null or p_after_revision<0 or p_limit is null or p_limit<1 or p_limit>100 then
        raise exception 'Invalid page' using errcode='22023';
    end if;
    select jsonb_build_object('changes',coalesce(jsonb_agg(to_jsonb(page) order by page.revision),'[]'::jsonb),
        'next_revision',coalesce(max(page.revision),p_after_revision), 'mutation_protocol',3,'complete_viewing',true) into result
    from (select revision,movie,log,resolution,mutation from cinegraph_private.viewing_changes where owner_id=actor and revision>p_after_revision
          order by revision limit p_limit) page;
    return result;
end;
$$;
commit;
