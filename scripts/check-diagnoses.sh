#!/usr/bin/env bash
# Asks the real Gemini model about eight typical problems, three times each, and writes the answers to
# target/diagnoses-<model>.json. Needs RELAY_GEMINI_API_KEY in .env and costs 24 requests.
# RELAY_GEMINI_MODEL chooses another model.
set -euo pipefail
cd "$(dirname "$0")/.."

# Only this one value, so that no other secret from .env reaches the tests.
key=${RELAY_GEMINI_API_KEY:-$(sed -n 's/^RELAY_GEMINI_API_KEY=//p' .env 2> /dev/null | tail -1)}
[ -n "$key" ] || { echo "Set RELAY_GEMINI_API_KEY in .env first" >&2; exit 1; }
RELAY_GEMINI_API_KEY=$key RELAY_CHECK_DIAGNOSES=true ./mvnw -q test -Dtest=RealGeminiTest
