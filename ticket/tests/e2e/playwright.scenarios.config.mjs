import { fileURLToPath } from "node:url";
import { defineConfig } from "playwright/test";
import config from "./playwright.config.mjs";

const baseURL = "http://127.0.0.1:4174";

export default defineConfig({
  ...config,
  testMatch: "**/scenarios.spec.mjs",
  use: { ...config.use, baseURL },
  webServer: {
    command: "npm run dev -- --port 4174 --strictPort",
    cwd: fileURLToPath(new URL("../../frontend/", import.meta.url)),
    url: `${baseURL}/scenarios`,
  },
});
