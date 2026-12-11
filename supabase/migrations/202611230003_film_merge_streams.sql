begin;

create or replace function public.pull_viewing_additions(p_after_revision bigint default 0, p_limit integer default 100)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare actor uuid := auth.uid(); result jsonb;
begin
    if actor is null then raise exception 'Sign in required' using errcode = '42501'; end if;
    if p_after_revision is null or p_after_revision < 0 or p_limit is null or p_limit < 1 or p_limit > 100 then
        raise exception 'Invalid page' using errcode = '22023';
    end if;
    select jsonb_build_object('changes', coalesce(jsonb_agg(to_jsonb(page) order by page.revision), '[]'::jsonb),
        'next_revision', coalesce(max(page.revision), p_after_revision), 'mutation_protocol', 3,
        'complete_viewing', true, 'complete_selected_viewing', true, 'selected_rating', true,
        'film_identity_upload', true, 'film_merge_preview', true) into result
    from (select revision, movie, log, resolution, mutation, film_merge from cinegraph_private.viewing_changes
        where owner_id = actor and revision > p_after_revision order by revision limit p_limit) page;
    return result;
end;
$$;

create or replace function public.pull_watchlist_changes(p_after_revision bigint default 0, p_limit integer default 200)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare actor uuid := auth.uid(); result jsonb;
begin
    if actor is null then raise exception 'Sign in required' using errcode = '42501'; end if;
    if p_after_revision is null or p_after_revision < 0 or p_limit is null or p_limit < 1 or p_limit > 500 then
        raise exception 'Invalid change page' using errcode = '22023';
    end if;
    select jsonb_build_object('changes', coalesce(jsonb_agg(to_jsonb(page) order by page.revision), '[]'::jsonb),
        'next_revision', coalesce(max(page.revision), p_after_revision)) into result
    from (select revision, movie, film_merge from cinegraph_private.watchlist_changes
        where owner_id = actor and revision > p_after_revision order by revision limit p_limit) page;
    return result;
end;
$$;

commit;
