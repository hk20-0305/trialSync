# TrialSync

TrialSync is an academic full-stack project for **clinical trial patient matching**. A coordinator keeps synthetic patient records and trial protocols, then screens a patient against an approved trial version. A **deterministic rule engine** decides every criterion as `pass`, `fail` or `unknown`, and the app stores the evidence behind each result.

> **Educational prototype. Synthetic data only.** TrialSync is not a medical device, a clinical decision system or a production hospital service.

## Core rule of the architecture

| Part | Job |
|------|-----|
| **Deterministic Rule Engine** (pure Java) | Makes the final eligibility decision |
| **RAG + Embeddings + LLM (Gemini)** | Retrieves and explains trial criteria only |
| **Groq** | Proposes import candidates and explains stored results only |

**No LLM can approve data, create evidence, or change a screening result.**

## Features

- Register / sign in with JWT bearer tokens (owner-scoped data; another user's records answer 404).
- Patient records with a controlled clinical catalog (conditions, medications, lab values with fixed units).
- Edit history for patients: voided facts with a reason, restore/undo, immutable activity trail.
- Trial protocols with versions. Criteria are built from the same catalog (guided rule builder); only an approved version can be screened.
- Single screening and bounded batch screening (patients x trials matrix).
- Per-criterion evidence, missing-information list and canonical explanation. Overall state: `potentially_eligible`, `likely_ineligible` or `needs_review`.
- Review-first import of pasted text or PDF (PDFBox text, Tesseract OCR fallback). Nothing becomes a record until the user approves it.
- Groq-assisted candidate extraction with a deterministic fallback.
- Screening explanation chat (Groq or deterministic explainer), max 10 stored messages per screening, validated citations.
- Canonical PDF report per saved screening.
- Criteria RAG API (index, retrieve, explain) for approved trial versions.
- Admin-only catalog management with RxNorm / LOINC suggestions.
- Light/dark theme, toasts, unsaved-change protection.

## Architecture

```mermaid
flowchart TB
    subgraph Browser["Browser - React 19 + Vite (web/)"]
        UI[Pages / components]
        API[api/client.js<br/>fetch + Bearer token]
        UI --> API
    end

    subgraph Backend["Spring Boot 3.3 - Java 21 (sp-backend/, port 8000)"]
        F1[CorsConfig -> TraceIdFilter -> SecurityFilter]
        C[controller/*]
        S[service/*<br/>owner scoping, transactions]
        R[repository/* - Spring Data JPA]
        ENG[domain/engine<br/>ScreeningEngine - DETERMINISTIC]
        NLP[nlp/*<br/>Groq extraction + chat]
        RAG[research/rag/*<br/>MiniLM embeddings + Gemini]
        IMP[imports/*<br/>PDFBox + Tesseract OCR]
        REP[report/*<br/>PDF report renderer]
        F1 --> C --> S --> R
        S --> ENG
        S --> NLP
        S --> IMP
        S --> REP
        C --> RAG
    end

    DB[(PostgreSQL 17<br/>Flyway migrations)]
    GROQ[Groq API]
    GEM[Google Gemini]

    API -->|HTTPS JSON| F1
    R --> DB
    NLP --> GROQ
    RAG --> GEM
```

### Request lifecycle

1. `web/src/api/client.js` sends the request with `Authorization: Bearer <token>`.
2. `TraceIdFilter` assigns an `X-Trace-ID`.
3. `SecurityFilter` skips public paths (health, register, login, docs) and otherwise authenticates the token into `SecurityContext`.
4. A controller binds and validates the request, then calls a service.
5. The service enforces ownership (`owner_id`) and business rules inside a transaction.
6. Errors always return `{ "error": { "code", "message", "trace_id", "field", "details" } }` via `GlobalExceptionHandler`.

## Tech stack

| Layer | Technology |
|-------|------------|
| Frontend | React 19, React Router 7, Vite 7 (plain JavaScript/JSX), Vitest, Playwright |
| Backend | Java 21, Spring Boot 3.3.5 (Web, Data JPA, Validation, Actuator), springdoc OpenAPI |
| Database | PostgreSQL 17, Flyway migrations |
| Auth | Hand-built HS256 JWT, PBKDF2-SHA256 password hashing (600,000 iterations) |
| PDF | Apache PDFBox 3 (text extraction and report rendering), Tesseract + Poppler for OCR |
| Embeddings | all-MiniLM-L6-v2 via LangChain4j 0.35 (local, in-memory store) |
| LLMs | Gemini (RAG explanations, via LangChain4j), Groq (extraction and chat, direct HTTP) |
| Rule engine | Deterministic DSL v1.0, pure Java |

## Project structure

```text
trialSync/
├── sp-backend/                      Spring Boot backend (Maven)
│   ├── pom.xml
│   ├── .env.example
│   └── src/
│       ├── main/java/com/trialsync/backend/
│       │   ├── config/              properties, CORS, Jackson, error handling
│       │   ├── security/            JWT, password hashing, SecurityFilter
│       │   ├── controller/          REST controllers
│       │   ├── service/             business rules, screening, chat, imports
│       │   ├── domain/engine/       deterministic rule engine
│       │   ├── domain/model/        engine types (Fact, Criterion, results)
│       │   ├── entity/ repository/  JPA entities and repositories
│       │   ├── dto/                 request/response contracts
│       │   ├── imports/             PDF/text extraction, OCR, candidate parsing
│       │   ├── nlp/                 Groq client, extractors, chat providers/policy
│       │   ├── research/rag/        embeddings, retrieval, Gemini explanation
│       │   ├── report/              PDF report layout
│       │   ├── terminology/         RxNorm / LOINC suggestions
│       │   └── demo/                demo seed runner
│       ├── main/resources/          application.yml, db/migration/*.sql
│       └── test/                    unit and integration tests
├── web/                             React frontend
│   ├── src/ (app, auth, api, pages, components, hooks, utils, test)
│   ├── e2e/                         Playwright specs
│   ├── Dockerfile, nginx.conf
│   └── .env.example
├── docs/                            architecture, evaluation, limitations, DB docs
├── agent-docs/                      contributor/agent guidance
└── AGENTS.md
```

## Screening flow

```mermaid
sequenceDiagram
    participant U as User (React)
    participant API as POST /api/v1/screenings
    participant SS as SnapshotService
    participant E as ScreeningEngine
    participant DB as PostgreSQL
    U->>API: patient_id + approved trial_version_id
    API->>API: check ownership, version must be approved
    API->>SS: freeze patient facts (SHA-256 content hash)
    SS->>DB: reuse or create patient_snapshots row
    API->>E: snapshot + criteria + screening date
    E-->>API: per-criterion result, evidence, missing info
    API->>DB: screenings + criterion_evaluations (one transaction)
    API-->>U: stored screening
```

Overall state: any required `fail` gives `likely_ineligible`; all required `pass` gives `potentially_eligible`; otherwise `needs_review`.

## Import flow (PDF or text)

1. `POST /api/v1/imports` with pasted text or base64 PDF (text limit 1 MB, PDF 5 MB / 10 pages).
2. `DocumentTextExtractor` reads text with PDFBox. If the PDF has too little text, `TesseractOcrRunner` renders pages (Poppler `pdftoppm`) and runs Tesseract.
3. The configured extractor proposes candidates: `GroqExtractor` (needs `GROQ_API_KEY`) or the rule-based parser. Groq output must pass local schema checks and every quoted source span must match the real page text; otherwise it falls back to the rule-based parser with a visible warning.
4. Candidates and source spans are stored as `documents` / `document_spans` with status `needs_review`.
5. The user edits candidates (`PUT /imports/{id}`) and approves (`POST /imports/{id}/approve`). Patient facts are matched to the catalog; anything unmatched becomes a review-only unsupported detail. Imported trials are created as drafts.

## RAG / embeddings / LLM flow

**Criteria RAG (`/api/v1/research/rag/...`)**

1. **Index** an approved trial version: each criterion becomes one chunk, embedded locally with all-MiniLM-L6-v2 and stored in an in-memory `EmbeddingStore` with `trial_version_id` metadata.
2. **Retrieve**: embed the query, search only that version's vectors, return top-K with provenance.
3. **Explain**: retrieved criteria (plus optional patient context) go to Gemini with strict instructions (no eligibility decisions, cite criterion IDs). `CitationProvenanceValidator` checks every cited ID was actually retrieved. Empty retrieval never calls Gemini; if Gemini is unavailable the API returns 503.

Index state and runs are saved in `eligibility_rag_indexes`, `eligibility_rag_runs`, `eligibility_rag_results`. The vector store itself is in memory, so it is rebuilt after restart (retrieve re-indexes automatically when it finds nothing).

**Screening chat (Groq)**: `ChatService` builds context from stored evaluations, applies refusal patterns first, calls the provider, then `ScreeningChatPolicy.validateAnswer` re-checks every citation against stored evaluations. Provider modes: `auto` (Groq if key set, else deterministic), `canonical`, `groq`, `disabled`.

## Deterministic rule engine

Located in `domain/engine` (`ScreeningEngine`, `RuleEvaluator`, `ThreeValuedLogic`). It uses no database, network, clock or model; the screening date is passed in. DSL v1.0 operators:

- Logic: `and`, `or`, `not` (three-valued)
- Presence: `present`, `absent`, `concept_is`, `concept_in`
- Numeric: `eq`, `lt`, `lte`, `gt`, `gte`, `between`
- Time: `current`, `within_before`
- Selection: `latest`, `any`

Missing, stale, conflicting, unsupported or unit-incompatible evidence returns `unknown`, never a silent pass. Exclusion criteria invert truth (a true exclusion is a `fail`).

## API overview

Base path `/api/v1`. All routes need a bearer token except health, `auth/register`, `auth/login` and API docs.

| Area | Endpoints |
|------|-----------|
| Auth | `POST /auth/register`, `POST /auth/login`, `GET /auth/me` |
| Health | `GET /health/live`, `GET /health/ready` (also at `/health/...` without the prefix) |
| Patients | `GET, POST /patients`; `GET, PATCH, DELETE /patients/{id}`; `GET /patients/{id}/activity` |
| Patient facts | `POST /patients/{id}/facts`; `PATCH, DELETE /patients/{id}/facts/{factId}` (DELETE needs a reason); `POST .../facts/{factId}/restore` |
| Unsupported details | `POST /patients/{id}/unsupported-details`; `PATCH, DELETE .../unsupported-details/{detailId}` |
| Catalog | `GET /patient-fact-catalog` |
| Catalog admin | `GET, POST /clinical-concepts`; `GET /clinical-concepts/suggestions`; `PATCH /clinical-concepts/{id}`; `POST .../retire`, `POST .../restore` |
| Trials | `GET, POST /trials`; `GET, PATCH, DELETE /trials/{id}` |
| Versions | `POST /trials/{id}/versions`; `POST /trials/{id}/versions/draft`; `PUT, DELETE /trials/{id}/versions/{versionId}` |
| Criteria | `POST .../versions/{vid}/criteria`; `POST .../guided-criteria`; `POST .../unsupported-criteria`; `PUT .../guided-criteria/{cid}`; `PUT, DELETE .../criteria/{cid}` |
| Screenings | `POST, GET /screenings`; `GET /screenings/{id}`; `GET /screenings/{id}/report.pdf` |
| Batches | `POST, GET /screening-batches`; `GET /screening-batches/{id}` |
| Chat | `GET, DELETE /screenings/{id}/conversation`; `POST /screenings/{id}/conversation/messages` |
| Imports | `POST /imports`; `GET, PUT, DELETE /imports/{id}`; `POST /imports/{id}/approve` |
| Criteria RAG | `POST /research/rag/trials/{versionId}/index`, `.../retrieve`, `.../explain` |

Interactive docs: `http://localhost:8000/docs` (OpenAPI JSON at `/openapi.json`).

## Database overview

PostgreSQL schema managed by Flyway (`sp-backend/src/main/resources/db/migration`). Hibernate only validates (`ddl-auto: validate`). 19 tables:

| Group | Tables |
|-------|--------|
| Identity | `users` |
| Import | `documents`, `document_spans` |
| Catalog | `clinical_concepts` (25 seeded concepts) |
| Patients | `patients`, `patient_facts`, `patient_unsupported_details`, `patient_change_events`, `patient_snapshots` |
| Trials | `trials`, `trial_versions`, `criteria` |
| Screening | `screening_batches`, `screenings`, `criterion_evaluations`, `screening_chat_messages` |
| RAG | `eligibility_rag_indexes`, `eligibility_rag_runs`, `eligibility_rag_results` |

Design points: patient snapshots are immutable and reused by content hash; screenings keep copies of trial labels; `screenings` reference trial versions and snapshots with `ON DELETE RESTRICT`; facts are voided, not deleted. Migration `V20260802_0017` dropped the former `research_*` tables and `alembic_version`. See [`docs/DATABASE_ARCHITECTURE.md`](docs/DATABASE_ARCHITECTURE.md) for column detail.

## Demo data

`DemoSeedService` creates an idempotent synthetic workspace: user `demo@trialsync.example` / `SyntheticDemo123!`, 6 patients, 2 approved trials, 12 screenings (4 potentially eligible, 4 likely ineligible, 4 needs review) and 8 chat messages. Re-running replaces only that user's data.

```bash
cd sp-backend
mvn spring-boot:run -Dspring-boot.run.arguments=--seed-demo
```

The login page also has a **Use demo account** button.

## Environment variables

**Backend** (`sp-backend/.env`, copy from `.env.example`; also read from real environment variables):

| Variable | Purpose |
|----------|---------|
| `DATABASE_URL`, `DATABASE_USERNAME`, `DATABASE_PASSWORD`, `DATABASE_POOL_SIZE` | JDBC connection (URL like `jdbc:postgresql://HOST:PORT/DB`) |
| `PORT` | Server port (default 8000) |
| `TRIALSYNC_ENVIRONMENT`, `TRIALSYNC_DEBUG` | Environment (`development`/`test`/`production`), debug flag |
| `TRIALSYNC_AUTH_SECRET` | JWT signing secret, **at least 32 characters** |
| `TRIALSYNC_ACCESS_TOKEN_MINUTES` | Token lifetime (5-1440, default 480) |
| `TRIALSYNC_CORS_ORIGINS` | Allowed browser origins |
| `TRIALSYNC_SCREENING_BATCH_MAX_PATIENTS` / `_MAX_TRIALS` / `_MAX_PAIRS` | Batch limits (50 / 10 / 500) |
| `GROQ_API_KEY`, `TRIALSYNC_GROQ_MODEL` | Groq credentials and model |
| `TRIALSYNC_EXTRACTION_PROVIDER` | `auto`, `rule_based`, `groq`, `disabled` |
| `TRIALSYNC_SCREENING_CHAT_PROVIDER` | `auto`, `canonical`, `groq`, `disabled` |
| `TRIALSYNC_PROVIDER_TIMEOUT_SECONDS`, `_MAX_RETRIES`, `_MAX_INPUT_CHARS` | Provider limits |
| `TRIALSYNC_SCREENING_CHAT_MESSAGE_MAX_CHARS`, `_MAX_MESSAGES`, `_MAX_ANSWER_CHARS` | Chat limits |
| `TRIALSYNC_TERMINOLOGY_SUGGESTIONS_ENABLED`, `_TIMEOUT_SECONDS`, `_MAX_RESULTS` | Terminology lookup |
| `TRIALSYNC_LOINC_USERNAME`, `TRIALSYNC_LOINC_PASSWORD` | Optional LOINC account |
| `GEMINI_API_KEY`, `TRIALSYNC_ELIGIBILITY_RAG_PROVIDER`, `TRIALSYNC_GEMINI_MODEL`, `TRIALSYNC_RAG_TIMEOUT_SECONDS`, `TRIALSYNC_RAG_TOP_K` | Criteria RAG / Gemini |

**Frontend** (`web/.env`, copy from `web/.env.example`): `VITE_API_BASE_URL`, for example `http://localhost:8000/api/v1`.

Never commit real keys or passwords.

## Local setup

Prerequisites: Java 21, Maven, Node.js 20.19+ with npm, a PostgreSQL 17 database. Tesseract and Poppler (`tesseract-ocr`, `poppler-utils`) are only needed for scanned-PDF OCR.

1. **Database**: create an empty PostgreSQL database (a local install or a container both work). Example container:

   ```bash
   docker run -d --name trialsync-db -p 5432:5432 \
     -e POSTGRES_DB=trialsync -e POSTGRES_USER=postgres -e POSTGRES_PASSWORD=postgres \
     postgres:17
   ```

2. **Backend config**:

   ```bash
   cd sp-backend
   cp .env.example .env
   # set DATABASE_URL=jdbc:postgresql://localhost:5432/trialsync, DATABASE_USERNAME,
   # DATABASE_PASSWORD, DATABASE_POOL_SIZE and a 32+ character TRIALSYNC_AUTH_SECRET
   ```

   (The example URL ends in `?sslmode=require`; drop that for a local database without SSL.)

3. **Run the backend** (Flyway applies migrations on startup):

   ```bash
   mvn spring-boot:run
   ```

4. **Run the frontend** in a second terminal:

   ```bash
   cd web
   cp .env.example .env
   npm ci
   npm run dev
   ```

5. Open `http://localhost:5173`. Check `http://localhost:8000/health/ready` and `http://localhost:8000/docs`.

## Testing

Backend (from `sp-backend/`):

```bash
mvn test
```

Unit tests need no database. Integration tests (`BaseIntegrationTest`, `FlywayMigrationTest`) read `DATABASE_URL` and the other `DATABASE_*` values from `sp-backend/.env` or the environment and need a reachable PostgreSQL; `FlywayMigrationTest` skips itself when none is reachable.

Frontend (from `web/`):

```bash
npm test          # Vitest
npm run lint
npm run build
npm run test:e2e  # Playwright; needs Chromium and a running, seeded backend
```

## Docker

Only the frontend image is defined in the files reviewed: `web/Dockerfile` builds the Vite app (build argument `VITE_API_BASE_URL`, default `/api/v1`) and serves it with nginx, which proxies `/api/`, `/health/`, `/docs` and `/openapi.json` to a host named `backend` on port 8000.

```bash
docker build -f web/Dockerfile --build-arg VITE_API_BASE_URL=/api/v1 -t trialsync-frontend .
```

There is no verified backend Dockerfile or deployment setup for the Java service yet, and the project is **not deployed**.

## Further reading

- [`docs/architecture.md`](docs/architecture.md), [`docs/DATABASE_ARCHITECTURE.md`](docs/DATABASE_ARCHITECTURE.md), [`docs/evaluation.md`](docs/evaluation.md), [`docs/limitations.md`](docs/limitations.md)
- [`agent-docs/AGENTS.md`](agent-docs/AGENTS.md) for contributor guidelines

## License

MIT (see `LICENSE`).
