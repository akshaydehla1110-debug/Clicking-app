from functools import lru_cache
from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_file=".env", extra="ignore")

    backend_host: str = "127.0.0.1"
    backend_port: int = 8000
    cors_origins: str = "http://localhost:5173,http://127.0.0.1:5173"

    default_dwell_seconds: int = 60
    default_safe_test_mode: bool = True
    headless_browser: bool = True
    proxy_db_path: str = "tabpulse_qa.db"

    authorized_proxy_list: str = ""
    authorized_proxy_feed_url: str = ""
    authorized_proxy_feed_bearer_token: str = ""

    # Placeholder only — no ProxyDB API endpoints are invented.
    # Supply official ProxyDB documentation to implement an authenticated client.
    proxydb_base_url: str = ""
    proxydb_api_key: str = ""

    # LambdaTest Real Device Automation credentials (server-side ONLY).
    # Never return these values in API responses, logs, or frontend payloads.
    lt_username: str = ""
    lt_access_key: str = ""
    lt_region: str = "us"

    # Autonomous AI Agent Mode — Fernet key for encrypting approved proxy credentials at rest.
    # Generate with: python -c "from cryptography.fernet import Fernet; print(Fernet.generate_key().decode())"
    # Never expose to frontend code, logs, or API responses.
    proxy_credential_key: str = ""
    agent_default_max_sessions: int = 5
    agent_default_max_retries: int = 2
    approved_ip_check_endpoints: str = (
        "https://api.ipify.org?format=json,"
        "https://api64.ipify.org?format=json,"
        "https://checkip.amazonaws.com,"
        "https://ifconfig.me/ip"
    )
    default_ip_check_url: str = "https://api.ipify.org?format=json"
    strict_proxy_fail_stop: bool = False

    # Central AI Brain / Gemini API configuration (server-side ONLY).
    # Never expose GEMINI_API_KEY in Android APKs, frontend JS, logs, or API payloads.
    ai_provider: str = "gemini"
    gemini_api_key: str = ""
    gemini_model: str = "gemini-2.5-flash"
    gemini_base_url: str = "https://generativelanguage.googleapis.com/v1beta"
    ai_request_timeout_seconds: float = 25.0
    ai_max_retries: int = 2

    @property
    def cors_origin_list(self) -> list[str]:
        return [origin.strip() for origin in self.cors_origins.split(",") if origin.strip()]

    @property
    def lambdatest_configured(self) -> bool:
        return bool(self.lt_username.strip() and self.lt_access_key.strip())

    @property
    def gemini_configured(self) -> bool:
        return bool(self.gemini_api_key.strip())


@lru_cache
def get_settings() -> Settings:
    return Settings()
