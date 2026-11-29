-- Executar no SQL Editor do Supabase
create table rides (
  id uuid primary key default gen_random_uuid(),
  driver_id uuid not null default auth.uid() references auth.users,
  pix_key text not null, pix_name text not null, pix_city text not null,
  lat double precision, lng double precision, location_at timestamptz,
  active boolean not null default true
);
create table stops (
  id uuid primary key default gen_random_uuid(),
  ride_id uuid not null references rides on delete cascade,
  seq int not null, address text not null,
  lat double precision not null, lng double precision not null,
  eta timestamptz, done_at timestamptz,
  unique (ride_id, seq), unique (ride_id, id)
);
create table passengers (
  id uuid primary key default gen_random_uuid(),
  ride_id uuid not null references rides on delete cascade,
  name text not null, phone text not null,
  amount numeric(10,2) not null check (amount > 0),
  pickup_stop uuid not null, dropoff_stop uuid not null,
  alerted_at timestamptz,
  token uuid not null unique default gen_random_uuid(),
  foreign key (ride_id, pickup_stop) references stops (ride_id, id),
  foreign key (ride_id, dropoff_stop) references stops (ride_id, id)
);
alter table rides enable row level security;
alter table stops enable row level security;
alter table passengers enable row level security;
create policy own_rides on rides for all to authenticated
  using (driver_id = auth.uid()) with check (driver_id = auth.uid());
create policy own_stops on stops for all to authenticated
  using (exists (select 1 from rides r where r.id = ride_id and r.driver_id = auth.uid()));
create policy own_passengers on passengers for all to authenticated
  using (exists (select 1 from rides r where r.id = ride_id and r.driver_id = auth.uid()));

-- Unica consulta aberta ao passageiro: so os dados dele, posicao arredondada (~500 m)
create function passenger_view(p_token uuid) returns json
language sql security definer set search_path = public as $$
  select case when not r.active then json_build_object('active', false) else
  json_build_object(
    'active', true, 'name', p.name, 'amount', p.amount,
    'pix_key', r.pix_key, 'pix_name', r.pix_name, 'pix_city', r.pix_city,
    'lat', round(r.lat / 0.005) * 0.005, 'lng', round(r.lng / 0.005) * 0.005,
    'location_at', r.location_at,
    'pickup', json_build_object('address', a.address, 'lat', a.lat, 'lng', a.lng, 'eta', a.eta, 'done', a.done_at is not null),
    'dropoff', json_build_object('address', b.address, 'lat', b.lat, 'lng', b.lng, 'eta', b.eta, 'done', b.done_at is not null),
    'next', a.done_at is null and (p.alerted_at is not null or a.seq =
      (select min(seq) from stops s where s.ride_id = r.id and s.done_at is null))
  ) end
  from passengers p join rides r on r.id = p.ride_id
  join stops a on a.id = p.pickup_stop join stops b on b.id = p.dropoff_stop
  where p.token = p_token
$$;
revoke all on function passenger_view(uuid) from public;
grant execute on function passenger_view(uuid) to anon, authenticated;

-- Acesso do motorista logado (as regras de linha continuam valendo)
grant select, insert, update, delete on public.rides, public.stops, public.passengers to authenticated;
