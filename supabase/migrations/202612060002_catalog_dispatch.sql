begin;

alter table cinegraph_private.movie_catalog_worker
    add column dispatch_token uuid,
    add column dispatch_until timestamptz not null default '-infinity';

create function cinegraph_private.issue_movie_catalog_dispatch()
returns uuid language plpgsql set search_path = '' as $$
declare
    dispatch uuid;
begin
    perform 1 from cinegraph_private.movie_catalog_worker where singleton for update;
    if not cinegraph_private.movie_catalog_due() then return null; end if;
    update cinegraph_private.movie_catalog_worker
    set dispatch_token = gen_random_uuid(), dispatch_until = statement_timestamp() + interval '25 seconds'
    where singleton and dispatch_until <= statement_timestamp()
    returning dispatch_token into dispatch;
    return dispatch;
end;
$$;

create function public.claim_scheduled_movie_catalog_batch(p_dispatch_token uuid)
returns jsonb language plpgsql security definer set search_path = '' as $$
begin
    update cinegraph_private.movie_catalog_worker
    set dispatch_token = null, dispatch_until = '-infinity'
    where singleton and dispatch_token = p_dispatch_token and dispatch_until > statement_timestamp();
    if not found then return null; end if;
    return public.claim_movie_catalog_batch();
end;
$$;

revoke all on function cinegraph_private.issue_movie_catalog_dispatch() from public, anon, authenticated;
revoke all on function public.claim_scheduled_movie_catalog_batch(uuid) from public, anon, authenticated;
grant execute on function public.claim_scheduled_movie_catalog_batch(uuid) to service_role;

commit;
