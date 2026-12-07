import { Readable } from "node:stream";
import type { Plugin } from "vite";
import { isScenarioId, isScenarioRun, isScenarioTimestamp, scenarioApiRoot, type ScenarioId } from "../src/scenarios/catalog";
import { createScenario } from "./scenario-api";

const idleTimeout = 60 * 60 * 1000;

export function scenarioPlugin(): Plugin {
  const runs = new Map<string, { scenario: ScenarioId; handle: ReturnType<typeof createScenario>; touched: number }>();
  return {
    name: "ticket-scenarios",
    apply: "serve",
    configureServer(server) {
      server.middlewares.use(scenarioApiRoot, async (request, response, next) => {
        try {
          const match = /^\/([^/]+)\/([^/]+)(\/.*)$/.exec(request.url ?? "");
          if (!match) {
            response.writeHead(404).end();
            return;
          }
          const [, run, scenario, path] = match;
          if (!isScenarioRun(run) || !isScenarioId(scenario)) {
            response.writeHead(404).end();
            return;
          }
          const now = Date.now();
          for (const [id, state] of runs) if (now - state.touched >= idleTimeout) runs.delete(id);
          const url = new URL(path, "http://ticket-scenario.test");
          const start = Number(url.searchParams.get("at"));
          const state = runs.get(run) ?? {
            scenario, handle: createScenario(scenario, run, isScenarioTimestamp(start) ? start : now), touched: now,
          };
          if (state.scenario !== scenario) {
            response.writeHead(404).end();
            return;
          }
          state.touched = now;
          runs.set(run, state);

          const headers = new Headers();
          for (const [name, values] of Object.entries(request.headersDistinct)) {
            for (const value of values ?? []) headers.append(name, value);
          }
          const init: RequestInit & { duplex?: "half" } = { method: request.method, headers };
          if (request.method === "POST") {
            init.body = Readable.toWeb(request) as ReadableStream<Uint8Array>;
            init.duplex = "half";
          }
          const result = await state.handle(new Request(url, init));
          if (response.destroyed) return;
          response.writeHead(result.status, { ...Object.fromEntries(result.headers), "X-Scenario-Time": String(state.handle.now()) });
          response.end(Buffer.from(await result.arrayBuffer()));
        } catch (error) {
          next(error);
        }
      });
    },
  };
}
