begin;
alter table cinegraph_private.viewing_changes add column resolution jsonb;
create table cinegraph_private.viewing_resolution_receipts (
    owner_id uuid not null references auth.users(id) on delete cascade,
    operation_id uuid not null, request jsonb not null, response jsonb not null,
    primary key(owner_id,operation_id)
);
create table cinegraph_private.viewing_log_aliases (
    owner_id uuid not null references auth.users(id) on delete cascade,
    retired_id uuid not null, canonical_id uuid not null,
    primary key(owner_id,retired_id)
);
alter table cinegraph_private.viewing_resolution_receipts enable row level security;
alter table cinegraph_private.viewing_log_aliases enable row level security;
revoke all on cinegraph_private.viewing_resolution_receipts,cinegraph_private.viewing_log_aliases from public,anon,authenticated;

create function public.resolve_viewing_review(p_operation_id uuid,p_remote_log_id uuid,p_expected_version bigint,
    p_local jsonb,p_choice text,p_copy_id uuid)
returns jsonb language plpgsql security definer set search_path='' as $$
declare
    actor uuid := auth.uid(); request jsonb; saved cinegraph_private.viewing_resolution_receipts%rowtype;
    incoming public.movie_logs%rowtype; local_record public.movie_logs%rowtype; chosen public.movie_logs%rowtype;
    movie public.library_movies%rowtype; local_id uuid; copy_id uuid; head bigint;
    before_rows jsonb; result_rows jsonb; retired jsonb := '[]'; event jsonb; answer jsonb;
    local_exists boolean := false; compatible boolean; outcome text := 'applied';
begin
    if actor is null then raise exception 'Sign in required' using errcode='42501'; end if;
    if p_operation_id is null or p_remote_log_id is null or p_expected_version is null or p_expected_version<1
        or p_choice not in ('auto','local','incoming','both') or p_choice is null or p_copy_id is null then
        raise exception 'Invalid resolution' using errcode='22023';
    end if;
    request := jsonb_build_object('remote',p_remote_log_id,'version',p_expected_version,'local',p_local,'choice',p_choice,'copy',p_copy_id);
    insert into cinegraph_private.watchlist_heads(owner_id) values(actor) on conflict do nothing;
    perform 1 from cinegraph_private.watchlist_heads where owner_id=actor for update;
    insert into cinegraph_private.viewing_heads(owner_id) values(actor) on conflict do nothing;
    select revision into head from cinegraph_private.viewing_heads where owner_id=actor for update;
    select * into saved from cinegraph_private.viewing_resolution_receipts where owner_id=actor and operation_id=p_operation_id;
    if found then
        if saved.request<>request then raise exception 'Operation identity reused' using errcode='22023'; end if;
        return saved.response;
    end if;
    select * into incoming from public.movie_logs where owner_id=actor and id=p_remote_log_id for update;
    if not found then raise exception 'Viewing unavailable' using errcode='22023'; end if;
    if incoming.deleted_at is not null and exists(select 1 from cinegraph_private.viewing_log_aliases where owner_id=actor and retired_id=incoming.id) then
        select l.* into incoming from public.movie_logs l join cinegraph_private.viewing_log_aliases a
        on a.owner_id=l.owner_id and a.canonical_id=l.id where a.owner_id=actor and a.retired_id=p_remote_log_id;
        outcome := 'conflict';
    end if;
    select * into movie from public.library_movies where owner_id=actor and id=incoming.movie_id;
    if movie.deleted_at is not null then raise exception 'Film unavailable' using errcode='22023'; end if;
    if incoming.version<>p_expected_version or incoming.deleted_at is not null then outcome := 'conflict'; end if;
    if p_local is not null and p_local<>'null'::jsonb then
        local_id := (p_local->>'id')::uuid;
        if local_id is null or (p_local->>'movie_id')::uuid is distinct from incoming.movie_id
            or (p_local->>'owner_id')::uuid is distinct from actor or length(coalesce(p_local->>'review',''))>100000
            or nullif(btrim(p_local->>'source_type'),'') is null
            or ((p_local->>'watched_date') is null and upper(p_local->>'source_type') in ('RATINGS','MANUAL_RATING')) then
            raise exception 'Invalid local viewing' using errcode='22023';
        end if;
        select * into local_record from public.movie_logs where owner_id=actor and id=local_id for update;
        local_exists := found;
        if local_exists and (local_record.movie_id<>incoming.movie_id or local_record.deleted_at is not null) then outcome := 'conflict'; end if;
        if local_exists and local_id<>incoming.id and (
            local_record.watched_date is distinct from (p_local->>'watched_date')::date
            or (local_record.rating is not null and local_record.rating is distinct from (p_local->>'rating')::numeric)
            or (nullif(local_record.review,'') is not null and local_record.review is distinct from nullif(p_local->>'review',''))
        ) then outcome := 'conflict'; end if;
    elsif p_choice<>'incoming' then raise exception 'Local viewing required' using errcode='22023'; end if;
    compatible := (p_local->>'watched_date')::date is not null
        and incoming.watched_date=(p_local->>'watched_date')::date
        and (incoming.rating is null or p_local->>'rating' is null or incoming.rating=(p_local->>'rating')::numeric)
        and (nullif(incoming.review,'') is null or nullif(p_local->>'review','') is null or incoming.review=p_local->>'review');
    if p_choice='auto' and not coalesce(compatible,false) then outcome := 'conflict'; end if;
    before_rows := jsonb_build_array(to_jsonb(incoming));
    if p_local is not null and p_local<>'null'::jsonb then before_rows := before_rows || jsonb_build_array(p_local); end if;
    if outcome='applied' then
        if p_choice in ('local','auto') then
            update public.movie_logs set
                watched_date=(p_local->>'watched_date')::date,
                logged_date=case when p_choice='auto' then coalesce(logged_date,(p_local->>'logged_date')::date) else (p_local->>'logged_date')::date end,
                rating=case when p_choice='auto' then coalesce(rating,(p_local->>'rating')::numeric) else (p_local->>'rating')::numeric end,
                review=case when p_choice='auto' then coalesce(nullif(review,''),nullif(p_local->>'review','')) else nullif(p_local->>'review','') end,
                rated_date=case when p_choice='auto' then coalesce(rated_date,(p_local->>'rated_date')::date) else (p_local->>'rated_date')::date end,
                is_rewatch=case when p_choice='auto' then is_rewatch or coalesce((p_local->>'is_rewatch')::boolean,false) else coalesce((p_local->>'is_rewatch')::boolean,false) end,
                created_at=coalesce(created_at,(p_local->>'created_at')::timestamptz),
                source_type=case when p_choice='auto' then source_type else p_local->>'source_type' end
            where owner_id=actor and id=incoming.id returning * into incoming;
        end if;
        if p_choice in ('incoming','both') then
            update public.movie_logs set source_type=source_type where owner_id=actor and id=incoming.id returning * into incoming;
        end if;
        result_rows := jsonb_build_array(to_jsonb(incoming));
        if p_choice='both' then
            copy_id := case when local_id=incoming.id then p_copy_id else local_id end;
            if exists(select 1 from cinegraph_private.viewing_log_aliases where owner_id=actor and retired_id=copy_id) then
                raise exception 'Viewing already combined; refresh review' using errcode='22023';
            end if;
            if copy_id=incoming.id or (copy_id=p_copy_id and exists(select 1 from public.movie_logs where owner_id=actor and id=copy_id)) then
                raise exception 'Copy identity conflict' using errcode='22023';
            end if;
            insert into public.movie_logs(owner_id,id,movie_id,watched_date,logged_date,rated_date,rating,review,is_rewatch,source_type,created_at)
            values(actor,copy_id,incoming.movie_id,(p_local->>'watched_date')::date,(p_local->>'logged_date')::date,
                (p_local->>'rated_date')::date,(p_local->>'rating')::numeric,nullif(p_local->>'review',''),
                coalesce((p_local->>'is_rewatch')::boolean,false),p_local->>'source_type',(p_local->>'created_at')::timestamptz)
            on conflict(owner_id,id) do update set watched_date=excluded.watched_date,logged_date=excluded.logged_date,
                rated_date=excluded.rated_date,rating=excluded.rating,review=excluded.review,is_rewatch=excluded.is_rewatch,source_type=excluded.source_type,created_at=coalesce(public.movie_logs.created_at,excluded.created_at)
            returning * into chosen;
            result_rows := result_rows || jsonb_build_array(to_jsonb(chosen));
        elsif local_id is not null and local_id<>incoming.id then
            if exists(select 1 from cinegraph_private.viewing_log_aliases where owner_id=actor and retired_id=incoming.id) then
                raise exception 'Viewing already combined; refresh review' using errcode='22023';
            end if;
            update public.movie_logs set deleted_at=clock_timestamp() where owner_id=actor and id=local_id and deleted_at is null;
            insert into cinegraph_private.viewing_log_aliases(owner_id,retired_id,canonical_id) values(actor,local_id,incoming.id)
            on conflict(owner_id,retired_id) do update set canonical_id=excluded.canonical_id;
            retired := jsonb_build_array(local_id);
        end if;
        head := head+1;
        update cinegraph_private.viewing_heads set revision=head where owner_id=actor;
        event := jsonb_build_object('logs',result_rows,'retired',retired,'before',before_rows);
        insert into cinegraph_private.viewing_changes(owner_id,revision,movie,resolution) values(actor,head,to_jsonb(movie),event);
        answer := jsonb_build_object('status','applied','change',jsonb_build_object('revision',head,'movie',to_jsonb(movie),'resolution',event));
    else
        answer := jsonb_build_object('status','conflict','change',jsonb_build_object('revision',head,'movie',to_jsonb(movie),'log',to_jsonb(incoming)));
    end if;
    insert into cinegraph_private.viewing_resolution_receipts values(actor,p_operation_id,request,answer);
    return answer;
end;
$$;
revoke all on function public.resolve_viewing_review(uuid,uuid,bigint,jsonb,text,uuid) from public,anon,authenticated;
grant execute on function public.resolve_viewing_review(uuid,uuid,bigint,jsonb,text,uuid) to authenticated;

create or replace function public.pull_viewing_additions(p_after_revision bigint default 0,p_limit integer default 100)
returns jsonb language plpgsql security definer set search_path='' as $$
declare actor uuid := auth.uid(); result jsonb;
begin
    if actor is null then raise exception 'Sign in required' using errcode='42501'; end if;
    if p_after_revision is null or p_after_revision<0 or p_limit is null or p_limit<1 or p_limit>100 then
        raise exception 'Invalid page' using errcode='22023';
    end if;
    select jsonb_build_object('changes',coalesce(jsonb_agg(to_jsonb(page) order by page.revision),'[]'::jsonb),
        'next_revision',coalesce(max(page.revision),p_after_revision)) into result
    from (select revision,movie,log,resolution from cinegraph_private.viewing_changes where owner_id=actor and revision>p_after_revision
          order by revision limit p_limit) page;
    return result;
end;
$$;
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
    if outcome='applied' and exists(select 1 from cinegraph_private.viewing_log_aliases where owner_id=actor and retired_id=p_log_id) then
        select l.* into viewing from public.movie_logs l join cinegraph_private.viewing_log_aliases a
        on a.owner_id=l.owner_id and a.canonical_id=l.id where a.owner_id=actor and a.retired_id=p_log_id;
        outcome := 'conflict';
    end if;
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


commit;
