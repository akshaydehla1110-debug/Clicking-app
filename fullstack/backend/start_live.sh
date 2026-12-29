#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")"

if [ ! -d ".venv" ]; then
  python3 -m venv .venv
fi

source .venv/bin/activate
pip install -q -r requirements.txt
python -m playwright install chromium

export HOST="${HOST:-0.0.0.0}"
export PORT="${PORT:-8000}"

echo "Starting TabPulse QA live FastAPI backend on http://${HOST}:${PORT}"
echo "Health check: http://127.0.0.1:${PORT}/api/health"
exec uvicorn app.main:app --host "${HOST}" --port "${PORT}"
