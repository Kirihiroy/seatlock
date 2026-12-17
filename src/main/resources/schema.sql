create table if not exists seats (
    id varchar(16) primary key
);
insert into seats(id) select 'A1' where not exists (select 1 from seats where id='A1');
insert into seats(id) select 'A2' where not exists (select 1 from seats where id='A2');
insert into seats(id) select 'B1' where not exists (select 1 from seats where id='B1');

create table if not exists bookings (
    id uuid primary key,
    seat varchar(16) not null references seats(id),
    request_key varchar(80) not null,
    state varchar(12) not null check (state in ('HELD','CONFIRMED','CANCELLED','EXPIRED')),
    expires_at bigint not null,
    unique(seat,request_key)
);
create index if not exists seat_state on bookings(seat,state);
create table if not exists outbox (
    event_id uuid primary key references bookings(id),
    created_at bigint not null,
    delivered_at bigint
);
create index if not exists pending_events on outbox(delivered_at,created_at);
