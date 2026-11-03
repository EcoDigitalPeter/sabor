// Admin — Receitas: botão "Estimar com IA" no formulário (contra mocks, sem backend).
// Cobre: estimar a partir dos ingredientes, ver o detalhe + total e aplicar os valores ao override.
import { test, expect, type Page } from "@playwright/test";

async function loginAsAdmin(page: Page) {
  await page.goto("/login");
  await page.getByLabel("Email").fill("admin@ottimizo.mz");
  await page.locator("#login-password").fill("password123");
  await page.getByRole("button", { name: "Entrar" }).click();
  await page.waitForURL("**/admin");
}

test.describe("Admin — Receitas — Estimar com IA", () => {
  test("estima, mostra o detalhe e aplica os valores", async ({ page }) => {
    await loginAsAdmin(page);
    await page
      .getByRole("navigation", { name: "Navegação admin" })
      .getByRole("link", { name: "Receitas" })
      .click();
    await page.waitForURL("**/admin/receitas");
    await page.getByRole("button", { name: "Nova receita" }).click();
    await page.waitForURL("**/admin/receitas/nova");

    const estimateButton = page.getByRole("button", { name: "Estimar com IA" });
    await expect(estimateButton).toBeDisabled();

    await page.getByPlaceholder("Pesquisar ingrediente…").fill("Arroz");
    await page.getByRole("button", { name: "Arroz", exact: true }).first().click();
    await page.getByLabel("Quantidade").fill("100");

    await expect(estimateButton).toBeEnabled();
    await estimateButton.click();

    const panel = page.getByLabel("Detalhe da estimativa de calorias");
    await expect(panel).toBeVisible();
    await expect(panel.getByText("Total estimado:")).toBeVisible();

    await page.getByRole("button", { name: "Aplicar estes valores" }).click();
    await expect(page.getByLabel("Calorias (kcal)")).toHaveValue(/^\d+$/);
  });
});
