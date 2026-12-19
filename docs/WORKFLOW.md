# How Fabric Assistant works

Fabric Assistant is a proof of concept of a retrieval agent. A tailor asks in plain language
(*"light blue with red pattern 100% cotton for a jacket"*). The agent turns that into structured
criteria, retrieves fabrics from PostgreSQL + pgvector, checks every result in code against the request,
decides by itself which constraints to loosen when too little matches, and explains what it returns.
Everything runs locally: Ollama for the language and embedding models, a small Python service for image
vectors.

This document follows one catalogue and one request through the system. [README.md](../README.md) covers
building and running it.

| PoC requirement | Where it lives | Section |
|---|---|---|
| 1. Data preparation &amp; contextualisation | JSON ingestion: normalise, crop, LLM swatch parsing, canonical text | [1](#1-ingestion-data-preparation--contextualisation) |
| 2. RAG pipeline design | Text + image embeddings in pgvector, hybrid retrieval with RRF, grounded summary | [2](#2-retrieval-the-rag-pipeline) |
| 3. Reasoning &amp; reflection | Code verifier + search agent that reviews its results and corrects course | [3](#3-verification-and-reflection) |
| 4. Tool-calling mechanisms | `preview_relaxations` / `relax_constraint` / `review_results` tools, LLM-driven loop | [4](#4-the-search-agent-tool-calling) |
| 5. Evaluation | Golden set, Recall@10 / Precision@5 / Hit@1, EXACT rate, grounded-summary rate | [5](#5-evaluation) |

```mermaid
flowchart LR
    subgraph Ingestion
        J[JSON export] --> N[Normalise specs]
        N --> C[Crop swatch]
        C --> V["Ollama vision LLM<br/>parses the swatch"]
        V --> T[Canonical text]
        T --> E1["Ollama nomic-embed-text"]
        C --> E2["Image embedding service<br/>FashionSigLIP"]
        E1 --> DB[(PostgreSQL + pgvector)]
        E2 --> DB
    end
    subgraph Search
        Q[Tailor's request] --> P["Ollama LLM parses<br/>(rules as fallback)"]
        P --> R["Hybrid retrieval<br/>lexical + vectors + attributes"]
        DB --> R
        R --> VER[Verify in code]
        VER -->|too few exact| A["Search agent<br/>tool calls"]
        A -->|relax_constraint| R
        VER -->|enough| S["Grounded LLM summary"]
        A --> S
        S --> OUT[Swatch cards + caveats + trace]
    end
```

## 1. Ingestion: data preparation &amp; contextualisation

Code: [`ingest/IngestionService`](../src/main/java/com/fabricassistant/ingest/IngestionService.java)

Every catalogue is one JSON export listed under `fabric.ingestion.sources` in
[`application.yml`](../src/main/resources/application.yml). On first start with an empty database every
source is ingested; afterwards `POST /api/v1/admin/ingestion/jobs` re-syncs one. Each swatch goes through:

1. **Read** ([`JsonCatalogueAdapter`](../src/main/java/com/fabricassistant/ingest/JsonCatalogueAdapter.java)).
   Either an array or `{"items": [...]}`. Mill strings are kept exactly as the mill wrote them:

   ```json
   {"sku": "AUR-1003", "composition": "98% cotone 2% EA", "weight": "240 g/m2", "width": "145",
    "color": "light blue", "accentColors": ["red"], "pattern": "stripe", "weave": "twill",
    "garment": "jacket", "description": "Stretch cotton twill in light blue with a fine red stripe.",
    "image": "images/aur-1003.jpg"}
   ```

   Only `sku` is required. `image` is resolved relative to the JSON file. The sample catalogues have no
   images, so a schematic swatch is rendered from the metadata instead.
2. **Skip if unchanged.** A SHA-256 over every field plus the image is stored with the row. When it and the
   model versions match, the swatch is skipped without any model calls. Changing the vision model, the
   embedding model or the prompt revision re-processes everything on the next sync.
3. **Normalise** ([`FabricNormalizer`](../src/main/java/com/fabricassistant/ingest/FabricNormalizer.java),
   `normalize/`). `"98% cotone 2% EA"` → cotton 98 / elastane 2; `"420 gr/ml"`, `"9 oz"` → g/m²;
   `"sky blue"` → colour family `LIGHT_BLUE`; `"tattersall"` → `CHECK`. Garment suitability is inferred
   from weight, fibre and weave.
4. **Crop** ([`SwatchImageProcessor`](../src/main/java/com/fabricassistant/ingest/SwatchImageProcessor.java)).
   Plain borders are trimmed and the central 80% kept. Original and crop are stored under
   `fabric.storage.root` and served at `/assets/swatches/**`.
5. **LLM parsing of the swatch** ([`SwatchVisionAnalyzer`](../src/main/java/com/fabricassistant/enrich/SwatchVisionAnalyzer.java)).
   The Ollama vision model (gemma4) gets the cropped image plus the mill's metadata as context and returns
   structured attributes (ground colour, accent colours, pattern, weave, a one-line description) through
   Spring AI structured output. The image wins over the mill where they disagree on colour; the mill's more
   specific pattern name ("windowpane") is kept where the model only says "check". If the model fails, the
   mill data is used and the next sync retries.
6. **Contextualise** ([`CanonicalText`](../src/main/java/com/fabricassistant/ingest/CanonicalText.java)).
   One sentence-style text per fabric: SKU, mill, composition, weight class, garments, colours, pattern,
   weave and description. This is what gets embedded and full-text indexed.
7. **Embed and store.** The canonical text goes to Ollama `nomic-embed-text` (768 dims, with its
   `search_document:` prefix) and the cropped image to the image embedding service (Marqo-FashionSigLIP,
   768 dims). Rows, fibre shares, both vectors and their model versions are upserted into PostgreSQL;
   pgvector HNSW indexes serve the vectors. A swatch missing from the export is deactivated, unless the
   export lists suspiciously few (`deactivation-guard-ratio`).

## 2. Retrieval: the RAG pipeline

Code: [`search/SearchService`](../src/main/java/com/fabricassistant/search/SearchService.java),
[`search/HybridSearchRepository`](../src/main/java/com/fabricassistant/search/HybridSearchRepository.java)

1. **Parse the request** ([`query/LlmQueryParser`](../src/main/java/com/fabricassistant/query/LlmQueryParser.java)).
   The Ollama LLM fills a typed schema: fibres with minimum percentages, ground and accent colours,
   patterns, weaves, weight, garments, a search phrase and which constraints the tailor stated explicitly.
   Code then checks the answer against the text: a colour, pattern, weave or fibre that the request does not
   name is dropped, and stated weights are parsed in code. A weight range inferred from the garment is
   marked *inferred*, not explicit. If the model times out or returns junk,
   [`RuleBasedQueryParser`](../src/main/java/com/fabricassistant/query/RuleBasedQueryParser.java) takes over.
2. **Embed the query** with `nomic-embed-text` (`search_query:` prefix). When the request describes how the
   cloth looks, its visual phrase is also embedded by the image service, in the same space as the swatch
   images.
3. **Retrieve in one SQL round trip.** CTEs compute five signals over the same filtered candidate set:
   full-text rank (`ts_rank_cd`), text-vector distance, image-vector distance, attribute match and exact SKU
   hit. Hard filters (fibre %, weight, colours, pattern) narrow the set; the rest only boosts.
4. **Fuse** with weighted Reciprocal Rank Fusion plus the attribute score, normalised to 0–1. Each result
   carries its score breakdown.
5. **Generate** ([`SummaryGenerator`](../src/main/java/com/fabricassistant/search/SummaryGenerator.java)).
   The LLM writes a short summary from the retrieved, verified rows only. It is accepted only if every SKU
   and percentage it mentions appears in those rows; otherwise a template summary is used.
   `meta.summarySource` says which (`LLM`, `TEMPLATE`, `TEMPLATE_UNGROUNDED`, `TEMPLATE_LLM_FAILED`).

## 3. Verification and reflection

Code: [`search/ConstraintVerifier`](../src/main/java/com/fabricassistant/search/ConstraintVerifier.java)

Retrieval ranks; it does not decide what is true. Every result is checked in code against the original
criteria:

- **EXACT** only if it meets every criterion it can be checked against.
- **PARTIAL** otherwise, with one caveat per deviation, e.g.
  `98% Cotton / 2% Elastane (asked for 100% cotton)` or
  `Weight 210 GSM (lighter than typical weight for a jacket, 220–380 GSM)`.

When the strict search returns fewer than `min-results-before-relaxation` (5) exact matches, the system
reflects on that outcome and corrects course by loosening constraints and searching again. There are two
ways to do this:

- **The search agent** (default when an LLM is configured): the LLM reads the verification report and
  decides what to loosen, one step at a time. See section 4.
- **Fixed tiers** (no LLM, agent switched off, or the agent failed): `STRICT` → `RELAXED` (100% becomes
  ≥85%, weight ±20%, accent colours and specific patterns become boosts) → `BROAD` (fibres only need to be
  present, colour filters become boosts).

Either way, loosened results are still verified against the *original* request, so a near match never
turns into an "exact" one; its caveats say what was given up. `meta.relaxation` says which way ran
(`NONE`, `AGENT`, `RULES`, or `AGENT+RULES` when the agent ended empty-handed and the tiers ran after it).

## 4. The search agent: tool calling

Code: [`agent/SearchAgent`](../src/main/java/com/fabricassistant/agent/SearchAgent.java),
[`agent/SearchAgentTools`](../src/main/java/com/fabricassistant/agent/SearchAgentTools.java),
[`search/Relaxation`](../src/main/java/com/fabricassistant/search/Relaxation.java)

The agent is the Ollama chat model with three tools, declared with Spring AI `@Tool`:

| Tool | What it does |
|---|---|
| `preview_relaxations()` | What-if analysis that changes nothing: for every constraint that could be loosened next, how many new fabrics a search would add and what the best of them would miss. |
| `review_results()` | Returns the verification report: results so far (EXACT / PARTIAL with caveats), the hard filters now applied, and the constraints that can still be loosened, each marked *explicit* or *inferred*. |
| `relax_constraint(constraint, reason)` | Loosens one hard filter, runs the hybrid search again, adds the new fabrics, and returns the updated report. `constraint` is one of `FIBER_PERCENTAGE`, `FIBER_PRESENCE`, `WEIGHT_WIDEN`, `WEIGHT_REMOVE`, `ACCENT_COLOR`, `PATTERN_TYPE`, `PATTERNED`, `BASE_COLOR`, `WEAVE`. |

The loop:

```mermaid
sequenceDiagram
    participant S as SearchService
    participant A as SearchAgent
    participant L as Ollama LLM
    participant T as Tools
    participant DB as pgvector
    S->>DB: strict search
    S->>S: verify, too few exact
    S->>A: run(tools)
    A->>L: system rules + opening report
    loop at most max-steps tool calls
        L-->>A: tool call, e.g. relax_constraint(WEIGHT_WIDEN, "weight is only inferred")
        A->>T: execute
        T->>DB: search with loosened filter
        T-->>A: observation (new matches + report)
        A->>L: observation
    end
    L-->>A: closing explanation for the tailor
    A-->>S: trace, relaxations, conclusion
```

The rules the model is given: preview first, loosen one constraint per call, prefer the step that brings
useful near matches while giving up least (inferred before explicit, small steps before large ones), never
what the tailor insisted on, look at what each step returned, and stop when the list is good enough or
only bad options remain. Deciding to loosen nothing is a valid outcome.

The loop is run by our code, not inside the model client, so that:

- it is **bounded**: `fabric.agent.max-steps` tool calls (default 5); then, or when the result list is
  full, the model gets one last turn without tools to explain what it did;
- **bad calls are survivable**: an unknown constraint, or one that changes nothing, is reported back to
  the model as an observation and it can try again;
- it is **observable**: every step (tool, arguments, observation), the stop reason, the relaxations and
  the model's explanation are returned in `meta.agent`;
- it **fails safe**: any model error ends the loop and the fixed tiers finish the job (`meta.relaxation`
  = `RULES`, `meta.agent.fallbackReason` says why). If the agent finishes with no results at all, the
  fixed tiers run after it (`AGENT+RULES`): showing the tailor nothing is never the agent's call alone.

A real trace from gemma4 on *"light blue with red pattern 100% cotton for a jacket"* (the strict search
found 3 exact matches, AUR-1001, AUR-1002 and AUR-1012):

**Step 1:** `preview_relaxations()` returns:

```
- FIBER_PERCENTAGE (explicit): would add 1 fabric; best AUR-1003 misses: 98% Cotton / 2% Elastane (asked for 100% cotton)
- FIBER_PRESENCE (explicit): would add 1 fabric; best AUR-1003 misses: 98% Cotton / 2% Elastane (asked for 100% cotton)
- WEIGHT_WIDEN (inferred): would add 0 fabrics
- WEIGHT_REMOVE (inferred): would add 0 fabrics
- ACCENT_COLOR (explicit): would add 1 fabric; best AUR-1022 misses: No red in the pattern (has navy)
- PATTERNED (explicit): would add 0 fabrics
- BASE_COLOR (explicit): would add 1 fabric; best AUR-1018 misses: Navy ground (asked for light blue)
```

**Step 2:** `relax_constraint(FIBER_PERCENTAGE, "The tailor might accept a very high percentage of cotton (e.g., 98%)
if the color and pattern are perfect.")` adds AUR-1003.

**Step 3:** `preview_relaxations()` again; now only ACCENT_COLOR and BASE_COLOR would add anything.

**Step 4:** `relax_constraint(ACCENT_COLOR, "The pattern color might be slightly off, but the light blue base and
cotton content are key for a jacket.")` adds AUR-1022.

**Result:** 3 EXACT matches, then AUR-1003 *(98% Cotton / 2% Elastane, asked for 100% cotton)* and AUR-1022
*(No red in the pattern, has navy)*. It skipped the weight steps because the preview showed they add
nothing, and it never gave up the light blue ground, which would have brought in a navy cloth.

This also shows the limits of a 7.5B local model. It loosened "100%", which the rules say not to give up,
and its closing sentence mentions only the second step. The verifier keeps that honest: AUR-1003 is
labelled PARTIAL with the exact deviation, so the tailor sees what was given up whatever the agent says.

## 5. Evaluation

Code: [`eval/EvaluationService`](../src/main/java/com/fabricassistant/eval/EvaluationService.java),
golden set: [`eval/golden-queries.json`](../src/main/resources/eval/golden-queries.json)

34 tailoring prompts, each mapped to the SKUs a tailor would expect:

```json
{"query": "brown herringbone tweed jacket", "relevant": ["HF-2004"],
 "partialOk": {"HF-2004": "Tweed runs heavier than the typical jacket range; the weight caveat is right"}}
```

Each prompt runs through the real search, and the report gives:

| Dimension | Metric |
|---|---|
| Relevance | **Recall@10**, **Precision@5** (with the maximum P@5 the set allows, since most prompts have 1–3 relevant SKUs) |
| Accuracy | **Hit@1**; **relevant SKUs returned as EXACT**; *match-type issues*: a relevant SKU that came back PARTIAL without a `partialOk` reason, or one listed there that is now EXACT |
| Clarity | **Grounded summary rate**: the share of LLM summaries that passed the grounding check |
| Behaviour | which parser answered (LLM / RULES), which relaxation ran (NONE / AGENT / RULES), summary source, median and total latency, and per prompt the agent's relaxations |

Two ways to run it:

- **Against the live models**: `curl -X POST localhost:8080/api/v1/eval/run` (add `?max=5` for a quick
  sample). This is the benchmark: switch the Ollama model, prompts or weights and compare reports.
- **Offline regression gate**: `GoldenEvalIT` (part of `./mvnw verify`) runs the same set with the rule
  parser and a hashing embedding model and fails the build if Recall@10 < 0.95, Hit@1 < 0.85, Precision@5
  < 90% of the maximum, or any match-type issue appears.

The golden set was written alongside the sample data, so treat it as a regression guard and a model
comparison, not a measure of real-world quality.

### Evaluation in practice: finding and fixing an agent weakness

The first live run of the agent (gemma4 through Ollama, all 34 prompts) scored Recall@10 0.941 and
Hit@1 0.912, and two prompts returned **nothing**. The per-prompt report and the agent traces showed why:
the agent chose blind. On *"khaki cotton twill 9oz"* it spent all four steps on fibre and weight, each
adding 0 fabrics, and never tried the ground colour that was actually blocking. On *"blue and white stripe
linen cotton"* it stopped after one useless step.

Two changes followed: the `preview_relaxations` what-if tool (plus "preview first" in the agent's rules),
and the empty-result safety net. Re-running the same evaluation:

| Live gemma4, 34 prompts | Before | After |
|---|---|---|
| Recall@10 | 0.941 | **1.000** |
| Precision@5 (max 0.247) | 0.229 | **0.247** |
| Hit@1 | 0.912 | **0.971** |
| Relevant SKUs returned as EXACT | 36 / 42 | 36 / 42 |
| Prompts with no results | 2 | **0** |
| LLM summaries accepted as grounded | 31 / 32 | **34 / 34** |
| Median latency | 19.3 s | 23.3 s |

Both remaining match-type issues come from ingestion, not the agent. The vision model saw the camel
coating HF-2005 as brown and the khaki twill AUR-1013 as tan, and by design the image wins over the mill on
ground colour, so those two are honest PARTIAL results for "camel" and "khaki". The offline gate
(rule parser) still scores 38 / 42 EXACT.

## Failure behaviour

Each model call goes through [`AiCallGuard`](../src/main/java/com/fabricassistant/ai/AiCallGuard.java):
timeout, bounded retries with backoff, and a circuit breaker per operation. Every LLM step has a
deterministic fallback, so search keeps working with Ollama down:

| Step | With Ollama | Without (or on failure) |
|---|---|---|
| Swatch parsing at ingestion | vision LLM attributes | mill metadata only; retried next sync |
| Text embedding | nomic-embed-text vectors | lexical + attribute ranking; row stored, retried next sync |
| Image embedding | FashionSigLIP vectors | no image signal; photo search returns 503 |
| Query parsing | LLM + code checks | rule-based parser |
| Relaxation | search agent | fixed tiers |
| Summary | grounded LLM summary | template |
