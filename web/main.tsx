import { createRoot } from "react-dom/client";
import { App } from "./App";
import "./styles/tokens.css";
import "./styles/layout.css";
import "./styles/board.css";
import "./styles/frame.css";
import "./styles/skin.css";

createRoot(document.getElementById("root")!).render(<App />);
