begin;

revoke select on public.movie_catalog from anon, authenticated;

create index library_movies_active_catalog_id on public.library_movies(tmdb_id)
    where deleted_at is null and tmdb_id is not null;

create table cinegraph_private.movie_catalog_queue (
    tmdb_id bigint primary key check (tmdb_id between 1 and 2147483647),
    watched_priority boolean not null,
    next_attempt_at timestamptz not null default '-infinity',
    failures integer not null default 0
);

create index movie_catalog_queue_due on cinegraph_private.movie_catalog_queue(next_attempt_at);

create table cinegraph_private.movie_catalog_worker (
    singleton boolean primary key check (singleton),
    lease_id uuid,
    lease_until timestamptz not null default '-infinity',
    claimed_ids bigint[] not null default '{}',
    cooldown_until timestamptz not null default '-infinity'
);

insert into cinegraph_private.movie_catalog_worker(singleton) values (true);

create function cinegraph_private.catalog_film_is_tracked(p_tmdb_id bigint)
returns boolean language sql stable set search_path = '' as $$
    select exists (
        select 1 from public.library_movies m
        where m.tmdb_id = p_tmdb_id and m.deleted_at is null and
            (m.is_watched or m.in_watchlist or exists (
                select 1 from public.movie_logs l
                where l.owner_id = m.owner_id and l.movie_id = m.id
                    and l.deleted_at is null and l.rating is not null
            ))
    );
$$;

create function cinegraph_private.enqueue_catalog_film(p_tmdb_id bigint, p_watched boolean)
returns void language sql set search_path = '' as $$
    insert into cinegraph_private.movie_catalog_queue as q(tmdb_id, watched_priority)
    select p_tmdb_id, p_watched where p_tmdb_id between 1 and 2147483647 and not exists (
        select 1 from cinegraph_private.movie_catalog_queue existing
        where existing.tmdb_id = p_tmdb_id and (existing.watched_priority or not p_watched)
    )
    on conflict (tmdb_id) do update set watched_priority = true
    where excluded.watched_priority and not q.watched_priority;
$$;

create function cinegraph_private.enqueue_catalog_library_change()
returns trigger language plpgsql security definer set search_path = '' as $$
begin
    if new.tmdb_id is not null and new.deleted_at is null and
        (new.is_watched or new.in_watchlist or exists (
            select 1 from public.movie_logs l where l.owner_id = new.owner_id and l.movie_id = new.id
                and l.deleted_at is null and l.rating is not null
        )) then
        perform cinegraph_private.enqueue_catalog_film(new.tmdb_id, new.is_watched);
    end if;
    return new;
end;
$$;

create trigger library_movie_catalog_enqueue
after insert or update of tmdb_id, is_watched, in_watchlist, deleted_at on public.library_movies
for each row execute function cinegraph_private.enqueue_catalog_library_change();

create function cinegraph_private.enqueue_catalog_rating()
returns trigger language plpgsql security definer set search_path = '' as $$
begin
    if new.rating is not null and new.deleted_at is null then
        perform cinegraph_private.enqueue_catalog_film(m.tmdb_id, m.is_watched)
        from public.library_movies m where m.owner_id = new.owner_id and m.id = new.movie_id
            and m.tmdb_id is not null and m.deleted_at is null;
    end if;
    return new;
end;
$$;

create trigger movie_log_catalog_enqueue
after insert or update of rating, deleted_at, movie_id on public.movie_logs
for each row execute function cinegraph_private.enqueue_catalog_rating();

insert into cinegraph_private.movie_catalog_queue(tmdb_id, watched_priority, next_attempt_at)
select m.tmdb_id, bool_or(m.is_watched),
    coalesce(max(c.refreshed_at) + interval '90 days', '-infinity')
from public.library_movies m
left join public.movie_catalog c on c.tmdb_id = m.tmdb_id
where m.tmdb_id between 1 and 2147483647 and m.deleted_at is null and
    (m.is_watched or m.in_watchlist or exists (
        select 1 from public.movie_logs l where l.owner_id = m.owner_id and l.movie_id = m.id
            and l.deleted_at is null and l.rating is not null
    ))
group by m.tmdb_id;

create function cinegraph_private.movie_catalog_due()
returns boolean language sql stable set search_path = '' as $$
    select exists (
        select 1 from cinegraph_private.movie_catalog_worker w
        where w.lease_until <= statement_timestamp() and w.cooldown_until <= statement_timestamp()
    ) and exists (
        select 1 from cinegraph_private.movie_catalog_queue q where q.next_attempt_at <= statement_timestamp()
            and cinegraph_private.catalog_film_is_tracked(q.tmdb_id)
    );
$$;

create function public.claim_movie_catalog_batch()
returns jsonb language plpgsql security definer set search_path = '' as $$
declare
    worker cinegraph_private.movie_catalog_worker%rowtype;
    ids bigint[];
    token uuid;
begin
    select * into worker from cinegraph_private.movie_catalog_worker where singleton for update;
    if worker.lease_until > statement_timestamp() or worker.cooldown_until > statement_timestamp() then
        return null;
    end if;
    select array_agg(d.tmdb_id order by d.watched_priority desc, d.next_attempt_at, d.tmdb_id) into ids
    from (
        select q.tmdb_id, q.watched_priority, q.next_attempt_at
        from cinegraph_private.movie_catalog_queue q
        where q.next_attempt_at <= statement_timestamp() and cinegraph_private.catalog_film_is_tracked(q.tmdb_id)
        order by q.watched_priority desc, q.next_attempt_at, q.tmdb_id
        limit 24
    ) d;
    if ids is null then return null; end if;
    token := gen_random_uuid();
    update cinegraph_private.movie_catalog_worker set lease_id = token, claimed_ids = ids,
        lease_until = statement_timestamp() + interval '90 seconds' where singleton;
    return jsonb_build_object('lease_id', token, 'tmdb_ids', ids);
end;
$$;

create function public.finish_movie_catalog_batch(p_lease_id uuid, p_results jsonb, p_cooldown_seconds integer default 0)
returns boolean language plpgsql security definer set search_path = '' as $$
declare
    worker cinegraph_private.movie_catalog_worker%rowtype;
    result record;
    processed bigint[] := '{}';
begin
    select * into worker from cinegraph_private.movie_catalog_worker where singleton for update;
    if p_lease_id is null or worker.lease_id is distinct from p_lease_id
        or worker.lease_until <= statement_timestamp() then return false; end if;
    if jsonb_typeof(p_results) is distinct from 'array' or jsonb_array_length(p_results) > 24
        or p_cooldown_seconds is null or p_cooldown_seconds not between 0 and 604800 then
        raise exception 'Invalid catalog batch' using errcode = '22023';
    end if;
    for result in select * from jsonb_to_recordset(p_results) as r(
        tmdb_id bigint, status text, title text, release_date date, poster_path text, runtime_minutes integer
    ) loop
        if result.tmdb_id is null or not (result.tmdb_id = any(worker.claimed_ids))
            or result.tmdb_id = any(processed) or result.status is null
            or result.status not in ('success', 'retry', 'not_found') then
            raise exception 'Invalid catalog batch result' using errcode = '22023';
        end if;
        processed := array_append(processed, result.tmdb_id);
        if result.status = 'success' then
            insert into public.movie_catalog as c(tmdb_id, title, release_date, poster_path, runtime_minutes, refreshed_at)
            values (result.tmdb_id, result.title, result.release_date, result.poster_path,
                nullif(result.runtime_minutes, 0), statement_timestamp())
            on conflict (tmdb_id) do update set title = excluded.title, release_date = excluded.release_date,
                poster_path = excluded.poster_path, runtime_minutes = coalesce(excluded.runtime_minutes, c.runtime_minutes),
                refreshed_at = excluded.refreshed_at;
        end if;
        update cinegraph_private.movie_catalog_queue q set
            next_attempt_at = statement_timestamp() + case result.status
                when 'success' then interval '90 days'
                when 'not_found' then interval '30 days'
                else least(interval '1 day', interval '5 minutes' * power(2, least(q.failures, 9)))
            end,
            failures = case when result.status = 'retry' then least(q.failures + 1, 10) else 0 end
        where q.tmdb_id = result.tmdb_id;
    end loop;
    update cinegraph_private.movie_catalog_worker set lease_id = null, claimed_ids = '{}',
        lease_until = '-infinity', cooldown_until = statement_timestamp() + make_interval(secs => p_cooldown_seconds)
    where singleton;
    return true;
end;
$$;

revoke all on function cinegraph_private.catalog_film_is_tracked(bigint),
    cinegraph_private.enqueue_catalog_film(bigint, boolean), cinegraph_private.enqueue_catalog_library_change(),
    cinegraph_private.enqueue_catalog_rating(), cinegraph_private.movie_catalog_due() from public, anon, authenticated;

revoke all on function public.claim_movie_catalog_batch(),
    public.finish_movie_catalog_batch(uuid, jsonb, integer) from public, anon, authenticated;
grant execute on function public.claim_movie_catalog_batch(),
    public.finish_movie_catalog_batch(uuid, jsonb, integer) to service_role;

commit;
