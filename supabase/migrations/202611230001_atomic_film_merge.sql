begin;

create table cinegraph_private.film_merge_receipts (
    owner_id uuid not null references auth.users(id) on delete cascade,
    operation_id uuid not null,
    request jsonb not null,
    response jsonb not null,
    primary key(owner_id, operation_id)
);
alter table cinegraph_private.film_merge_receipts enable row level security;
revoke all on cinegraph_private.film_merge_receipts from public, anon, authenticated;

create table cinegraph_private.film_merge_log_guards (
    transaction_id bigint not null,
    owner_id uuid not null,
    log_id uuid not null,
    source_movie_id uuid not null,
    target_movie_id uuid not null,
    primary key(transaction_id, owner_id, log_id)
);
alter table cinegraph_private.film_merge_log_guards enable row level security;
revoke all on cinegraph_private.film_merge_log_guards from public, anon, authenticated;

alter table cinegraph_private.viewing_changes add column film_merge jsonb;
alter table cinegraph_private.watchlist_changes add column film_merge jsonb;

create or replace function cinegraph_private.stamp_record()
returns trigger language plpgsql set search_path = '' as $$
begin
    if tg_op = 'INSERT' then
        new.version := 1;
    else
        if new.owner_id <> old.owner_id then
            raise exception 'Record ownership is immutable' using errcode = '23514';
        end if;
        if tg_table_name = 'profiles' then
            if old.username is not null and new.username is distinct from old.username then
                raise exception 'Username is immutable' using errcode = '23514';
            end if;
        end if;
        if (to_jsonb(new)->'id') is distinct from (to_jsonb(old)->'id')
            or (to_jsonb(new)->'list_id') is distinct from (to_jsonb(old)->'list_id')
            or (to_jsonb(new)->'key') is distinct from (to_jsonb(old)->'key') then
            raise exception 'Record identity is immutable' using errcode = '23514';
        end if;
        if (to_jsonb(new)->'movie_id') is distinct from (to_jsonb(old)->'movie_id') then
            if tg_table_name <> 'movie_logs' then
                raise exception 'Record identity is immutable' using errcode = '23514';
            end if;
            if not exists (select 1 from cinegraph_private.film_merge_log_guards g
                where g.transaction_id = txid_current() and g.owner_id = old.owner_id and g.log_id = old.id
                    and g.source_movie_id = old.movie_id and g.target_movie_id = new.movie_id) then
                raise exception 'Record identity is immutable' using errcode = '23514';
            end if;
        end if;
        if tg_table_name = 'ignored_movies' then
            if new.tmdb_id <> old.tmdb_id then
                raise exception 'Record identity is immutable' using errcode = '23514';
            end if;
        end if;
        new.version := old.version + 1;
    end if;
    new.updated_at := clock_timestamp();
    return new;
end;
$$;

create function cinegraph_private.merge_account_films(
    p_operation_id uuid, p_source_id uuid, p_source_version bigint,
    p_target_id uuid, p_target_version bigint, p_viewing_revision bigint,
    p_watchlist_revision bigint, p_expected_logs jsonb
) returns jsonb language plpgsql security definer set search_path = '' as $$
declare
    actor uuid := auth.uid();
    request jsonb;
    receipt cinegraph_private.film_merge_receipts%rowtype;
    source_movie public.library_movies%rowtype;
    target_movie public.library_movies%rowtype;
    source_after public.library_movies%rowtype;
    target_after public.library_movies%rowtype;
    viewing_head bigint;
    watchlist_head bigint;
    expected_logs jsonb;
    actual_logs jsonb;
    before_logs jsonb;
    target_logs jsonb;
    after_logs jsonb;
    merge_event jsonb;
    reason text;
    response jsonb;
begin
    if actor is null then raise exception 'Sign in required' using errcode = '42501'; end if;
    if p_operation_id is null or p_source_id is null or p_target_id is null or p_source_id = p_target_id
        or p_source_version is null or p_source_version < 1 or p_target_version is null or p_target_version < 1
        or p_viewing_revision is null or p_viewing_revision < 0 or p_watchlist_revision is null or p_watchlist_revision < 0
        or jsonb_typeof(p_expected_logs) is distinct from 'array' or jsonb_array_length(p_expected_logs) > 1000 then
        raise exception 'Invalid film merge request' using errcode = '22023';
    end if;
    if exists (select 1 from jsonb_array_elements(p_expected_logs) e
        where jsonb_typeof(e) is distinct from 'object' or not (e ?& array['id','version'])
            or e - array['id','version'] <> '{}'::jsonb or jsonb_typeof(e->'id') <> 'string'
            or jsonb_typeof(e->'version') <> 'number') then
        raise exception 'Invalid expected viewings' using errcode = '22023';
    end if;
    select coalesce(jsonb_agg(jsonb_build_object('id', id, 'version', version) order by id), '[]'::jsonb)
        into expected_logs from jsonb_to_recordset(p_expected_logs) as x(id uuid, version bigint);
    if exists (select 1 from jsonb_to_recordset(p_expected_logs) as x(id uuid, version bigint)
        where id is null or version is null or version < 1)
        or (select count(distinct id) from jsonb_to_recordset(p_expected_logs) as x(id uuid, version bigint)) <> jsonb_array_length(p_expected_logs) then
        raise exception 'Invalid expected viewings' using errcode = '22023';
    end if;
    request := jsonb_build_object('source_id', p_source_id, 'source_version', p_source_version,
        'target_id', p_target_id, 'target_version', p_target_version, 'viewing_revision', p_viewing_revision,
        'watchlist_revision', p_watchlist_revision, 'logs', expected_logs);
    insert into cinegraph_private.watchlist_heads(owner_id) values(actor) on conflict do nothing;
    select revision into watchlist_head from cinegraph_private.watchlist_heads where owner_id = actor for update;
    insert into cinegraph_private.viewing_heads(owner_id) values(actor) on conflict do nothing;
    select revision into viewing_head from cinegraph_private.viewing_heads where owner_id = actor for update;
    select * into receipt from cinegraph_private.film_merge_receipts where owner_id = actor and operation_id = p_operation_id;
    if found then
        if receipt.request <> request then raise exception 'Operation identity reused' using errcode = '22023'; end if;
        return receipt.response;
    end if;
    perform 1 from public.library_movies where owner_id = actor and id in (p_source_id, p_target_id) order by id for update;
    select * into source_movie from public.library_movies where owner_id = actor and id = p_source_id;
    select * into target_movie from public.library_movies where owner_id = actor and id = p_target_id;
    perform 1 from public.movie_logs where owner_id = actor and movie_id in (p_source_id, p_target_id) order by id for update;
    select coalesce(jsonb_agg(jsonb_build_object('id', id, 'version', version) order by id), '[]'::jsonb)
        into actual_logs from public.movie_logs where owner_id = actor and movie_id in (p_source_id, p_target_id);
    if source_movie.id is null or target_movie.id is null or source_movie.deleted_at is not null or target_movie.deleted_at is not null
        or source_movie.version <> p_source_version or target_movie.version <> p_target_version
        or viewing_head <> p_viewing_revision or watchlist_head <> p_watchlist_revision or actual_logs <> expected_logs then
        reason := 'stale_snapshot';
    elsif exists (select 1 from public.movie_logs where owner_id=actor and movie_id in (p_source_id,p_target_id)
        group by movie_id having count(*) > 500) then
        reason := 'snapshot_too_large';
    elsif source_movie.tmdb_id is null or source_movie.tmdb_id is distinct from target_movie.tmdb_id
        or (source_movie.imdb_id is not null and target_movie.imdb_id is not null and source_movie.imdb_id <> target_movie.imdb_id)
        or (source_movie.letterboxd_uri is not null and target_movie.letterboxd_uri is not null and source_movie.letterboxd_uri <> target_movie.letterboxd_uri)
        or exists (select 1 from public.library_movies m where m.owner_id = actor and m.id not in (p_source_id, p_target_id)
            and ((m.tmdb_id is not null and m.tmdb_id = source_movie.tmdb_id)
                or (m.imdb_id is not null and m.imdb_id in (source_movie.imdb_id, target_movie.imdb_id))
                or (m.letterboxd_uri is not null and m.letterboxd_uri in (source_movie.letterboxd_uri, target_movie.letterboxd_uri)))) then
        reason := 'identity_review';
    elsif source_movie.in_watchlist and target_movie.in_watchlist and source_movie.added_date is not null
        and target_movie.added_date is not null and source_movie.added_date <> target_movie.added_date then
        reason := 'watchlist_review';
    elsif exists (select 1 from public.movie_logs l where l.owner_id = actor and l.movie_id in (p_source_id, p_target_id) and l.deleted_at is not null)
        or exists (select 1 from public.movie_logs s join public.movie_logs t on t.owner_id = s.owner_id and t.movie_id = p_target_id
            where s.owner_id = actor and s.movie_id = p_source_id and
                ((s.watched_date is not null and s.watched_date = t.watched_date)
                 or (s.watched_date is null and s.rated_date is null)
                 or (t.watched_date is null and t.rated_date is null)
                 or (s.watched_date is null and s.rated_date is not null and (s.rated_date = t.watched_date or s.rated_date = t.rated_date))
                 or (t.watched_date is null and t.rated_date is not null and (t.rated_date = s.watched_date or t.rated_date = s.rated_date)))) then
        reason := 'viewing_review';
    elsif exists (select 1 from public.list_entries where owner_id = actor and movie_id = p_source_id) then
        reason := 'list_review';
    end if;
    if reason is not null then
        response := jsonb_build_object('status', 'conflict', 'reason', reason,
            'viewing_revision', viewing_head, 'watchlist_revision', watchlist_head);
    else
        select coalesce(jsonb_agg(to_jsonb(l) order by l.id), '[]'::jsonb) into before_logs
            from public.movie_logs l where l.owner_id = actor and l.movie_id = p_source_id;
        select coalesce(jsonb_agg(to_jsonb(l) order by l.id), '[]'::jsonb) into target_logs
            from public.movie_logs l where l.owner_id = actor and l.movie_id = p_target_id;
        insert into cinegraph_private.film_merge_log_guards(transaction_id, owner_id, log_id, source_movie_id, target_movie_id)
            select txid_current(), actor, id, p_source_id, p_target_id from public.movie_logs
            where owner_id = actor and movie_id = p_source_id;
        update public.movie_logs set movie_id = p_target_id where owner_id = actor and movie_id = p_source_id;
        select coalesce(jsonb_agg(to_jsonb(l) order by l.id), '[]'::jsonb) into after_logs
            from public.movie_logs l where l.owner_id = actor and l.id in
                (select g.log_id from cinegraph_private.film_merge_log_guards g where g.transaction_id = txid_current() and g.owner_id = actor);
        delete from cinegraph_private.film_merge_log_guards where transaction_id = txid_current() and owner_id = actor;
        update public.library_movies set is_watched = source_movie.is_watched or target_movie.is_watched,
            in_watchlist = source_movie.in_watchlist or target_movie.in_watchlist,
            added_date = case when source_movie.in_watchlist and not target_movie.in_watchlist then source_movie.added_date
                when target_movie.in_watchlist then coalesce(target_movie.added_date, case when source_movie.in_watchlist then source_movie.added_date end)
                else target_movie.added_date end,
            imdb_id = coalesce(target_movie.imdb_id, source_movie.imdb_id),
            letterboxd_uri = coalesce(target_movie.letterboxd_uri, source_movie.letterboxd_uri)
            where owner_id = actor and id = p_target_id returning * into target_after;
        update public.library_movies set deleted_at = clock_timestamp(), in_watchlist = false, is_watched = false
            where owner_id = actor and id = p_source_id returning * into source_after;
        merge_event := jsonb_build_object('operation_id', p_operation_id, 'source_before', to_jsonb(source_movie),
            'source_after', to_jsonb(source_after), 'target_before', to_jsonb(target_movie), 'target_after', to_jsonb(target_after),
            'viewings_before', before_logs, 'viewings_after', after_logs, 'target_viewings_before', target_logs,
            'source_watched_before', source_movie.is_watched, 'target_watched_before', target_movie.is_watched,
            'target_watched_after', target_after.is_watched);
        watchlist_head := watchlist_head + 1;
        insert into cinegraph_private.watchlist_changes(owner_id, revision, movie, film_merge) values(actor, watchlist_head, to_jsonb(target_after), merge_event);
        watchlist_head := watchlist_head + 1;
        insert into cinegraph_private.watchlist_changes(owner_id, revision, movie, film_merge) values(actor, watchlist_head, to_jsonb(source_after), merge_event);
        update cinegraph_private.watchlist_heads set revision = watchlist_head where owner_id = actor;
        viewing_head := viewing_head + 1;
        insert into cinegraph_private.viewing_changes(owner_id, revision, movie, film_merge)
        values(actor, viewing_head, to_jsonb(target_after), merge_event);
        update cinegraph_private.viewing_heads set revision = viewing_head where owner_id = actor;
        response := jsonb_build_object('status', 'applied', 'source_movie', to_jsonb(source_after),
            'target_movie', to_jsonb(target_after), 'viewing_revision', viewing_head, 'watchlist_revision', watchlist_head);
    end if;
    insert into cinegraph_private.film_merge_receipts(owner_id, operation_id, request, response)
        values(actor, p_operation_id, request, response);
    return response;
end;
$$;
revoke all on function cinegraph_private.merge_account_films(uuid,uuid,bigint,uuid,bigint,bigint,bigint,jsonb) from public, anon, authenticated;

commit;
