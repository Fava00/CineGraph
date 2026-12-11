begin;

create policy cinegraph_receive_private_sync_notifications
on realtime.messages for select to authenticated
using (
    extension = 'broadcast'
    and topic = realtime.topic()
    and realtime.topic() = 'cinegraph:library:' || (select auth.uid())::text
);

create function cinegraph_private.notify_library_change()
returns trigger
language plpgsql
security definer
set search_path = ''
as $$
begin
    perform realtime.send('{}'::jsonb, 'changed', 'cinegraph:library:' || new.owner_id::text, true);
    return new;
exception when others then
    return new;
end
$$;

revoke all on function cinegraph_private.notify_library_change() from public, anon, authenticated;

create trigger notify_watchlist_change
after insert on cinegraph_private.watchlist_changes
for each row execute function cinegraph_private.notify_library_change();

create trigger notify_viewing_change
after insert on cinegraph_private.viewing_changes
for each row execute function cinegraph_private.notify_library_change();

commit;
