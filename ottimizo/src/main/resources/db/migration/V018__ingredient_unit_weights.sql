create table ingredient_unit_weights (
    id bigint generated always as identity primary key,
    ingredient_id bigint not null references ingredients(id) on delete cascade,
    unit varchar(40) not null,
    grams numeric(10,2) not null check (grams > 0),
    source varchar(10) not null check (source in ('ADMIN', 'AI')),
    created_at timestamptz not null default now(),
    constraint uq_ingredient_unit_weights unique (ingredient_id, unit)
);
