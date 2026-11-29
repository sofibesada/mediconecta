// Solo para esta maquina: usa el Chrome instalado en lugar del Chromium de Playwright.
import base from "./playwright.config";
export default { ...base, projects: base.projects!.map((p) => ({ ...p, use: { ...p.use, channel: "chrome" } })) };
