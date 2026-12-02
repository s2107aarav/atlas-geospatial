# Demo Scenario — Solvane Quarry Buffer Check (ALL SYNTHETIC)

Seeder: `scripts/seed_demo_investigation.sh` (requires backend :8080 + worker).
Run: `scripts/run-local.sh`, then `make demo-investigation`.
Output prints `INV:<uuid>`; open `http://localhost:4173/?investigation=<id>`.
Runtime ~2–3 min. Everything the seeder writes is labeled SYNTHETIC
(`[SYNTHETIC DEMO]` text, synthetic provenance tier) and can never attach to
a real assessment (422 + DB quarantine).

## Narrative (3-minute tour)

**Q:** Did the fictional Solvane quarry expand into the protected wetland
buffer Mar–Aug 2026?

1. Open investigation "Solvane quarry buffer check (SYNTHETIC DEMO)".
2. Six PIRs: IR-001 March baseline, IR-002 August extent, IR-003 buffer
   clearing events, IR-004 independent corroboration, IR-005 contradictions,
   IR-006 gaps.
3. Entities: Solvane Aggregate Quarry (FACILITY, alias Solvane Quarry),
   Solvane Wetland Buffer (LOCATION), River Watch Alliance (ORGANIZATION).
4. Two synthetic bulletins: River Watch June report (clearing, western edge)
   vs operator filing (work inside eastern zone — location dispute).
5. Two satellite captures: March `Forest_1.tif` + generated August variant
   (center clearing: NIR↓, red↑) via `/upload` → Prithvi embed → assign to case.
6. Event "Clearing appears between March and August captures"
   (`timePrecision=month`, 2 upload evidence links).
7. Hypothesis "Quarry clearing expanded into the wetland buffer Mar–Aug 2026":
   SUPPORTS=bulletin, CONTRADICTS=operator filing → conflict banner, stays OPEN.
8. Gap: "No imagery April–July; exact onset unresolved"
   (`neededType=SATELLITE_OPTICAL`, April–July 2026) + NBO suggestion.
9. Copilot summarize → cites stored ids or INSUFFICIENT_EVIDENCE; ACH/NBO/
   graph/timeline/pack all read the same stored rows.

Expected end-state check: `GET /hypotheses/{id}` →
`status=OPEN, contradictionDetected=true, supports=1, contradicts=1`.
