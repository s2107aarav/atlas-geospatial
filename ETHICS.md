# Ethics & Legitimate Use

Open sources only. No classified intake, no hacking, no personal data.

- No person identification (no faces, plates, identity fusion).
- No autonomous targeting, no weapon pairing, no live troop-position support.
- Human-in-loop mandatory: Unverified/Probable/Confirmed + disconfirm checklist.
- Berkeley Protocol for digital investigations: archive, verify, do-no-harm, transparency.
- Blocklist bboxes honored; civilian harm mitigation over recall.
- Audit log (`mission_audit`) records what bbox/mode was queried, no PII.
- EuroSAT demo geos are synthetic (`georef_quality=synthetic`) — never present as operational truth.

## Evidence Integrity Charter
- Statement typing is mandatory: SOURCE_FACT cites stored evidence, MODEL_INFERENCE
  names its model, ANALYST_ASSESSMENT is human-owned, INSUFFICIENT_EVIDENCE is a
  valid and expected output.
- Synthetic quarantine is structural: synthetic rows are rejected from real
  assessments at the service layer (422), not by UI convention.
- No PERSON entity kind exists in schema or code; person-identifying intake is
  out of scope and will be refused.
- Hypotheses are never auto-concluded; contradictions are surfaced, not resolved
  by the system; gaps are first-class records.
- Generative models are off unless explicitly configured, and their outputs are
  re-validated statement-by-statement before storage.
