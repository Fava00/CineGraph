begin;

create table cinegraph_private.relinked_viewing_receipts (
    owner_id uuid not null references auth.users(id) on delete cascade,
    operation_id uuid not null,
    request jsonb not null,
    response jsonb not null,
    primary key(owner_id, operation_id)
);
alter table cinegraph_private.relinked_viewing_receipts enable row level security;
revoke all on cinegraph_private.relinked_viewing_receipts from public, anon, authenticated;

create function public.append_to_relinked_film(
    p_operation_id uuid, p_source_movie_id uuid, p_source_version bigint,
    p_target_movie_id uuid, p_target_version bigint, p_title text, p_year integer,
    p_kind text, p_entry jsonb
) returns jsonb language plpgsql security definer set search_path='' as $$
declare
    actor uuid := auth.uid();
    request jsonb;
    receipt cinegraph_private.relinked_viewing_receipts%rowtype;
    source_movie public.library_movies%rowtype;
    target_movie public.library_movies%rowtype;
    answer jsonb;
    result jsonb;
    head bigint;
begin
    if actor is null then raise exception 'Sign in required' using errcode='42501'; end if;
    if p_operation_id is null or p_source_movie_id is null or p_target_movie_id is null or
        p_source_movie_id = p_target_movie_id or p_source_version is null or p_source_version < 1 or
        p_target_version is null or p_target_version < 1 or p_title is null or
        length(btrim(p_title)) = 0 or length(p_title) > 1000 or p_kind is null or
        p_kind not in ('viewing','rating') or jsonb_typeof(p_entry) is distinct from 'object' then
        raise exception 'Invalid film relink upload' using errcode='22023';
    end if;
    if not (p_entry ?& array['log_id','watched_date','logged_date','rated_date','rating','review','created_at','is_rewatch','source_type'])
        or p_entry - array['log_id','watched_date','logged_date','rated_date','rating','review','created_at','is_rewatch','source_type'] <> '{}'::jsonb
        or jsonb_typeof(p_entry->'log_id') <> 'string'
        or jsonb_typeof(p_entry->'watched_date') not in ('string','null')
        or jsonb_typeof(p_entry->'logged_date') not in ('string','null')
        or jsonb_typeof(p_entry->'rated_date') not in ('string','null')
        or jsonb_typeof(p_entry->'rating') not in ('number','null')
        or jsonb_typeof(p_entry->'review') not in ('string','null')
        or jsonb_typeof(p_entry->'created_at') not in ('string','null')
        or jsonb_typeof(p_entry->'is_rewatch') <> 'boolean'
        or jsonb_typeof(p_entry->'source_type') <> 'string'
        or (p_kind = 'rating' and ((p_entry->>'watched_date') is not null or (p_entry->>'is_rewatch')::boolean)) then
        raise exception 'Invalid film relink entry' using errcode='22023';
    end if;
    request := jsonb_build_object('source_movie_id',p_source_movie_id,'source_version',p_source_version,
        'target_movie_id',p_target_movie_id,'target_version',p_target_version,'title',p_title,
        'year',p_year,'kind',p_kind,'entry',p_entry);
    insert into cinegraph_private.watchlist_heads(owner_id) values(actor) on conflict do nothing;
    perform 1 from cinegraph_private.watchlist_heads where owner_id=actor for update;
    insert into cinegraph_private.viewing_heads(owner_id) values(actor) on conflict do nothing;
    select revision into head from cinegraph_private.viewing_heads where owner_id=actor for update;
    select * into receipt from cinegraph_private.relinked_viewing_receipts where owner_id=actor and operation_id=p_operation_id;
    if found then
        if receipt.request <> request then raise exception 'Operation identity reused' using errcode='22023'; end if;
        return receipt.response;
    end if;
    select * into source_movie from public.library_movies where owner_id=actor and id=p_source_movie_id for update;
    select * into target_movie from public.library_movies where owner_id=actor and id=p_target_movie_id for update;
    if source_movie.id is null or source_movie.deleted_at is not null or source_movie.version <> p_source_version or
        target_movie.id is null or target_movie.deleted_at is not null or target_movie.version <> p_target_version then
        answer := jsonb_build_object('status','conflict','source_movie',case when source_movie.id is null then null else to_jsonb(source_movie) end,
            'target_movie',case when target_movie.id is null then null else to_jsonb(target_movie) end,'revision',head);
    else
        if p_kind = 'rating' then
            result := public.append_rating_to_selected_film(p_operation_id,p_target_movie_id,p_target_version,p_title,p_year,
                (p_entry->>'log_id')::uuid,(p_entry->>'logged_date')::date,(p_entry->>'rated_date')::date,
                (p_entry->>'rating')::numeric,p_entry->>'review',p_entry->>'source_type',(p_entry->>'created_at')::timestamptz);
        else
            result := public.append_complete_viewing_to_selected_film(jsonb_build_object('rating',p_entry->'rating',
                'rated_date',p_entry->'rated_date','review',p_entry->'review','created_at',p_entry->'created_at'),
                p_operation_id,p_target_movie_id,p_target_version,p_title,p_year,(p_entry->>'log_id')::uuid,
                (p_entry->>'watched_date')::date,(p_entry->>'logged_date')::date,
                (p_entry->>'is_rewatch')::boolean,p_entry->>'source_type');
        end if;
        answer := jsonb_build_object('status',result->>'status','source_movie',to_jsonb(source_movie),
            'target_movie',result->'movie','log',result->'log','revision',result->'revision');
    end if;
    insert into cinegraph_private.relinked_viewing_receipts values(actor,p_operation_id,request,answer);
    return answer;
end;
$$;
revoke all on function public.append_to_relinked_film(uuid,uuid,bigint,uuid,bigint,text,integer,text,jsonb) from public,anon;
grant execute on function public.append_to_relinked_film(uuid,uuid,bigint,uuid,bigint,text,integer,text,jsonb) to authenticated;


create function public.append_to_separate_film(
    p_operation_id uuid, p_source_movie_id uuid, p_source_version bigint,
    p_new_movie_id uuid, p_title text, p_year integer, p_tmdb_id bigint,
    p_imdb_id text, p_letterboxd_uri text, p_kind text, p_entry jsonb
) returns jsonb language plpgsql security definer set search_path='' as $$
declare
    actor uuid := auth.uid();
    request jsonb;
    receipt cinegraph_private.relinked_viewing_receipts%rowtype;
    source_movie public.library_movies%rowtype;
    existing_movie public.library_movies%rowtype;
    matching_movie public.library_movies%rowtype;
    matches integer;
    answer jsonb;
    result jsonb;
    head bigint;
begin
    if actor is null then raise exception 'Sign in required' using errcode='42501'; end if;
    if p_operation_id is null or p_new_movie_id is null or p_title is null or length(btrim(p_title))=0 or length(p_title)>1000
        or (p_tmdb_id is not null and p_tmdb_id<=0) or (p_imdb_id is not null and p_imdb_id !~ '^tt[0-9]+$')
        or length(p_letterboxd_uri)>2048 or (p_source_movie_id is null) <> (p_source_version is null)
        or (p_source_version is not null and p_source_version<1) or p_source_movie_id=p_new_movie_id
        or p_kind is null or p_kind not in ('viewing','rating') or jsonb_typeof(p_entry) is distinct from 'object'
        or not (p_entry ?& array['log_id','watched_date','logged_date','rated_date','rating','review','created_at','is_rewatch','source_type'])
        or p_entry - array['log_id','watched_date','logged_date','rated_date','rating','review','created_at','is_rewatch','source_type'] <> '{}'::jsonb
        or jsonb_typeof(p_entry->'log_id') <> 'string' or jsonb_typeof(p_entry->'is_rewatch') <> 'boolean'
        or jsonb_typeof(p_entry->'source_type') <> 'string'
        or jsonb_typeof(p_entry->'watched_date') not in ('string','null')
        or jsonb_typeof(p_entry->'logged_date') not in ('string','null')
        or jsonb_typeof(p_entry->'rated_date') not in ('string','null')
        or jsonb_typeof(p_entry->'rating') not in ('number','null')
        or jsonb_typeof(p_entry->'review') not in ('string','null')
        or jsonb_typeof(p_entry->'created_at') not in ('string','null')
        or (p_kind='rating' and ((p_entry->>'watched_date') is not null or (p_entry->>'is_rewatch')::boolean)) then
        raise exception 'Invalid separate-film upload' using errcode='22023';
    end if;
    request := jsonb_build_object('kind','separate_film','source_movie_id',p_source_movie_id,'source_version',p_source_version,
        'new_movie_id',p_new_movie_id,'title',p_title,'year',p_year,'tmdb_id',p_tmdb_id,'imdb_id',p_imdb_id,
        'letterboxd_uri',p_letterboxd_uri,'entry_kind',p_kind,'entry',p_entry);
    insert into cinegraph_private.watchlist_heads(owner_id) values(actor) on conflict do nothing;
    perform 1 from cinegraph_private.watchlist_heads where owner_id=actor for update;
    insert into cinegraph_private.viewing_heads(owner_id) values(actor) on conflict do nothing;
    select revision into head from cinegraph_private.viewing_heads where owner_id=actor for update;
    select * into receipt from cinegraph_private.relinked_viewing_receipts where owner_id=actor and operation_id=p_operation_id;
    if found then
        if receipt.request<>request then raise exception 'Operation identity reused' using errcode='22023'; end if;
        return receipt.response;
    end if;
    if p_source_movie_id is not null then
        select * into source_movie from public.library_movies where owner_id=actor and id=p_source_movie_id for update;
    end if;
    select * into existing_movie from public.library_movies where owner_id=actor and id=p_new_movie_id for update;
    select count(*) into matches from public.library_movies m where m.owner_id=actor and
        ((p_tmdb_id is not null and m.tmdb_id=p_tmdb_id) or (p_imdb_id is not null and m.imdb_id=p_imdb_id) or
        (p_letterboxd_uri is not null and m.letterboxd_uri=p_letterboxd_uri));
    if matches=1 then
        select * into matching_movie from public.library_movies m where m.owner_id=actor and
            ((p_tmdb_id is not null and m.tmdb_id=p_tmdb_id) or (p_imdb_id is not null and m.imdb_id=p_imdb_id) or
            (p_letterboxd_uri is not null and m.letterboxd_uri=p_letterboxd_uri));
    end if;
    if (p_source_movie_id is not null and (source_movie.id is null or source_movie.deleted_at is not null or source_movie.version<>p_source_version))
        or existing_movie.id is not null then
        answer := jsonb_build_object('status','conflict','source_movie',case when source_movie.id is null then null else to_jsonb(source_movie) end,
            'target_movie',case when existing_movie.id is null then null else to_jsonb(existing_movie) end,'revision',head);
    elsif matches>0 then
        answer := jsonb_build_object('status','identity_conflict','source_movie',case when source_movie.id is null then null else to_jsonb(source_movie) end,
            'target_movie',case when matching_movie.id is null then null else to_jsonb(matching_movie) end,'revision',head);
    else
        if p_kind='rating' then
            result := public.append_rating_only(p_operation_id,p_new_movie_id,p_title,p_year,p_tmdb_id,p_imdb_id,p_letterboxd_uri,
                (p_entry->>'log_id')::uuid,(p_entry->>'logged_date')::date,(p_entry->>'rated_date')::date,
                (p_entry->>'rating')::numeric,p_entry->>'review',p_entry->>'source_type',(p_entry->>'created_at')::timestamptz);
        else
            result := public.append_complete_viewing(jsonb_build_object('rating',p_entry->'rating','rated_date',p_entry->'rated_date',
                'review',p_entry->'review','created_at',p_entry->'created_at'),p_operation_id,p_new_movie_id,p_title,p_year,
                p_tmdb_id,p_imdb_id,p_letterboxd_uri,(p_entry->>'log_id')::uuid,(p_entry->>'watched_date')::date,
                (p_entry->>'logged_date')::date,(p_entry->>'is_rewatch')::boolean,p_entry->>'source_type');
        end if;
        answer := jsonb_build_object('status',result->>'status','source_movie',case when source_movie.id is null then null else to_jsonb(source_movie) end,
            'target_movie',result->'movie','log',result->'log','revision',result->'revision');
    end if;
    insert into cinegraph_private.relinked_viewing_receipts values(actor,p_operation_id,request,answer);
    return answer;
end;
$$;
revoke all on function public.append_to_separate_film(uuid,uuid,bigint,uuid,text,integer,bigint,text,text,text,jsonb) from public,anon;
grant execute on function public.append_to_separate_film(uuid,uuid,bigint,uuid,text,integer,bigint,text,text,text,jsonb) to authenticated;

commit;
