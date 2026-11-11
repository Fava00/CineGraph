begin;

create function public.restore_deleted_library_movie(p_operation_id uuid, p_movie_id uuid, p_expected_version bigint)
returns jsonb language plpgsql security definer set search_path='' as $$
declare
    actor uuid := auth.uid(); request jsonb; saved cinegraph_private.watchlist_receipts%rowtype;
    movie public.library_movies%rowtype; head bigint; answer jsonb; outcome text := 'applied';
begin
    if actor is null then raise exception 'Sign in required' using errcode='42501'; end if;
    if p_operation_id is null or p_movie_id is null or p_expected_version is null or p_expected_version < 1 then
        raise exception 'Invalid film restoration' using errcode='22023';
    end if;
    request := jsonb_build_object('kind','restore_deleted_library_movie','movie_id',p_movie_id,'expected_version',p_expected_version);
    insert into cinegraph_private.watchlist_heads(owner_id) values(actor) on conflict do nothing;
    select revision into head from cinegraph_private.watchlist_heads where owner_id=actor for update;
    select * into saved from cinegraph_private.watchlist_receipts where owner_id=actor and operation_id=p_operation_id;
    if found then
        if saved.request <> request then raise exception 'Operation identity reused' using errcode='22023'; end if;
        return saved.response;
    end if;
    select * into movie from public.library_movies where owner_id=actor and id=p_movie_id for update;
    if not found then outcome := 'unavailable';
    elsif movie.version <> p_expected_version or movie.deleted_at is null then outcome := 'conflict';
    else
        update public.library_movies set deleted_at=null where owner_id=actor and id=p_movie_id returning * into movie;
        head := head + 1;
        update cinegraph_private.watchlist_heads set revision=head where owner_id=actor;
        insert into cinegraph_private.watchlist_changes(owner_id,revision,movie) values(actor,head,to_jsonb(movie));
    end if;
    answer := jsonb_build_object('status',outcome,'movie',case when movie.id is null then null else to_jsonb(movie) end,'revision',head);
    insert into cinegraph_private.watchlist_receipts values(actor,p_operation_id,request,answer);
    return answer;
end;
$$;
revoke all on function public.restore_deleted_library_movie(uuid,uuid,bigint) from public,anon;
grant execute on function public.restore_deleted_library_movie(uuid,uuid,bigint) to authenticated;

create or replace function public.pull_viewing_additions(p_after_revision bigint default 0,p_limit integer default 100)
returns jsonb language plpgsql security definer set search_path='' as $$
declare actor uuid := auth.uid(); result jsonb;
begin
    if actor is null then raise exception 'Sign in required' using errcode='42501'; end if;
    if p_after_revision is null or p_after_revision<0 or p_limit is null or p_limit<1 or p_limit>100 then
        raise exception 'Invalid page' using errcode='22023';
    end if;
    select jsonb_build_object('changes',coalesce(jsonb_agg(to_jsonb(page) order by page.revision),'[]'::jsonb),
        'next_revision',coalesce(max(page.revision),p_after_revision), 'mutation_protocol',2) into result
    from (select revision,movie,log,resolution,mutation from cinegraph_private.viewing_changes where owner_id=actor and revision>p_after_revision
          order by revision limit p_limit) page;
    return result;
end;
$$;
commit;
