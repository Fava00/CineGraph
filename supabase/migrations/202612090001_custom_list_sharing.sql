begin;

create table cinegraph_private.shared_custom_lists (
    owner_id uuid not null references auth.users(id) on delete cascade,
    id uuid not null,
    revision bigint not null check (revision > 0),
    audience text not null check (audience in ('private','friends','public')),
    snapshot jsonb,
    primary key (owner_id,id),
    check ((audience = 'private') = (snapshot is null))
);
alter table cinegraph_private.shared_custom_lists enable row level security;
revoke all on cinegraph_private.shared_custom_lists from public, anon, authenticated;

create function public.save_shared_custom_list(
    p_owner_id uuid, p_id uuid, p_revision bigint, p_audience text, p_snapshot jsonb
)
returns bigint language plpgsql security definer set search_path = '' as $$
declare
    actor uuid := cinegraph_private.people_actor();
    profile_visibility text;
    films jsonb;
    cleaned jsonb;
    saved_revision bigint;
begin
    if actor is distinct from p_owner_id then
        raise exception 'Account changed' using errcode = '42501';
    end if;
    if p_id is null or p_revision is null or p_revision < 1
        or p_audience is null or p_audience not in ('private','friends','public') then
        raise exception 'Invalid list sharing request' using errcode = '22023';
    end if;

    select p.visibility into profile_visibility from public.profiles p where p.owner_id = actor and p.deleted_at is null;
    if p_audience = 'public' and profile_visibility is distinct from 'public' then
        raise exception 'A public profile is required' using errcode = '42501';
    end if;

    if p_audience <> 'private' then
        if p_snapshot is null or pg_column_size(p_snapshot) > 2097152
            or jsonb_typeof(p_snapshot->'name') is distinct from 'string'
            or char_length(btrim(p_snapshot->>'name')) not between 1 and 60
            or jsonb_typeof(p_snapshot->'description') is distinct from 'string'
            or char_length(p_snapshot->>'description') > 500
            or jsonb_typeof(p_snapshot->'ranked') is distinct from 'boolean'
            or jsonb_typeof(p_snapshot->'films') is distinct from 'array' then
            raise exception 'Invalid list snapshot' using errcode = '22023';
        end if;
        if exists (
            select 1 from jsonb_array_elements(p_snapshot->'films') f
            where jsonb_typeof(f->'title') is distinct from 'string'
                or char_length(btrim(f->>'title')) not between 1 and 1000
                or coalesce(f->>'year','') !~ '^[0-9]{1,4}$'
                or (f->>'tmdb_id' is not null and (f->>'tmdb_id') !~ '^[1-9][0-9]{0,9}$')
                or (f->>'poster_path' is not null and (f->>'poster_path') !~ '^/[A-Za-z0-9_.-]{1,120}$')
                or char_length(coalesce(f->>'note','')) > 200
        ) then
            raise exception 'Invalid film snapshot' using errcode = '22023';
        end if;
        select coalesce(jsonb_agg(jsonb_build_object(
            'title', f->>'title', 'year', (f->>'year')::integer,
            'tmdb_id', (f->>'tmdb_id')::bigint, 'poster_path', f->>'poster_path',
            'note', coalesce(f->>'note','')
        ) order by position), '[]'::jsonb) into films
        from jsonb_array_elements(p_snapshot->'films') with ordinality as x(f, position);
        cleaned := jsonb_build_object(
            'name', btrim(p_snapshot->>'name'), 'description', p_snapshot->>'description',
            'ranked', p_snapshot->'ranked', 'films', films
        );
    end if;

    insert into cinegraph_private.shared_custom_lists as a (owner_id,id,revision,audience,snapshot)
    values (actor,p_id,p_revision,p_audience,cleaned)
    on conflict (owner_id,id) do update set
        revision=excluded.revision, audience=excluded.audience, snapshot=excluded.snapshot
    where a.revision < excluded.revision;

    select a.revision into saved_revision from cinegraph_private.shared_custom_lists a
    where a.owner_id=actor and a.id=p_id;
    return saved_revision;
end;
$$;

create function cinegraph_private.can_read_shared_list(p_actor uuid, p_owner uuid, p_audience text)
returns boolean language sql stable set search_path = '' as $$
    select p_actor is not null and p_audience <> 'private' and exists (
        select 1 from public.profiles p
        where p.owner_id = p_owner and p.username is not null and p.deleted_at is null
          and not cinegraph_private.people_has_block(p_actor,p_owner)
          and not cinegraph_private.people_has_block(p_owner,p_actor)
          and (
              p_actor = p_owner
              or (p_audience = 'public' and p.visibility = 'public')
              or (p_audience = 'friends' and cinegraph_private.people_connection(p_actor,p_owner)->>'state' = 'friends')
          )
    );
$$;

create function public.list_shared_custom_lists(p_owner_id uuid, p_after uuid default null)
returns table(id uuid,name text,ranked boolean) language sql stable security definer set search_path = '' as $$
    select s.id, s.snapshot->>'name', (s.snapshot->>'ranked')::boolean
    from cinegraph_private.shared_custom_lists s
    where s.owner_id=p_owner_id and (p_after is null or s.id > p_after)
      and cinegraph_private.can_read_shared_list(cinegraph_private.people_actor(),s.owner_id,s.audience)
    order by s.id
    limit 30;
$$;

create function public.get_shared_custom_list(p_owner_id uuid, p_id uuid)
returns jsonb language sql stable security definer set search_path = '' as $$
    select s.snapshot from cinegraph_private.shared_custom_lists s
    where s.owner_id=p_owner_id and s.id=p_id
      and cinegraph_private.can_read_shared_list(cinegraph_private.people_actor(),s.owner_id,s.audience);
$$;

revoke all on function cinegraph_private.can_read_shared_list(uuid,uuid,text) from public, anon, authenticated;
revoke all on function public.save_shared_custom_list(uuid,uuid,bigint,text,jsonb),
    public.list_shared_custom_lists(uuid,uuid), public.get_shared_custom_list(uuid,uuid) from public, anon, authenticated;
grant execute on function public.save_shared_custom_list(uuid,uuid,bigint,text,jsonb),
    public.list_shared_custom_lists(uuid,uuid), public.get_shared_custom_list(uuid,uuid) to authenticated;

commit;
