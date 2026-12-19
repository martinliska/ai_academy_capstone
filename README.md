# Fabric Assistant: a fabric search agent (PoC)

Ask in plain language, e.g. *"light blue with red pattern 100% cotton for a jacket"*, and get verified
swatch cards back. Each card says whether it is an exact match or what it misses, and the response
explains what the agent did to find it.

Everything runs locally: **Ollama** (gemma4 for parsing, swatch analysis, the agent and summaries;
nomic-embed-text for text vectors), **PostgreSQL 16 + pgvector**, and a small **Python image embedding
service**. No API keys.

Spring Boot 4.2 · Spring AI 2.1 · Java 25 · PostgreSQL 16 + pgvector · Ollama · FastAPI + open_clip

**[docs/WORKFLOW.md](docs/WORKFLOW.md) explains the whole workflow step by step.**

## What the PoC shows

| PoC requirement | How Fabric Assistant does it |
|---|---|
| **1. Data preparation &amp; contextualisation** | Mill catalogues come in as JSON. Each swatch is normalised (`"98% cotone 2% EA"` → cotton 98 / elastane 2, `"9 oz"` → g/m²), its image cropped, and parsed by the Ollama vision LLM into structured colour, pattern and weave. A canonical text gives every fabric one consistent description to embed. |
| **2. RAG pipeline** | Text vectors (nomic-embed-text) and image vectors (FashionSigLIP) stored in pgvector. A single SQL query fuses full-text, text-vector, image-vector, attribute and SKU signals with Reciprocal Rank Fusion. The LLM summary is generated from the retrieved rows only and rejected if it mentions anything that is not in them. |
| **3. Reasoning &amp; reflection** | Every result is verified in code against the request: EXACT, or PARTIAL with caveats. When too few are exact, the agent reviews that report, decides what matters least, loosens it, looks at what came back, and corrects course or stops. |
| **4. Tool calling** | The Ollama LLM drives three tools (Spring AI `@Tool`): `preview_relaxations` (what would each step bring?), `relax_constraint` (loosen one filter and search again) and `review_results`, in a bounded, traced loop. Every call, observation and the agent's explanation are returned in the response. |
| **5. Evaluation** | A 34-prompt golden set scored for relevance (Recall@10, Precision@5), accuracy (Hit@1, relevant SKUs returned as EXACT) and clarity (grounded-summary rate). Run it against the live models via `POST /api/v1/eval/run`, or offline as a test gate. |

```mermaid
flowchart LR
    J[JSON catalogue] --> I["Ingestion<br/>normalise · crop · vision LLM · embed"]
    I --> DB[(PostgreSQL + pgvector)]
    Q[Request] --> P[LLM parser] --> R[Hybrid retrieval] --> V[Verify]
    DB --> R
    V -->|too few exact| A[Search agent] -->|tool: relax_constraint| R
    V --> S[Grounded summary] --> O[Cards + caveats + agent trace]
    A --> S
```

## Prerequisites

| | Version | Check |
|---|---|---|
| Java (JDK) | 25 | `java -version` |
| Docker with Compose | any recent | `docker compose version` |
| Ollama | 0.30.9 or newer (gemma4) | `ollama --version` |
| Hardware | ~16 GB RAM; gemma4 is a 6.6 GB download | |

Maven is not needed: the project ships with the Maven wrapper (`./mvnw`).

## Build and run

**1. Pull the models** (once):

```bash
ollama pull gemma4
```

```bash
ollama pull nomic-embed-text
```

gemma4 is used for everything conversational. It has vision (swatch analysis) and tool calling (the
agent). Make sure Ollama is running (`ollama serve`, or the desktop app).

**2. Start PostgreSQL and the image embedding service:**

```bash
docker compose up -d --build
```

The first build of `image-embeddings` downloads CPU torch and the FashionSigLIP weights (about 1 GB) and
takes a few minutes. Check it is up with `curl localhost:8100/health`.

**3. Build and test the app:**

```bash
./mvnw verify
```

This runs 57 unit tests and 37 integration tests (they start their own pgvector container via
Testcontainers and use scripted or fake models, so they need Docker but not Ollama), including the
offline golden evaluation.

**4. Run it:**

```bash
./mvnw spring-boot:run
```

On first start with an empty database it ingests the two sample catalogues in
[`src/main/resources/sample/`](src/main/resources/sample/): 38 fabrics from two fictional mills. With the
vision model on this takes about 2–3 minutes on an M1 Pro. Follow it in the log (`Ingestion of ...
finished`) or with `curl localhost:8080/api/v1/admin/ingestion/jobs`. The API is on `localhost:8080`.

To build a runnable jar instead: `./mvnw package -DskipTests`, then `java -jar target/fabric-assistant-0.1.0-SNAPSHOT.jar`.

**Starting over:** `docker compose down -v` deletes the database volume. Do this if an earlier version
of the app created the schema with different vector sizes (that version defaulted to 1536-dimensional text
vectors; the PoC uses 768).

## Try it

**A search where the agent has to step in** (only 3 fabrics match everything):

```bash
curl -s localhost:8080/api/v1/fabrics/search -H 'Content-Type: application/json' \
  -d '{"query":"light blue with red pattern 100% cotton for a jacket","limit":10}' | jq '{summary, meta, results: [.results[] | {skuCode, matchType, retrievalTier, caveats}]}'
```

What to look at in the response:

- `parsedCriteria`: what the LLM understood, with `explicitConstraints` and the `inferredGsmRange` from
  the garment;
- `results[]`: `matchType` (EXACT / PARTIAL), `caveats`, `matchReasons`, `retrievalTier` (which step
  found it), `scoreBreakdown`;
- `meta.relaxation`: `NONE`, `AGENT`, `RULES`, or `AGENT+RULES` (the agent found nothing, so the fixed tiers ran too);
- `meta.agent`: `steps` (each tool call with its arguments and observation), `relaxations`, `stopReason`,
  `conclusion` (the agent's explanation), `tokens`;
- `summary` and `meta.summarySource` (`LLM` if the grounded summary was accepted).

**A search that is answered straight away:** `"navy pinstripe suit"`. **A SKU lookup:** `"AUR-1013"`.

**Search by photo** (needs the image service):

```bash
curl -s localhost:8080/api/v1/fabrics/search/by-image -F image=@data/swatches/cropped/aurora/ss27-cotton-linen/aur-1001.png -F query='100% cotton'
```

`GET /api/v1/fabrics/{id}/similar` returns the fabrics that look most like a stored one.

**Run the evaluation against the live models:**

```bash
curl -s -X POST 'localhost:8080/api/v1/eval/run?max=5' | jq 'del(.cases)'
```

Without `max` it runs all 34 prompts (about 12 minutes with gemma4 on an M1 Pro).

**Re-ingest a catalogue** after changing its JSON:

```bash
curl -s localhost:8080/api/v1/admin/ingestion/jobs -H 'Content-Type: application/json' -d '{"millCode":"AURORA"}'
```

The response has a job id; poll `GET /api/v1/admin/ingestion/jobs/{id}`. Options: `catalogueCode`,
`dryRun` (count only, write nothing), `forceReembed` (re-run the models on unchanged swatches).

## Adding a catalogue

1. Put the mill's JSON export somewhere the app can read: an array of swatches, or `{"items": [...]}`.
   Fields: `sku` (required), `composition`, `weight`, `width`, `color`, `accentColors`, `pattern`,
   `weave`, `garment`, `description`, `sourceUrl`, `image` (relative to the JSON file), `extra`. Keep the
   mill's own wording; the normalisers handle it. See
   [`harrow-finch-aw27.json`](src/main/resources/sample/harrow-finch-aw27.json).
2. Add a source under `fabric.ingestion.sources` in
   [`application.yml`](src/main/resources/application.yml) with `mill-code`, `mill-name`,
   `catalogue-code`, `catalogue-name` and `location` (a file path or `classpath:` resource).
3. Restart, then `POST /api/v1/admin/ingestion/jobs` with its `millCode`.

## Measured results

Sample catalogues, M1 Pro with 16 GB, gemma4 + nomic-embed-text through Ollama:

| | |
|---|---|
| Ingestion of 38 swatches with vision parsing and text embeddings | ~2.5 min, 0 errors |
| Search answered without the agent | a few seconds (LLM parsing ~3–7 s, summary ~2 s) |
| Search where the agent runs (preview + relax steps + closing turn) | ~15–30 s, median 23 s |
| Golden eval, **live gemma4** | Recall@10 1.00 · Precision@5 0.247 (max 0.247) · Hit@1 0.97 · 36/42 relevant SKUs EXACT · 34/34 LLM summaries grounded |
| Golden eval, offline (rule parser, hashing embeddings) | Recall@10 1.00 · Precision@5 0.247 (max 0.247) · Hit@1 1.00 · 38/42 relevant SKUs EXACT |

[WORKFLOW.md §5](docs/WORKFLOW.md#evaluation-in-practice-finding-and-fixing-an-agent-weakness) shows how the
live evaluation found an agent weakness (Recall@10 was 0.94, two prompts returned nothing) and how it was
fixed.

Offline, the 4 PARTIAL results all have a `partialOk` reason in the golden set (e.g. tweed is heavier than
the typical jacket range, so its weight caveat is correct). Live, two more are PARTIAL because the vision
model reads their ground colour differently from the mill (camel seen as brown, khaki as tan), and the
image wins on ground colour by design.

## Configuration

All settings are in [`application.yml`](src/main/resources/application.yml). The useful ones:

| Env var | Default | Effect |
|---|---|---|
| `OLLAMA_BASE_URL` | `http://localhost:11434` | Ollama server |
| `OLLAMA_CHAT_MODEL` | `gemma4` | Model for parsing, swatch analysis, the agent and summaries. Needs vision and tool calling (`qwen2.5vl:7b` also works for vision). |
| `OLLAMA_EMBEDDING_MODEL` / `TEXT_EMBEDDING_DIM` | `nomic-embed-text` / `768` | Text embeddings. The dimension is fixed when the schema is first created. |
| `IMAGE_EMBEDDING_URL` | `http://localhost:8100` | Image embedding service; empty turns image vectors off |
| `VLM_ENABLED` | `true` | LLM parsing of each swatch image during ingestion |
| `AGENT_ENABLED` / `AGENT_MAX_STEPS` | `true` / `5` | The search agent and its tool-call budget. Off = fixed relaxation tiers. |
| `LLM_SUMMARY` | `true` | Grounded LLM summary (template otherwise) |
| `AI_TIMEOUT` | `60s` | Per model call |
| `AI_CHAT_PROVIDER` / `AI_EMBEDDING_PROVIDER` | `ollama` | `none` runs the app without that model: rule parser, fixed tiers, template summary, lexical + attribute search |
| `DB_URL` / `DB_USER` / `DB_PASSWORD` | `localhost:5432/fabrics`, `fabrics` / `fabrics` | Database |
| `INGEST_ON_STARTUP` | `true` | Ingest the configured catalogues when the database is empty |

Model versions (vision model + prompt revision, embedding model + prefixes, image model) are stored with
every fabric. Changing one re-processes the swatches on the next sync.

## Tests

```bash
./mvnw test      # 57 unit tests: normalisation, parsing, verification, relaxation steps, fusion, summaries
./mvnw verify    # + 37 integration tests on a Testcontainers pgvector database
```

The model paths are tested without Ollama:

- `SearchAgentIT` drives the agent with a scripted chat model that issues real tool calls against the
  database: the normal loop, the preview, bad tool calls and the step budget, deciding to loosen nothing,
  the empty-result safety net, and falling back to fixed tiers when the model fails.
- `VisionAndLlmIT` covers swatch parsing and query parsing through Spring AI's real structured-output
  handling, including malformed answers and provider failures.
- `ImageSearchIT` uses a fake image service whose vectors come from colour histograms and texture.
- `GoldenEvalIT` is the offline evaluation gate (see [WORKFLOW.md §5](docs/WORKFLOW.md#5-evaluation)).

The image service has its own tests (fake model, no torch):

```bash
cd embedding-service && python3 -m venv .venv && .venv/bin/pip install -r requirements-dev.txt && .venv/bin/python -m pytest tests
```

## Project layout

```
src/main/java/com/fabricassistant/
  ingest/      JSON reading, normalisation, cropping, ingestion jobs, upsert      (1. data preparation)
  normalize/   composition, weight, colour and pattern parsers
  enrich/      vision LLM swatch analysis, text and image embedding clients
  query/       LLM query parser with code checks, rule-based fallback
  search/      hybrid retrieval, RRF, verifier, relaxation steps, summary         (2. RAG, 3. verification)
  agent/       search agent loop and its tools                                    (3. reflection, 4. tool calling)
  eval/        golden-set evaluation                                              (5. evaluation)
  ai/          timeouts, retries and circuit breakers around model calls
  api/         REST controllers
src/main/resources/
  sample/      the two demo catalogues (JSON)
  eval/        golden-queries.json
  db/migration Flyway schema (pgvector, HNSW indexes)
embedding-service/   Python image/text embedding service (FastAPI + open_clip)
docs/WORKFLOW.md     how it all fits together
```

## Limits of the PoC

- Sample data only: two fictional mills, 38 fabrics, with rendered placeholder images. The golden set was
  written alongside it, so it guards against regressions and compares models; it does not measure
  real-world quality.
- The agent triggers whenever the strict search finds fewer than 5 exact matches, which with this small
  catalogue is most requests. That costs ~15–30 s with a local 7.5B model.
- No authentication: the admin and eval endpoints are open. Put them behind Spring Security or a gateway
  before exposing the app.
- Ingestion reads JSON exports only. Other formats (CSV, PDF, web portals) would be new readers that
  produce the same `RawSwatch` records.
