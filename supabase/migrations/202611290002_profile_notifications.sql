begin;

create policy cinegraph_receive_private_profile_notifications
on realtime.messages for select to authenticated
using (
    extension = 'broadcast'
    and topic = realtime.topic()
    and realtime.topic() = 'cinegraph:profile:' || (select auth.uid())::text
);

create function cinegraph_private.notify_profile_completed()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
begin
    if new.username is not null and new.deleted_at is null
       and (tg_op = 'INSERT' or old.username is null) then
        perform realtime.send('{}'::jsonb, 'profile_completed', 'cinegraph:profile:' || new.owner_id::text, true);
    end if;
    return new;
exception when others then
    return new;
end
$$;

revoke all on function cinegraph_private.notify_profile_completed() from public, anon, authenticated;

create trigger notify_profile_completed
after insert or update of username on public.profiles
for each row execute function cinegraph_private.notify_profile_completed();

commit;
