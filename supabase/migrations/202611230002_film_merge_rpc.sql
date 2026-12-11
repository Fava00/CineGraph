begin;

create function public.merge_account_films(
    p_operation_id uuid, p_source_id uuid, p_source_version bigint,
    p_target_id uuid, p_target_version bigint, p_viewing_revision bigint,
    p_watchlist_revision bigint, p_expected_logs jsonb
) returns jsonb language sql security definer set search_path = '' as $$
    select cinegraph_private.merge_account_films(p_operation_id, p_source_id, p_source_version,
        p_target_id, p_target_version, p_viewing_revision, p_watchlist_revision, p_expected_logs);
$$;
revoke all on function public.merge_account_films(uuid,uuid,bigint,uuid,bigint,bigint,bigint,jsonb) from public, anon, authenticated;

commit;
