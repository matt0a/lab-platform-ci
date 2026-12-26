// Cross-check of ajv-strict-cases.json against the frontend's Ajv 2020 in strict mode (the set-up of plan §2.7).
// Run from the repository root after `npm install` in frontend/:
//   node backend/src/test/resources/schema-conventions/check-with-ajv.mjs [repo root] [checkout with frontend/node_modules]
// Prints one line per case and per real form schema; exits 1 if Ajv accepts a case or rejects a real schema.
import { createRequire } from "node:module";
import { readFileSync, readdirSync } from "node:fs";
import { join, resolve } from "node:path";

const root = resolve(process.argv[2] ?? ".");
const modules = resolve(process.argv[3] ?? root);
const require = createRequire(join(modules, "frontend", "package.json"));
const Ajv2020 = require("ajv/dist/2020").default;
const addFormats = require("ajv-formats").default ?? require("ajv-formats");

const X_VOCABULARY = [
  "x-unit", "x-decimals", "x-reference-range", "x-critical-range", "x-enum-labels", "x-illustrative",
  "x-item-label", "x-enum-groups", "x-eligible-groups",
];

function compiles(schema) {
  const ajv = new Ajv2020({ allErrors: true, strict: true, logger: false });
  addFormats(ajv);
  ajv.addVocabulary(X_VOCABULARY);
  try {
    ajv.compile(schema);
    return { ok: true };
  } catch (error) {
    return { ok: false, message: error.message };
  }
}

let failed = false;
const here = join(root, "backend", "src", "test", "resources", "schema-conventions");
const { cases } = JSON.parse(readFileSync(join(here, "ajv-strict-cases.json"), "utf8"));
for (const { name, schema } of cases) {
  const result = compiles(schema);
  console.log(`${result.ok ? "ACCEPTED (unexpected)" : "rejected"}: ${name}${result.ok ? "" : ` -- ${result.message}`}`);
  failed ||= result.ok;
}

const forms = join(root, "backend", "src", "main", "resources", "config", "forms");
for (const department of readdirSync(forms)) {
  for (const file of readdirSync(join(forms, department)).filter((f) => f.endsWith(".schema.json"))) {
    const result = compiles(JSON.parse(readFileSync(join(forms, department, file), "utf8")));
    console.log(`${result.ok ? "compiles" : "REJECTED (unexpected)"}: ${department}/${file}${result.ok ? "" : ` -- ${result.message}`}`);
    failed ||= !result.ok;
  }
}
process.exit(failed ? 1 : 0);
