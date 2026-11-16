import os
import re
import json
import time
import asyncio
import sqlite3
import logging
import imaplib
import email as email_lib
from email.header import decode_header
from pathlib import Path

import requests
from dotenv import load_dotenv
from telegram import Update, InlineKeyboardButton, InlineKeyboardMarkup
from telegram.ext import (
    Application,
    CommandHandler,
    CallbackQueryHandler,
    MessageHandler,
    ContextTypes,
    filters,
)

# ---------------- CONFIG ----------------

load_dotenv()

TOKEN = os.getenv("BOT_TOKEN", "")
ADMIN_ID = int(os.getenv("ADMIN_ID", "0"))

BASE = Path(__file__).resolve().parent
DATA = BASE / "data"
UPLOADS = DATA / "uploads"
DB_PATH = DATA / "bot.db"

DATA.mkdir(parents=True, exist_ok=True)
UPLOADS.mkdir(parents=True, exist_ok=True)

# ---------------- OUTLOOK / MICROSOFT GRAPH CONFIG ----------------
# This project ships with a pre-configured Entra app that supports
# personal Microsoft accounts.
# If you care about privacy, replace OUTLOOK_CLIENT_ID with your own
# app registration in .env (see README).

OUTLOOK_EMAIL = os.getenv("OUTLOOK_EMAIL", "")
OUTLOOK_CLIENT_ID = os.getenv(
    "OUTLOOK_CLIENT_ID",
    "0d33bf72-5e7c-4c88-861c-0ec795750c42",
)
OUTLOOK_AUTHORITY = os.getenv(
    "OUTLOOK_AUTHORITY",
    "https://login.microsoftonline.com/consumers",
)
OUTLOOK_GRAPH_SCOPE = os.getenv(
    "OUTLOOK_GRAPH_SCOPE",
    "Mail.Read Mail.ReadWrite Mail.Send Calendars.ReadWrite offline_access",
)
OUTLOOK_GRAPH_BASE_URL = os.getenv(
    "OUTLOOK_GRAPH_BASE_URL",
    "https://graph.microsoft.com/v1.0",
)
OUTLOOK_DEFAULT_FOLDERS = [
    f.strip()
    for f in os.getenv("OUTLOOK_DEFAULT_FOLDERS", "INBOX,Archive").split(",")
    if f.strip()
]
OUTLOOK_TOKEN_CACHE_PATH = Path(
    os.getenv("OUTLOOK_TOKEN_CACHE_PATH", "data/mail/oauth_token_cache.json")
)
OUTLOOK_DATA_DIR = Path(
    os.getenv("OUTLOOK_DATA_DIR", "data/mail")
)

# Make Outlook directories (relative to BASE if not absolute)
if not OUTLOOK_DATA_DIR.is_absolute():
    OUTLOOK_DATA_DIR = BASE / OUTLOOK_DATA_DIR
if not OUTLOOK_TOKEN_CACHE_PATH.is_absolute():
    OUTLOOK_TOKEN_CACHE_PATH = BASE / OUTLOOK_TOKEN_CACHE_PATH

OUTLOOK_DATA_DIR.mkdir(parents=True, exist_ok=True)
OUTLOOK_TOKEN_CACHE_PATH.parent.mkdir(parents=True, exist_ok=True)

DEVICE_CODE_URL = f"{OUTLOOK_AUTHORITY}/oauth2/v2.0/devicecode"
TOKEN_URL = f"{OUTLOOK_AUTHORITY}/oauth2/v2.0/token"

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s %(levelname)s %(name)s: %(message)s"
)
log = logging.getLogger("mailbot")

PAGE_SIZE = 10
MAX_FILE_SIZE = 1024 * 1024

EMAIL_RE = re.compile(
    r"^[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]+@"
    r"[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)+$"
)

# ---------------- OUTLOOK HELPERS ----------------

def outlook_configured() -> bool:
    return bool(OUTLOOK_CLIENT_ID and OUTLOOK_AUTHORITY and OUTLOOK_GRAPH_BASE_URL)

def outlook_status_text() -> str:
    if outlook_configured():
        short_id = OUTLOOK_CLIENT_ID[:8] + "..." if len(OUTLOOK_CLIENT_ID) > 8 else OUTLOOK_CLIENT_ID
        return f"✅ مهيأ (Client ID: {short_id})"
    return "❌ غير مهيأ"

def outlook_info_text() -> str:
    return (
        "📬 إعدادات Outlook / Microsoft Graph\n\n"
        f"الحالة: {outlook_status_text()}\n"
        f"البريد الافتراضي: {OUTLOOK_EMAIL or '(غير محدد)'}\n"
        f"Authority: {OUTLOOK_AUTHORITY}\n"
        f"Graph URL: {OUTLOOK_GRAPH_BASE_URL}\n"
        f"Scopes: {OUTLOOK_GRAPH_SCOPE}\n"
        f"المجلدات الافتراضية: {', '.join(OUTLOOK_DEFAULT_FOLDERS)}\n"
        f"كاش التوكن: {OUTLOOK_TOKEN_CACHE_PATH}\n"
        f"مجلد البيانات: {OUTLOOK_DATA_DIR}\n\n"
        "طريقة الدخول:\n"
        "1) من ملف TXT فيه refresh_token + client_id (تلقائي)\n"
        "2) أو تسجيل دخول يدوي بزر 🔐 تسجيل دخول Outlook\n\n"
        "ملاحظة أمنية: التوكنات محفوظة في قاعدة البيانات المحلية. "
        "احمِ ملف bot.db ولا تشاركه."
    )

def token_cache_path_for(email: str) -> Path:
    safe = re.sub(r"[^A-Za-z0-9@._-]", "_", email.strip().lower())
    return OUTLOOK_DATA_DIR / f"{safe}.token.json"

def save_tokens(email: str, tokens: dict) -> Path:
    path = token_cache_path_for(email)
    path.parent.mkdir(parents=True, exist_ok=True)
    data = {"email": email.strip().lower(), **tokens}
    path.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")
    try:
        os.chmod(path, 0o600)
    except Exception:
        pass
    try:
        OUTLOOK_TOKEN_CACHE_PATH.parent.mkdir(parents=True, exist_ok=True)
        OUTLOOK_TOKEN_CACHE_PATH.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")
        os.chmod(OUTLOOK_TOKEN_CACHE_PATH, 0o600)
    except Exception:
        pass
    return path

def load_tokens(email: str):
    path = token_cache_path_for(email)
    if path.exists():
        try:
            return json.loads(path.read_text(encoding="utf-8"))
        except Exception:
            return None
    if OUTLOOK_TOKEN_CACHE_PATH.exists():
        try:
            d = json.loads(OUTLOOK_TOKEN_CACHE_PATH.read_text(encoding="utf-8"))
            if d.get("email", "").lower() == email.strip().lower():
                return d
        except Exception:
            pass
    return None

def is_logged_in_file(email: str) -> bool:
    t = load_tokens(email)
    return bool(t and t.get("refresh_token"))

def request_device_code() -> dict:
    resp = requests.post(
        DEVICE_CODE_URL,
        data={"client_id": OUTLOOK_CLIENT_ID, "scope": OUTLOOK_GRAPH_SCOPE},
        timeout=30,
    )
    resp.raise_for_status()
    return resp.json()

def poll_device_code(device_code: str, interval: int, expires_in: int) -> dict:
    deadline = time.time() + expires_in
    while time.time() < deadline:
        time.sleep(interval)
        resp = requests.post(
            TOKEN_URL,
            data={
                "grant_type": "urn:ietf:params:oauth:grant-type:device_code",
                "client_id": OUTLOOK_CLIENT_ID,
                "device_code": device_code,
            },
            timeout=30,
        )
        data = resp.json()
        if resp.status_code == 200:
            return data
        err = data.get("error")
        if err == "authorization_pending":
            continue
        if err == "slow_down":
            interval += 5
            continue
        raise RuntimeError(f"OAuth error: {data}")
    raise TimeoutError("انتهت مهلة تسجيل الدخول، حاول مرة أخرى.")

def refresh_with_client(refresh_token: str, client_id: str) -> dict:
    """Refresh token using original scopes (no scope param first).
    This fixes AADSTS70000 when tokens were issued with fewer scopes
    than OUTLOOK_GRAPH_SCOPE. Falls back to offline_access, then full scope.
    """
    cid = client_id or OUTLOOK_CLIENT_ID
    attempts = [
        # 1) No scope -> uses original grant scopes (best for file tokens)
        {"grant_type": "refresh_token", "client_id": cid, "refresh_token": refresh_token},
        # 2) Minimal scope
        {"grant_type": "refresh_token", "client_id": cid, "refresh_token": refresh_token, "scope": "offline_access"},
        # 3) Graph Mail.Read only
        {"grant_type": "refresh_token", "client_id": cid, "refresh_token": refresh_token, "scope": "https://graph.microsoft.com/Mail.Read offline_access"},
        # 4) Full configured scope (last resort)
        {"grant_type": "refresh_token", "client_id": cid, "refresh_token": refresh_token, "scope": OUTLOOK_GRAPH_SCOPE},
    ]
    last_error = None
    for data in attempts:
        try:
            resp = requests.post(TOKEN_URL, data=data, timeout=30)
            if resp.status_code == 200:
                return resp.json()
            # Save error and try next
            try:
                last_error = resp.json()
            except Exception:
                last_error = {"error": resp.text[:300]}
            log.warning("Refresh attempt failed (scope=%s): %s", data.get("scope", "(none)"), last_error)
            continue
        except Exception as e:
            last_error = {"error": str(e)}
            log.warning("Refresh attempt exception: %s", e)
            continue
    raise RuntimeError(f"Refresh failed after all attempts: {last_error}")

def refresh_access_token(refresh_token: str) -> dict:
    return refresh_with_client(refresh_token, OUTLOOK_CLIENT_ID)

def get_valid_access_token(email: str):
    tokens = load_tokens(email)
    if not tokens or not tokens.get("refresh_token"):
        return None
    try:
        new = refresh_access_token(tokens["refresh_token"])
        merged = {**tokens, **new, "email": email.strip().lower()}
        save_tokens(email, merged)
        return new.get("access_token")
    except Exception:
        log.exception("Refresh token failed for %s", email)
        return tokens.get("access_token")

def strip_html(text: str) -> str:
    if not text:
        return ""
    text = re.sub(r"<script.*?</script>", " ", text, flags=re.DOTALL | re.IGNORECASE)
    text = re.sub(r"<style.*?</style>", " ", text, flags=re.DOTALL | re.IGNORECASE)
    text = re.sub(r"<[^>]+>", " ", text)
    text = re.sub(r"&nbsp;", " ", text)
    text = re.sub(r"&amp;", "&", text)
    text = re.sub(r"&lt;", "<", text)
    text = re.sub(r"&gt;", ">", text)
    text = re.sub(r"&quot;", '"', text)
    text = re.sub(r"\s+", " ", text)
    return text.strip()

def fetch_last_message(email: str):
    access = get_valid_access_token(email)
    if not access:
        return None, "not_logged_in"
    headers = {"Authorization": f"Bearer {access}"}
    params = {
        "$top": 1,
        "$orderby": "receivedDateTime desc",
        "$select": "subject,from,receivedDateTime,bodyPreview,body,isRead",
    }
    url = f"{OUTLOOK_GRAPH_BASE_URL}/me/messages"
    resp = requests.get(url, headers=headers, params=params, timeout=30)
    if resp.status_code == 401:
        return None, "unauthorized"
    resp.raise_for_status()
    data = resp.json()
    msgs = data.get("value", [])
    if not msgs:
        return None, "empty"
    return msgs[0], "ok"

def format_graph_message(msg: dict, email: str) -> str:
    subject = msg.get("subject") or "(بدون عنوان)"
    sender_obj = msg.get("from") or {}
    sender_addr = sender_obj.get("emailAddress") or {}
    sender_name = sender_addr.get("name") or ""
    sender_email = sender_addr.get("address") or ""
    sender_str = f"{sender_name} <{sender_email}>" if sender_name else sender_email or "غير معروف"
    date_str = msg.get("receivedDateTime") or ""
    preview = msg.get("bodyPreview") or ""
    body_obj = msg.get("body") or {}
    body_content = body_obj.get("content") or ""
    body_type = (body_obj.get("contentType") or "").lower()
    if body_type == "html":
        body_text = strip_html(body_content)
    else:
        body_text = body_content.strip()
    content = body_text or preview or "(لا يوجد نص)"
    if len(content) > 3000:
        content = content[:3000] + "\n\n... [تم اقتطاع النص]"
    text = (
        f"📩 آخر رسالة — {email}\n"
        f"{'─' * 20}\n"
        f"📌 الموضوع: {subject}\n"
        f"👤 من: {sender_str}\n"
        f"🕐 التاريخ: {date_str}\n"
        f"{'─' * 20}\n\n"
        f"{content}"
    )
    return text

# ---------------- DATABASE ----------------

def connect():
    db = sqlite3.connect(DB_PATH)
    db.row_factory = sqlite3.Row
    return db

def init_db():
    with connect() as db:
        db.execute("""
            CREATE TABLE IF NOT EXISTS users (
                user_id INTEGER PRIMARY KEY,
                name TEXT,
                username TEXT,
                status TEXT DEFAULT 'pending'
            )
        """)
        db.execute("""
            CREATE TABLE IF NOT EXISTS mailboxes (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                user_id INTEGER NOT NULL,
                email TEXT NOT NULL,
                password TEXT DEFAULT '',
                refresh_token TEXT DEFAULT '',
                client_id TEXT DEFAULT '',
                UNIQUE(user_id, email)
            )
        """)
        db.execute("""
            CREATE TABLE IF NOT EXISTS uploads (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                user_id INTEGER NOT NULL,
                filename TEXT NOT NULL,
                count INTEGER NOT NULL,
                path TEXT NOT NULL DEFAULT ''
            )
        """)
        # Per-file grouping: link each upload to its mailboxes
        db.execute("""
            CREATE TABLE IF NOT EXISTS file_mailboxes (
                upload_id INTEGER NOT NULL,
                mailbox_id INTEGER NOT NULL,
                PRIMARY KEY (upload_id, mailbox_id)
            )
        """)
        # Migrations for mailboxes (add credential columns if missing)
        mb_cols = {row["name"] for row in db.execute("PRAGMA table_info(mailboxes)")}
        if "password" not in mb_cols:
            db.execute("ALTER TABLE mailboxes ADD COLUMN password TEXT DEFAULT ''")
        if "refresh_token" not in mb_cols:
            db.execute("ALTER TABLE mailboxes ADD COLUMN refresh_token TEXT DEFAULT ''")
        if "client_id" not in mb_cols:
            db.execute("ALTER TABLE mailboxes ADD COLUMN client_id TEXT DEFAULT ''")
        # Compatibility with an older uploads table.
        columns = {
            row["name"]
            for row in db.execute("PRAGMA table_info(uploads)")
        }
        if "path" not in columns:
            db.execute(
                "ALTER TABLE uploads ADD COLUMN path TEXT NOT NULL DEFAULT ''"
            )

def is_admin(uid):
    return uid == ADMIN_ID

def is_approved(uid):
    if is_admin(uid):
        return True
    with connect() as db:
        row = db.execute(
            "SELECT status FROM users WHERE user_id = ?",
            (uid,)
        ).fetchone()
    return bool(row and row["status"] == "approved")

def get_email_count(uid):
    with connect() as db:
        return db.execute(
            "SELECT COUNT(*) FROM mailboxes WHERE user_id = ?",
            (uid,)
        ).fetchone()[0]

def get_file_count(uid):
    with connect() as db:
        return db.execute(
            "SELECT COUNT(*) FROM uploads WHERE user_id = ?",
            (uid,)
        ).fetchone()[0]

def get_mailbox(email_id: int, uid: int):
    with connect() as db:
        return db.execute(
            "SELECT id, email, password, refresh_token, client_id FROM mailboxes WHERE id = ? AND user_id = ?",
            (email_id, uid),
        ).fetchone()

def mailbox_has_auth(row) -> bool:
    if row is None:
        return False
    try:
        if row["refresh_token"]:
            return True
    except Exception:
        pass
    try:
        if row["password"]:
            return True
    except Exception:
        pass
    return is_logged_in_file(row["email"])

def update_mailbox_tokens(email_id: int, uid: int, refresh_token: str = "", client_id: str = "", password: str = ""):
    with connect() as db:
        if refresh_token:
            db.execute(
                "UPDATE mailboxes SET refresh_token = ?, client_id = COALESCE(NULLIF(?, ''), client_id) WHERE id = ? AND user_id = ?",
                (refresh_token, client_id, email_id, uid),
            )
        if password:
            db.execute(
                "UPDATE mailboxes SET password = ? WHERE id = ? AND user_id = ?",
                (password, email_id, uid),
            )

def get_access_for_mailbox(row):
    """Return access token using DB refresh_token first, then file tokens."""
    email = row["email"]
    db_refresh = row["refresh_token"] if "refresh_token" in row.keys() else ""
    db_client = row["client_id"] if "client_id" in row.keys() else ""
    if db_refresh:
        try:
            new = refresh_with_client(db_refresh, db_client or OUTLOOK_CLIENT_ID)
            access = new.get("access_token")
            new_refresh = new.get("refresh_token")
            if new_refresh and new_refresh != db_refresh:
                # Rotate token in DB
                with connect() as db:
                    db.execute(
                        "UPDATE mailboxes SET refresh_token = ? WHERE id = ?",
                        (new_refresh, row["id"]),
                    )
            # Also cache to file for compatibility
            try:
                save_tokens(email, new)
            except Exception:
                pass
            return access
        except Exception:
            log.exception("DB refresh_token failed for %s, trying file tokens", email)
    return get_valid_access_token(email)

def get_token_via_ropc(email_addr: str, password: str, client_id: str):
    """Try Resource Owner Password Credentials flow (may fail for personal accounts)."""
    cid = client_id or OUTLOOK_CLIENT_ID
    resp = requests.post(
        TOKEN_URL,
        data={
            "grant_type": "password",
            "client_id": cid,
            "username": email_addr,
            "password": password,
            "scope": "https://graph.microsoft.com/Mail.Read offline_access",
        },
        timeout=30,
    )
    if resp.status_code == 200:
        return resp.json().get("access_token")
    log.warning("ROPC failed for %s: %s", email_addr, resp.text[:300])
    return None

def fetch_last_via_imap_password(email_addr: str, password: str):
    """Try IMAP basic auth with password (may fail if Microsoft disabled basic auth)."""
    try:
        imap = imaplib.IMAP4_SSL("outlook.office365.com", 993)
        imap.login(email_addr, password)
        imap.select("INBOX")
        status, data = imap.search(None, "ALL")
        if status != "OK" or not data or not data[0]:
            imap.logout()
            return None, "empty"
        ids = data[0].split()
        if not ids:
            imap.logout()
            return None, "empty"
        last_id = ids[-1]
        status, fetched = imap.fetch(last_id, "(RFC822)")
        imap.logout()
        if status != "OK" or not fetched or not fetched[0]:
            return None, "empty"
        raw = fetched[0][1]
        msg = email_lib.message_from_bytes(raw)
        subject = decode_mime_header(msg.get("Subject", "(بدون عنوان)"))
        sender = decode_mime_header(msg.get("From", "غير معروف"))
        date_str = msg.get("Date", "")
        body_text = ""
        if msg.is_multipart():
            for part in msg.walk():
                if part.get_content_type() == "text/plain" and "attachment" not in str(part.get("Content-Disposition", "")):
                    payload = part.get_payload(decode=True)
                    if payload:
                        body_text = payload.decode(part.get_content_charset() or "utf-8", errors="ignore")
                        break
        else:
            payload = msg.get_payload(decode=True)
            if payload:
                body_text = payload.decode(msg.get_content_charset() or "utf-8", errors="ignore")
        if len(body_text) > 3000:
            body_text = body_text[:3000] + "\n\n... [تم اقتطاع النص]"
        text = (
            f"📩 آخر رسالة (كلمة مرور) — {email_addr}\n"
            f"{'─' * 20}\n"
            f"📌 الموضوع: {subject}\n"
            f"👤 من: {sender}\n"
            f"🕐 التاريخ: {date_str}\n"
            f"{'─' * 20}\n\n"
            f"{body_text or '(لا يوجد نص)'}"
        )
        return text, "ok_password"
    except Exception as e:
        log.exception("IMAP password login failed for %s", email_addr)
        return None, f"password_failed: {e}"

def decode_mime_header(value: str) -> str:
    if not value:
        return ""
    parts = decode_header(value)
    out = ""
    for text, charset in parts:
        if isinstance(text, bytes):
            out += text.decode(charset or "utf-8", errors="ignore")
        else:
            out += text
    return out

def fetch_last_via_imap(email_addr: str, access_token: str):
    """Fallback: read last message via IMAP XOAUTH2 (works with IMAP-scoped tokens)."""
    try:
        imap = imaplib.IMAP4_SSL("outlook.office365.com", 993)
        auth_string = f"user={email_addr}\x01auth=Bearer {access_token}\x01\x01"
        imap.authenticate("XOAUTH2", lambda x: auth_string)
        imap.select("INBOX")
        status, data = imap.search(None, "ALL")
        if status != "OK" or not data or not data[0]:
            imap.logout()
            return None, "empty"
        ids = data[0].split()
        if not ids:
            imap.logout()
            return None, "empty"
        last_id = ids[-1]
        status, fetched = imap.fetch(last_id, "(RFC822)")
        imap.logout()
        if status != "OK" or not fetched or not fetched[0]:
            return None, "empty"
        raw = fetched[0][1]
        msg = email_lib.message_from_bytes(raw)
        subject = decode_mime_header(msg.get("Subject", "(بدون عنوان)"))
        sender = decode_mime_header(msg.get("From", "غير معروف"))
        date_str = msg.get("Date", "")
        body_text = ""
        if msg.is_multipart():
            for part in msg.walk():
                ctype = part.get_content_type()
                disp = str(part.get("Content-Disposition", ""))
                if ctype == "text/plain" and "attachment" not in disp:
                    payload = part.get_payload(decode=True)
                    if payload:
                        charset = part.get_content_charset() or "utf-8"
                        body_text = payload.decode(charset, errors="ignore")
                        break
            if not body_text:
                for part in msg.walk():
                    if part.get_content_type() == "text/html":
                        payload = part.get_payload(decode=True)
                        if payload:
                            body_text = strip_html(payload.decode(part.get_content_charset() or "utf-8", errors="ignore"))
                            break
        else:
            payload = msg.get_payload(decode=True)
            if payload:
                body_text = payload.decode(msg.get_content_charset() or "utf-8", errors="ignore")
                if msg.get_content_type() == "text/html":
                    body_text = strip_html(body_text)
        if len(body_text) > 3000:
            body_text = body_text[:3000] + "\n\n... [تم اقتطاع النص]"
        text = (
            f"📩 آخر رسالة (IMAP) — {email_addr}\n"
            f"{'─' * 20}\n"
            f"📌 الموضوع: {subject}\n"
            f"👤 من: {sender}\n"
            f"🕐 التاريخ: {date_str}\n"
            f"{'─' * 20}\n\n"
            f"{body_text or '(لا يوجد نص)'}"
        )
        return text, "ok_imap"
    except Exception as e:
        log.exception("IMAP fetch failed for %s", email_addr)
        return None, f"imap_failed: {e}"

def fetch_last_for_mailbox(row):
    email_addr = row["email"]
    access = get_access_for_mailbox(row)
    if not access:
        # No refresh_token — try password-based methods (email|password format)
        password = row["password"] if "password" in row.keys() else ""
        client_id = row["client_id"] if "client_id" in row.keys() else ""
        if password:
            # Try ROPC first
            try:
                rop_access = get_token_via_ropc(email_addr, password, client_id)
                if rop_access:
                    access = rop_access
                else:
                    # Try IMAP password directly
                    pwd_text, pwd_status = fetch_last_via_imap_password(email_addr, password)
                    if pwd_status == "ok_password":
                        return pwd_text, "ok_password"
                    if pwd_status == "empty":
                        return None, "empty"
                    return None, pwd_status
            except Exception as e:
                log.exception("Password fetch failed for %s", email_addr)
                return None, f"password_failed: {e}"
        else:
            return None, "not_logged_in"
    # Try Graph first
    try:
        headers = {"Authorization": f"Bearer {access}"}
        params = {
            "$top": 1,
            "$orderby": "receivedDateTime desc",
            "$select": "subject,from,receivedDateTime,bodyPreview,body,isRead",
        }
        url = f"{OUTLOOK_GRAPH_BASE_URL}/me/messages"
        resp = requests.get(url, headers=headers, params=params, timeout=30)
        if resp.status_code == 200:
            data = resp.json()
            msgs = data.get("value", [])
            if not msgs:
                return None, "empty"
            return msgs[0], "ok"
        log.warning("Graph fetch status %s for %s, trying IMAP fallback", resp.status_code, email_addr)
    except Exception as e:
        log.warning("Graph fetch exception for %s: %s, trying IMAP", email_addr, e)
    # Fallback to IMAP (works when token has IMAP scope but not Graph)
    imap_text, imap_status = fetch_last_via_imap(email_addr, access)
    if imap_status == "ok_imap":
        return imap_text, "ok_imap"
    if imap_status == "empty":
        return None, "empty"
    return None, "unauthorized"

def test_mailbox_auth(row) -> tuple:
    """Test if mailbox refresh_token is valid. Returns (ok: bool, detail: str)."""
    email = row["email"]
    db_refresh = row["refresh_token"] if "refresh_token" in row.keys() else ""
    db_client = row["client_id"] if "client_id" in row.keys() else ""
    if not db_refresh and not is_logged_in_file(email):
        return False, "لا يوجد تفويض محفوظ لهذا البريد. ارفع ملف TXT فيه refresh_token."
    # Try DB token first
    if db_refresh:
        try:
            new = refresh_with_client(db_refresh, db_client or OUTLOOK_CLIENT_ID)
            if new.get("access_token"):
                # Rotate token
                if new.get("refresh_token") and new["refresh_token"] != db_refresh:
                    with connect() as db:
                        db.execute("UPDATE mailboxes SET refresh_token = ? WHERE id = ?", (new["refresh_token"], row["id"]))
                return True, "✅ التفويض صالح ويعمل — يمكنك جلب الرسائل."
            return False, "التفويض لم يرجع access_token."
        except requests.HTTPError as e:
            detail = ""
            try:
                detail = e.response.json().get("error_description", "")[:200]
            except Exception:
                detail = str(e)[:200]
            return False, f"❌ التفويض منتهي/غير صالح.\nالسبب: {detail}\n\nالحل: ارفع ملف TXT جديد بنفس البريد وبتفويض جديد (refresh_token جديد)."
        except Exception as e:
            return False, f"❌ خطأ أثناء الفحص: {e}"
    # Fallback to file token
    try:
        access = get_valid_access_token(email)
        if access:
            return True, "✅ التفويض (من تسجيل الدخول) صالح."
        return False, "❌ التفويض غير صالح. ارفع ملفاً جديداً."
    except Exception as e:
        return False, f"❌ خطأ: {e}"

# ---------------- KEYBOARDS ----------------

def home_keyboard():
    # Simplified: only 3 buttons, Outlook status hidden (use /outlook command)
    return InlineKeyboardMarkup([
        [
            InlineKeyboardButton(
                "📁 ملفاتي المرفوعة",
                callback_data="files"
            )
        ],
        [
            InlineKeyboardButton(
                "📋 كل إيميلاتي",
                callback_data="mail:0"
            )
        ],
        [
            InlineKeyboardButton(
                "📤 رفع ملف جديد",
                callback_data="upload"
            )
        ],
    ])

def admin_keyboard():
    return InlineKeyboardMarkup([
        [
            InlineKeyboardButton(
                "👥 طلبات الانضمام",
                callback_data="pending"
            )
        ],
        [
            InlineKeyboardButton(
                "📊 الإحصائيات",
                callback_data="stats"
            )
        ],
    ])

def email_actions_keyboard(email_id: int, email: str, has_auth: bool):
    # Simplified: no Outlook status / manual login buttons.
    # Bot works purely via file authorization.
    return InlineKeyboardMarkup([
        [
            InlineKeyboardButton(
                "⏮️ السابق",
                callback_data=f"nav_prev:{email_id}"
            ),
            InlineKeyboardButton(
                "⏭️ التالي",
                callback_data=f"nav_next:{email_id}"
            ),
        ],
        [
            InlineKeyboardButton(
                "📩 جلب آخر رسالة",
                callback_data=f"fetch_last:{email_id}"
            )
        ],
        [
            InlineKeyboardButton(
                "🔍 فحص التفويض",
                callback_data=f"check_auth:{email_id}"
            )
        ],
        [
            InlineKeyboardButton(
                "📤 تحديث التفويض من ملف",
                callback_data="upload"
            )
        ],
        [
            InlineKeyboardButton(
                "⬅️ العودة للقائمة",
                callback_data="mail:0"
            )
        ],
    ])

def get_adjacent_mailbox_id(current_id: int, uid: int, direction: str):
    """Return next/prev mailbox id for same user (wrap around)."""
    with connect() as db:
        rows = db.execute(
            "SELECT id FROM mailboxes WHERE user_id = ? ORDER BY id",
            (uid,),
        ).fetchall()
    ids = [r["id"] for r in rows]
    if not ids or current_id not in ids:
        return None
    idx = ids.index(current_id)
    if direction == "next":
        return ids[(idx + 1) % len(ids)]
    else:
        return ids[(idx - 1) % len(ids)]

# ---------------- START ----------------

async def start(update: Update, context: ContextTypes.DEFAULT_TYPE):
    user = update.effective_user
    if is_admin(user.id):
        await update.message.reply_text(
            "👑 أهلاً بك أيها المدير.",
            reply_markup=admin_keyboard()
        )
        return
    with connect() as db:
        db.execute("""
            INSERT INTO users(user_id, name, username, status)
            VALUES (?, ?, ?, 'pending')
            ON CONFLICT(user_id) DO UPDATE SET
                name = excluded.name,
                username = excluded.username
        """, (
            user.id,
            user.full_name,
            user.username
        ))
    if is_approved(user.id):
        await show_home(update, user.id)
        return
    await update.message.reply_text(
        "⏳ تم إرسال طلب الانضمام.\n"
        "هذا البوت خاص، تم إرسال طلبك إلى الإدارة."
    )
    if ADMIN_ID:
        buttons = InlineKeyboardMarkup([[
            InlineKeyboardButton(
                "✅ قبول",
                callback_data=f"approve:{user.id}"
            ),
            InlineKeyboardButton(
                "❌ رفض",
                callback_data=f"reject:{user.id}"
            )
        ]])
        try:
            await context.bot.send_message(
                ADMIN_ID,
                f"طلب انضمام جديد\n\n"
                f"الاسم: {user.full_name}\n"
                f"المعرف: {user.id}",
                reply_markup=buttons
            )
        except Exception:
            log.exception("Could not notify administrator")

async def show_home(update_or_message, uid):
    # Accept both Update (from /start) and Message (from callback)
    if hasattr(update_or_message, "effective_message"):
        target = update_or_message.effective_message
    else:
        target = update_or_message
    message = (
        "🤖 بوت إدارة البريد\n\n"
        f"📧 إجمالي الإيميلات: {get_email_count(uid)}\n"
        f"📁 عدد الملفات: {get_file_count(uid)}\n"
        "🔐 الصلاحية: مستخدم معتمد\n\n"
        "اختر ما تريد فعله:"
    )
    await target.reply_text(
        message,
        reply_markup=home_keyboard()
    )

# ---------------- EMAIL PAGINATION ----------------

async def show_emails(message, uid, page):
    with connect() as db:
        total = db.execute(
            "SELECT COUNT(*) FROM mailboxes WHERE user_id = ?",
            (uid,)
        ).fetchone()[0]
        pages = max(1, (total + PAGE_SIZE - 1) // PAGE_SIZE)
        page = max(0, min(page, pages - 1))
        rows = db.execute("""
            SELECT id, email, refresh_token
            FROM mailboxes
            WHERE user_id = ?
            ORDER BY id
            LIMIT ? OFFSET ?
        """, (
            uid,
            PAGE_SIZE,
            page * PAGE_SIZE
        )).fetchall()
    if not rows:
        await message.reply_text(
            "لا توجد عناوين بريد محفوظة.",
            reply_markup=home_keyboard()
        )
        return
    buttons = []
    for row in rows:
        has_auth = bool(row["refresh_token"]) or is_logged_in_file(row["email"])
        mark = " ✅" if has_auth else ""
        buttons.append([
            InlineKeyboardButton(
                f"📧 {row['email']}{mark}",
                callback_data=f"email:{row['id']}"
            )
        ])
    navigation = []
    if page > 0:
        navigation.append(
            InlineKeyboardButton(
                "⬅️ السابق",
                callback_data=f"mail:{page - 1}"
            )
        )
    if page < pages - 1:
        navigation.append(
            InlineKeyboardButton(
                "التالي ➡️",
                callback_data=f"mail:{page + 1}"
            )
        )
    if navigation:
        buttons.append(navigation)
    buttons.append([
        InlineKeyboardButton(
            "🏠 الرئيسية",
            callback_data="home"
        )
    ])
    await message.reply_text(
        f"📩 قائمة البريد\n"
        f"الإجمالي: {total}\n"
        f"الصفحة: {page + 1} من {pages}\n\n"
        "✅ = تفويض جاهز من الملف\n"
        "اختر عنوان البريد:",
        reply_markup=InlineKeyboardMarkup(buttons)
    )

async def show_files(message, uid):
    with connect() as db:
        rows = db.execute("""
            SELECT u.id, u.filename, u.count,
                   (SELECT COUNT(*) FROM file_mailboxes fm WHERE fm.upload_id = u.id) AS linked
            FROM uploads u
            WHERE u.user_id = ?
            ORDER BY u.id DESC
            LIMIT 30
        """, (uid,)).fetchall()
    if not rows:
        await message.reply_text(
            "لا توجد ملفات مرفوعة.\n\nاضغط 📤 رفع ملف جديد لإضافة ملف.",
            reply_markup=home_keyboard()
        )
        return
    buttons = []
    for row in rows:
        # Use linked count if available (per-file), else stored count
        cnt = row["linked"] if row["linked"] else row["count"]
        buttons.append([
            InlineKeyboardButton(
                f"📁 {row['filename']} ({cnt})",
                callback_data=f"file:{row['id']}:0"
            )
        ])
    buttons.append([
        InlineKeyboardButton("🏠 الرئيسية", callback_data="home")
    ])
    await message.reply_text(
        "📁 ملفاتي المرفوعة\n\n"
        "كل ملف له صفحته لوحده — اضغط على أي ملف لعرض إيميلاته فقط:",
        reply_markup=InlineKeyboardMarkup(buttons)
    )

async def show_file_emails(message, uid, upload_id, page):
    with connect() as db:
        upload = db.execute(
            "SELECT id, filename FROM uploads WHERE id = ? AND user_id = ?",
            (upload_id, uid),
        ).fetchone()
        if not upload:
            await message.reply_text("الملف غير موجود.", reply_markup=home_keyboard())
            return
        total = db.execute("""
            SELECT COUNT(*) FROM file_mailboxes fm
            JOIN mailboxes m ON m.id = fm.mailbox_id
            WHERE fm.upload_id = ? AND m.user_id = ?
        """, (upload_id, uid)).fetchone()[0]
        pages = max(1, (total + PAGE_SIZE - 1) // PAGE_SIZE)
        page = max(0, min(page, pages - 1))
        rows = db.execute("""
            SELECT m.id, m.email, m.refresh_token
            FROM file_mailboxes fm
            JOIN mailboxes m ON m.id = fm.mailbox_id
            WHERE fm.upload_id = ? AND m.user_id = ?
            ORDER BY m.id
            LIMIT ? OFFSET ?
        """, (upload_id, uid, PAGE_SIZE, page * PAGE_SIZE)).fetchall()
    if not rows:
        await message.reply_text(
            f"📁 {upload['filename']}\n\n"
            "لا توجد إيميلات مرتبطة بهذا الملف.\n"
            "إذا رفعت الملف قبل تحديث البوت، أعد رفع الملف مرة ثانية لربط إيميلاته بهذه الصفحة.",
            reply_markup=InlineKeyboardMarkup([[
                InlineKeyboardButton("⬅️ كل الملفات", callback_data="files"),
                InlineKeyboardButton("🏠 الرئيسية", callback_data="home"),
            ]])
        )
        return
    buttons = []
    for row in rows:
        has_auth = bool(row["refresh_token"]) or is_logged_in_file(row["email"])
        mark = " ✅" if has_auth else ""
        buttons.append([
            InlineKeyboardButton(
                f"📧 {row['email']}{mark}",
                callback_data=f"email:{row['id']}"
            )
        ])
    navigation = []
    if page > 0:
        navigation.append(InlineKeyboardButton("⬅️ السابق", callback_data=f"file:{upload_id}:{page - 1}"))
    if page < pages - 1:
        navigation.append(InlineKeyboardButton("التالي ➡️", callback_data=f"file:{upload_id}:{page + 1}"))
    if navigation:
        buttons.append(navigation)
    buttons.append([
        InlineKeyboardButton("⬅️ كل الملفات", callback_data="files"),
        InlineKeyboardButton("🏠 الرئيسية", callback_data="home"),
    ])
    buttons.append([
        InlineKeyboardButton("🗑️ حذف هذا الملف", callback_data=f"del_file:{upload_id}"),
    ])
    await message.reply_text(
        f"📁 {upload['filename']}\n"
        f"الإجمالي في هذا الملف: {total}\n"
        f"الصفحة: {page + 1} من {pages}\n\n"
        "✅ = تفويض جاهز\n"
        "اختر عنوان البريد:",
        reply_markup=InlineKeyboardMarkup(buttons)
    )

# ---------------- OUTLOOK ACTIONS ----------------

async def start_outlook_login(message, uid, email_id, email, context):
    await message.reply_text(f"⏳ جارٍ بدء تسجيل الدخول لـ {email} ...")
    try:
        dc = await asyncio.to_thread(request_device_code)
    except Exception as e:
        log.exception("Device code request failed")
        await message.reply_text(f"❌ تعذر بدء تسجيل الدخول: {e}")
        return
    user_code = dc.get("user_code", "")
    verification_uri = dc.get("verification_uri", "https://www.microsoft.com/link")
    verification_uri_complete = dc.get("verification_uri_complete", verification_uri)
    device_code = dc.get("device_code", "")
    interval = int(dc.get("interval", 5))
    expires_in = int(dc.get("expires_in", 900))
    await message.reply_text(
        f"🔐 تسجيل دخول Outlook\n"
        f"البريد: {email}\n\n"
        f"1) افتح هذا الرابط:\n{verification_uri_complete}\n\n"
        f"أو افتح: {verification_uri}\n"
        f"وأدخل الكود: {user_code}\n\n"
        f"2) سجّل الدخول بالبريد {email} نفسه\n"
        f"3) اضغط قبول / موافقة على الصلاحيات\n\n"
        f"⏳ بانتظار موافقتك... المهلة {expires_in // 60} دقيقة\n"
        "سأرسل لك رسالة فور نجاح التسجيل.",
        reply_markup=InlineKeyboardMarkup([[
            InlineKeyboardButton("🏠 الرئيسية", callback_data="home")
        ]])
    )
    async def poll_and_notify():
        try:
            tokens = await asyncio.to_thread(poll_device_code, device_code, interval, expires_in)
            save_tokens(email, tokens)
            # Save to DB as well
            update_mailbox_tokens(email_id, uid, refresh_token=tokens.get("refresh_token", ""), client_id=OUTLOOK_CLIENT_ID)
            await context.bot.send_message(
                uid,
                f"✅ تم تسجيل الدخول بنجاح!\n"
                f"البريد: {email}\n\n"
                "الآن اختر البريد من القائمة واضغط 📩 جلب آخر رسالة.",
            )
        except Exception as e:
            log.exception("Device code poll failed")
            try:
                await context.bot.send_message(uid, f"❌ فشل تسجيل الدخول: {e}\nحاول مرة أخرى من زر تسجيل الدخول.")
            except Exception:
                pass
    asyncio.create_task(poll_and_notify())

async def do_fetch_last(message, uid, email_id, context):
    row = get_mailbox(email_id, uid)
    if not row:
        await message.reply_text("البريد غير موجود.")
        return
    email = row["email"]
    has_auth = mailbox_has_auth(row)
    if not has_auth:
        await message.reply_text(
            f"🔐 لا يوجد تفويض لهذا البريد بعد.\n\n"
            f"البريد: {email}\n\n"
            "إما ارفع ملف TXT فيه refresh_token + client_id لهذا البريد، "
            "أو اضغط تسجيل دخول Outlook.",
            reply_markup=email_actions_keyboard(email_id, email, has_auth),
        )
        return
    await message.reply_text(f"⏳ جارٍ جلب آخر رسالة من {email} ...")
    try:
        row_dict = dict(row)
        msg, status = await asyncio.to_thread(fetch_last_for_mailbox, row_dict)
    except Exception as e:
        log.exception("Fetch last message failed")
        await message.reply_text(
            f"❌ حدث خطأ أثناء الجلب: {e}\n\n"
            "غالباً التفويض منتهي. الحل: ارفع ملف TXT جديد بنفس البريد "
            "وفيه refresh_token جديد، وسيستبدل البوت التفويض القديم تلقائياً.",
            reply_markup=email_actions_keyboard(email_id, email, False),
        )
        return
    if status == "not_logged_in":
        await message.reply_text(
            "🔐 التفويض غير صالح أو منتهي.\n\n"
            "الحل: ارفع ملف TXT جديد بنفس البريد وبتفويض جديد "
            "(email|password|refresh_token|client_id)\n"
            "وسيتم استبدال التفويض القديم. لا حاجة لتسجيل الدخول اليدوي إذا كان الملف صالحاً.",
            reply_markup=email_actions_keyboard(email_id, email, False),
        )
        return
    if status == "unauthorized":
        await message.reply_text(
            "❌ التوكن منتهي أو غير صالح (401).\n\n"
            "الحل: ارفع ملف TXT جديد بنفس البريد وبتفويض جديد. "
            "البوت سيستبدل التفويض القديم تلقائياً.",
            reply_markup=email_actions_keyboard(email_id, email, False),
        )
        return
    if status == "empty" or not msg:
        await message.reply_text(
            f"📭 لا توجد رسائل في صندوق {email} (INBOX).",
            reply_markup=email_actions_keyboard(email_id, email, True),
        )
        return
    if status.startswith("password_failed"):
        await message.reply_text(
            f"❌ تعذر الدخول بكلمة المرور لهذا البريد.\n\n"
            f"السبب: {status}\n\n"
            "مايكروسوفت منعت الدخول بكلمة المرور لهذا الحساب (Basic Auth معطل).\n"
            "الحل: ارفع ملفاً فيه refresh_token + client_id لهذا البريد.",
            reply_markup=email_actions_keyboard(email_id, email, False),
        )
        return
    if status in ("ok_imap", "ok_password"):
        text = msg if isinstance(msg, str) else format_graph_message(msg, email)
    else:
        text = format_graph_message(msg, email)
    if len(text) > 4000:
        text = text[:4000] + "\n\n... [تم اقتطاع النص]"
    await message.reply_text(
        text,
        reply_markup=email_actions_keyboard(email_id, email, True),
    )

# ---------------- CALLBACKS ----------------

async def callbacks(update: Update, context: ContextTypes.DEFAULT_TYPE):
    q = update.callback_query
    await q.answer()
    uid = q.from_user.id
    action = q.data
    # Admin approval and rejection
    if action.startswith(("approve:", "reject:")):
        if not is_admin(uid):
            await q.answer("غير مصرح لك.", show_alert=True)
            return
        decision, target = action.split(":")
        target = int(target)
        status = (
            "approved" if decision == "approve"
            else "rejected"
        )
        with connect() as db:
            db.execute(
                "UPDATE users SET status = ? WHERE user_id = ?",
                (status, target)
            )
        await q.edit_message_reply_markup(reply_markup=None)
        try:
            await context.bot.send_message(
                target,
                "✅ تمت الموافقة على طلبك. أرسل /start."
                if status == "approved"
                else "❌ تم رفض طلب الانضمام."
            )
        except Exception:
            log.exception("Notification failed")
        return
    if action == "pending":
        if not is_admin(uid):
            return
        with connect() as db:
            rows = db.execute("""
                SELECT user_id, name
                FROM users
                WHERE status = 'pending'
                ORDER BY user_id
                LIMIT 30
            """).fetchall()
        if not rows:
            await q.message.reply_text("لا توجد طلبات جديدة.")
            return
        for row in rows:
            buttons = InlineKeyboardMarkup([[
                InlineKeyboardButton(
                    "✅ قبول",
                    callback_data=f"approve:{row['user_id']}"
                ),
                InlineKeyboardButton(
                    "❌ رفض",
                    callback_data=f"reject:{row['user_id']}"
                )
            ]])
            await q.message.reply_text(
                f"{row['name']}\nID: {row['user_id']}",
                reply_markup=buttons
            )
        return
    if action == "stats":
        if not is_admin(uid):
            return
        with connect() as db:
            users = db.execute(
                "SELECT COUNT(*) FROM users"
            ).fetchone()[0]
            emails = db.execute(
                "SELECT COUNT(*) FROM mailboxes"
            ).fetchone()[0]
            files = db.execute(
                "SELECT COUNT(*) FROM uploads"
            ).fetchone()[0]
            with_auth = db.execute(
                "SELECT COUNT(*) FROM mailboxes WHERE refresh_token != '' AND refresh_token IS NOT NULL"
            ).fetchone()[0]
        await q.message.reply_text(
            f"📊 الإحصائيات\n\n"
            f"المستخدمون: {users}\n"
            f"الإيميلات: {emails}\n"
            f"إيميلات بتفويض جاهز: {with_auth}\n"
            f"الملفات: {files}\n"
            f"Outlook: {outlook_status_text()}"
        )
        return
    if action == "outlook":
        await q.message.reply_text(
            outlook_info_text(),
            reply_markup=InlineKeyboardMarkup([[
                InlineKeyboardButton("🏠 الرئيسية", callback_data="home")
            ]])
        )
        return
    if not is_approved(uid):
        await q.message.reply_text("حسابك غير معتمد.")
        return
    if action == "home":
        await show_home(update, uid)
    elif action == "upload":
        await q.message.reply_text(
            "📤 أرسل ملف TXT فيه التفويض.\n\n"
            "الصيغة الكاملة (الأفضل):\n"
            "email|password|refresh_token|client_id\n\n"
            "مثال:\n"
            "user@outlook.com|Pass123|M.C...refresh_token...|0d33bf72-...\n\n"
            "صيغ أخرى مقبولة:\n"
            "email\n"
            "email|password\n\n"
            "البوت سيحفظ التفويض (refresh_token + client_id) "
            "ويدخل به تلقائياً لقراءة الرسائل.\n"
            "إذا رفعت ملفاً جديداً بنفس البريد، سيتم استبدال "
            "التفويض القديم بالجديد تلقائياً.\n"
            "ملاحظة: كلمة المرور وحدها لا تكفي لـ Graph، "
            "يلزم refresh_token صالح وغير منتهي."
        )
    elif action.startswith("mail:"):
        page = int(action.split(":")[1])
        await show_emails(q.message, uid, page)
    elif action.startswith("email:"):
        email_id = int(action.split(":")[1])
        row = get_mailbox(email_id, uid)
        if not row:
            await q.message.reply_text("البريد غير موجود.")
            return
        email = row["email"]
        has_auth = mailbox_has_auth(row)
        status_line = "✅ تفويض جاهز — يمكنك جلب الرسائل مباشرة" if has_auth else "🔐 لا يوجد تفويض — ارفع ملف TXT فيه refresh_token لهذا البريد"
        await q.message.reply_text(
            f"📧 البريد المختار:\n\n{email}\n\n"
            f"{status_line}\n\n"
            "اختر إجراء:",
            reply_markup=email_actions_keyboard(email_id, email, has_auth),
        )
    elif action.startswith("login:"):
        email_id = int(action.split(":")[1])
        row = get_mailbox(email_id, uid)
        if not row:
            await q.message.reply_text("البريد غير موجود.")
            return
        await start_outlook_login(q.message, uid, email_id, row["email"], context)
    elif action.startswith("fetch_last:"):
        email_id = int(action.split(":")[1])
        await do_fetch_last(q.message, uid, email_id, context)
    elif action.startswith("check_auth:"):
        email_id = int(action.split(":")[1])
        row = get_mailbox(email_id, uid)
        if not row:
            await q.message.reply_text("البريد غير موجود.")
            return
        await q.message.reply_text(f"⏳ جارٍ فحص تفويض {row['email']} ...")
        ok, detail = await asyncio.to_thread(test_mailbox_auth, dict(row))
        await q.message.reply_text(
            f"🔍 نتيجة فحص التفويض\nالبريد: {row['email']}\n\n{detail}",
            reply_markup=email_actions_keyboard(email_id, row["email"], ok),
        )
    elif action == "files":
        await show_files(q.message, uid)
    elif action.startswith("file:"):
        parts = action.split(":")
        upload_id = int(parts[1])
        page = int(parts[2]) if len(parts) > 2 else 0
        await show_file_emails(q.message, uid, upload_id, page)
    elif action.startswith("del_file:"):
        upload_id = int(action.split(":")[1])
        with connect() as db:
            upload = db.execute(
                "SELECT filename FROM uploads WHERE id = ? AND user_id = ?",
                (upload_id, uid),
            ).fetchone()
            if not upload:
                await q.message.reply_text("الملف غير موجود.")
                return
            fname = upload["filename"]
            # Get linked mailbox ids before deleting links
            linked = db.execute(
                "SELECT mailbox_id FROM file_mailboxes WHERE upload_id = ?",
                (upload_id,),
            ).fetchall()
            db.execute("DELETE FROM file_mailboxes WHERE upload_id = ?", (upload_id,))
            db.execute("DELETE FROM uploads WHERE id = ? AND user_id = ?", (upload_id, uid))
            # Delete orphan mailboxes (no longer in any file)
            for r in linked:
                mid = r["mailbox_id"]
                still = db.execute(
                    "SELECT COUNT(*) FROM file_mailboxes WHERE mailbox_id = ?",
                    (mid,),
                ).fetchone()[0]
                if still == 0:
                    db.execute("DELETE FROM mailboxes WHERE id = ? AND user_id = ?", (mid, uid))
        await q.message.reply_text(
            f"🗑️ تم حذف الملف: {fname}\nوإيميلاته من صفحته.",
            reply_markup=home_keyboard(),
        )
    elif action.startswith(("nav_prev:", "nav_next:")):
        direction = "prev" if action.startswith("nav_prev:") else "next"
        current_id = int(action.split(":")[1])
        target_id = get_adjacent_mailbox_id(current_id, uid, direction)
        if not target_id:
            await q.message.reply_text("لا يوجد بريد آخر للتنقل إليه.")
            return
        row = get_mailbox(target_id, uid)
        if not row:
            await q.message.reply_text("البريد غير موجود.")
            return
        has_auth = mailbox_has_auth(row)
        status_line = "✅ تفويض جاهز" if has_auth else "🔐 لا يوجد تفويض — ارفع ملفاً جديداً"
        await q.message.reply_text(
            f"📧 البريد المختار:\n\n{row['email']}\n\n{status_line}\n\nاختر إجراء:",
            reply_markup=email_actions_keyboard(target_id, row["email"], has_auth),
        )

# ---------------- RECEIVE TXT ----------------

def parse_line(line: str):
    """Parse a line into (email, password, refresh_token, client_id) or None.
    Format: email|password|refresh_token|client_id
    Handles refresh_token containing '|' by taking last field as client_id.
    """
    value = line.strip()
    if not value:
        return None
    if "|" in value:
        parts = [p.strip() for p in value.split("|")]
        email = parts[0].lower() if parts else ""
        if not EMAIL_RE.fullmatch(email):
            return None
        password = parts[1] if len(parts) > 1 else ""
        # Find client_id by UUID pattern (handles 4-field and 5-field formats)
        # 4 fields: email|password|refresh_token|client_id
        # 5 fields: email|password|refresh_token|client_id|recovery_email
        uuid_re = re.compile(r"^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
        client_id = ""
        refresh_token = ""
        uuid_idx = None
        for i, p in enumerate(parts):
            if i >= 2 and uuid_re.fullmatch(p):
                uuid_idx = i
                client_id = p
                break
        if uuid_idx is not None:
            refresh_token = "|".join(parts[2:uuid_idx])
        elif len(parts) >= 4:
            # Fallback: assume 4th field is client_id
            client_id = parts[3]
            refresh_token = "|".join(parts[2:3])
        elif len(parts) == 3:
            refresh_token = parts[2]
            client_id = ""
        return email, password, refresh_token, client_id
    elif "----" in value:
        parts = [p.strip() for p in value.split("----")]
        email = parts[0].lower() if parts else ""
        if not EMAIL_RE.fullmatch(email):
            return None
        password = parts[1] if len(parts) > 1 else ""
        refresh_token = parts[2] if len(parts) > 2 else ""
        client_id = parts[3] if len(parts) > 3 else ""
        return email, password, refresh_token, client_id
    else:
        email = value.lower()
        if not EMAIL_RE.fullmatch(email):
            return None
        return email, "", "", ""

async def receive_file(update: Update, context: ContextTypes.DEFAULT_TYPE):
    uid = update.effective_user.id
    doc = update.message.document
    if not is_approved(uid):
        await update.message.reply_text("حسابك غير معتمد.")
        return
    if not doc.file_name or not doc.file_name.lower().endswith(".txt"):
        await update.message.reply_text("أرسل ملف TXT فقط.")
        return
    if doc.file_size and doc.file_size > MAX_FILE_SIZE:
        await update.message.reply_text(
            "حجم الملف أكبر من الحد المسموح (1 ميغابايت)."
        )
        return
    temp_path = UPLOADS / f"temp_{uid}.txt"
    try:
        telegram_file = await context.bot.get_file(doc.file_id)
        await telegram_file.download_to_drive(
            custom_path=str(temp_path)
        )
        content = temp_path.read_text(encoding="utf-8-sig")
        # email -> (password, refresh_token, client_id)
        parsed = {}
        invalid = 0
        with_token = 0
        for line in content.splitlines():
            if not line.strip():
                continue
            result = parse_line(line)
            if not result:
                invalid += 1
                continue
            email, password, refresh_token, client_id = result
            # Keep the entry with token if duplicates
            if email in parsed:
                old = parsed[email]
                # Prefer entry that has refresh_token
                if refresh_token and not old[1]:
                    parsed[email] = (password, refresh_token, client_id)
                continue
            parsed[email] = (password, refresh_token, client_id)
            if refresh_token:
                with_token += 1
        if not parsed:
            await update.message.reply_text(
                "لم يتم العثور على عناوين بريد صالحة.\n"
                "تأكد أن البريد موجود في بداية كل سطر."
            )
            return
        with connect() as db:
            before = db.execute(
                "SELECT COUNT(*) FROM mailboxes WHERE user_id = ?",
                (uid,)
            ).fetchone()[0]
            for email, (password, refresh_token, client_id) in parsed.items():
                # Insert if new
                db.execute("""
                    INSERT OR IGNORE INTO mailboxes(user_id, email, password, refresh_token, client_id)
                    VALUES (?, ?, ?, ?, ?)
                """, (uid, email, password, refresh_token, client_id))
                # Update credentials if provided (don't wipe existing with empty)
                if refresh_token:
                    db.execute("""
                        UPDATE mailboxes
                        SET refresh_token = ?, client_id = COALESCE(NULLIF(?, ''), client_id), password = COALESCE(NULLIF(?, ''), password)
                        WHERE user_id = ? AND email = ?
                    """, (refresh_token, client_id, password, uid, email))
                elif password:
                    db.execute("""
                        UPDATE mailboxes SET password = ?
                        WHERE user_id = ? AND email = ?
                    """, (password, uid, email))
            after = db.execute(
                "SELECT COUNT(*) FROM mailboxes WHERE user_id = ?",
                (uid,)
            ).fetchone()[0]
            added = after - before
            columns = {
                row["name"]
                for row in db.execute("PRAGMA table_info(uploads)")
            }
            if "path" in columns:
                cur = db.execute("""
                    INSERT INTO uploads(user_id, filename, count, path)
                    VALUES (?, ?, ?, ?)
                """, (
                    uid,
                    doc.file_name,
                    len(parsed),
                    ""
                ))
            else:
                cur = db.execute("""
                    INSERT INTO uploads(user_id, filename, count)
                    VALUES (?, ?, ?)
                """, (
                    uid,
                    doc.file_name,
                    len(parsed)
                ))
            upload_id = cur.lastrowid
            # Link this file to its mailboxes (per-file pages)
            for email in parsed.keys():
                row = db.execute(
                    "SELECT id FROM mailboxes WHERE user_id = ? AND email = ?",
                    (uid, email),
                ).fetchone()
                if row:
                    db.execute(
                        "INSERT OR IGNORE INTO file_mailboxes(upload_id, mailbox_id) VALUES (?, ?)",
                        (upload_id, row["id"]),
                    )
        await update.message.reply_text(
            "✅ اكتمل استيراد الملف\n\n"
            f"الملف: {doc.file_name}\n"
            f"العناوين الصحيحة في هذا الملف: {len(parsed)}\n"
            f"عناوين جديدة كلياً: {added}\n"
            f"عناوين بتفويض جاهز (refresh_token): {with_token}\n"
            f"الأسطر غير الصالحة: {invalid}\n\n"
            "📁 هذا الملف له صفحته لوحده الآن.\n"
            "اذهب إلى 📁 ملفاتي المرفوعة واضغط على اسم الملف "
            "لعرض إيميلاته فقط، ثم 📩 جلب آخر رسالة.",
            reply_markup=home_keyboard()
        )
    except UnicodeDecodeError:
        await update.message.reply_text(
            "تعذر قراءة الملف. احفظه بترميز UTF-8."
        )
    except Exception:
        log.exception("File processing failed")
        await update.message.reply_text(
            "حدث خطأ أثناء معالجة الملف. "
            "راجع سجل Terminal لمعرفة التفاصيل."
        )
    finally:
        if temp_path.exists():
            temp_path.unlink()

# ---------------- STATUS / OUTLOOK COMMANDS ----------------

async def status_command(update: Update, context: ContextTypes.DEFAULT_TYPE):
    await update.message.reply_text(
        "✅ البوت يعمل.\n"
        f"عناوينك المحفوظة: {get_email_count(update.effective_user.id)}\n"
        f"Outlook: {outlook_status_text()}"
    )

async def outlook_command(update: Update, context: ContextTypes.DEFAULT_TYPE):
    await update.message.reply_text(outlook_info_text())

async def error_handler(update, context):
    log.error(
        "Unhandled Telegram error",
        exc_info=context.error
    )

# ---------------- MAIN ----------------

def main():
    if not TOKEN:
        raise RuntimeError("BOT_TOKEN غير موجود في ملف .env")
    if not ADMIN_ID:
        raise RuntimeError("ADMIN_ID غير موجود في ملف .env")
    init_db()
    app = Application.builder().token(TOKEN).build()
    app.add_handler(CommandHandler("start", start))
    app.add_handler(CommandHandler("status", status_command))
    app.add_handler(CommandHandler("outlook", outlook_command))
    app.add_handler(CallbackQueryHandler(callbacks))
    app.add_handler(
        MessageHandler(
            filters.Document.ALL,
            receive_file
        )
    )
    app.add_error_handler(error_handler)
    print("================================")
    print("Telegram Mail Bot is running")
    print("Database:", DB_PATH)
    print("Outlook:", outlook_status_text())
    print("Outlook data:", OUTLOOK_DATA_DIR)
    print("================================")
    app.run_polling()

if __name__ == "__main__":
    main()
