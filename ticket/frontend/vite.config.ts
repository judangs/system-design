import { defineConfig, loadEnv, type ProxyOptions } from "vite";
import { scenarioPlugin } from "./dev/scenario-plugin";

export default defineConfig(({ mode }) => {
  const local = loadEnv(mode, process.cwd(), "");
  const target = process.env.TICKET_API_TARGET ?? local.TICKET_API_TARGET ?? "http://127.0.0.1:8080";
  const paymentToken = process.env.TICKET_MOCK_PAYMENT_CALLBACK_TOKEN
    ?? local.TICKET_MOCK_PAYMENT_CALLBACK_TOKEN
    ?? "local-mock-payment-token";

  const proxy: Record<string, ProxyOptions> = {
    "/api": {
      target,
      changeOrigin: true,
      configure(server) {
        server.on("proxyReq", (outgoing, incoming) => {
          outgoing.removeHeader("X-Mock-Payment-Token");
          if (incoming.method === "POST" && /^\/api\/mock-payments\/[0-9a-f-]{36}\/callback(?:\?|$)/i.test(incoming.url ?? "")) {
            outgoing.setHeader("X-Mock-Payment-Token", paymentToken);
          }
        });
      },
    },
    "/concerts": { target, changeOrigin: true },
  };

  return {
    plugins: [scenarioPlugin()],
    server: { host: "127.0.0.1", proxy },
    preview: { host: "127.0.0.1", proxy },
  };
});
