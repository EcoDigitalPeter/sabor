-- Torna a constraint DEFERRABLE INITIALLY DEFERRED: o Hibernate substitui a
-- lista de passos de uma receita via clear()+addAll() (RecipeService#resolveSteps),
-- o que pode intercalar DELETEs e INSERTs do mesmo flush e colidir
-- temporariamente em (recipe_id, step_order) antes de chegar ao estado final.
-- Com a constraint deferida para o COMMIT, essa colisao intra-transacao deixa
-- de rebentar em "duplicate key value violates unique constraint".
alter table recipe_steps
    drop constraint recipe_steps_recipe_id_step_order_key;

alter table recipe_steps
    add constraint recipe_steps_recipe_id_step_order_key
        unique (recipe_id, step_order)
        deferrable initially deferred;
