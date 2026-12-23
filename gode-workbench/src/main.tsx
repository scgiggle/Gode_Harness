import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import App from "./App";
import { Tooltip } from "./components/Tooltip";
import { WorkbenchPluginProvider } from "./lib/plugins/WorkbenchPluginProvider";
import "./styles.css";

createRoot(document.getElementById("root")!).render(
  <StrictMode>
    <WorkbenchPluginProvider>
      <App />
    </WorkbenchPluginProvider>
    <Tooltip />
  </StrictMode>,
);
