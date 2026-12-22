#!/usr/bin/env python3
"""Tests for fetch_bedrock_guardrail_permissions.py, on the Amazon Bedrock user guide's prerequisites for model
inference in its markup."""
from __future__ import annotations

import json

import pytest

import fetch_bedrock_guardrail_permissions as f
import vendored_sources

REQUIRED = '<code class="code">bedrock:ApplyGuardrail</code> – Required to apply a guardrail during model invocation.'


def prerequisites(*required: str) -> str:
    said = ('<code class="code">bedrock:GetGuardrail</code> – Required to use a guardrail during model invocation.',
            *(required or (REQUIRED,)),
            '<code class="code">bedrock:ListGuardrails</code> – Required to choose a guardrail in the Amazon Bedrock '
            'console.')
    return ('<html><body><p>The following actions allow a role to access and apply guardrails from Amazon Bedrock '
            'Guardrails during model invocation:</p><div class="itemizedlist"><ul class="itemizedlist">'
            + "".join(f'<li class="listitem"><p>{each}</p></li>' for each in said) + "</ul></div></body></html>")


def test_the_action_required_to_apply_a_guardrail_is_copied_with_its_sentence():
    built = f.build({f.PREREQUISITES: prerequisites()}.__getitem__)
    assert built["_source"]["pages"] == [f.PREREQUISITES]
    assert built["_source"]["fetcher"] == "tools/aws/fetch_bedrock_guardrail_permissions.py"
    # bedrock:GetGuardrail's item says it is required to use a guardrail, not to apply one.
    assert built["action"] == {"action": "bedrock:ApplyGuardrail",
                               "sentence": "bedrock:ApplyGuardrail – Required to apply a guardrail during model "
                                           "invocation."}


@pytest.mark.parametrize("page", [
    prerequisites(REQUIRED.replace("during model invocation", "during inference")),
    prerequisites(REQUIRED, REQUIRED.replace("ApplyGuardrail", "ApplyGuardrails")),
])
def test_a_page_whose_wording_changed_is_refused(page):
    with pytest.raises(ValueError, match="not one"):
        f.build({f.PREREQUISITES: page}.__getitem__)


def test_verify_fails_on_a_stale_file_and_cannot_run_without_the_page(tmp_path, monkeypatch, capsys):
    pages_now = {f.PREREQUISITES: prerequisites()}
    output = tmp_path / "bedrock-guardrail-permissions.json"
    monkeypatch.setattr(f, "OUTPUT", output)
    monkeypatch.setattr(vendored_sources, "REPO_ROOT", tmp_path)
    assert f.main([], fetch=pages_now.__getitem__) == 0
    assert json.loads(output.read_text(encoding="utf-8"))["action"]["action"] == "bedrock:ApplyGuardrail"
    assert f.main(["--verify"], fetch=pages_now.__getitem__) == 0
    assert not f.stale(json.loads(output.read_text(encoding="utf-8")), pages_now)
    pages_now[f.PREREQUISITES] = prerequisites(REQUIRED.replace("bedrock:ApplyGuardrail", "bedrock:UseGuardrail"))
    assert f.main(["--verify"], fetch=pages_now.__getitem__) == 1

    def unreachable(url: str) -> str:
        raise OSError("unreachable")
    assert f.main(["--verify"], fetch=unreachable) == 2
    assert "could not read the Amazon Bedrock user guide" in capsys.readouterr().err
