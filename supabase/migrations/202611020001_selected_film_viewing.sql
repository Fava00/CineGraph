begin;

create table cinegraph_private.selected_viewing_receipts (
    owner_id uuid not null references auth.users(id) on delete cascade,
    operation_id uuid not null,
    request jsonb not null,
    response jsonb not null,
    primary key(owner_id,operation_id)
);
alter table cinegraph_private.selected_viewing_receipts enable row level security;
revoke all on cinegraph_private.selected_viewing_receipts from public,anon,authenticated;

create function public.append_viewing_to_selected_film(
    p_operation_id uuid, p_movie_id uuid, p_expected_movie_version bigint, p_title text,
    p_year integer, p_log_id uuid, p_watched_date date, p_logged_date date,
    p_is_rewatch boolean, p_source_type text
) returns jsonb language plpgsql security definer set search_path='' as $$
declare
    actor uuid := auth.uid(); request jsonb; saved cinegraph_private.selected_viewing_receipts%rowtype;
    movie public.library_movies%rowtype; head bigint; answer jsonb;
begin
    if actor is null then raise exception 'Sign in required' using errcode='42501'; end if;
    if p_operation_id is null or p_movie_id is null or p_expected_movie_version is null or p_expected_movie_version<1
        or p_title is null or length(btrim(p_title))=0 or length(p_title)>1000 or p_is_rewatch is null
        or p_source_type is null or length(btrim(p_source_type))=0 or length(p_source_type)>100 then
        raise exception 'Invalid selected-film viewing' using errcode='22023';
    end if;
    request := jsonb_build_object('movie_id',p_movie_id,'expected_version',p_expected_movie_version,'title',p_title,
        'year',p_year,'log_id',p_log_id,'watched_date',p_watched_date,'logged_date',p_logged_date,
        'is_rewatch',p_is_rewatch,'source_type',p_source_type);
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
        answer := public.append_viewing(p_operation_id,p_movie_id,p_title,p_year,null,null,null,p_log_id,
            p_watched_date,p_logged_date,p_is_rewatch,p_source_type);
    end if;
    insert into cinegraph_private.selected_viewing_receipts values(actor,p_operation_id,request,answer);
    return answer;
end;
$$;
revoke all on function public.append_viewing_to_selected_film(uuid,uuid,bigint,text,integer,uuid,date,date,boolean,text) from public,anon;
grant execute on function public.append_viewing_to_selected_film(uuid,uuid,bigint,text,integer,uuid,date,date,boolean,text) to authenticated;

create or replace function public.pull_viewing_additions(p_after_revision bigint default 0,p_limit integer default 100)
returns jsonb language plpgsql security definer set search_path='' as $$
declare actor uuid := auth.uid(); result jsonb;
begin
    if actor is null then raise exception 'Sign in required' using errcode='42501'; end if;
    if p_after_revision is null or p_after_revision<0 or p_limit is null or p_limit<1 or p_limit>100 then
        raise exception 'Invalid page' using errcode='22023';
    end if;
    select jsonb_build_object('changes',coalesce(jsonb_agg(to_jsonb(page) order by page.revision),'[]'::jsonb),
        'next_revision',coalesce(max(page.revision),p_after_revision), 'mutation_protocol',3) into result
    from (select revision,movie,log,resolution,mutation from cinegraph_private.viewing_changes where owner_id=actor and revision>p_after_revision
          order by revision limit p_limit) page;
    return result;
end;
$$;
commit;
