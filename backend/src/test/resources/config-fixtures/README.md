# Shared form-validation fixtures

These are synthetic result-attribute documents for every configured test (the seven current demo tests, the HIV Ag/Ab ELISA added in S3.13, the Microbiology culture, and the Dengue NS1 and HIV screen tests retired in S2.15, whose published forms stay for their stored results), with values that are illustrative only (Decision D12). The backend validates them with networknt `json-schema-validator` 3.0.9 in `ConfigContentTest`. The frontend copies the **same files** into its tests and validates them with Ajv 2020 (plan §2.7, S1.13). Both validators must accept and reject exactly the same documents, with the same **normalised field errors** (defined below).

## Layout

```
config-fixtures/<department-code>/<test-code>/
  fixtures.json          # manifest of form version 1
  <case>.json            # one result-attributes document per case
  v<N>/                  # one folder per later form version (v2, v3, ...)
    fixtures.json        # manifest of form version N
    <case>.json
```

Every document in a folder is listed once in that folder's `fixtures.json`, and every listed file exists. `ConfigContentTest` checks both.

Every form version on disk has its own manifest: the test folder holds version 1, and each later version `N` has a `v<N>/` folder (S1.13b added `serology/dengue_ns1/v2/`). The fixtures of a published version are never edited, moved or deleted, just like the version itself (D31). The department config points at the newest version, so the frontend form uses the newest manifest of each test; older manifests prove that results entered on older versions still validate as they did.

## Manifest format (`fixtures.json`)

```json
{
  "x-illustrative": "Synthetic fixture documents; values are illustrative (Decision D12).",
  "note": "…",
  "department": "serology",
  "test": "dengue_ns1",
  "formSchema": "forms/serology/dengue_ns1.v1",
  "fixtures": [
    { "file": "valid-elisa.json", "valid": true, "description": "ELISA with its index value" },
    { "file": "elisa-no-index.json", "valid": false, "description": "ELISA without index value",
      "errors": [ { "path": "/index_value", "keyword": "required" } ] }
  ]
}
```

- `formSchema` is the schema reference of the version these fixtures are for, relative to `src/main/resources/config/`. Add `.schema.json` to get the file name. It must match the folder: version 1 in the test folder, version N in `v<N>/`.
- `valid: true` means the document must produce **no** errors. Such entries have no `errors`.
- `valid: false` means `errors` lists **every** normalised field error the document must produce, no more and no fewer. The order does not matter.
  - `path` is the JSON Pointer of the field the error belongs to.
  - `keyword` is the JSON Schema keyword that failed, as networknt names it.

Each manifest covers at least: one valid document, a missing required field, an out-of-range value, a bad enum code (numeric forms have no enum, so a wrong type stands in), an extra property, and both sides of each conditional rule (Dengue NS1 ELISA index and, from v2, no index for RDT; Syphilis RPR titre). Dengue IgM (S2.15) and the HIV Ag/Ab ELISA (S3.13) also have an `EQUIVOCAL` case: equivocal is not a result code.

## Normalisation rules (cross-validator equivalence)

The two validators report errors differently. They are compared only after both sides are reduced to a set of `(path, keyword)` pairs:

| Rule | Ajv 2020 (frontend) | networknt 3.0.9 (backend) |
| --- | --- | --- |
| Field path of a `required` error | `instancePath + "/" + params.missingProperty` | `instanceLocation + "/" + error.getProperty()` |
| Field path of an `additionalProperties` error | `instancePath + "/" + params.additionalProperty` | `instanceLocation + "/" + error.getProperty()` |
| Field path of any other error | `instancePath` | `instanceLocation` (JSON Pointer path type) |
| `if`/`then`/`else` summary error | **ignore** every error with `keyword === "if"` (Ajv's "must match "then" schema") | not emitted |
| False subschema (e.g. RPR `titre` on a non-reactive result) | keyword `"false schema"` → normalise to `"false"` | keyword `"false"` |

Validator set-up both sides must use:

- **Ajv:** `new Ajv2020({ allErrors: true, strict: true })`, `ajv-formats`, and `addVocabulary` with exactly the keywords in `ConfigContentTest.X_VOCABULARY` (`x-unit`, `x-decimals`, `x-reference-range`, `x-critical-range`, `x-enum-labels`, `x-illustrative`, from S3b.4 the repeatable-group hints `x-item-label`, `x-enum-groups`, `x-eligible-groups`, and from S3b.13 the panel hints of a culture isolate's susceptibility results `x-panels`, `x-panel-exclusions`, `x-urine-only`, `x-breakpoints`, `x-illustrative-panel`).
- **networknt:** a draft 2020-12 dialect that registers those keywords as annotations and rejects every other unknown keyword (`DisallowUnknownKeywordFactory`), with `PathType.JSON_POINTER`. See `ConfigContentTest.strictRegistry()`. By default networknt only logs a warning for unknown keywords, whereas Ajv strict mode throws.

Both treat `8.0` as the integer `8`, so the fixtures never rely on telling the two apart.

The S1.13 resolver tests must apply these rules when they compare Ajv's output with the manifests. The rules define equivalence of normalised field errors, not of raw error objects or messages: messages differ between the validators and are written by our own code.

## Adding or changing a fixture

1. Add the document and its manifest entry in the same change.
2. Run `cd backend && ./mvnw test -Dtest=ConfigContentTest`.
3. Copy the folder to the frontend fixtures and run its resolver tests.
4. A new schema version gets its own fixtures in a new `v<N>/` folder (copy the documents that still apply, add cases for what changed). Never edit fixtures to fit a changed published schema; published versions are immutable.
