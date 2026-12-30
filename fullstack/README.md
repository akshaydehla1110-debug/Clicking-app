# TabPulse QA — Companion Full-Stack Dashboard

This directory contains the complete **React + TypeScript + Python FastAPI + Playwright (Chromium)** full-stack implementation alongside the native Android Jetpack Compose app in `/app/`.

## Features

- **Automatic Proxy Manager (SQLite WAL):** HTTP, HTTPS, and SOCKS5 support with country & protocol filters, search, allowlisted sorting, pagination, latency & success-rate tracking, health monitoring, and failure logs.
- **Permitted ProxyDB Import Workflow:** No invented ProxyDB API endpoints. Open `https://proxydb.net/` in your browser, filter as needed, then paste table rows / upload TXT, CSV, or JSON exports (plus an optional single-request user-triggered fetch of a permitted `https://proxydb.net/` public listing page with graceful fallback).
- **Connectivity Testing:** Fast async TCP sweep (`Check All`) plus per-proxy Playwright Chromium end-to-end probe against a safe QA URL.
- **Automatic Session Assignment:** Ranks working proxies by highest success rate then lowest latency, optionally filtered by protocol and country.
- **LambdaTest Ad Testing Mode (Real Android Chrome):** Uses official LambdaTest REST & W3C WebDriver APIs (`LT_USERNAME`, `LT_ACCESS_KEY`, `LT_REGION` in backend `.env` only). Runs ~40s progressive-scroll ad audits per device, rotates eligible free Android devices within account quotas, hard-disables screenshots/video, and saves reports in SQLite.
- **Staging Ad QA & Fraud Detection Lab:** Device emulation profiles (`Pixel 7`, `iPhone 14`, `iPad (gen 7)`, `Desktop Chrome`), isolated contexts, allowlisted staging server exemption, non-billable `TEST` vs. isolated `PRODUCTION` ledgers, synthetic bot-detection confusion matrix, screenshots, and CSV reports.
- **AI Website Ad Testing Automation (Playwright):** Scans authorized URLs across Desktop (`1440x900`) and Mobile (`Pixel 7`), captures full-page and per-ad PNG screenshots, extracts position, image, title, destination URL, and clickable selector, runs **Test Ads** inside isolated contexts (sandbox clicks for test units; non-destructive broken-link verification with zero spoofed clicks on live ads), and stores `PASSED`/`FAILED`/`PENDING` reports and testing history in SQLite.

## Safety & Compliance Boundaries

- **Safe Test Mode (default ON):** Runs against `backend/mock_site/index.html` containing clearly labeled local mock ad elements (`data-mock-ad="true"`).
- **Third-Party Ad Guard (always ON globally):** Blocks outbound requests and clicks to real third-party ad networks. Only your explicitly configured staging ad server origin is exempted in the Lab.
- **Credential Hygiene:** Proxy credentials (`user:pass@` or `host:port:user:pass`) are stripped/redacted before storage, logging, or API responses.
- **Strictly Excluded:** No ad-click generation, click fraud, CAPTCHA bypass, anti-detection evasion, or proxy rotation to manipulate ad impressions/clicks.

## Project Structure

```text
fullstack/
├── .env.example
├── README.md
├── backend/
│   ├── requirements.txt
│   ├── mock_site/
│   │   └── index.html
│   ├── tests/
│   │   └── test_proxy_manager.py
│   └── app/
│       ├── __init__.py
│       ├── config.py
│       ├── models.py
│       ├── database.py
│       ├── proxy_manager.py
│       ├── lab_service.py
│       ├── automation.py
│       └── main.py
└── frontend/
    ├── package.json
    ├── tsconfig.json
    ├── vite.config.ts
    ├── index.html
    └── src/
        ├── main.tsx
        ├── types.ts
        ├── index.css
        ├── ProxyManagerPanel.tsx
        └── App.tsx
```

## How to Run Locally

### 1. Start the FastAPI + Playwright Backend

```bash
cd fullstack/backend
python3 -m venv .venv
source .venv/bin/activate
pip install -r requirements.txt
playwright install chromium
cp ../.env.example .env
uvicorn app.main:app --reload --port 8000
```

### 2. Run Backend Unit Tests

```bash
cd fullstack/backend
python3 -m unittest discover -s tests -v
```

### 3. Start the React + TypeScript Frontend

Open a second terminal:

```bash
cd fullstack/frontend
npm install
npm run dev
```

Open `http://localhost:5173` in your browser. Vite automatically proxies `/api/*` and `/ws/*` to `http://127.0.0.1:8000`.

### 4. Configure Autonomous AI Agent Mode & LambdaTest Credentials

In `fullstack/backend/.env` (never in frontend `.env` or Android code):

```env
LT_USERNAME=your_lambdatest_username
LT_ACCESS_KEY=your_lambdatest_access_key
LT_REGION=us
PROXY_CREDENTIAL_KEY=<generate via: python -c "from cryptography.fernet import Fernet; print(Fernet.generate_key().decode())">
AGENT_DEFAULT_MAX_SESSIONS=5
AGENT_DEFAULT_MAX_RETRIES=2
```

- Start with **Test 1 Free Device** (`POST /api/agent/test-single-device`) to verify free-plan LambdaTest device allocation, Chrome launch (ad blocker disabled for inspection, screenshots & video hard-disabled), progressive scrolling, responsive/link/tab/ad inspection, and guaranteed device release.
- Proxy credentials added in the **Approved Proxy Health Pool** are encrypted at rest with Fernet (`PROXY_CREDENTIAL_KEY`) and never returned in API responses or logs.
- Run `python3 -m unittest tests/test_autonomous_agent.py -v` after installing `requirements.txt`.

### 5. Build & Download Android APKs (Debug & Release)

- **Pre-built Debug APK in Repo:** `tabpulse-debug.apk` at project root (also output at `app/build/outputs/apk/debug/app-debug.apk`).
- **One-click Web Download:** When running the FastAPI + Vite fullstack app, click **Download DEBUG APK** in the dashboard header or fetch `/api/apk/download?variant=debug`.
- **Build Debug APK:**

```bash
./gradlew :app:assembleDebug
```

- **Build Signed Release APK:** Create an upload keystore (`my-upload-key.jks` with alias `upload`) or pass `KEYSTORE_PATH`, `STORE_PASSWORD`, and `KEY_PASSWORD`:

```bash
keytool -genkey -v -keystore my-upload-key.jks -keyalg RSA -keysize 2048 -validity 10000 -alias upload
KEYSTORE_PATH=./my-upload-key.jks STORE_PASSWORD="<store_pass>" KEY_PASSWORD="<key_pass>" ./gradlew :app:assembleRelease
```

Release output will be generated at `app/build/outputs/apk/release/app-release.apk`.


