alter table ingredients
    add column purchase_unit_label varchar(60),
    add column units_per_package numeric(10,2) check (units_per_package is null or units_per_package > 0);
