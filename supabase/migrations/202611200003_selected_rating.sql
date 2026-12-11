begin;

create function public.append_rating_to_selected_film(
    p_operation_id uuid, p_movie_id uuid, p_expected_movie_version bigint,
    p_title text, p_year integer, p_log_id uuid, p_logged_date date, p_rated_date date,
    p_rating numeric, p_review text, p_source_type text, p_created_at timestamptz
) returns jsonb language plpgsql security definer set search_path='' as $$
declare
    actor uuid := auth.uid();
    request jsonb;
    saved cinegraph_private.selected_viewing_receipts%rowtype;
    movie public.library_movies%rowtype;
    head bigint;
    answer jsonb;
begin
    if actor is null then raise exception 'Sign in required' using errcode='42501'; end if;
    if p_operation_id is null or p_movie_id is null or p_expected_movie_version is null or p_expected_movie_version<1
        or p_log_id is null or p_title is null or length(btrim(p_title))=0 or length(p_title)>1000
        or p_source_type is null or upper(p_source_type) not in ('RATINGS','MANUAL_RATING')
        or length(p_review)>100000 or (p_rating is not null and
        (p_rating<0.5 or p_rating>5 or p_rating*2<>trunc(p_rating*2)))
        or (p_created_at is not null and not isfinite(p_created_at))
        or (p_logged_date is not null and not isfinite(p_logged_date))
        or (p_rated_date is not null and not isfinite(p_rated_date)) then
        raise exception 'Invalid selected-film rating' using errcode='22023';
    end if;
    request := jsonb_build_object('kind','selected_rating','movie_id',p_movie_id,'expected_version',p_expected_movie_version,
        'title',p_title,'year',p_year,'log_id',p_log_id,'logged_date',p_logged_date,'rated_date',p_rated_date,
        'rating',p_rating,'review',p_review,'source_type',p_source_type,'created_at',p_created_at);
    insert into cinegraph_private.watchlist_heads(owner_id) values(actor) on conflict do nothing;
    perform 1 from cinegraph_private.watchlist_heads where owner_id=actor for update;
    select * into saved from cinegraph_private.selected_viewing_receipts where owner_id=actor and operation_id=p_operation_id;
    if found then
        if saved.request<>request then raise exception 'Operation identity reused' using errcode='22023'; end if;
        return saved.response;
    end if;
    insert into cinegraph_private.viewing_heads(owner_id) values(actor) on conflict do nothing;
    select revision into head from cinegraph_private.viewing_heads where owner_id=actor for update;
    select * into movie from public.library_movies where owner_id=actor and id=p_movie_id for update;
    if not found or movie.deleted_at is not null or movie.version<>p_expected_movie_version then
        answer := jsonb_build_object('status','conflict','movie',case when movie.id is null then null else to_jsonb(movie) end,
            'log',null,'revision',head);
    else
        answer := public.append_rating_only(p_operation_id,p_movie_id,p_title,p_year,null,null,null,p_log_id,
            p_logged_date,p_rated_date,p_rating,p_review,p_source_type,p_created_at);
    end if;
    insert into cinegraph_private.selected_viewing_receipts values(actor,p_operation_id,request,answer);
    return answer;
end;
$$;
revoke all on function public.append_rating_to_selected_film(uuid,uuid,bigint,text,integer,uuid,date,date,numeric,text,text,timestamptz) from public,anon;
grant execute on function public.append_rating_to_selected_film(uuid,uuid,bigint,text,integer,uuid,date,date,numeric,text,text,timestamptz) to authenticated;

create or replace function public.pull_viewing_additions(p_after_revision bigint default 0,p_limit integer default 100)
returns jsonb language plpgsql security definer set search_path='' as $$
declare actor uuid := auth.uid(); result jsonb;
begin
    if actor is null then raise exception 'Sign in required' using errcode='42501'; end if;
    if p_after_revision is null or p_after_revision<0 or p_limit is null or p_limit<1 or p_limit>100 then
        raise exception 'Invalid page' using errcode='22023';
    end if;
    select jsonb_build_object('changes',coalesce(jsonb_agg(to_jsonb(page) order by page.revision),'[]'::jsonb),
        'next_revision',coalesce(max(page.revision),p_after_revision), 'mutation_protocol',3,'complete_viewing',true,'complete_selected_viewing',true,'selected_rating',true) into result
    from (select revision,movie,log,resolution,mutation from cinegraph_private.viewing_changes where owner_id=actor and revision>p_after_revision
          order by revision limit p_limit) page;
    return result;
end;
$$;
commit;
