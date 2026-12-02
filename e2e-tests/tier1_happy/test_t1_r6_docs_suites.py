"""Consistency checks for the published setup and architecture guides."""
import re
import pytest

pytestmark = [pytest.mark.tier1, pytest.mark.req_r6, pytest.mark.mode_static]


def test_local_documentation_links_resolve(e2e_config):
    root = e2e_config.repo_root
    paths = [root / "README.md", root / "ARCHITECTURE.md", root / "frontend/README.md",
             root / "research_revision/README.md", *sorted((root / "docs").glob("*.md"))]
    for path in paths:
        for target in re.findall(r"\]\(([^)]+)\)", path.read_text()):
            if "://" not in target and not target.startswith("#"):
                assert (path.parent / target.split("#")[0]).exists(), (path, target)


def test_documented_schema_and_replay_match_repository(e2e_config):
    root = e2e_config.repo_root
    migrations = list((root / "db/init").glob("*.sql"))
    for name in ("README.md", "ARCHITECTURE.md"):
        text = (root / name).read_text()
        assert f"{len(migrations)} numbered migrations" in text
        assert "replay/2" in text
        assert "B02, B03, B04, B8A, B11, B12" in text


def test_repository_attribution_and_citation_agree(e2e_config):
    root = e2e_config.repo_root
    readme = (root / "README.md").read_text()
    citation = (root / "CITATION.cff").read_text()
    assert "Aarav Singh" in readme
    assert "https://github.com/s2107aarav/atlas-geospatial" in readme
    assert "repository-code: https://github.com/s2107aarav/atlas-geospatial" in citation
    assert "family-names: Singh" in citation and "given-names: Aarav" in citation
