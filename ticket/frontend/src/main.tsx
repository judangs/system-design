import { createRoot } from "react-dom/client";
import { App } from "./App";
import "./styles.css";

const root = createRoot(document.getElementById("root")!);
if (import.meta.env.DEV && window.location.pathname === "/scenarios") {
  void import("./scenarios/ScenarioPage").then(({ ScenarioPage }) => root.render(<ScenarioPage />));
} else {
  root.render(<App />);
}
