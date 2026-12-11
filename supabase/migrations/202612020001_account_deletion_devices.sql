create table public.account_deletion_devices (
    secret_hash text primary key check (secret_hash ~ '^[0-9a-f]{64}$'),
    owner_id uuid not null,
    expires_at timestamptz not null
);

alter table public.account_deletion_devices enable row level security;
revoke all on public.account_deletion_devices from public, anon, authenticated, service_role;
grant select, delete on public.account_deletion_devices to service_role;

create index account_deletion_devices_expiry on public.account_deletion_devices (expires_at);

create function public.register_account_deletion_device(p_hash text, p_owner uuid)
returns boolean
language plpgsql
security definer
set search_path = ''
as $$
begin
    delete from public.account_deletion_devices where expires_at <= now();

    insert into public.account_deletion_devices as device (secret_hash, owner_id, expires_at)
    values (p_hash, p_owner, now() + interval '90 days')
    on conflict (secret_hash) do update set expires_at = excluded.expires_at
    where device.owner_id = excluded.owner_id;
    return found;
end;
$$;

revoke all on function public.register_account_deletion_device(text, uuid) from public, anon, authenticated;
grant execute on function public.register_account_deletion_device(text, uuid) to service_role;
