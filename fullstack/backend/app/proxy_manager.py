import asyncio
import base64
import csv
import html as html_lib
import io
import ipaddress
import json
import re
import socket
import ssl
import time
import uuid
from datetime import datetime
from typing import Awaitable, Callable, Optional
from urllib.parse import urlparse

import httpx

from .agent_proxy_health import CredentialCipher, redact_proxy_secrets
from .database import ProxyDatabase
from .models import (
    AddProxyRequest,
    ProxyConnectionStatus,
    ProxyEntry,
    ProxyHealthLog,
    ProxySelectionStrategy,
    ProxyStatus,
    SessionProxyRecord,
)

ALLOWED_SCHEMES = {"http", "https", "socks5"}
METADATA_HOSTS = {"169.254.169.254", "metadata.google.internal"}
PERMITTED_PROXYDB_HOSTS = {"proxydb.net", "www.proxydb.net"}
DEFAULT_APPROVED_IP_CHECK_ENDPOINTS = (
    "https://api.ipify.org?format=json",
    "https://api64.ipify.org?format=json",
    "https://checkip.amazonaws.com",
    "https://ifconfig.me/ip",
)
MAX_IMPORT_BYTES = 250_000
MIN_PROXYDB_COOLDOWN_S = 30.0
MIN_AUTO_REFRESH_SECONDS = 300
BLOCKED_AD_DOMAINS = (
    "doubleclick.net",
    "googlesyndication.com",
    "googleadservices.com",
    "criteo.com",
    "taboola.com",
    "outbrain.com",
)


def mask_proxy_credentials(text: str) -> str:
    """Redact credentials in URLs or host:port:user:pass strings before logging/returning."""
    if not text:
        return ""
    masked = re.sub(r"://[^:@/\s]+:[^@/\s]+@", "://***:***@", text)
    masked = re.sub(r"\b([a-zA-Z0-9.-]+:\d{2,5}):[^\s:,;]+:[^\s:,;]+\b", r"\1:***", masked)
    return masked


def is_private_or_restricted_host(host: str) -> bool:
    lower = host.lower().strip()
    if lower in {"localhost"} or lower.endswith(".local") or lower in METADATA_HOSTS:
        return True
    try:
        ip = ipaddress.ip_address(lower)
        return ip.is_private or ip.is_loopback or ip.is_link_local or ip.is_multicast or ip.is_reserved
    except ValueError:
        pass
    try:
        infos = socket.getaddrinfo(host, None)
        for info in infos:
            ip = ipaddress.ip_address(info[4][0])
            if ip.is_private or ip.is_loopback or ip.is_link_local or ip.is_multicast or ip.is_reserved:
                return True
    except socket.gaierror:
        pass
    return False


def _normalize_protocol(raw: str, default: str = "http") -> str:
    proto = (raw or default).strip().lower()
    if proto == "socks":
        return "socks5"
    if proto in ALLOWED_SCHEMES:
        return proto
    return default if default in ALLOWED_SCHEMES else "http"


def _normalize_country(raw: str) -> str:
    clean = re.sub(r"[^A-Za-z]", "", (raw or "").strip()).upper()
    if len(clean) == 2:
        return clean
    if raw and raw.strip():
        return raw.strip().upper()[:16]
    return "UNKNOWN"


def _make_entry(
    host: str,
    port: int,
    protocol: str,
    country: str = "UNKNOWN",
    anonymity: str = "",
    label: str = "",
    has_auth: bool = False,
    source: str = "User List",
) -> Optional[ProxyEntry]:
    clean_host = host.strip().lower()
    if not clean_host or " " in clean_host or len(clean_host) > 253:
        return None
    if not (1 <= port <= 65535):
        return None
    if clean_host in METADATA_HOSTS:
        return None
    norm_proto = _normalize_protocol(protocol)
    return ProxyEntry(
        id=str(uuid.uuid4()),
        label=label.strip()[:80],
        endpoint=f"{norm_proto}://{clean_host}:{port}",
        host=clean_host,
        port=port,
        protocol=norm_proto,
        country=_normalize_country(country),
        anonymity=anonymity.strip()[:32],
        has_auth=has_auth,
        source=source[:60],
        status=ProxyStatus.UNTESTED,
        created_at=datetime.now().isoformat(timespec="seconds"),
    )


def validate_ip_check_url(
    url: str,
    extra_approved_endpoints: Optional[list[str]] = None,
    allow_local_test_endpoint: bool = False,
) -> str:
    """Validate that an IP-check endpoint is on the approved allowlist and safe from SSRF."""
    raw = (url or DEFAULT_APPROVED_IP_CHECK_ENDPOINTS[0]).strip()
    parsed = urlparse(raw)
    host = (parsed.hostname or "").lower().strip()
    if not host:
        raise ValueError("IP-check URL must include a valid hostname.")
    if any(host == d or host.endswith(f".{d}") for d in BLOCKED_AD_DOMAINS):
        raise ValueError("Third-party ad domains cannot be used as IP-check endpoints.")

    if allow_local_test_endpoint and parsed.scheme in {"http", "https"} and host in {"127.0.0.1", "localhost"}:
        return raw

    if parsed.scheme != "https":
        raise ValueError("Approved IP-check endpoints must use HTTPS.")
    if is_private_or_restricted_host(host):
        raise ValueError("Private, loopback, or metadata hosts are blocked for IP verification.")

    approved_hosts: set[str] = set()
    for ep in (*DEFAULT_APPROVED_IP_CHECK_ENDPOINTS, *(extra_approved_endpoints or [])):
        ep_host = (urlparse(ep.strip()).hostname or "").lower().strip()
        if ep_host:
            approved_hosts.add(ep_host)
    if host not in approved_hosts:
        raise ValueError(
            f"Unapproved IP-check host '{host}'. Allowed hosts: {', '.join(sorted(approved_hosts))}."
        )
    return raw


def extract_verified_ip(body: str) -> str:
    """Parse JSON (`{\"ip\": ...}`) or plain-text IP response and validate it via ipaddress."""
    trimmed = (body or "").strip()
    if not trimmed:
        raise ValueError("IP-check endpoint returned an empty response.")

    candidate = ""
    if trimmed.startswith("{"):
        try:
            payload = json.loads(trimmed)
            if isinstance(payload, dict):
                candidate = str(payload.get("ip") or payload.get("origin") or "").strip()
        except json.JSONDecodeError:
            candidate = ""
    if not candidate:
        first_line = trimmed.splitlines()[0].strip()
        candidate = first_line.split(",")[0].strip()

    try:
        parsed_ip = ipaddress.ip_address(candidate)
    except ValueError as exc:
        raise ValueError("IP-check endpoint did not return a valid IP address.") from exc
    return str(parsed_ip)


def parse_proxy_line_with_creds(
    line: str,
    source: str = "User List",
    default_protocol: str = "http",
    default_country: str = "UNKNOWN",
) -> tuple[Optional[ProxyEntry], str, str]:
    raw = line.strip()
    if not raw or raw.startswith("#") or raw.startswith("//"):
        return None, "", ""

    protocol = _normalize_protocol(default_protocol)
    if "://" in raw:
        scheme, rest = raw.split("://", 1)
        scheme = scheme.lower().strip()
        if scheme == "socks":
            scheme = "socks5"
        if scheme not in ALLOWED_SCHEMES:
            return None, "", ""
        protocol = scheme
        raw = rest

    raw = raw.split("/", 1)[0]
    username = ""
    password = ""
    has_auth = False
    if "@" in raw:
        cred_part, raw = raw.rsplit("@", 1)
        has_auth = True
        if ":" in cred_part:
            username, password = cred_part.split(":", 1)
        else:
            username = cred_part

    parts = raw.split(":")
    if len(parts) not in (2, 4):
        return None, "", ""
    if len(parts) == 4:
        has_auth = True
        username = parts[2].strip()
        password = parts[3]

    host = parts[0].strip().lower()
    try:
        port = int(parts[1].strip())
    except ValueError:
        return None, "", ""

    entry = _make_entry(
        host=host,
        port=port,
        protocol=protocol,
        country=default_country,
        has_auth=has_auth,
        source=source,
    )
    return entry, username.strip(), password


def parse_proxy_line(
    line: str,
    source: str = "User List",
    default_protocol: str = "http",
    default_country: str = "UNKNOWN",
) -> Optional[ProxyEntry]:
    entry, _user, _pwd = parse_proxy_line_with_creds(
        line=line,
        source=source,
        default_protocol=default_protocol,
        default_country=default_country,
    )
    return entry


def parse_csv_proxies(
    csv_text: str,
    source: str = "CSV Import",
    default_protocol: str = "http",
    default_country: str = "UNKNOWN",
) -> tuple[list[ProxyEntry], int]:
    """Parse header-based or positional CSV exports (e.g. ip,port,protocol,country,anonymity)."""
    entries: list[ProxyEntry] = []
    skipped = 0
    stream = io.StringIO(csv_text.lstrip("\ufeff"))
    rows = [r for r in csv.reader(stream) if any(cell.strip() for cell in r)]
    if not rows:
        return [], 0

    header = [c.strip().lower() for c in rows[0]]
    has_header = any(h in {"ip", "host", "address", "endpoint", "port"} for h in header)

    def idx_of(*names: str) -> Optional[int]:
        for name in names:
            if name in header:
                return header.index(name)
        return None

    if has_header:
        host_idx = idx_of("ip", "host", "address", "server")
        port_idx = idx_of("port")
        proto_idx = idx_of("protocol", "type", "scheme")
        country_idx = idx_of("country", "country_code", "cc", "location")
        anon_idx = idx_of("anonymity", "anon")
        label_idx = idx_of("label", "name")
        endpoint_idx = idx_of("endpoint", "proxy")
        data_rows = rows[1:]
    else:
        host_idx = 0
        port_idx = 1
        proto_idx = 2
        country_idx = 3
        anon_idx = 4
        label_idx = None
        endpoint_idx = None
        data_rows = rows

    for row in data_rows:
        if endpoint_idx is not None and endpoint_idx < len(row) and ":" in row[endpoint_idx]:
            entry = parse_proxy_line(
                row[endpoint_idx],
                source=source,
                default_protocol=row[proto_idx] if proto_idx is not None and proto_idx < len(row) else default_protocol,
                default_country=row[country_idx] if country_idx is not None and country_idx < len(row) else default_country,
            )
            if entry:
                if label_idx is not None and label_idx < len(row):
                    entry.label = row[label_idx].strip()[:80]
                if anon_idx is not None and anon_idx < len(row):
                    entry.anonymity = row[anon_idx].strip()[:32]
                entries.append(entry)
            else:
                skipped += 1
            continue

        if host_idx is not None and port_idx is not None and host_idx < len(row) and port_idx < len(row):
            raw_host = row[host_idx].strip()
            raw_port = row[port_idx].strip()
            if ":" in raw_host and not raw_port.isdigit():
                entry = parse_proxy_line(raw_host, source=source, default_protocol=default_protocol, default_country=default_country)
            else:
                try:
                    port = int(raw_port)
                except ValueError:
                    skipped += 1
                    continue
                proto = row[proto_idx].strip() if proto_idx is not None and proto_idx < len(row) else default_protocol
                country = row[country_idx].strip() if country_idx is not None and country_idx < len(row) else default_country
                anon = row[anon_idx].strip() if anon_idx is not None and anon_idx < len(row) else ""
                label = row[label_idx].strip() if label_idx is not None and label_idx < len(row) else ""
                entry = _make_entry(raw_host, port, proto, country, anon, label, source=source)
            if entry:
                entries.append(entry)
            else:
                skipped += 1
        elif len(row) == 1:
            entry = parse_proxy_line(row[0], source=source, default_protocol=default_protocol, default_country=default_country)
            if entry:
                entries.append(entry)
            else:
                skipped += 1
        else:
            skipped += 1

    return entries, skipped


def parse_json_proxies(
    json_text: str,
    source: str = "JSON Import",
    default_protocol: str = "http",
) -> tuple[list[ProxyEntry], int]:
    try:
        payload = json.loads(json_text)
    except json.JSONDecodeError:
        return [], 1

    items = payload
    if isinstance(payload, dict):
        for key in ("proxies", "data", "results", "list"):
            if isinstance(payload.get(key), list):
                items = payload[key]
                break
        else:
            items = [payload]

    if not isinstance(items, list):
        return [], 1

    entries: list[ProxyEntry] = []
    skipped = 0
    for item in items:
        if isinstance(item, str):
            e = parse_proxy_line(item, source=source, default_protocol=default_protocol)
        elif isinstance(item, dict):
            if "endpoint" in item and isinstance(item["endpoint"], str):
                e = parse_proxy_line(
                    item["endpoint"],
                    source=source,
                    default_protocol=str(item.get("protocol") or item.get("type") or default_protocol),
                    default_country=str(item.get("country") or item.get("country_code") or "UNKNOWN"),
                )
            else:
                host = str(item.get("ip") or item.get("host") or "").strip()
                try:
                    port = int(item.get("port"))
                except (TypeError, ValueError):
                    skipped += 1
                    continue
                proto = str(item.get("protocol") or item.get("type") or default_protocol)
                country = str(item.get("country") or item.get("country_code") or "UNKNOWN")
                anon = str(item.get("anonymity") or "")
                label = str(item.get("label") or item.get("name") or "")
                e = _make_entry(host, port, proto, country, anon, label, source=source)
        else:
            e = None

        if e:
            entries.append(e)
        else:
            skipped += 1

    return entries, skipped


def parse_proxydb_public_listing(
    raw_data: str,
    source: str = "ProxyDB Import",
    default_protocol: str = "http",
) -> tuple[list[ProxyEntry], int]:
    """Parse user-supplied ProxyDB public listing data (HTML table, CSV, JSON, or pasted text).

    Does NOT call any undocumented/invented ProxyDB API endpoints.
    """
    trimmed = raw_data.strip()
    if not trimmed:
        return [], 0

    if trimmed.startswith(("[", "{")):
        return parse_json_proxies(trimmed, source=source, default_protocol=default_protocol)

    # Detect ProxyDB-style or generic HTML table rows
    if "<tr" in trimmed.lower() or "<td" in trimmed.lower():
        entries: list[ProxyEntry] = []
        skipped = 0
        for row_html in re.findall(r"<tr[^>]*>(.*?)</tr>", trimmed, flags=re.IGNORECASE | re.DOTALL):
            clean = html_lib.unescape(re.sub(r"<[^>]+>", " ", row_html))
            clean = re.sub(r"\s+", " ", clean).strip()
            ep_match = re.search(r"\b((?:\d{1,3}\.){3}\d{1,3}|[a-zA-Z0-9-]+(?:\.[a-zA-Z0-9-]+)+):(\d{2,5})\b", clean)
            if not ep_match:
                continue
            host, port_str = ep_match.group(1), ep_match.group(2)
            proto_match = re.search(r"\b(socks5|https|http)\b", clean, flags=re.IGNORECASE)
            cc_match = re.search(r"\b([A-Z]{2})\b", clean)
            proto = proto_match.group(1).lower() if proto_match else default_protocol
            country = cc_match.group(1) if cc_match and cc_match.group(1) not in {"IP", "OK", "NO"} else "UNKNOWN"
            entry = _make_entry(host, int(port_str), proto, country=country, source=source)
            if entry:
                entries.append(entry)
            else:
                skipped += 1
        if entries:
            return entries, skipped

    # Detect CSV format (comma-separated header or multi-column lines)
    first_line = trimmed.splitlines()[0]
    if "," in first_line and (
        any(tok in first_line.lower() for tok in ("ip", "host", "port", "protocol", "country"))
        or len(first_line.split(",")) >= 3
    ):
        return parse_csv_proxies(trimmed, source=source, default_protocol=default_protocol)

    # Otherwise parse line-by-line plain text (supports pasted "198.51.100.1:8080 HTTP US" rows)
    entries = []
    skipped = 0
    for line in trimmed.splitlines():
        row = line.strip()
        if not row or row.startswith("#") or row.startswith("//"):
            continue
        direct = parse_proxy_line(row, source=source, default_protocol=default_protocol)
        if direct:
            entries.append(direct)
            continue
        ep_match = re.search(r"\b((?:\d{1,3}\.){3}\d{1,3}|[a-zA-Z0-9-]+(?:\.[a-zA-Z0-9-]+)+):(\d{2,5})\b", row)
        if ep_match:
            proto_match = re.search(r"\b(socks5|https|http)\b", row, flags=re.IGNORECASE)
            cc_match = re.search(r"(?:\s|\t|\|)([A-Z]{2})(?:\s|\t|\||$)", row)
            proto = proto_match.group(1).lower() if proto_match else default_protocol
            country = cc_match.group(1) if cc_match else "UNKNOWN"
            e = _make_entry(ep_match.group(1), int(ep_match.group(2)), proto, country=country, source=source)
            if e:
                entries.append(e)
            else:
                skipped += 1
        else:
            skipped += 1

    return entries, skipped


class ProxyManager:
    """SQLite-backed Automatic Proxy Manager for authorized website QA testing."""

    def __init__(
        self,
        db_path: str = "tabpulse_qa.db",
        initial_list: str = "",
        credential_key: str = "",
        approved_ip_check_endpoints: Optional[list[str]] = None,
    ) -> None:
        self.db = ProxyDatabase(db_path)
        self.cipher = CredentialCipher(credential_key)
        self.approved_ip_check_endpoints = list(
            approved_ip_check_endpoints or DEFAULT_APPROVED_IP_CHECK_ENDPOINTS
        )
        self._last_proxydb_fetch_ts: float = 0.0
        self._last_proxydb_fetch_monotonic: float = 0.0
        self.last_proxydb_refresh_at: Optional[str] = None
        self.auto_refresh_enabled: bool = False
        self.auto_refresh_interval_s: int = 900
        self._auto_refresh_task: Optional[asyncio.Task] = None
        if initial_list:
            self.add_bulk(initial_list.replace(",", "\n"), source="Env Seed")

    def _encrypt_creds(self, username: str, password: str) -> str:
        user = (username or "").strip()
        pwd = password or ""
        if not user and not pwd:
            return ""
        return self.cipher.encrypt(f"{user}\n{pwd}")

    def get_decrypted_credentials(self, proxy_id: str) -> tuple[str, str]:
        """Server-side internal only. Never expose return value in API responses or logs."""
        blob = self.db.get_encrypted_credentials(proxy_id)
        if not blob:
            return "", ""
        plain = self.cipher.decrypt(blob)
        if "\n" not in plain:
            return plain, ""
        user, pwd = plain.split("\n", 1)
        return user, pwd

    def get_proxy_secrets(self, proxy_id: Optional[str]) -> list[str]:
        if not proxy_id:
            return []
        try:
            user, pwd = self.get_decrypted_credentials(proxy_id)
            return [s for s in (user, pwd) if s]
        except Exception:
            return []

    def get_playwright_proxy_config(self, proxy_id: str) -> Optional[dict[str, str]]:
        """Build Playwright context proxy dict server-side (never serialize to frontend)."""
        entry = self.db.get(proxy_id)
        if not entry:
            return None
        cfg: dict[str, str] = {"server": entry.endpoint}
        if entry.has_auth or self.db.get_encrypted_credentials(proxy_id):
            user, pwd = self.get_decrypted_credentials(proxy_id)
            if user:
                cfg["username"] = user
            if pwd:
                cfg["password"] = pwd
        return cfg

    def list_all(self) -> list[ProxyEntry]:
        return self.db.list_all()

    def query_page(
        self,
        search: str = "",
        protocol: Optional[str] = None,
        country: Optional[str] = None,
        status: Optional[str] = None,
        sort_by: str = "status",
        page: int = 1,
        page_size: int = 20,
    ) -> dict:
        return self.db.query_page(
            search=search,
            protocol=protocol,
            country=country,
            status=status,
            sort_by=sort_by,
            page=page,
            page_size=page_size,
        )

    def get(self, proxy_id: Optional[str]) -> Optional[ProxyEntry]:
        if not proxy_id:
            return None
        return self.db.get(proxy_id)

    def clear(self) -> None:
        self.db.clear()

    def remove(self, proxy_id: str) -> bool:
        return self.db.delete(proxy_id)

    def mark_used(self, proxy_id: str) -> None:
        self.db.mark_used(proxy_id, datetime.now().strftime("%Y-%m-%d %H:%M:%S"))

    def list_health_logs(self, limit: int = 100, failures_only: bool = False) -> list[ProxyHealthLog]:
        return self.db.list_health_logs(limit=limit, failures_only=failures_only)

    def clear_health_logs(self) -> None:
        self.db.clear_health_logs()

    def record_session_proxy(
        self,
        session_id: str,
        source: str,
        target_url: str,
        proxy_id: Optional[str],
        proxy_endpoint: str,
        connection_status: str,
        verified_exit_ip: Optional[str] = None,
        reassigned_from_proxy_id: Optional[str] = None,
        error_detail: Optional[str] = None,
        record_id: Optional[str] = None,
        started_at: Optional[str] = None,
        ended_at: Optional[str] = None,
    ) -> SessionProxyRecord:
        secrets = self.get_proxy_secrets(proxy_id)
        safe_err = redact_proxy_secrets(error_detail or "", secrets)[:240] or None
        safe_ep = redact_proxy_secrets(proxy_endpoint or "", secrets)[:160]
        rec = SessionProxyRecord(
            id=record_id or f"{session_id}:{proxy_id or 'none'}",
            session_id=session_id,
            source=source,
            target_url=redact_proxy_secrets(target_url, secrets)[:400],
            proxy_id=proxy_id,
            proxy_endpoint=safe_ep or "unknown",
            connection_status=connection_status,
            verified_exit_ip=verified_exit_ip,
            reassigned_from_proxy_id=reassigned_from_proxy_id,
            error_detail=safe_err,
            started_at=started_at or datetime.now().isoformat(timespec="seconds"),
            ended_at=ended_at,
        )
        return self.db.upsert_session_proxy_record(rec)

    def list_session_proxy_records(
        self, limit: int = 50, session_id: Optional[str] = None
    ) -> list[SessionProxyRecord]:
        return self.db.list_session_proxy_records(limit=limit, session_id=session_id)

    def clear_session_proxy_records(self) -> None:
        self.db.clear_session_proxy_records()

    def mark_proxy_failed_in_session(self, proxy_id: str, error_detail: str) -> Optional[ProxyEntry]:
        secrets = self.get_proxy_secrets(proxy_id)
        safe_err = redact_proxy_secrets(error_detail or "Proxy connection failed.", secrets)[:140]
        return self.db.record_check_result(
            proxy_id,
            ProxyStatus.FAILED,
            None,
            datetime.now().strftime("%H:%M:%S"),
            safe_err,
            check_mode="SESSION",
            protocol_ok=False,
        )

    def _insert_entries(
        self,
        entries: list[ProxyEntry],
        cred_blobs: Optional[list[str]] = None,
    ) -> tuple[int, int]:
        added = 0
        duplicates = 0
        blobs = cred_blobs if cred_blobs is not None else [""] * len(entries)
        for entry, blob in zip(entries, blobs):
            if self.db.insert_ignore(entry, cred_encrypted=blob):
                added += 1
            else:
                if blob:
                    self.db.upsert_credentials(
                        entry.protocol, entry.host, entry.port, blob, entry.label, entry.country
                    )
                duplicates += 1
        return added, duplicates

    def add_manual(self, req: AddProxyRequest) -> tuple[ProxyEntry, bool]:
        proto = req.protocol.strip().lower()
        if proto == "socks":
            proto = "socks5"
        if proto not in ALLOWED_SCHEMES:
            raise ValueError("Protocol must be http, https, or socks5.")

        host = req.host.strip().lower()
        if not host or " " in host or "://" in host:
            raise ValueError("Enter a valid hostname or IP address without a URL scheme.")
        if host in METADATA_HOSTS:
            raise ValueError("Restricted metadata address blocked.")

        cred_blob = self._encrypt_creds(req.username, req.password)
        has_auth = bool(req.has_auth or cred_blob)

        entry = _make_entry(
            host=host,
            port=req.port,
            protocol=proto,
            country=req.country,
            label=req.label,
            has_auth=has_auth,
            source="Manual",
        )
        if not entry:
            raise ValueError("Invalid proxy host or port.")
        inserted = self.db.insert_ignore(entry, cred_encrypted=cred_blob)
        if not inserted:
            existing = self.db.upsert_credentials(
                entry.protocol, entry.host, entry.port, cred_blob, entry.label, entry.country
            )
            if existing:
                entry = existing
        return entry, inserted

    def add_bulk(
        self,
        raw_text: str,
        source: str = "User List",
        default_protocol: str = "http",
        default_country: str = "UNKNOWN",
    ) -> tuple[int, int]:
        entries: list[ProxyEntry] = []
        cred_blobs: list[str] = []
        skipped = 0
        for line in raw_text.splitlines():
            trimmed = line.strip()
            if not trimmed or trimmed.startswith("#"):
                continue
            entry, user, pwd = parse_proxy_line_with_creds(
                trimmed,
                source=source,
                default_protocol=default_protocol,
                default_country=default_country,
            )
            if entry is None:
                skipped += 1
            else:
                entries.append(entry)
                cred_blobs.append(self._encrypt_creds(user, pwd))
        added, _dupes = self._insert_entries(entries, cred_blobs=cred_blobs)
        return added, skipped

    def import_file_content(
        self,
        filename: str,
        content: str,
        default_protocol: str = "http",
    ) -> tuple[int, int, str]:
        lower = filename.lower()
        if len(content) > MAX_IMPORT_BYTES:
            raise ValueError(f"File exceeds maximum allowed import size ({MAX_IMPORT_BYTES // 1000} KB).")
        if lower.endswith(".csv"):
            entries, skipped = parse_csv_proxies(content, source="CSV Import", default_protocol=default_protocol)
            fmt = "CSV"
        elif lower.endswith(".json"):
            entries, skipped = parse_json_proxies(content, source="JSON Import", default_protocol=default_protocol)
            fmt = "JSON"
        else:
            entries, skipped = parse_proxydb_public_listing(
                content, source="TXT Import", default_protocol=default_protocol
            )
            fmt = "TXT"
        added, _ = self._insert_entries(entries)
        return added, skipped, fmt

    def import_proxydb_listing_text(
        self, raw_listing_data: str, default_protocol: str = "http"
    ) -> tuple[int, int]:
        if len(raw_listing_data) > 300_000:
            raise ValueError("Listing payload exceeds 300 KB limit.")
        entries, skipped = parse_proxydb_public_listing(
            raw_listing_data, source="ProxyDB Public", default_protocol=default_protocol
        )
        added, _ = self._insert_entries(entries)
        return added, skipped

    async def fetch_proxydb_public_page(
        self, listing_url: str, default_protocol: str = "http"
    ) -> tuple[int, int, str]:
        """User-triggered single fetch of a permitted ProxyDB public listing page.

        Does NOT invent API endpoints, bypass anti-bot challenges, or scrape aggressively.
        Falls back cleanly with guidance to use TXT/CSV/paste import if blocked.
        """
        url = (listing_url or "https://proxydb.net/").strip()
        parsed = urlparse(url)
        host = (parsed.hostname or "").lower()
        if parsed.scheme != "https" or host not in PERMITTED_PROXYDB_HOSTS:
            raise ValueError("ProxyDB import URL must use https://proxydb.net/.")
        if is_private_or_restricted_host(host):
            raise ValueError("Restricted network host blocked.")

        last_fetch = max(self._last_proxydb_fetch_ts, self._last_proxydb_fetch_monotonic)
        elapsed = time.monotonic() - last_fetch
        if last_fetch > 0 and elapsed < MIN_PROXYDB_COOLDOWN_S:
            wait_s = int(MIN_PROXYDB_COOLDOWN_S - elapsed) + 1
            raise ValueError(
                f"Respecting ProxyDB.net rate-limit cooldown. Please wait {wait_s}s before refreshing again, or upload a TXT/CSV/JSON export."
            )

        now_mono = time.monotonic()
        self._last_proxydb_fetch_ts = now_mono
        self._last_proxydb_fetch_monotonic = now_mono
        async with httpx.AsyncClient(
            timeout=8.0,
            follow_redirects=False,
            headers={
                "User-Agent": "TabPulseQA-ManualImport/1.0 (authorized QA tool)",
                "Accept": "text/html,text/plain,application/json;q=0.9",
            },
        ) as client:
            resp = await client.get(url)
            if resp.status_code in (403, 429, 503):
                raise ValueError(
                    f"ProxyDB returned HTTP {resp.status_code}. Please copy or export the public listing (TXT/CSV) in your browser and paste/upload it below."
                )
            resp.raise_for_status()
            body = resp.text[:MAX_IMPORT_BYTES]

        added, skipped = self.import_proxydb_listing_text(body, default_protocol=default_protocol)
        if added == 0 and skipped == 0:
            raise ValueError(
                "No public proxy rows detected in the fetched page (proxydb.net relies on browser rendering and has no open JSON/CSV API). Copy the listing table or upload TXT/CSV/JSON below."
            )
        self.last_proxydb_refresh_at = datetime.now().strftime("%H:%M:%S")
        return added, skipped, f"Imported {added} new proxies from ProxyDB public listing ({skipped} skipped/duplicates)."

    async def import_from_authorized_feed(
        self, feed_url: str, bearer_token: str = "", default_protocol: str = "http"
    ) -> tuple[int, int]:
        parsed = urlparse(feed_url.strip())
        if parsed.scheme not in {"http", "https"} or not parsed.hostname:
            raise ValueError("Feed URL must use http:// or https:// with a valid hostname.")
        if is_private_or_restricted_host(parsed.hostname):
            raise ValueError("Feed URL cannot target private, loopback, or link-local addresses.")

        headers = {"Accept": "text/plain, text/csv, application/json;q=0.9"}
        if bearer_token:
            headers["Authorization"] = f"Bearer {bearer_token}"

        async with httpx.AsyncClient(timeout=8.0, follow_redirects=False) as client:
            resp = await client.get(feed_url, headers=headers)
            resp.raise_for_status()
            text = resp.text[:MAX_IMPORT_BYTES]

        added, skipped, _ = self.import_file_content(
            filename=parsed.path or "feed.txt",
            content=text,
            default_protocol=default_protocol,
        )
        return added, skipped

    async def check_one(self, proxy_id: str, timeout_s: float = 4.0) -> Optional[ProxyEntry]:
        """Real backend validation: TCP connect + authenticated HTTP CONNECT or SOCKS5 handshake."""
        entry = self.db.get(proxy_id)
        if not entry:
            return None

        self.db.mark_checking(proxy_id)
        now = datetime.now().strftime("%H:%M:%S")
        start = time.perf_counter()
        writer = None
        secrets: list[str] = []
        username = ""
        password = ""
        has_stored_creds = bool(entry.has_auth or self.db.get_encrypted_credentials(proxy_id))
        if has_stored_creds:
            try:
                username, password = self.get_decrypted_credentials(proxy_id)
                secrets = [s for s in (username, password) if s]
            except Exception as exc:
                safe_err = redact_proxy_secrets(f"Credential decrypt error: {exc}", secrets)[:80]
                return self.db.record_check_result(
                    proxy_id, ProxyStatus.FAILED, None, now, safe_err,
                    check_mode="AUTH", protocol_ok=False, auth_required=True,
                )

        try:
            reader, writer = await asyncio.wait_for(
                asyncio.open_connection(entry.host, entry.port),
                timeout=timeout_s,
            )
            proto = entry.protocol.lower()
            if proto in ("http", "https"):
                auth_header = ""
                if username or password:
                    token = base64.b64encode(f"{username}:{password}".encode("utf-8")).decode("ascii")
                    auth_header = f"Proxy-Authorization: Basic {token}\r\n"
                probe = (
                    f"CONNECT example.com:443 HTTP/1.1\r\n"
                    f"Host: example.com:443\r\n"
                    f"{auth_header}"
                    f"Proxy-Connection: close\r\n\r\n"
                ).encode("ascii")
                writer.write(probe)
                await asyncio.wait_for(writer.drain(), timeout=timeout_s)
                first_line = await asyncio.wait_for(reader.readline(), timeout=timeout_s)
                banner = first_line.decode("latin-1", errors="ignore").strip()
                latency = max(1, int((time.perf_counter() - start) * 1000))
                if not banner.startswith("HTTP/"):
                    return self.db.record_check_result(
                        proxy_id, ProxyStatus.FAILED, latency, now,
                        "Unsupported/invalid HTTP proxy response",
                        check_mode="HTTP_PROTO", protocol_ok=False, auth_required=False,
                    )
                if " 407 " in banner or "407 Proxy" in banner or " 401 " in banner or " 403 " in banner:
                    return self.db.record_check_result(
                        proxy_id, ProxyStatus.FAILED, latency, now,
                        f"Auth required or expired ({banner[:36]})",
                        check_mode="HTTP_PROTO", protocol_ok=True, auth_required=True,
                    )
                return self.db.record_check_result(
                    proxy_id, ProxyStatus.WORKING, latency, now, None,
                    check_mode="HTTP_PROTO", protocol_ok=True, auth_required=bool(username or password),
                )

            if proto == "socks5":
                # RFC 1928 greeting: VER=5, NMETHODS=2, NO_AUTH(0x00), USER_PASS(0x02)
                writer.write(b"\x05\x02\x00\x02")
                await asyncio.wait_for(writer.drain(), timeout=timeout_s)
                reply = await asyncio.wait_for(reader.readexactly(2), timeout=timeout_s)
                latency = max(1, int((time.perf_counter() - start) * 1000))
                ver, method = reply[0], reply[1]
                if ver != 0x05:
                    return self.db.record_check_result(
                        proxy_id, ProxyStatus.FAILED, latency, now,
                        "Unsupported: non-SOCKS5 handshake reply",
                        check_mode="SOCKS5", protocol_ok=False, auth_required=False,
                    )
                if method == 0x02:
                    if not (username or password):
                        return self.db.record_check_result(
                            proxy_id, ProxyStatus.FAILED, latency, now,
                            "SOCKS5 auth required (credentials needed)",
                            check_mode="SOCKS5", protocol_ok=True, auth_required=True,
                        )
                    u_bytes = username.encode("utf-8")[:255]
                    p_bytes = password.encode("utf-8")[:255]
                    writer.write(bytes([0x01, len(u_bytes)]) + u_bytes + bytes([len(p_bytes)]) + p_bytes)
                    await asyncio.wait_for(writer.drain(), timeout=timeout_s)
                    auth_reply = await asyncio.wait_for(reader.readexactly(2), timeout=timeout_s)
                    latency = max(1, int((time.perf_counter() - start) * 1000))
                    if len(auth_reply) < 2 or auth_reply[1] != 0x00:
                        return self.db.record_check_result(
                            proxy_id, ProxyStatus.FAILED, latency, now,
                            "SOCKS5 username/password authentication rejected",
                            check_mode="SOCKS5", protocol_ok=True, auth_required=True,
                        )
                    return self.db.record_check_result(
                        proxy_id, ProxyStatus.WORKING, latency, now, None,
                        check_mode="SOCKS5", protocol_ok=True, auth_required=True,
                    )
                if method == 0xFF:
                    return self.db.record_check_result(
                        proxy_id, ProxyStatus.FAILED, latency, now,
                        "SOCKS5 rejected offered auth methods",
                        check_mode="SOCKS5", protocol_ok=True, auth_required=True,
                    )
                return self.db.record_check_result(
                    proxy_id, ProxyStatus.WORKING, latency, now, None,
                    check_mode="SOCKS5", protocol_ok=True, auth_required=False,
                )

            latency = max(1, int((time.perf_counter() - start) * 1000))
            return self.db.record_check_result(
                proxy_id, ProxyStatus.WORKING, latency, now, None, check_mode="TCP",
                protocol_ok=True, auth_required=False,
            )
        except asyncio.TimeoutError:
            return self.db.record_check_result(
                proxy_id, ProxyStatus.FAILED, None, now, f"Timeout ({timeout_s:.1f}s)",
                check_mode="PROTO", protocol_ok=False,
            )
        except asyncio.IncompleteReadError:
            return self.db.record_check_result(
                proxy_id, ProxyStatus.FAILED, None, now, "Unsupported protocol / closed early",
                check_mode="PROTO", protocol_ok=False,
            )
        except Exception as exc:
            safe_err = redact_proxy_secrets(str(exc), secrets)[:70]
            return self.db.record_check_result(
                proxy_id, ProxyStatus.FAILED, None, now, safe_err,
                check_mode="PROTO", protocol_ok=False,
            )
        finally:
            if writer is not None:
                writer.close()
                try:
                    await writer.wait_closed()
                except Exception:
                    pass

    async def check_with_playwright(
        self, proxy_id: str, probe_url: str = "https://example.com", timeout_ms: int = 8000
    ) -> Optional[ProxyEntry]:
        """Verify an authorized proxy end-to-end using Playwright Chromium against a safe QA URL."""
        entry = self.db.get(proxy_id)
        if not entry:
            return None

        parsed = urlparse(probe_url.strip())
        host = (parsed.hostname or "").lower()
        if parsed.scheme not in {"http", "https"} or not host:
            raise ValueError("Probe URL must be a valid http:// or https:// address.")
        if any(host == d or host.endswith(f".{d}") for d in BLOCKED_AD_DOMAINS):
            raise ValueError("Cannot probe third-party ad network domains.")

        self.db.mark_checking(proxy_id)
        now = datetime.now().strftime("%H:%M:%S")
        start = time.perf_counter()
        secrets = self.get_proxy_secrets(proxy_id)

        try:
            from playwright.async_api import async_playwright

            proxy_cfg = self.get_playwright_proxy_config(proxy_id) or {"server": entry.endpoint}
            async with async_playwright() as p:
                browser = await p.chromium.launch(
                    headless=True,
                    args=["--no-sandbox", "--disable-dev-shm-usage"],
                )
                try:
                    ctx = await browser.new_context(proxy=proxy_cfg)
                    page = await ctx.new_page()
                    await page.goto(probe_url, wait_until="domcontentloaded", timeout=timeout_ms)
                    await ctx.close()
                finally:
                    await browser.close()

            latency = max(1, int((time.perf_counter() - start) * 1000))
            return self.db.record_check_result(
                proxy_id, ProxyStatus.WORKING, latency, now, None, check_mode="PLAYWRIGHT"
            )
        except Exception as exc:
            safe_err = redact_proxy_secrets(str(exc), secrets)[:80]
            return self.db.record_check_result(
                proxy_id, ProxyStatus.FAILED, None, now, safe_err, check_mode="PLAYWRIGHT"
            )

    async def _fetch_via_http_proxy_socket(
        self,
        entry: ProxyEntry,
        target_url: str,
        username: str = "",
        password: str = "",
        timeout_s: float = 8.0,
    ) -> str:
        """Stdlib fallback HTTP/HTTPS proxy GET client used when httpx is unavailable/stubbed."""
        parsed = urlparse(target_url)
        target_host = parsed.hostname or ""
        target_port = parsed.port or (443 if parsed.scheme == "https" else 80)
        path = parsed.path or "/"
        if parsed.query:
            path = f"{path}?{parsed.query}"

        auth_header = ""
        if username or password:
            tok = base64.b64encode(f"{username}:{password}".encode("utf-8")).decode("ascii")
            auth_header = f"Proxy-Authorization: Basic {tok}\r\n"

        reader, writer = await asyncio.wait_for(
            asyncio.open_connection(entry.host, entry.port),
            timeout=timeout_s,
        )
        try:
            if parsed.scheme == "https":
                connect_req = (
                    f"CONNECT {target_host}:{target_port} HTTP/1.1\r\n"
                    f"Host: {target_host}:{target_port}\r\n"
                    f"{auth_header}"
                    f"Proxy-Connection: keep-alive\r\n\r\n"
                ).encode("ascii")
                writer.write(connect_req)
                await asyncio.wait_for(writer.drain(), timeout=timeout_s)
                status_line = (await asyncio.wait_for(reader.readline(), timeout=timeout_s)).decode("latin-1", errors="ignore")
                if " 200 " not in status_line:
                    raise RuntimeError(f"Proxy tunnel rejected ({status_line.strip()[:50]})")
                while True:
                    hdr = await asyncio.wait_for(reader.readline(), timeout=timeout_s)
                    if not hdr or hdr in (b"\r\n", b"\n"):
                        break
                ssl_ctx = ssl.create_default_context()
                await writer.start_tls(ssl_ctx, server_hostname=target_host)
                req = (
                    f"GET {path} HTTP/1.1\r\n"
                    f"Host: {target_host}\r\n"
                    f"Accept: application/json,text/plain\r\n"
                    f"Connection: close\r\n\r\n"
                ).encode("ascii")
            else:
                req = (
                    f"GET {target_url} HTTP/1.1\r\n"
                    f"Host: {target_host}:{target_port}\r\n"
                    f"{auth_header}"
                    f"Accept: application/json,text/plain\r\n"
                    f"Connection: close\r\n\r\n"
                ).encode("ascii")

            writer.write(req)
            await asyncio.wait_for(writer.drain(), timeout=timeout_s)
            raw = await asyncio.wait_for(reader.read(32_768), timeout=timeout_s)
            text = raw.decode("utf-8", errors="replace")
            if "\r\n\r\n" in text:
                head, body = text.split("\r\n\r\n", 1)
            elif "\n\n" in text:
                head, body = text.split("\n\n", 1)
            else:
                head, body = "", text
            first = head.splitlines()[0] if head else ""
            if " 407 " in first or " 401 " in first or " 403 " in first:
                raise RuntimeError(f"Proxy auth failed ({first.strip()[:50]})")
            if first and not (" 200 " in first or " 201 " in first):
                raise RuntimeError(f"IP check returned ({first.strip()[:50]})")
            return body
        finally:
            writer.close()
            try:
                await writer.wait_closed()
            except Exception:
                pass

    async def verify_exit_ip(
        self,
        proxy_id: str,
        ip_check_url: Optional[str] = None,
        timeout_s: float = 8.0,
        use_playwright: bool = False,
        playwright_fetcher: Optional[Callable[[str, dict[str, str]], Awaitable[str]]] = None,
        allow_local_test_endpoint: bool = False,
    ) -> dict:
        """Verify the outgoing public IP routed through a specific proxy via an approved IP-check URL."""
        entry = self.db.get(proxy_id)
        if not entry:
            raise ValueError("Proxy not found.")

        validated_url = validate_ip_check_url(
            ip_check_url or self.approved_ip_check_endpoints[0],
            extra_approved_endpoints=self.approved_ip_check_endpoints,
            allow_local_test_endpoint=allow_local_test_endpoint,
        )
        checked_at = datetime.now().strftime("%H:%M:%S")
        secrets = self.get_proxy_secrets(proxy_id)

        try:
            proxy_cfg = self.get_playwright_proxy_config(proxy_id) or {"server": entry.endpoint}
            body = ""
            if playwright_fetcher is not None:
                body = await asyncio.wait_for(playwright_fetcher(validated_url, proxy_cfg), timeout=timeout_s)
            elif use_playwright:
                from playwright.async_api import async_playwright

                async with async_playwright() as p:
                    browser = await p.chromium.launch(
                        headless=True,
                        args=["--no-sandbox", "--disable-dev-shm-usage"],
                    )
                    try:
                        ctx = await browser.new_context(proxy=proxy_cfg)
                        page = await ctx.new_page()
                        await page.goto(validated_url, wait_until="domcontentloaded", timeout=int(timeout_s * 1000))
                        body = await page.inner_text("body")
                        await ctx.close()
                    finally:
                        await browser.close()
            else:
                username, password = ("", "")
                if entry.has_auth or self.db.get_encrypted_credentials(proxy_id):
                    username, password = self.get_decrypted_credentials(proxy_id)

                client_cls = getattr(httpx, "AsyncClient", None)
                has_real_httpx = client_cls is not None and client_cls is not object and hasattr(client_cls, "get")
                if has_real_httpx:
                    proxy_url = entry.endpoint
                    if username or password:
                        from urllib.parse import quote

                        proxy_url = (
                            f"{entry.protocol}://{quote(username, safe='')}:{quote(password, safe='')}"
                            f"@{entry.host}:{entry.port}"
                        )
                    async with client_cls(proxy=proxy_url, timeout=timeout_s, follow_redirects=False) as client:
                        resp = await client.get(validated_url, headers={"Accept": "application/json,text/plain"})
                        resp.raise_for_status()
                        body = resp.text
                else:
                    if entry.protocol == "socks5":
                        raise RuntimeError("SOCKS5 exit-IP check requires Playwright or httpx[socks].")
                    body = await self._fetch_via_http_proxy_socket(
                        entry=entry,
                        target_url=validated_url,
                        username=username,
                        password=password,
                        timeout_s=timeout_s,
                    )

            exit_ip = extract_verified_ip(body)
            updated = self.db.record_exit_ip(
                proxy_id=proxy_id,
                exit_ip=exit_ip,
                checked_at=checked_at,
                connected=True,
            )
            return {
                "ok": True,
                "proxy": updated,
                "verified_exit_ip": exit_ip,
                "ip_check_url": validated_url,
                "checked_at": checked_at,
                "connection_status": ProxyConnectionStatus.CONNECTED.value,
            }
        except Exception as exc:
            safe_err = redact_proxy_secrets(str(exc), secrets)[:140] or "Exit IP check failed."
            updated = self.db.record_exit_ip(
                proxy_id=proxy_id,
                exit_ip=None,
                checked_at=checked_at,
                error_detail=safe_err,
                connected=False,
            )
            return {
                "ok": False,
                "proxy": updated,
                "verified_exit_ip": None,
                "ip_check_url": validated_url,
                "checked_at": checked_at,
                "connection_status": ProxyConnectionStatus.FAILED.value,
                "error": safe_err,
            }

    async def request_and_validate_proxy(
        self,
        preferred_proxy_id: Optional[str] = None,
        strategy: ProxySelectionStrategy = ProxySelectionStrategy.BEST_QUALITY,
        protocol: Optional[str] = None,
        country: Optional[str] = None,
        exclude_ids: Optional[set[str]] = None,
        verify_exit_ip: bool = False,
        ip_check_url: Optional[str] = None,
        timeout_s: float = 4.5,
        allow_local_test_endpoint: bool = False,
    ) -> tuple[ProxyEntry, dict[str, str]]:
        """Select an eligible proxy, validate connectivity BEFORE browser start, and return Playwright config.

        Never claims a proxy is active until live connectivity (and optional exit-IP) succeeds.
        """
        candidates: list[ProxyEntry] = []
        if preferred_proxy_id:
            explicit = self.db.get(preferred_proxy_id)
            if not explicit:
                raise ValueError(f"Requested proxy '{preferred_proxy_id}' not found.")
            candidates = [explicit]
        else:
            seen: set[str] = set()
            excl = set(exclude_ids or set())
            best = self.select_proxy(
                strategy=strategy,
                protocol=protocol,
                country=country,
                exclude_ids=excl,
            )
            if best and best.id not in seen:
                candidates.append(best)
                seen.add(best.id)

            all_entries = self.db.list_all()
            if protocol and protocol.strip().upper() != "ALL":
                norm = _normalize_protocol(protocol)
                all_entries = [p for p in all_entries if p.protocol.lower() == norm]
            if country and country.strip().upper() != "ALL":
                cc = country.strip().upper()
                all_entries = [p for p in all_entries if p.country.upper() == cc]

            # Prioritize WORKING then UNTESTED proxies, excluding explicitly excluded IDs first
            for p in all_entries:
                if p.id not in seen and p.id not in excl and p.status in (ProxyStatus.WORKING, ProxyStatus.UNTESTED):
                    candidates.append(p)
                    seen.add(p.id)

        if not candidates:
            raise ValueError("No eligible proxies available in Proxy Manager.")

        last_err = "Proxy connectivity check failed."
        for cand in candidates:
            checked = await self.check_one(cand.id, timeout_s=timeout_s)
            if not checked or checked.status != ProxyStatus.WORKING:
                secrets = self.get_proxy_secrets(cand.id)
                last_err = redact_proxy_secrets(
                    (checked.error_detail if checked else None) or f"Proxy {cand.endpoint} failed connectivity check.",
                    secrets,
                )
                continue

            if verify_exit_ip:
                ip_res = await self.verify_exit_ip(
                    proxy_id=cand.id,
                    ip_check_url=ip_check_url,
                    timeout_s=max(timeout_s, 6.0),
                    allow_local_test_endpoint=allow_local_test_endpoint,
                )
                if not ip_res.get("ok"):
                    last_err = str(ip_res.get("error") or f"Exit IP check failed for {cand.endpoint}")
                    continue
                checked = ip_res.get("proxy") or self.db.get(cand.id) or checked

            cfg = self.get_playwright_proxy_config(checked.id)
            if not cfg:
                last_err = f"Unable to build Playwright proxy config for {cand.endpoint}."
                continue
            self.mark_used(checked.id)
            return checked, cfg

        raise ValueError(last_err)

    async def check_all(self, concurrency: int = 6) -> tuple[int, int]:
        entries = self.db.list_all()
        sem = asyncio.Semaphore(max(1, min(16, concurrency)))
        working = 0
        failed = 0

        async def _probe(pid: str) -> bool:
            async with sem:
                res = await self.check_one(pid)
                return bool(res and res.status == ProxyStatus.WORKING)

        results = await asyncio.gather(*[_probe(e.id) for e in entries])
        for ok in results:
            if ok:
                working += 1
            else:
                failed += 1
        return working, failed

    def select_proxy(
        self,
        strategy: ProxySelectionStrategy = ProxySelectionStrategy.BEST_QUALITY,
        protocol: Optional[str] = None,
        country: Optional[str] = None,
        current_proxy_id: Optional[str] = None,
        exclude_ids: Optional[set[str]] = None,
    ) -> Optional[ProxyEntry]:
        candidates = [p for p in self.db.list_all() if p.status == ProxyStatus.WORKING]
        if protocol and protocol.strip().upper() != "ALL":
            norm = _normalize_protocol(protocol)
            candidates = [p for p in candidates if p.protocol.lower() == norm]
        if country and country.strip().upper() != "ALL":
            cc = country.strip().upper()
            candidates = [p for p in candidates if p.country.upper() == cc]
        if not candidates:
            return None

        if exclude_ids:
            non_excluded = [p for p in candidates if p.id not in exclude_ids]
            if non_excluded:
                candidates = non_excluded

        if strategy == ProxySelectionStrategy.LOWEST_LATENCY:
            return min(
                candidates,
                key=lambda p: (
                    p.latency_ms if p.latency_ms is not None else 999_999,
                    -p.success_rate,
                    p.last_used_at or "",
                    p.host,
                    p.port,
                ),
            )

        if strategy == ProxySelectionStrategy.ROUND_ROBIN:
            ordered = sorted(
                candidates,
                key=lambda p: (p.host, p.port, p.protocol.lower(), p.id),
            )
            if not current_proxy_id:
                return ordered[0]
            ids = [p.id for p in ordered]
            if current_proxy_id not in ids:
                return ordered[0]
            return ordered[(ids.index(current_proxy_id) + 1) % len(ordered)]

        # Default: BEST_QUALITY (highest success rate, then lowest measured latency)
        return min(
            candidates,
            key=lambda p: (
                -p.success_rate,
                p.latency_ms if p.latency_ms is not None else 999_999,
                p.last_used_at or "",
                p.host,
                p.port,
            ),
        )

    def pick_fastest_working(
        self,
        protocol: Optional[str] = None,
        country: Optional[str] = None,
    ) -> Optional[ProxyEntry]:
        return self.select_proxy(
            strategy=ProxySelectionStrategy.BEST_QUALITY,
            protocol=protocol,
            country=country,
        )

    async def verify_lambdatest_compatibility(
        self,
        proxy_id: str,
        lt_username: str,
        lt_access_key: str,
        lt_region: str = "us",
    ) -> dict:
        """Honest real-environment check for LambdaTest real-device proxy compatibility.

        On LambdaTest Real Device Automation, HTTP/HTTPS/SOCKS5 custom proxies require
        running LambdaTest Tunnel (--proxy-host/--proxy-port/--proxy-type) and passing
        tunnel=true in lt:options. Direct proxy capability injection is not supported.
        A proxy is NEVER marked COMPATIBLE unless an actual check confirms it.
        """
        entry = self.db.get(proxy_id)
        if not entry:
            raise ValueError("Proxy not found.")

        checked_at = datetime.now().strftime("%H:%M:%S")
        # Step 1: Ensure real protocol & connectivity check passes first
        checked = await self.check_one(proxy_id)
        if not checked or checked.status != ProxyStatus.WORKING:
            reason = (checked.error_detail if checked else None) or "Proxy failed connectivity/protocol validation."
            updated = self.db.record_lt_compatibility(proxy_id, "INCOMPATIBLE", reason, checked_at)
            return {
                "proxy": updated,
                "compatible": False,
                "status": "INCOMPATIBLE",
                "reason": reason,
            }

        # Step 2: Confirm LambdaTest credentials are present on backend
        if not (lt_username.strip() and lt_access_key.strip()):
            reason = "Configure LT_USERNAME and LT_ACCESS_KEY on backend to verify LambdaTest compatibility."
            updated = self.db.record_lt_compatibility(proxy_id, "UNTESTED", reason, checked_at)
            return {
                "proxy": updated,
                "compatible": False,
                "status": "UNTESTED",
                "reason": reason,
            }

        # Step 3: Check official LambdaTest Tunnel API for an active tunnel
        import base64

        auth = base64.b64encode(f"{lt_username.strip()}:{lt_access_key.strip()}".encode("utf-8")).decode("ascii")
        headers = {"Authorization": f"Basic {auth}", "Accept": "application/json"}
        api_base = "https://eu-api.lambdatest.com/automation/api/v1" if lt_region.lower() == "eu" else "https://api.lambdatest.com/automation/api/v1"

        try:
            async with httpx.AsyncClient(timeout=12.0) as client:
                t_resp = await client.get(f"{api_base}/tunnels", headers=headers)
                if t_resp.status_code in (401, 403):
                    reason = f"LambdaTest auth rejected (HTTP {t_resp.status_code})."
                    updated = self.db.record_lt_compatibility(proxy_id, "UNTESTED", reason, checked_at)
                    return {"proxy": updated, "compatible": False, "status": "UNTESTED", "reason": reason}
                t_data = t_resp.json().get("data", []) if t_resp.status_code == 200 else []
                active_tunnels = [
                    t for t in (t_data if isinstance(t_data, list) else [])
                    if str(t.get("status", "")).lower() in ("running", "active", "connected")
                ]
                if not active_tunnels:
                    flag = f"--proxy-type socks5 " if entry.protocol == "socks5" else ""
                    reason = (
                        f"No active LambdaTest Tunnel detected. Real Android devices require launching "
                        f"LambdaTestTunnel {flag}--proxy-host {entry.host} --proxy-port {entry.port} first."
                    )
                    updated = self.db.record_lt_compatibility(proxy_id, "UNSUPPORTED", reason, checked_at)
                    return {"proxy": updated, "compatible": False, "status": "UNSUPPORTED", "reason": reason}

                # Tunnel exists; verify it accepts real Android Chrome session initiation (zero screenshots)
                tunnel_name = str(active_tunnels[0].get("tunnel_name") or active_tunnels[0].get("tunnelName") or "")
                list_resp = await client.get(
                    "https://mobile-api.lambdatest.com/mobile-automation/api/v1/list",
                    params={"os": "android", "region": lt_region.lower()},
                    headers=headers,
                )
                if list_resp.status_code != 200:
                    reason = f"LambdaTest device list unavailable (HTTP {list_resp.status_code})."
                    updated = self.db.record_lt_compatibility(proxy_id, "INCOMPATIBLE", reason, checked_at)
                    return {"proxy": updated, "compatible": False, "status": "INCOMPATIBLE", "reason": reason}

                from .autonomous_agent import filter_free_eligible_android_devices

                devices = filter_free_eligible_android_devices(list_resp.json())
                if not devices:
                    reason = "No free-plan Android devices currently available to run session probe."
                    updated = self.db.record_lt_compatibility(proxy_id, "UNTESTED", reason, checked_at)
                    return {"proxy": updated, "compatible": False, "status": "UNTESTED", "reason": reason}

                dev = devices[0]
                lt_opts: dict = {
                    "w3c": True,
                    "isRealMobile": True,
                    "platformName": "Android",
                    "deviceName": dev["deviceName"],
                    "platformVersion": dev["platformVersion"],
                    "browserName": "Chrome",
                    "build": "TabPulse Proxy Compat Probe",
                    "name": f"Compat {entry.protocol}:{entry.port}",
                    "tunnel": True,
                    "visual": False,
                    "video": False,
                    "network": False,
                }
                if tunnel_name:
                    lt_opts["tunnelName"] = tunnel_name

                caps = {"capabilities": {"alwaysMatch": {"platformName": "Android", "browserName": "Chrome", "lt:options": lt_opts}}}
                s_resp = await client.post(
                    "https://mobile-hub.lambdatest.com/wd/hub/session",
                    headers={**headers, "Content-Type": "application/json"},
                    json=caps,
                    timeout=55.0,
                )
                if s_resp.status_code >= 400:
                    reason = f"LambdaTest tunnel session rejected (HTTP {s_resp.status_code})."
                    updated = self.db.record_lt_compatibility(proxy_id, "INCOMPATIBLE", reason, checked_at)
                    return {"proxy": updated, "compatible": False, "status": "INCOMPATIBLE", "reason": reason}

                sid = (s_resp.json().get("value") or {}).get("sessionId") or s_resp.json().get("sessionId")
                try:
                    if sid:
                        nav = await client.post(
                            f"https://mobile-hub.lambdatest.com/wd/hub/session/{sid}/url",
                            headers={**headers, "Content-Type": "application/json"},
                            json={"url": "https://example.com"},
                            timeout=25.0,
                        )
                        if nav.status_code >= 400:
                            reason = f"Navigation through LambdaTest Tunnel failed (HTTP {nav.status_code})."
                            updated = self.db.record_lt_compatibility(proxy_id, "INCOMPATIBLE", reason, checked_at)
                            return {"proxy": updated, "compatible": False, "status": "INCOMPATIBLE", "reason": reason}
                finally:
                    if sid:
                        try:
                            await client.delete(
                                f"https://mobile-hub.lambdatest.com/wd/hub/session/{sid}",
                                headers=headers,
                                timeout=10.0,
                            )
                        except Exception:
                            pass

                reason = f"Confirmed via active LambdaTest Tunnel on {dev['deviceName']} (zero screenshots)."
                updated = self.db.record_lt_compatibility(proxy_id, "COMPATIBLE", reason, checked_at)
                return {"proxy": updated, "compatible": True, "status": "COMPATIBLE", "reason": reason}
        except Exception as exc:
            safe_err = mask_proxy_credentials(str(exc))[:150]
            updated = self.db.record_lt_compatibility(proxy_id, "INCOMPATIBLE", safe_err, checked_at)
            return {"proxy": updated, "compatible": False, "status": "INCOMPATIBLE", "reason": safe_err}

    async def refresh_and_validate_proxydb(
        self,
        listing_url: str = "https://proxydb.net/",
        default_protocol: str = "http",
        validate_after: bool = True,
    ) -> dict:
        added, skipped, message = await self.fetch_proxydb_public_page(
            listing_url=listing_url,
            default_protocol=default_protocol,
        )
        working = 0
        failed = 0
        if validate_after and added > 0:
            working, failed = await self.check_all(concurrency=5)
        return {
            "added": added,
            "skipped": skipped,
            "working": working,
            "failed": failed,
            "last_refresh_at": self.last_proxydb_refresh_at,
            "message": message + (f" Validated: {working} healthy, {failed} failed." if validate_after and added > 0 else ""),
        }

    def auto_refresh_status(self) -> dict:
        return {
            "enabled": self.auto_refresh_enabled,
            "interval_seconds": self.auto_refresh_interval_s,
            "last_refresh_at": self.last_proxydb_refresh_at,
            "cooldown_seconds": int(MIN_PROXYDB_COOLDOWN_S),
        }

    async def start_auto_refresh(
        self,
        interval_seconds: int = 900,
        listing_url: str = "https://proxydb.net/",
        default_protocol: str = "http",
    ) -> dict:
        clamped = max(MIN_AUTO_REFRESH_SECONDS, min(86400, int(interval_seconds)))
        await self.stop_auto_refresh()
        self.auto_refresh_enabled = True
        self.auto_refresh_interval_s = clamped

        async def _loop() -> None:
            while self.auto_refresh_enabled:
                try:
                    await self.refresh_and_validate_proxydb(
                        listing_url=listing_url,
                        default_protocol=default_protocol,
                        validate_after=True,
                    )
                except Exception:
                    # Respect ProxyDB limitations gracefully; still revalidate existing pool
                    await self.check_all(concurrency=4)
                await asyncio.sleep(self.auto_refresh_interval_s)

        self._auto_refresh_task = asyncio.create_task(_loop())
        return self.auto_refresh_status()

    async def stop_auto_refresh(self) -> dict:
        self.auto_refresh_enabled = False
        if self._auto_refresh_task and not self._auto_refresh_task.done():
            self._auto_refresh_task.cancel()
            try:
                await asyncio.wait_for(self._auto_refresh_task, timeout=3.0)
            except (asyncio.CancelledError, asyncio.TimeoutError):
                pass
        self._auto_refresh_task = None
        return self.auto_refresh_status()

