# Control room lab

A local Java 21 / Spring Boot web app for a control room deal-research and review workflow. All companies, events, rules, operators and decisions are synthetic. Use fictional data only. No bank connectors or secrets are required.

## Start

Run `mvn -B -ntp verify` from this directory with JDK 21 and Maven 3.9. Then run `java -jar target/controlroom-1.0.0.jar` and visit http://127.0.0.1:8741/. On this Windows machine, scripts/start.ps1 uses the workspace JDK if present. Direct mode invokes the same inbox service synchronously without a broker.

For the local Kafka path, start `./scripts/broker.ps1` after verification in a dedicated PowerShell terminal. It reuses the test classpath on this machine. Wait for “Broker ready”. In another terminal run

```powershell
$env:CONTROLROOM_KAFKA='true'
$env:KAFKA_BOOTSTRAP_SERVERS='127.0.0.1:19092'
./scripts/start.ps1
```

Stop the application and disposable broker with Ctrl+C in their terminals. The broker is for development only. You can instead point KAFKA_BOOTSTRAP_SERVERS at your own local plaintext broker. Do not connect to production. A local H2 file under data retains the review queue and audit rows between launches.

## Try a deal

The workstation opens a dedicated H2 file under `data/workstation`. The previous lab database remains at `data/controlroom`. An empty workstation receives nine fictional cases once. Later launches retain your work. Select **Restricted list** for one row per security with links to each source case. **Reports** shows case outcomes, CSV export, and access to historical audit checks.

For a second-review example, open Titan under **Pending second review**. Switch the simulated reviewer from A. Reyes to M. Chen to approve or return the request. **Wall Crossing** opens the request register. Vista has a pending request for Jordan Lee. Reviewers are selected within one local session, with independent names enforced by the server. The **Mark announced** action advances a mandated deal. Publishing restrictions remains an explicit action.

1. Select Falcon and a trading desk. Trigger research. Expand each stage to see the MCP input, result, latency, attempts and OpenTelemetry span ID. The synthetic registry resolves a subsidiary to its parent. The conflict search finds another live project under that parent.
2. Record a wall crossing with a fictional reason. Publish restrictions to see one read-model row per instrument and desk, including the permitted activity. End them to remove them from the active list. The original rows and review history remain in H2.
3. Try Watch only on a flagged deal. An additional simulated supervisor action is required. Monitoring alone creates no trading restriction.
4. Lark holds a protected change until accepted. North needs an explicit entity choice. Delta stops when source and replica versions disagree. Iris blocks watch-only and manual release of sanctioned securities. Reed exercises tool denial. Vista simulates one transient timeout.

## Research workbench

Select a row in the workstation and open **MCP research** in the top menu. Deal-specific investigations inherit the selected event. On narrow screens the queue filters move into the toolbar. **Export** downloads the filtered rows. Case notes are stored in H2 and appear in Notes & activity and History. The standalone **Research workbench** is also available at http://127.0.0.1:8741/workbench.html.

| Workflow | How to try it |
|---|---|
| Changed-deal triage | Trigger **Lark · Baseline for versioned triage** in the deal queue. In the workbench, select that baseline and queue a protected edit for **Contoso Labs**. Run triage on the queued edit. The review shows BCN-EQ added, CTSO-EQ and CTSO-2031 removed, and the newly surfaced Harbor deal. Simulated lag makes the assessment incomplete. |
| Restriction suggestions | Select Falcon and switch between Acquisition and Offering to compare drafts. The dates and permitted trades come from synthetic policy rules. |
| Wall-crossing review | Select Falcon and Analyst B to see flags for role, assignment, and past crossings. |
| Restriction end checks | Publish restrictions for Falcon in the queue and then select that event. Its synthetic closure notice makes it a candidate for review. |
| Security ID search | Publish Falcon on Equities first. Enter CTSO-EQ in the query and select Equities. The lookup matches a literal security ID and uses the selected desk and date. |
| Point-in-time audit pack | After publishing a restriction, select today to see the approved state, publication snapshot, and actor history. Dates use the server's local calendar and show state at day end. |
| Data quality | Check Contoso Labs with simulated lag to see the parent mismatch, missing instrument, and stale deal data. |
| Independent evidence verification | Check Contoso Ltd for agreement, then Contoso Labs for a conflicting parent from the second fixture registry. |
| Restriction what-if preview | Choose a desk and date to compare the proposed rows with its currently published rows. |
| Published-list reconciliation | Publish a restriction and enable the simulated delay to see how an omitted row is flagged. |

The workbench runs parallel specialist checks with an optional model review step. Java assigns each specialist an explicit MCP tool scope and verifies permission for each call and source-attribution request. Results show tool inputs, evidence, and an OpenTelemetry trace. The workbench records approval or rejection of an assessment separately from applying a protected edit, granting access, or publishing a restriction. Use the deal queue for operational actions.

Restriction publication snapshots start with the first publish or end action after installing the workbench. A protected edit with a baseline reference saves both immutable event payloads at intake. Legacy events without this reference remain reviewable in the queue, and their triage reports incomplete version evidence. Lifecycle and employee facts are synthetic.

Run `mvn verify` for the golden cases and integration tests. With the local broker running, use `./scripts/browser-test.ps1` for both Edge suites. This starts a disposable instance on 8742 with an in-memory database and its own Kafka topic.

## From event to evidence

Send a unique JSON record to topic `controlroom.workstation`, keyed by project, or POST it to `/api/deals` with Content-Type application/json. Kafka mode returns the queued ID. GET `/api` returns the case history, the active restricted list and the latest 200 decisions.

```json
{"eventId":"demo-101","project":"Falcon","target":"Contoso Ltd","desk":"Equities","kind":"NEW"}
```

- **Api.java** publishes events and consumes them in group controlroom-research-v1. Each event is a separate review snapshot. Inbox.java persists results and protects against reprocessing a committed event ID. Reusing the ID with different contents is rejected. Concurrent duplicates can repeat research before the unique insert. This is not an exactly-once system.
- **Workflow.java** creates an isolated Spring State Machine for each run. The graph controls which tool runs next. Protected changes stop at intake. Identity → securities → conflicts → independent verification → monitoring → summary → review. Missing or stale evidence takes the hold edge. Human selection starts a new graph with the prior trace retained. The graph runs in memory. Completed evidence and review decisions persist separately.
- **Tools.java** hosts and calls the MCP Java SDK over loopback Streamable HTTP. The application checks the role before calling a tool. A random local endpoint and role checks are demo safeguards. There is no enterprise identity provider or mTLS.
- **Application.java** wires an optional Spring AI ChatClient and the OpenTelemetry SDK. Set OTEL_EXPORTER_OTLP_TRACES_ENDPOINT to an OTLP HTTP traces URL ending in /v1/traces before startup to export spans. Otherwise the UI exposes trace and span IDs locally.
- **AI mode** is off by default. Set CONTROLROOM_MODEL to an installed OpenAI-compatible model name. The default base URL is http://127.0.0.1:11434. Override with CONTROLROOM_BASE_URL and CONTROLROOM_MODEL_KEY for an authorized test endpoint. Each research specialist can choose one permitted follow-up, finish or request review. Structured output cannot authorize changes. Each generation requests at most 180 output tokens and has a 20-second caller timeout. The model is advisory, with deterministic hold conditions enforced first.
- **CI** runs Maven verify on pushes and pull requests when this folder is the repository root. The CSV golden set tests deterministic research. The local HTTP fixture exercises Spring AI structured output, an additional MCP lookup and OTLP delivery. The Kafka test starts a real disposable broker. These tests do not measure real-model quality. The optional Windows browser check uses Node, Edge and the sibling workspace's Playwright installation via `node scripts/check.cjs`.

## Inspect the research agents

Select Titan or Falcon and open **Agent trace**. Use **Run read-only preview** to evaluate the saved intake with current code. This leaves the original snapshot and decisions unchanged. Protected intake still stops for acceptance. Rules mode executes checks without model calls.

In AI mode each research stage gets its own system instructions and structured prior findings. Java supplies the required evidence and binds the family key. A specialist may request SOURCE for attribution or choose one of these MCP lookups.

| Specialist | Required evidence | Optional domain lookup |
| --- | --- | --- |
| Identity | identity | registry |
| Securities | securities | coverage |
| Conflicts | conflicts | securities |
| Verification | ledger | registry |
| Monitoring | monitor | securities |
| Summary | evidence and prior findings | conflicts or monitor |

The verifier gets only identity context and the separate synthetic ledger. It cannot query the primary conflict tool. Both verdicts must match their own evidence. Java compares family, version, engagements and restrictions before continuing. Disagreement, missing evidence, invalid output, extra calls and review requests stop the run as INCOMPLETE. Both synthetic registers are served by one local MCP server. The separate workbench keeps its parallel checks and attribution-only review.

## Boundaries

This lab implements the deal-research and review path. It does not include scheduled future restrictions, bulk ingestion, retention, employee directory, external downstream distribution or Salesforce. Versioning covers explicit protected edits linked to a stored baseline. Insider recording uses a single simulated individual. Roles share a session. Sanctions, pricing signals and matching use small deterministic fixtures. Alerts are for demo review only.
