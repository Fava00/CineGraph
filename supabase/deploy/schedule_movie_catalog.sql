begin;

create extension if not exists pg_cron;
create extension if not exists pg_net;

do $$
begin
    if not exists (
        select 1 from vault.decrypted_secrets where name = 'cinegraph_catalog_project_url'
            and decrypted_secret ~ '^https://[a-z0-9]+\.supabase\.co$'
    ) then
        raise exception 'Set the CineGraph catalog project URL in Vault before scheduling';
    end if;
end;
$$;

select cron.schedule('cinegraph-movie-catalog', '30 seconds', $job$
    with pending as materialized (
        select decrypted_secret as url, cinegraph_private.issue_movie_catalog_dispatch() as dispatch
        from vault.decrypted_secrets where name = 'cinegraph_catalog_project_url'
            and decrypted_secret ~ '^https://[a-z0-9]+\.supabase\.co$'
    )
    select net.http_post(
        url := pending.url || '/functions/v1/refresh-movie-catalog',
        headers := jsonb_build_object(
            'Content-Type', 'application/json',
            'x-cinegraph-catalog-dispatch', pending.dispatch
        ),
        body := '{}'::jsonb,
        timeout_milliseconds := 55000
    )
    from pending where pending.dispatch is not null;
$job$);

commit;
