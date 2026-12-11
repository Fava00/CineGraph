begin;

create schema if not exists cinegraph_private;
revoke all on schema cinegraph_private from public, anon, authenticated;

create table public.profiles (
    owner_id uuid primary key references auth.users(id) on delete cascade,
    username text unique check (username ~ '^[a-z0-9_]{3,30}$'),
    avatar_id text not null default 'default' check (avatar_id in ('default', 'film', 'ticket', 'star', 'popcorn')),
    visibility text not null default 'private' check (visibility = 'private'),
    version bigint not null default 1 check (version > 0),
    updated_at timestamptz not null default clock_timestamp(),
    deleted_at timestamptz
);

create table public.movie_catalog (
    tmdb_id bigint primary key check (tmdb_id > 0),
    title text not null check (length(btrim(title)) > 0),
    release_date date,
    poster_path text,
    runtime_minutes integer check (runtime_minutes >= 0),
    refreshed_at timestamptz not null default clock_timestamp()
);

create table public.library_movies (
    owner_id uuid not null references auth.users(id) on delete cascade,
    id uuid not null,
    tmdb_id bigint check (tmdb_id > 0),
    import_title text not null check (length(btrim(import_title)) > 0),
    import_year integer,
    imdb_id text check (imdb_id ~ '^tt[0-9]+$'),
    letterboxd_uri text,
    is_watched boolean not null default false,
    in_watchlist boolean not null default false,
    added_date date,
    version bigint not null default 1 check (version > 0),
    updated_at timestamptz not null default clock_timestamp(),
    deleted_at timestamptz,
    primary key (owner_id, id)
);

create table public.movie_logs (
    owner_id uuid not null references auth.users(id) on delete cascade,
    id uuid not null,
    movie_id uuid not null,
    watched_date date,
    logged_date date,
    rated_date date,
    rating numeric check (rating between 0.5 and 5 and rating * 2 = trunc(rating * 2)),
    review text,
    is_rewatch boolean not null default false,
    source_type text not null check (length(btrim(source_type)) > 0),
    created_at timestamptz,
    version bigint not null default 1 check (version > 0),
    updated_at timestamptz not null default clock_timestamp(),
    deleted_at timestamptz,
    primary key (owner_id, id),
    foreign key (owner_id, movie_id) references public.library_movies(owner_id, id) on delete cascade
);

create table public.custom_lists (
    owner_id uuid not null references auth.users(id) on delete cascade,
    id uuid not null,
    name text not null check (length(btrim(name)) > 0),
    version bigint not null default 1 check (version > 0),
    updated_at timestamptz not null default clock_timestamp(),
    deleted_at timestamptz,
    primary key (owner_id, id)
);

create unique index custom_lists_active_name on public.custom_lists(owner_id, name) where deleted_at is null;

create table public.list_entries (
    owner_id uuid not null references auth.users(id) on delete cascade,
    list_id uuid not null,
    movie_id uuid not null,
    version bigint not null default 1 check (version > 0),
    updated_at timestamptz not null default clock_timestamp(),
    deleted_at timestamptz,
    primary key (owner_id, list_id, movie_id),
    foreign key (owner_id, list_id) references public.custom_lists(owner_id, id) on delete cascade,
    foreign key (owner_id, movie_id) references public.library_movies(owner_id, id) on delete cascade
);

create table public.ignored_movies (
    owner_id uuid not null references auth.users(id) on delete cascade,
    tmdb_id bigint not null check (tmdb_id > 0),
    title text not null,
    year integer,
    ignored_at timestamptz not null,
    version bigint not null default 1 check (version > 0),
    updated_at timestamptz not null default clock_timestamp(),
    deleted_at timestamptz,
    primary key (owner_id, tmdb_id)
);

create table public.user_preferences (
    owner_id uuid not null references auth.users(id) on delete cascade,
    key text not null check (key in ('language', 'rating_display')),
    value text not null,
    version bigint not null default 1 check (version > 0),
    updated_at timestamptz not null default clock_timestamp(),
    deleted_at timestamptz,
    primary key (owner_id, key),
    check (
        (key = 'language' and value ~ '^[a-z]{2,3}(-[A-Za-z0-9]{2,8})*$')
        or (key = 'rating_display' and value in ('stars', 'ten_point'))
    )
);

create index library_movies_tmdb on public.library_movies(owner_id, tmdb_id);
create index movie_logs_movie on public.movie_logs(owner_id, movie_id);
create index list_entries_movie on public.list_entries(owner_id, movie_id);

create function cinegraph_private.stamp_record()
returns trigger
language plpgsql
set search_path = ''
as $$
begin
    if tg_op = 'INSERT' then
        new.version := 1;
    else
        if new.owner_id <> old.owner_id then
            raise exception 'Record ownership is immutable' using errcode = '23514';
        end if;
        if tg_table_name = 'profiles' then
            if old.username is not null and new.username is distinct from old.username then
                raise exception 'Username is immutable' using errcode = '23514';
            end if;
        end if;
        if (to_jsonb(new)->'id') is distinct from (to_jsonb(old)->'id')
            or (to_jsonb(new)->'list_id') is distinct from (to_jsonb(old)->'list_id')
            or (to_jsonb(new)->'movie_id') is distinct from (to_jsonb(old)->'movie_id')
            or (to_jsonb(new)->'key') is distinct from (to_jsonb(old)->'key') then
            raise exception 'Record identity is immutable' using errcode = '23514';
        end if;
        if tg_table_name = 'ignored_movies' then
            if new.tmdb_id <> old.tmdb_id then
                raise exception 'Record identity is immutable' using errcode = '23514';
            end if;
        end if;
        new.version := old.version + 1;
    end if;
    new.updated_at := clock_timestamp();
    return new;
end;
$$;

revoke all on function cinegraph_private.stamp_record() from public, anon, authenticated;

do $$
declare
    table_name text;
begin
    foreach table_name in array array[
        'profiles', 'library_movies', 'movie_logs', 'custom_lists',
        'list_entries', 'ignored_movies', 'user_preferences'
    ] loop
        execute format('alter table public.%I enable row level security', table_name);
        execute format('revoke all on public.%I from public, anon, authenticated', table_name);
        execute format('grant select on public.%I to authenticated', table_name);
        execute format('grant all on public.%I to service_role', table_name);
        execute format(
            'create policy owner_select on public.%I for select to authenticated using ((select auth.uid()) = owner_id)',
            table_name
        );
        execute format(
            'create policy owner_insert on public.%I for insert to authenticated with check ((select auth.uid()) = owner_id)',
            table_name
        );
        execute format(
            'create policy owner_update on public.%I for update to authenticated using ((select auth.uid()) = owner_id) with check ((select auth.uid()) = owner_id)',
            table_name
        );
        execute format(
            'create policy owner_delete on public.%I for delete to authenticated using ((select auth.uid()) = owner_id)',
            table_name
        );
        execute format(
            'create trigger stamp_record before insert or update on public.%I for each row execute function cinegraph_private.stamp_record()',
            table_name
        );
        execute format('create index %I on public.%I(owner_id, updated_at)', table_name || '_updated', table_name);
    end loop;
end;
$$;

alter table public.movie_catalog enable row level security;
revoke all on public.movie_catalog from public, anon, authenticated;
grant select on public.movie_catalog to authenticated;
grant all on public.movie_catalog to service_role;
create policy catalog_read on public.movie_catalog for select to authenticated using (true);

commit;
