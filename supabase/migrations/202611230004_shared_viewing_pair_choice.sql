begin;

create table cinegraph_private.viewing_pair_choice_receipts (
    owner_id uuid not null references auth.users(id) on delete cascade,
    operation_id uuid not null,
    request jsonb not null,
    response jsonb not null,
    primary key(owner_id, operation_id)
);
alter table cinegraph_private.viewing_pair_choice_receipts enable row level security;
revoke all on cinegraph_private.viewing_pair_choice_receipts from public, anon, authenticated;

create function cinegraph_private.resolve_viewing_pair(
    p_operation_id uuid, p_movie_id uuid, p_movie_version bigint,
    p_source_id uuid, p_source_version bigint, p_target_id uuid, p_target_version bigint,
    p_choice text
) returns jsonb language plpgsql security definer set search_path = '' as $$
declare
    actor uuid := auth.uid();
    request jsonb;
    receipt cinegraph_private.viewing_pair_choice_receipts%rowtype;
    movie public.library_movies%rowtype;
    source_log public.movie_logs%rowtype;
    target_log public.movie_logs%rowtype;
    winner public.movie_logs%rowtype;
    loser public.movie_logs%rowtype;
    head bigint;
    before_rows jsonb;
    result_rows jsonb;
    retired jsonb := '[]'::jsonb;
    event jsonb;
    response jsonb;
    reason text;
begin
    if actor is null then raise exception 'Sign in required' using errcode = '42501'; end if;
    if p_operation_id is null or p_movie_id is null or p_movie_version is null or p_movie_version < 1
        or p_source_id is null or p_target_id is null or p_source_id = p_target_id
        or p_source_version is null or p_source_version < 1 or p_target_version is null or p_target_version < 1
        or p_choice is null or p_choice not in ('source','target','combine','both') then
        raise exception 'Invalid viewing choice' using errcode = '22023';
    end if;
    request := jsonb_build_object('movie_id', p_movie_id, 'movie_version', p_movie_version,
        'source_id', p_source_id, 'source_version', p_source_version,
        'target_id', p_target_id, 'target_version', p_target_version, 'choice', p_choice);
    insert into cinegraph_private.watchlist_heads(owner_id) values(actor) on conflict do nothing;
    perform 1 from cinegraph_private.watchlist_heads where owner_id = actor for update;
    insert into cinegraph_private.viewing_heads(owner_id) values(actor) on conflict do nothing;
    select revision into head from cinegraph_private.viewing_heads where owner_id = actor for update;
    select * into receipt from cinegraph_private.viewing_pair_choice_receipts where owner_id = actor and operation_id = p_operation_id;
    if found then
        if receipt.request <> request then raise exception 'Operation identity reused' using errcode = '22023'; end if;
        return receipt.response;
    end if;
    select * into movie from public.library_movies where owner_id = actor and id = p_movie_id for update;
    perform 1 from public.movie_logs where owner_id = actor and id in (p_source_id, p_target_id) order by id for update;
    select * into source_log from public.movie_logs where owner_id = actor and id = p_source_id;
    select * into target_log from public.movie_logs where owner_id = actor and id = p_target_id;
    if movie.id is null or movie.deleted_at is not null or movie.version <> p_movie_version
        or source_log.id is null or target_log.id is null or source_log.deleted_at is not null or target_log.deleted_at is not null
        or source_log.movie_id <> p_movie_id or target_log.movie_id <> p_movie_id
        or source_log.version <> p_source_version or target_log.version <> p_target_version then
        reason := 'stale_snapshot';
    elsif exists (select 1 from cinegraph_private.viewing_log_aliases where owner_id = actor and
        (retired_id in (p_source_id, p_target_id) or canonical_id in (p_source_id, p_target_id))) then
        reason := 'identity_review';
    elsif p_choice = 'combine' and (
        (source_log.watched_date is not null and target_log.watched_date is not null and source_log.watched_date <> target_log.watched_date)
        or (source_log.logged_date is not null and target_log.logged_date is not null and source_log.logged_date <> target_log.logged_date)
        or (source_log.rated_date is not null and target_log.rated_date is not null and source_log.rated_date <> target_log.rated_date)
        or (source_log.rating is not null and target_log.rating is not null and source_log.rating <> target_log.rating)
        or (nullif(source_log.review, '') is not null and nullif(target_log.review, '') is not null and source_log.review <> target_log.review)
        or (source_log.created_at is not null and target_log.created_at is not null and source_log.created_at <> target_log.created_at)
        or source_log.source_type <> target_log.source_type) then
        reason := 'incompatible_details';
    end if;
    if reason is not null then
        response := jsonb_build_object('status', 'conflict', 'reason', reason, 'revision', head);
    else
        before_rows := jsonb_build_array(to_jsonb(source_log), to_jsonb(target_log));
        if p_choice = 'both' then
            result_rows := before_rows;
        else
            if p_choice = 'source' then winner := source_log; loser := target_log;
            else winner := target_log; loser := source_log; end if;
            if p_choice = 'combine' then
                update public.movie_logs set watched_date = coalesce(target_log.watched_date, source_log.watched_date),
                    logged_date = coalesce(target_log.logged_date, source_log.logged_date),
                    rated_date = coalesce(target_log.rated_date, source_log.rated_date),
                    rating = coalesce(target_log.rating, source_log.rating),
                    review = coalesce(nullif(target_log.review, ''), nullif(source_log.review, '')),
                    is_rewatch = target_log.is_rewatch or source_log.is_rewatch,
                    created_at = coalesce(target_log.created_at, source_log.created_at)
                    where owner_id = actor and id = winner.id returning * into winner;
            else
                update public.movie_logs set source_type = source_type where owner_id = actor and id = winner.id returning * into winner;
            end if;
            update public.movie_logs set deleted_at = clock_timestamp() where owner_id = actor and id = loser.id;
            insert into cinegraph_private.viewing_log_aliases(owner_id, retired_id, canonical_id) values(actor, loser.id, winner.id);
            result_rows := jsonb_build_array(to_jsonb(winner));
            retired := jsonb_build_array(loser.id);
        end if;
        head := head + 1;
        update cinegraph_private.viewing_heads set revision = head where owner_id = actor;
        event := jsonb_build_object('logs', result_rows, 'retired', retired, 'before', before_rows, 'pair_choice', true);
        insert into cinegraph_private.viewing_changes(owner_id, revision, movie, resolution) values(actor, head, to_jsonb(movie), event);
        response := jsonb_build_object('status', 'applied', 'change',
            jsonb_build_object('revision', head, 'movie', to_jsonb(movie), 'resolution', event));
    end if;
    insert into cinegraph_private.viewing_pair_choice_receipts(owner_id, operation_id, request, response)
        values(actor, p_operation_id, request, response);
    return response;
end;
$$;
revoke all on function cinegraph_private.resolve_viewing_pair(uuid,uuid,bigint,uuid,bigint,uuid,bigint,text) from public, anon, authenticated;

create function public.resolve_viewing_pair(
    p_operation_id uuid, p_movie_id uuid, p_movie_version bigint,
    p_source_id uuid, p_source_version bigint, p_target_id uuid, p_target_version bigint,
    p_choice text
) returns jsonb language sql security definer set search_path = '' as $$
    select cinegraph_private.resolve_viewing_pair(p_operation_id, p_movie_id, p_movie_version,
        p_source_id, p_source_version, p_target_id, p_target_version, p_choice);
$$;
revoke all on function public.resolve_viewing_pair(uuid,uuid,bigint,uuid,bigint,uuid,bigint,text) from public, anon, authenticated;

commit;
