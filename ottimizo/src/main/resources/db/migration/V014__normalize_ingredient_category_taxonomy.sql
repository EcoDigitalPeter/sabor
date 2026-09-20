-- Normaliza ingredients.category para a taxonomia fechada de 6 valores usada
-- pelo frontend (ShoppingCategory, CategoryIcon.tsx) e definida em P-06
-- (docs/plano/02-ui-ux-plan.md §P-06): CEREAIS_E_FARINHAS, PROTEINA,
-- VEGETAIS_E_FOLHAS, LEGUMINOSAS, TEMPEROS_E_OLEOS, OUTROS.
--
-- Ate' aqui o campo era texto livre (admin escrevia manualmente, ex.:
-- "Especiarias", "Horticulas", "Lacteos", "Gorduras e Oleos") e nao batia
-- com o enum fechado que a lista de compras usa para agrupar por categoria
-- -- o grupo ficava sem correspondencia e desaparecia da UI (bug relatado
-- 2026-09-09: GET /me/shopping-list devolvia 27 itens mas a pagina nao
-- mostrava nada). IngredientSheet.tsx passa a usar um <select> fechado nos
-- mesmos 6 valores a partir de agora; esta migracao corrige os dados ja
-- gravados antes dessa mudanca.
update ingredients
set category = case lower(trim(category))
    when 'cereais e farinhas' then 'CEREAIS_E_FARINHAS'
    when 'padaria' then 'CEREAIS_E_FARINHAS'
    when 'proteína' then 'PROTEINA'
    when 'proteina' then 'PROTEINA'
    when 'lácteos' then 'PROTEINA'
    when 'lacteos' then 'PROTEINA'
    when 'vegetais e folhas' then 'VEGETAIS_E_FOLHAS'
    when 'hortículas' then 'VEGETAIS_E_FOLHAS'
    when 'horticulas' then 'VEGETAIS_E_FOLHAS'
    when 'tubérculos' then 'VEGETAIS_E_FOLHAS'
    when 'tuberculos' then 'VEGETAIS_E_FOLHAS'
    when 'leguminosas' then 'LEGUMINOSAS'
    when 'temperos e óleos' then 'TEMPEROS_E_OLEOS'
    when 'temperos e oleos' then 'TEMPEROS_E_OLEOS'
    when 'especiarias' then 'TEMPEROS_E_OLEOS'
    when 'gorduras e óleos' then 'TEMPEROS_E_OLEOS'
    when 'gorduras e oleos' then 'TEMPEROS_E_OLEOS'
    when 'outros' then 'OUTROS'
    when 'fruta' then 'OUTROS'
    when 'bebidas' then 'OUTROS'
    else 'OUTROS'
end
where category not in ('CEREAIS_E_FARINHAS', 'PROTEINA', 'VEGETAIS_E_FOLHAS', 'LEGUMINOSAS', 'TEMPEROS_E_OLEOS', 'OUTROS');

alter table ingredients
    add constraint ingredients_category_check
        check (category in ('CEREAIS_E_FARINHAS', 'PROTEINA', 'VEGETAIS_E_FOLHAS', 'LEGUMINOSAS', 'TEMPEROS_E_OLEOS', 'OUTROS'));
