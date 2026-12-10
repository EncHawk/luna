import { afterEach, expect, spyOn, test } from "bun:test";
import { renderToStaticMarkup } from "react-dom/server";
import { NarratorModels } from "../../web/components/NarratorModels";
import { modelsApi } from "../../web/api/models";
import { hubRepoSchema } from "../../shared/model-library";
const mocks: { mockRestore(): void }[] = [];
afterEach(() => { for (const mock of mocks.splice(0)) mock.mockRestore(); });
test("Settings model manager exposes reference/copy, explicit installs and local runtime controls", () => {
  const html = renderToStaticMarkup(<NarratorModels />);
  for (const text of ["Narrator models", "Installed", "Curated catalog", "Install from Hugging Face", "List GGUF files", "Absolute .gguf path", "Reference", "Copy", "1 GiB", "Run active model now"]) expect(html).toContain(text);
  expect(html).toContain("chess evidence stays on this computer");
});
test("model client supplies the anti-CSRF custom header for both reads and writes", async () => {
  const listing = hubRepoSchema.parse({ repo: "a/b", revision: "a".repeat(40), license: "test", url: "https://huggingface.co/a/b", files: [] });
  const fetcher = spyOn(globalThis, "fetch").mockResolvedValue(Response.json(listing)); mocks.push(fetcher);
  expect(await modelsApi.hub("a/b")).toEqual(listing);
  expect(fetcher.mock.calls[0]).toMatchObject(["/api/models/hf", { method: "POST", headers: { "X-Model-Manager": "1", "Content-Type": "application/json" }, body: '{"repo":"a/b"}' }]);
  fetcher.mockResolvedValue(Response.json({ directory: "/models", installed: [], catalog: [], download: { state: "idle", file: null, bytes: 0, total: 0, speed: 0, eta: null, error: null } }));
  await modelsApi.overview(); expect(fetcher.mock.calls[1]![1]).toMatchObject({ headers: { "X-Model-Manager": "1" } });
});
test("model client surfaces disk/loader errors and respects cancellation", async () => {
  const fetcher = spyOn(globalThis, "fetch").mockResolvedValue(Response.json({ error: { code: "bad_request", message: "Not enough free disk space" } }, { status: 400 })); mocks.push(fetcher);
  const controller = new AbortController(); await expect(modelsApi.action("/install", {}, controller.signal)).rejects.toThrow("Not enough free disk space"); expect(fetcher.mock.calls[0]![1]!.signal).toBe(controller.signal);
});
