begin;

create table cinegraph_private.people_blocks (
    blocker uuid not null references auth.users(id) on delete cascade,
    blocked uuid not null references auth.users(id) on delete cascade,
    primary key (blocker, blocked),
    check (blocker <> blocked)
);
alter table cinegraph_private.people_blocks enable row level security;
revoke all on cinegraph_private.people_blocks from public, anon, authenticated;
create index people_blocks_blocked on cinegraph_private.people_blocks (blocked);

create function cinegraph_private.people_has_block(p_blocker uuid, p_blocked uuid)
returns boolean language sql stable set search_path = '' as $$
    select exists (
        select 1 from cinegraph_private.people_blocks b where b.blocker = p_blocker and b.blocked = p_blocked
    );
$$;
revoke all on function cinegraph_private.people_has_block(uuid,uuid) from public, anon, authenticated;

create or replace function cinegraph_private.people_connection(p_actor uuid, p_target uuid)
returns jsonb language sql stable set search_path = '' as $$
    select case
        when cinegraph_private.people_has_block(p_actor, p_target) then relation || '{"state":"blocked"}'
        when cinegraph_private.people_has_block(p_target, p_actor) then '{"state":"unavailable","revision":null}'::jsonb
        else relation
    end
    from (select coalesce((
        select jsonb_build_object(
            'state', case when f.status <> 'pending' then f.status
                when f.requester = p_actor then 'sent' else 'incoming' end,
            'revision', f.revision
        )
        from cinegraph_private.people_friendships f
        where f.first_owner = least(p_actor, p_target) and f.second_owner = greatest(p_actor, p_target)
    ), '{"state":"none","revision":null}'::jsonb) as relation) value;
$$;

create or replace function public.change_people_connection(p_owner_id uuid, p_action text, p_expected_revision uuid)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare
    actor uuid := cinegraph_private.people_actor();
    first_id uuid := least(actor, p_owner_id);
    second_id uuid := greatest(actor, p_owner_id);
    existing cinegraph_private.people_friendships%rowtype;
    relation jsonb;
    next_status text;
begin
    if p_owner_id is null or p_owner_id = actor or p_action is null
        or p_action not in ('send', 'accept', 'decline', 'cancel', 'remove', 'block', 'unblock') then
        raise exception 'Invalid relationship action' using errcode = '22023';
    end if;
    if not exists (
        select 1 from public.profiles p where p.owner_id = p_owner_id and p.username is not null and p.deleted_at is null
    ) then return null; end if;

    perform pg_advisory_xact_lock(hashtextextended('cinegraph:people:' || first_id::text || ':' || second_id::text, 0));
    relation := cinegraph_private.people_connection(actor, p_owner_id);
    if relation->>'state' = 'unavailable' then return null; end if;
    if (relation->>'revision')::uuid is distinct from p_expected_revision
        or (relation->>'state' = 'blocked' and p_action <> 'unblock') then
        return relation || '{"applied":false}';
    end if;

    select * into existing from cinegraph_private.people_friendships f
    where f.first_owner = first_id and f.second_owner = second_id;
    next_status := case
        when p_action = 'block' then 'none'
        when p_action = 'unblock' and relation->>'state' = 'blocked' then 'none'
        when p_action = 'send' and coalesce(existing.status, 'none') = 'none' then 'pending'
        when p_action = 'accept' and existing.status = 'pending' and existing.requester = p_owner_id then 'friends'
        when p_action = 'decline' and existing.status = 'pending' and existing.requester = p_owner_id then 'none'
        when p_action = 'cancel' and existing.status = 'pending' and existing.requester = actor then 'none'
        when p_action = 'remove' and existing.status = 'friends' then 'none'
    end;
    if next_status is null then return relation || '{"applied":false}'; end if;

    if p_action = 'block' then
        insert into cinegraph_private.people_blocks (blocker, blocked) values (actor, p_owner_id);
    elsif p_action = 'unblock' then
        delete from cinegraph_private.people_blocks b where b.blocker = actor and b.blocked = p_owner_id;
    end if;

    insert into cinegraph_private.people_friendships (first_owner, second_owner, status, requester)
    values (first_id, second_id, next_status, case when next_status = 'pending' then actor end)
    on conflict (first_owner, second_owner) do update
    set status = excluded.status, requester = excluded.requester, revision = excluded.revision;

    return cinegraph_private.people_connection(actor, p_owner_id) || '{"applied":true}';
end;
$$;

create or replace function public.search_people(p_prefix text)
returns table (owner_id uuid, username text, avatar_id text)
language plpgsql stable security definer set search_path = '' as $$
declare
    actor uuid := cinegraph_private.people_actor();
    prefix text := lower(btrim(p_prefix));
begin
    if prefix is null or char_length(prefix) not between 1 and 20 or prefix !~ '^[a-z0-9_.]+$' then
        return;
    end if;

    return query
    select p.owner_id, p.username, p.avatar_id
    from public.profiles p
    where p.owner_id <> actor and p.deleted_at is null and p.username is not null
      and p.username like replace(prefix, '_', chr(92) || '_') || '%' escape chr(92)
      and not cinegraph_private.people_has_block(actor, p.owner_id)
      and not cinegraph_private.people_has_block(p.owner_id, actor)
    order by (p.username = prefix) desc, p.username collate "C"
    limit 25;
end;
$$;

create or replace function public.list_people_connections()
returns table (owner_id uuid, username text, avatar_id text, relationship jsonb)
language plpgsql stable security definer set search_path = '' as $$
declare actor uuid := cinegraph_private.people_actor();
begin
    return query
    select p.owner_id, p.username, p.avatar_id, relation.value
    from cinegraph_private.people_friendships f
    join public.profiles p on p.owner_id = case when f.first_owner = actor then f.second_owner else f.first_owner end
    cross join lateral (select cinegraph_private.people_connection(actor, p.owner_id) as value) relation
    where (f.first_owner = actor or f.second_owner = actor)
      and p.username is not null and p.deleted_at is null
      and relation.value->>'state' not in ('none', 'unavailable')
    order by p.username collate "C";
end;
$$;

create or replace function public.get_people_connection(p_owner_id uuid)
returns jsonb language plpgsql stable security definer set search_path = '' as $$
declare
    actor uuid := cinegraph_private.people_actor();
    relation jsonb := cinegraph_private.people_connection(actor, p_owner_id);
begin
    if relation->>'state' = 'unavailable' or not exists (
        select 1 from public.profiles p where p.owner_id = p_owner_id and p.username is not null and p.deleted_at is null
    ) then return null; end if;
    return relation;
end;
$$;

alter function public.get_people_profile(uuid) set schema cinegraph_private;
revoke all on function cinegraph_private.get_people_profile(uuid) from public, anon, authenticated;

create function public.get_people_profile(p_owner_id uuid)
returns jsonb language plpgsql stable security definer set search_path = '' as $$
declare actor uuid := cinegraph_private.people_actor();
begin
    if cinegraph_private.people_has_block(actor, p_owner_id)
        or cinegraph_private.people_has_block(p_owner_id, actor) then return null; end if;
    return cinegraph_private.get_people_profile(p_owner_id);
end;
$$;

revoke all on function public.get_people_profile(uuid) from public, anon, authenticated;
grant execute on function public.get_people_profile(uuid) to authenticated;

commit;
