alter table ingredients
    add column contains_gluten boolean not null default false;

alter table recipes
    add column generated_for_user_id bigint references users(id) on delete set null;

alter table recipes
    drop constraint if exists recipes_status_check;

alter table recipes
    add constraint recipes_status_check
        check (status in ('DRAFT', 'PUBLISHED', 'AI_GENERATED'));

drop index if exists ux_recipes_name;

create unique index ux_recipes_name
    on recipes (lower(name))
    where status <> 'AI_GENERATED';

create index ix_recipes_generated_for_user
    on recipes (generated_for_user_id)
    where generated_for_user_id is not null;
