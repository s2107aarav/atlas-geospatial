.PHONY: test eval eval-project demo seed-small demo-investigation lint trivy up down

PYTHON := $(if $(wildcard ai-worker-env/bin/python),./ai-worker-env/bin/python,$(shell command -v python3 || command -v python))

test: eval
	cd frontend && npm test

up:
	docker compose up -d postgres rabbitmq redis
down:
	docker compose down

seed-small:
	$(PYTHON) scripts/ingest_stac.py --limit 2000
	@echo "seeded 2k COGs + data/stac_items.jsonl (<500MB target). Then: ingest_eurosat --resume"

demo: up seed-small
	@echo "open http://localhost:5173  api http://localhost:8080/api/v1/intelligence/system/status"

demo-investigation:
	./scripts/seed_demo_investigation.sh

eval:
	HF_HUB_OFFLINE=1 OFFLINE_MODE=true ALLOW_RANDOM_WEIGHTS=true $(PYTHON) -m pytest ai-worker/tests/ -v
	cd geospatial-orchestrator && ./mvnw test

eval-project:
	python3 scripts/evaluate_project.py
	cd geospatial-orchestrator && ./mvnw test -q

lint:
	cd frontend && npm run lint

trivy:
	trivy fs --severity HIGH,CRITICAL . || true
