import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";

// In development the dev server forwards API calls to the two services, as nginx does in the container.
const squad = process.env.SQUAD_URL ?? "http://localhost:8081";
const wallet = process.env.WALLET_URL ?? "http://localhost:8082";

export default defineConfig({
  plugins: [react()],
  server: {
    port: 8080,
    strictPort: true,
    proxy: {
      "/api/auth": squad,
      "/api/squads": squad,
      "/api/wallets": wallet,
      "/mock-gateway": wallet,
    },
  },
});
