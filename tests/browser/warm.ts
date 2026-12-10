// Bun 1.3.5 bundles an HTML route lazily and can panic ("Unknown tag: 0") on the first request.
// Fetch every page route once before the browser connects; one retry covers a failed first build.
export async function warmUp(base: URL | string, paths: string[] = ["/"]) {
  for (const path of paths) {
    const url = new URL(path, base);
    for (let attempt = 1; ; attempt++) {
      try { await (await fetch(url)).text(); break; }
      catch (error) { if (attempt >= 2) throw error; }
    }
  }
}
