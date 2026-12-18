import { readFileSync, statSync } from "node:fs";
import { dirname, relative, resolve } from "node:path";
import ts from "typescript";

// Same-layer imports and third-party packages are allowed; this table limits cross-layer edges.
const allowed: Record<string, string[]> = {
  shared: [], "server/chess": ["shared"], "server/engine": ["shared", "server/chess"],
  "server/facts": ["shared", "server/chess", "server/engine"],
  "server/narrator": ["shared", "server/facts"],
  "server/training": ["shared", "server/chess", "server/engine", "server/facts", "server/narrator"],
  "server/prep": ["shared", "server/chess", "server/engine", "server/facts", "server/narrator"],
  "server/review": ["shared", "server/chess", "server/engine", "server/facts", "server/narrator"],
  "server/importers": ["shared", "server/chess", "server/engine", "server/facts", "server/narrator"],
  "server/insights": ["shared", "server/chess", "server/engine", "server/facts", "server/narrator"],
  "server/db": ["shared"], web: ["shared"],
};
function layer(file: string): string {
  const parts = file.split("/");
  return parts[0] === "server" && parts.length > 2 ? parts.slice(0, 2).join("/") : parts[0]!;
}
export async function checkImports(root: string): Promise<string[]> {
  const files: string[] = [];
  for (const folder of ["shared", "server", "web"]) {
    for await (const file of new Bun.Glob("**/*.{ts,tsx}").scan({ cwd: resolve(root, folder), absolute: true })) files.push(file);
  }
  const graph = new Map<string, string[]>();
  const errors: string[] = [];
  for (const file of files) {
    const from = relative(root, file);
    const source = ts.createSourceFile(file, readFileSync(file, "utf8"), ts.ScriptTarget.Latest, true);
    const edges: string[] = [];
    graph.set(file, edges);
    const visit = (node: ts.Node) => {
      let specifier: string | undefined;
      let typeOnly = false;
      if ((ts.isImportDeclaration(node) || ts.isExportDeclaration(node)) && node.moduleSpecifier && ts.isStringLiteral(node.moduleSpecifier)) {
        specifier = node.moduleSpecifier.text;
        typeOnly = ts.isImportDeclaration(node)
          ? !!node.importClause?.isTypeOnly || !!(node.importClause?.namedBindings && ts.isNamedImports(node.importClause.namedBindings) && !node.importClause.name && node.importClause.namedBindings.elements.length && node.importClause.namedBindings.elements.every(e => e.isTypeOnly))
          : node.isTypeOnly;
      } else if (ts.isImportTypeNode(node) && ts.isLiteralTypeNode(node.argument) && ts.isStringLiteral(node.argument.literal)) {
        specifier = node.argument.literal.text;
        typeOnly = true;
      } else if (ts.isImportEqualsDeclaration(node) && ts.isExternalModuleReference(node.moduleReference) && node.moduleReference.expression && ts.isStringLiteral(node.moduleReference.expression)) {
        specifier = node.moduleReference.expression.text;
        typeOnly = node.isTypeOnly;
      } else if (ts.isCallExpression(node) && (node.expression.kind === ts.SyntaxKind.ImportKeyword || node.expression.getText(source) === "require")) {
        const arg = node.arguments[0];
        if (arg && ts.isStringLiteral(arg)) specifier = arg.text;
        else errors.push(`${from}: nonliteral imports cannot be checked`);
      }
      if (specifier) {
        const resolved = ts.resolveModuleName(specifier, file, { moduleResolution: ts.ModuleResolutionKind.Bundler, allowImportingTsExtensions: true }, ts.sys).resolvedModule?.resolvedFileName;
        // Bun's HTML bundler resolves these assets, while TypeScript only knows their declarations.
        const asset = specifier.startsWith(".") && /\.(html|css|svg|sql)$/.test(specifier) ? resolve(dirname(file), specifier) : undefined;
        const existingAsset = asset && statSync(asset, { throwIfNoEntry: false })?.isFile();
        if (!resolved && specifier.startsWith(".") && !existingAsset) errors.push(`${from}: unresolved import ${specifier}`);
        if (resolved && !resolved.includes("/node_modules/")) {
          const to = relative(root, resolved);
          const fromLayer = layer(from), toLayer = layer(to);
          const allow = fromLayer === toLayer ||
            (fromLayer === "server/http" && (to.startsWith("server/") || toLayer === "shared")) ||
            (fromLayer === "server") || (allowed[fromLayer]?.includes(toLayer) ?? false);
          if (!allow) errors.push(`${from}: forbidden import ${to}`);
          if (((fromLayer === "server/facts" && toLayer === "server/engine") ||
               (fromLayer === "server/narrator" && toLayer === "server/facts")) && !typeOnly) {
            errors.push(`${from}: ${toLayer} imports must be type-only`);
          }
          edges.push(resolve(resolved));
        }
      }
      ts.forEachChild(node, visit);
    };
    visit(source);
  }
  const visited = new Set<string>(), active = new Set<string>();
  function walk(file: string) {
    if (active.has(file)) { errors.push(`Import cycle at ${relative(root, file)}`); return; }
    if (visited.has(file)) return;
    active.add(file);
    for (const next of graph.get(file) ?? []) walk(next);
    active.delete(file);
    visited.add(file);
  }
  for (const file of files) walk(file);
  return errors;
}
if (import.meta.main) {
  const errors = await checkImports(process.cwd());
  if (errors.length) { console.error(errors.join("\n")); process.exitCode = 1; }
  else console.log("Import boundaries and cycles: OK");
}
