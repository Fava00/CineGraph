begin;

alter table public.profiles drop constraint profiles_username_check;
alter table public.profiles add constraint profiles_username_format_check check (
    username is null or (
        char_length(username) between 3 and 20
        and username ~ '^[a-z0-9_]+(\.[a-z0-9_]+)*$'
        and username not in ('admin', 'administrator', 'support', 'help', 'official', 'moderator', 'mod', 'cinegraph', 'cinegraph_support', 'cinegraph_admin')
    )
) not valid;

alter table public.profiles drop constraint profiles_visibility_check;
alter table public.profiles add constraint profiles_visibility_check check (visibility in ('private', 'public'));

create function public.profile_username_available(p_username text)
returns boolean language plpgsql security definer set search_path = '' as $$
begin
    if auth.uid() is null then raise exception 'Sign in required' using errcode = '42501'; end if;
    if p_username is null or char_length(p_username) not between 3 and 20
        or p_username !~ '^[a-z0-9_]+(\.[a-z0-9_]+)*$'
        or p_username in ('admin', 'administrator', 'support', 'help', 'official', 'moderator', 'mod', 'cinegraph', 'cinegraph_support', 'cinegraph_admin') then
        return false;
    end if;
    return not exists (select 1 from public.profiles where username = p_username);
end;
$$;

create function public.setup_profile(p_username text, p_avatar_id text default 'default', p_visibility text default 'private')
returns public.profiles language plpgsql security definer set search_path = '' as $$
declare actor uuid := auth.uid(); result public.profiles;
begin
    if actor is null then raise exception 'Sign in required' using errcode = '42501'; end if;
    if p_username is null or char_length(p_username) not between 3 and 20
        or p_username !~ '^[a-z0-9_]+(\.[a-z0-9_]+)*$'
        or p_username in ('admin', 'administrator', 'support', 'help', 'official', 'moderator', 'mod', 'cinegraph', 'cinegraph_support', 'cinegraph_admin')
        or p_avatar_id not in ('default', 'film', 'ticket', 'star', 'popcorn') or p_avatar_id is null
        or p_visibility not in ('private', 'public') or p_visibility is null then
        raise exception 'Invalid profile details' using errcode = '22023';
    end if;
    insert into public.profiles(owner_id, username, avatar_id, visibility)
    values(actor, p_username, p_avatar_id, p_visibility)
    on conflict (owner_id) do update set username = excluded.username, avatar_id = excluded.avatar_id,
        visibility = excluded.visibility where public.profiles.username is null and public.profiles.deleted_at is null
    returning * into result;
    if result.owner_id is null then raise exception 'Profile already exists' using errcode = '23514'; end if;
    return result;
end;
$$;

create function public.update_profile_settings(p_avatar_id text, p_visibility text)
returns public.profiles language plpgsql security definer set search_path = '' as $$
declare actor uuid := auth.uid(); result public.profiles;
begin
    if actor is null then raise exception 'Sign in required' using errcode = '42501'; end if;
    if p_avatar_id is null or p_avatar_id not in ('default', 'film', 'ticket', 'star', 'popcorn')
        or p_visibility is null or p_visibility not in ('private', 'public') then
        raise exception 'Invalid profile settings' using errcode = '22023';
    end if;
    update public.profiles set avatar_id = p_avatar_id, visibility = p_visibility
    where owner_id = actor and username is not null and deleted_at is null returning * into result;
    if result.owner_id is null then raise exception 'Profile setup required' using errcode = '23514'; end if;
    return result;
end;
$$;

revoke all on function public.profile_username_available(text) from public, anon;
revoke all on function public.setup_profile(text, text, text) from public, anon;
revoke all on function public.update_profile_settings(text, text) from public, anon;
grant execute on function public.profile_username_available(text) to authenticated;
grant execute on function public.setup_profile(text, text, text) to authenticated;
grant execute on function public.update_profile_settings(text, text) to authenticated;

commit;
