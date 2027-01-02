#!/usr/bin/env python3
import base64
import hashlib
import hmac
import json
import os
import re
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

try:
    from cryptography.hazmat.primitives.ciphers.aead import AESGCM
    HAS_CRYPTO = True
except ImportError:
    HAS_CRYPTO = False

DATA_DIR = os.environ.get("UNIHOME_DATA_DIR", os.path.join(os.path.dirname(__file__), "data"))
CONFIG_PATH = os.path.join(DATA_DIR, "bridge_config.json")
PORT = int(os.environ.get("UNIHOME_PORT", "8788"))
APP_VERSION = "1.0.0-synology"

TUYA_CLIENT_ID = "HA_3y9q4ak7g4ephrvke"
TUYA_LOGIN_BASE = "https://apigw.iotbing.com"

os.makedirs(DATA_DIR, exist_ok=True)
cfg_lock = threading.Lock()
sync_lock = threading.Lock()

cached_devices = []
cached_scenarios = []
last_sync_at = 0


def load_config():
    with cfg_lock:
        if os.path.exists(CONFIG_PATH):
            try:
                with open(CONFIG_PATH, "r", encoding="utf-8") as f:
                    return json.load(f)
            except Exception:
                pass
        return {
            "bridgeToken": "",
            "yandexToken": "",
            "tuyaSession": None,
            "homeAssistantUrl": "",
            "homeAssistantToken": "",
            "cachedDevices": [],
            "cachedScenarios": [],
        }


def save_config(cfg):
    with cfg_lock:
        os.makedirs(DATA_DIR, exist_ok=True)
        tmp = CONFIG_PATH + ".tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(cfg, f, ensure_ascii=False, indent=2)
        os.replace(tmp, CONFIG_PATH)


def http_json(url, method="GET", headers=None, body_obj=None, timeout=12):
    hdrs = {"User-Agent": "UniHome-Synology-Bridge/1.0"}
    if headers:
        hdrs.update(headers)
    data = None
    if body_obj is not None:
        raw = body_obj if isinstance(body_obj, str) else json.dumps(body_obj, ensure_ascii=False)
        data = raw.encode("utf-8")
        hdrs.setdefault("Content-Type", "application/json; charset=utf-8")
    req = urllib.request.Request(url, data=data, headers=hdrs, method=method.upper())
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            txt = resp.read().decode("utf-8", errors="replace")
            return resp.status, json.loads(txt) if txt.strip() else {}
    except urllib.error.HTTPError as e:
        txt = e.read().decode("utf-8", errors="replace")
        raise RuntimeError(f"HTTP {e.code}: {txt[:200]}")


# ---------------------------------------------------------------------------
# Tuya Sharing Client (AES-128-GCM)
# ---------------------------------------------------------------------------
def _md5_hex(s: str) -> str:
    return hashlib.md5(s.encode("utf-8")).hexdigest()


def _hmac_sha256_hex(key: str, msg: str) -> str:
    return hmac.new(key.encode("utf-8"), msg.encode("utf-8"), hashlib.sha256).hexdigest()


def _derive_tuya_secret(rid: str, sid: str, hash_key: str) -> str:
    msg = hash_key
    if sid:
        mod = 16
        part = "".join(sid[ord(sid[i]) % mod] for i in range(min(len(sid), mod)))
        msg = f"{msg}_{part}"
    return _hmac_sha256_hex(rid, msg)[:16]


def _aes_gcm_encrypt(plain_json: str, secret: str) -> str:
    if not HAS_CRYPTO:
        raise RuntimeError("Python package 'cryptography' is required for Tuya Sharing")
    chars = "ABCDEFGHJKMNPQRSTWXYZabcdefhijkmnprstwxyz2345678"
    nonce = "".join(chars[b % len(chars)] for b in os.urandom(12)).encode("utf-8")
    aes = AESGCM(secret.encode("utf-8"))
    ct = aes.encrypt(nonce, plain_json.encode("utf-8"), None)
    return base64.b64encode(nonce).decode("ascii") + base64.b64encode(ct).decode("ascii")


def _aes_gcm_decrypt(cipher_b64: str, secret: str) -> str:
    if not HAS_CRYPTO:
        raise RuntimeError("Python package 'cryptography' is required for Tuya Sharing")
    raw = base64.b64decode(cipher_b64)
    if len(raw) <= 12:
        raise RuntimeError("Tuya encdata слишком короткий")
    nonce = raw[:12]
    ct = raw[12:]
    aes = AESGCM(secret.encode("utf-8"))
    plain = aes.decrypt(nonce, ct, None)
    return plain.decode("utf-8")


def _tuya_request(session: dict, method: str, path: str, params=None, body=None):
    rid = str(uuid.uuid4())
    sid = ""
    refresh_token = session.get("refreshToken", "")
    access_token = session.get("accessToken", "")
    endpoint = session.get("endpoint", "").rstrip("/")
    hash_key = _md5_hex(rid + refresh_token)
    secret = _derive_tuya_secret(rid, sid, hash_key)

    query_enc = ""
    url = f"{endpoint}{path}"
    if params:
        query_enc = _aes_gcm_encrypt(json.dumps(params, separators=(",", ":"), ensure_ascii=False), secret)
        url += "?encdata=" + urllib.parse.quote(query_enc)

    body_enc = ""
    wrapped_body = None
    if body:
        body_enc = _aes_gcm_encrypt(json.dumps(body, separators=(",", ":"), ensure_ascii=False), secret)
        wrapped_body = {"encdata": body_enc}

    t_ms = str(int(time.time() * 1000))
    headers = {
        "X-appKey": TUYA_CLIENT_ID,
        "X-requestId": rid,
        "X-sid": sid,
        "X-time": t_ms,
    }
    if access_token:
        headers["X-token"] = access_token

    order = ["X-appKey", "X-requestId", "X-sid", "X-time", "X-token"]
    header_part = "||".join(f"{k}={headers[k]}" for k in order if headers.get(k))
    sign_str = header_part + query_enc + body_enc
    headers["X-sign"] = _hmac_sha256_hex(hash_key, sign_str)

    _, root = http_json(url, method=method, headers=headers, body_obj=wrapped_body, timeout=12)
    if not root.get("success"):
        raise RuntimeError(f"Tuya ({root.get('code')}): {root.get('msg', 'error')}")
    enc_res = root.get("result")
    if isinstance(enc_res, str) and enc_res:
        plain = _aes_gcm_decrypt(enc_res, secret)
        try:
            root["result"] = json.loads(plain)
        except Exception:
            root["result"] = plain
    return root


def _ensure_fresh_tuya(cfg: dict):
    session = cfg.get("tuyaSession")
    if not session or not session.get("endpoint") or not session.get("refreshToken"):
        return None
    now_ms = int(time.time() * 1000)
    if session.get("expireAtMs", 0) - 60000 > now_ms:
        return session
    resp = _tuya_request(session, "GET", f"/v1.0/m/token/{session['refreshToken']}")
    res = resp.get("result") or {}
    server_t = resp.get("t") or now_ms
    expire_sec = res.get("expireTime") or res.get("expire_time") or 7200
    session = dict(session)
    session["uid"] = res.get("uid") or session.get("uid", "")
    session["accessToken"] = res.get("accessToken") or res.get("access_token") or session.get("accessToken", "")
    session["refreshToken"] = res.get("refreshToken") or res.get("refresh_token") or session.get("refreshToken", "")
    session["expireAtMs"] = int(server_t) + int(expire_sec) * 1000
    cfg["tuyaSession"] = session
    save_config(cfg)
    return session


def fetch_tuya_devices(cfg: dict):
    if not HAS_CRYPTO:
        return []
    session = _ensure_fresh_tuya(cfg)
    if not session:
        return []
    homes_resp = _tuya_request(session, "GET", "/v1.0/m/life/users/homes")
    homes = homes_resp.get("result") or []
    out = []
    for h in homes:
        owner_id = str(h.get("ownerId") or "")
        home_name = h.get("name") or "Дом"
        if not owner_id:
            continue
        dev_resp = _tuya_request(session, "GET", "/v1.0/m/life/ha/home/devices", params={"homeId": owner_id})
        for d in (dev_resp.get("result") or []):
            dev_id = str(d.get("id") or "")
            if not dev_id:
                continue
            name = d.get("name") or "Tuya"
            category_code = str(d.get("category") or "")
            online = bool(d.get("online", False))
            statuses = d.get("status") or []
            status_map = {s.get("code"): s.get("value") for s in statuses if isinstance(s, dict) and s.get("code")}
            dp_names = d.get("dpName") or {}

            channels = []
            for k, v in status_map.items():
                if re.match(r"^switch_\d+$", str(k)) and isinstance(v, bool):
                    label = dp_names.get(k) or k
                    channels.append({"code": k, "label": label, "isOn": v})

            is_on = None
            if channels:
                is_on = any(c["isOn"] for c in channels)
            else:
                for k in ("switch_led", "switch_1", "switch", "Power"):
                    if isinstance(status_map.get(k), bool):
                        is_on = status_map[k]
                        break

            temp = None
            for tk in ("va_temperature", "temp_current", "temperature"):
                if tk in status_map and isinstance(status_map[tk], (int, float)):
                    val = float(status_map[tk])
                    temp = round(val / 10.0, 1) if abs(val) > 60 else round(val, 1)
                    break

            hum = None
            for hk in ("va_humidity", "humidity_value", "humidity"):
                if hk in status_map and isinstance(status_map[hk], (int, float)):
                    val = float(status_map[hk])
                    hum = int(round(val / 10.0)) if val > 100 else int(round(val))
                    break

            cat_label = "Розетки"
            if category_code in ("dj", "dd", "xdd", "fwl"):
                cat_label = "Свет"
            elif category_code in ("wsdcg", "wk"):
                cat_label = "Датчик"
            elif category_code in ("kg",):
                cat_label = "Выключатель"
            elif category_code in ("dlq", "bh"):
                cat_label = "Автомат"
            elif category_code in ("rs",):
                cat_label = "Бойлер"

            out.append({
                "uid": f"tuya_{dev_id}",
                "tuyaId": dev_id,
                "name": name,
                "home": home_name,
                "room": str(d.get("roomName") or "Дом"),
                "category": cat_label,
                "source": "Tuya",
                "online": online,
                "isOn": is_on,
                "temp": temp,
                "humidity": hum,
                "channels": channels,
                "statusCodes": list(status_map.keys()),
            })
    return out


# ---------------------------------------------------------------------------
# Yandex IoT Client (Дом с Алисой)
# ---------------------------------------------------------------------------
def fetch_yandex_info(token: str):
    if not token:
        return [], []
    _, info = http_json(
        "https://api.iot.yandex.net/v1.0/user/info",
        headers={"Authorization": f"Bearer {token}"},
        timeout=12,
    )
    rooms = {r["id"]: r.get("name", "Дом") for r in (info.get("rooms") or []) if "id" in r}
    households = {h["id"]: h.get("name", "Наш дом") for h in (info.get("households") or []) if "id" in h}

    devices = []
    for d in (info.get("devices") or []):
        did = str(d.get("id") or "")
        name = d.get("name") or "Устройство"
        dtype = str(d.get("type") or "")
        room_name = rooms.get(d.get("room"), "Дом")
        home_name = households.get(d.get("household_id"), "Наш дом")
        caps = d.get("capabilities") or []
        props = d.get("properties") or []

        is_on = None
        target_temp = None
        brightness = None
        for c in caps:
            ctype = c.get("type", "")
            st = c.get("state") or {}
            inst = st.get("instance", "")
            val = st.get("value")
            if ctype == "devices.capabilities.on_off" and isinstance(val, bool):
                is_on = val
            elif ctype == "devices.capabilities.range":
                if inst == "temperature" and isinstance(val, (int, float)):
                    target_temp = int(round(val))
                elif inst == "brightness" and isinstance(val, (int, float)):
                    brightness = int(round(val))

        temp = None
        hum = None
        for p in props:
            st = p.get("state") or {}
            inst = st.get("instance", "")
            val = st.get("value")
            if inst == "temperature" and isinstance(val, (int, float)):
                temp = round(float(val), 1)
            elif inst == "humidity" and isinstance(val, (int, float)):
                hum = int(round(float(val)))

        cat_label = "Устройство"
        if "light" in dtype:
            cat_label = "Свет"
        elif "socket" in dtype:
            cat_label = "Розетки"
        elif "thermostat.ac" in dtype or "air_conditioner" in dtype:
            cat_label = "Климат"
        elif "thermostat" in dtype:
            cat_label = "Бойлер"
        elif "vacuum" in dtype:
            cat_label = "Пылесос"
        elif "tv" in dtype or "media_device" in dtype:
            cat_label = "ТВ"
        elif "smart_speaker" in dtype:
            cat_label = "Колонка"
        elif "sensor" in dtype:
            cat_label = "Датчик"
        elif "switch" in dtype:
            cat_label = "Выключатель"

        item = {
            "uid": f"yandex_{did}",
            "yandexId": did,
            "name": name,
            "home": home_name,
            "room": room_name,
            "category": cat_label,
            "source": "Яндекс",
            "online": True,
        }
        if is_on is not None:
            item["isOn"] = is_on
        if temp is not None:
            item["temp"] = temp
        if target_temp is not None:
            item["targetTemp"] = target_temp
        if hum is not None:
            item["humidity"] = hum
        if brightness is not None:
            item["brightness"] = brightness
        devices.append(item)

    scenarios = []
    for s in (info.get("scenarios") or []):
        if s.get("is_active", True):
            scenarios.append({
                "id": str(s.get("id") or ""),
                "name": s.get("name") or "Сценарий",
                "source": "Яндекс",
            })
    return devices, scenarios


# ---------------------------------------------------------------------------
# Snapshot & Command Matcher
# ---------------------------------------------------------------------------
def refresh_snapshot(force=False):
    global cached_devices, cached_scenarios, last_sync_at
    with sync_lock:
        if not force and cached_devices and (time.time() - last_sync_at < 25):
            return cached_devices, cached_scenarios

        cfg = load_config()
        merged_devs = []
        merged_scens = []

        y_devs, y_scens = [], []
        try:
            y_devs, y_scens = fetch_yandex_info(cfg.get("yandexToken", ""))
        except Exception as e:
            print("Yandex sync err:", e)

        t_devs = []
        try:
            t_devs = fetch_tuya_devices(cfg)
        except Exception as e:
            print("Tuya sync err:", e)

        # Merge Tuya & Yandex (preserve Tuya multi-gang channels alongside Yandex devices)
        seen_names = set()
        for td in t_devs:
            merged_devs.append(td)
            seen_names.add((td["name"].lower(), td["room"].lower()))
        for yd in y_devs:
            key = (yd["name"].lower(), yd["room"].lower())
            if key not in seen_names:
                merged_devs.append(yd)
        merged_scens.extend(y_scens)

        # Also keep any cached-only devices synced from Android (e.g. Midea/Xiaomi/Honor/Saures),
        # but NEVER re-inject stale cached Tuya/multigang snapshots when live Yandex/Tuya is present!
        live_uids = {d["uid"] for d in merged_devs}
        for cd in (cfg.get("cachedDevices") or []):
            cid = str(cd.get("uid") or "")
            csrc = str(cd.get("source") or "")
            if cid in live_uids:
                continue
            if (csrc == "Tuya" or cid.startswith("tuya_") or cid.startswith("multigang_")) and (y_devs or t_devs):
                continue
            merged_devs.append(cd)
        scen_ids = {s["id"] for s in merged_scens}
        for cs in (cfg.get("cachedScenarios") or []):
            if cs.get("id") not in scen_ids:
                merged_scens.append(cs)

        if merged_devs:
            cached_devices = merged_devs
            cached_scenarios = merged_scens
            last_sync_at = time.time()
        return cached_devices, cached_scenarios


def norm(s: str) -> str:
    s = (s or "").lower().replace("ё", "е")
    s = re.sub(r"[^a-zа-я0-9\s]+", " ", s)
    return re.sub(r"\s+", " ", s).strip()


def russian_stem(w: str) -> str:
    if len(w) >= 6:
        return w[:-2][:5]
    if len(w) in (4, 5):
        return w[:-1]
    return w


def token_overlap(a: str, b: str) -> int:
    ta = {russian_stem(w) for w in a.split() if len(w) >= 3}
    tb = {russian_stem(w) for w in b.split() if len(w) >= 3}
    if not ta or not tb:
        return 0
    return sum(1 for x in ta if any(x == y or x.startswith(y) or y.startswith(x) for y in tb))


def detect_cat_hint(q: str):
    if re.search(r"(свет|ламп|люстр|бра|подсвет|светильн)", q):
        return "Свет"
    if re.search(r"(розетк|удлинит)", q):
        return "Розетки"
    if re.search(r"(кондиц|кондей|сплит|климат)", q):
        return "Климат"
    if re.search(r"(бойлер|водонагрев)", q):
        return "Бойлер"
    if re.search(r"(пылесос|робот)", q):
        return "Пылесос"
    if re.search(r"(телев|тв|tv|приставк)", q):
        return "ТВ"
    if re.search(r"(колонк|алис|станц)", q):
        return "Колонка"
    if re.search(r"(датчик|температур|термометр|влажност)", q):
        return "Датчик"
    if re.search(r"(выключат|клавиш)", q):
        return "Выключатель"
    return None


def yandex_action(token: str, device_id: str, cap_type: str, instance: str, value):
    body = {
        "devices": [{
            "id": device_id,
            "actions": [{
                "type": cap_type,
                "state": {"instance": instance, "value": value}
            }]
        }]
    }
    _, resp = http_json(
        "https://api.iot.yandex.net/v1.0/devices/actions",
        method="POST",
        headers={"Authorization": f"Bearer {token}"},
        body_obj=body,
    )
    return resp


def tuya_command(cfg: dict, tuya_id: str, code: str, value):
    session = _ensure_fresh_tuya(cfg)
    if not session:
        raise RuntimeError("Сессия Tuya не настроена")
    return _tuya_request(
        session,
        method="POST",
        path=f"/v1.1/m/thing/{tuya_id}/commands",
        body={"commands": [{"code": code, "value": value}]}
    )


def _toggle_single_channel(cfg: dict, pool: list, d: dict, ch: dict, turn_on: bool):
    tuya_id = d.get("tuyaId") or re.sub(r"^(tuya_|multigang_)", "", str(d.get("uid", "")))
    errs = []
    if tuya_id and cfg.get("tuyaSession"):
        try:
            tuya_command(cfg, tuya_id, ch["code"], turn_on)
            ch["isOn"] = turn_on
            return True, ch.get("label") or ch.get("code")
        except Exception as e:
            errs.append(f"{ch.get('label')} (Tuya): {e}")
    if cfg.get("yandexToken"):
        ch_lbl = norm(ch.get("label", ""))
        yd = next(
            (x for x in pool if x.get("yandexId") and (norm(x.get("name", "")) == ch_lbl or (len(ch_lbl) >= 3 and ch_lbl in norm(x.get("name", ""))))),
            None,
        )
        if yd:
            try:
                yandex_action(cfg["yandexToken"], yd["yandexId"], "devices.capabilities.on_off", "on", turn_on)
                ch["isOn"] = turn_on
                yd["isOn"] = turn_on
                return True, ch.get("label") or yd.get("name")
            except Exception as e2:
                errs.append(f"{ch.get('label')} (Яндекс): {e2}")
    return False, "; ".join(errs) or "Не удалось переключить канал"


def execute_command(action: str, target: str, value=None, home_hint=None, uid=None, channel_code=None):
    cfg = load_config()
    devices, scenarios = refresh_snapshot(force=False)
    act = (action or "status").strip().lower().replace("-", "_").replace(" ", "_")
    tgt = norm(target)
    home_q = norm(home_hint or "")
    uid_s = (uid or "").strip()
    ch_code_s = (channel_code or "").strip()

    pool = devices
    if home_q:
        hp = [d for d in devices if home_q in norm(d.get("home", "")) or norm(d.get("home", "")) in home_q]
        if hp:
            pool = hp

    # 0. Exact UID / Scenario ID / Channel routing (for UniHome Android client)
    if uid_s:
        if act in ("run_scenario", "scenario"):
            exact_s = next((s for s in scenarios if str(s.get("id", "")) == uid_s), None)
            if exact_s:
                if not cfg.get("yandexToken"):
                    return False, "Не задан токен Яндекс (Алиса) на сервере Synology.", 0
                http_json(
                    f"https://api.iot.yandex.net/v1.0/scenarios/{exact_s['id']}/actions",
                    method="POST",
                    headers={"Authorization": f"Bearer {cfg['yandexToken']}"},
                    body_obj={},
                )
                return True, f"Сценарий «{exact_s['name']}» запущен", 1
        exact_d = next(
            (
                d for d in devices
                if str(d.get("uid", "")) == uid_s
                or (d.get("yandexId") and str(d.get("yandexId")) == uid_s)
                or (d.get("tuyaId") and str(d.get("tuyaId")) == uid_s)
                or re.sub(r"^(tuya_|yandex_|multigang_)", "", str(d.get("uid", ""))) == re.sub(r"^(tuya_|yandex_|multigang_)", "", uid_s)
            ),
            None,
        )
        if exact_d and ch_code_s and act in ("turn_on", "on", "turn_off", "off"):
            ch = next((c for c in (exact_d.get("channels") or []) if c.get("code") == ch_code_s), None)
            if ch is None:
                ch = {"code": ch_code_s, "label": target or ch_code_s}
            turn_on = act in ("turn_on", "on")
            ok, msg = _toggle_single_channel(cfg, devices, exact_d, ch, turn_on)
            if ok:
                return True, f"{'Включил' if turn_on else 'Выключил'}: {msg}", 1
            return False, msg, 0
    else:
        exact_d = None

    # 1. Check multi-gang channels first (e.g. "ёлка на кухне")
    if exact_d is None:
        ch_matches = []
        for d in pool:
            d_room = norm(d.get("room", ""))
            for ch in (d.get("channels") or []):
                lbl = norm(ch.get("label", ""))
                if not lbl:
                    continue
                sc = 0
                if lbl == tgt:
                    sc += 130
                elif len(lbl) >= 3 and (lbl in tgt or tgt in lbl):
                    sc += 80
                else:
                    sc += token_overlap(tgt, lbl) * 35
                if sc > 0 and d_room and (d_room in tgt or token_overlap(tgt, d_room) > 0):
                    sc += 30
                if sc >= 45:
                    ch_matches.append((sc, d, ch))
        if ch_matches and act in ("turn_on", "on", "turn_off", "off", "status"):
            ch_matches.sort(key=lambda x: x[0], reverse=True)
            top_sc = ch_matches[0][0]
            picked = [(d, ch) for sc, d, ch in ch_matches if sc >= top_sc - 15][:4]
            if act == "status":
                msg = "; ".join(f"{c['label']} ({d['room']}): {'включено' if c.get('isOn') else 'выключено'}" for d, c in picked)
                return True, msg, len(picked)
            turn_on = act in ("turn_on", "on")
            ok_names = []
            errs = []
            for d, ch in picked:
                ok, msg = _toggle_single_channel(cfg, pool, d, ch, turn_on)
                if ok:
                    ok_names.append(msg)
                else:
                    errs.append(msg)
            if ok_names:
                return True, f"{'Включил' if turn_on else 'Выключил'}: {', '.join(ok_names)}", len(ok_names)
            return False, "; ".join(errs) or "Не удалось переключить канал", 0

    # 2. Scenarios
    if act in ("run_scenario", "scenario"):
        best_s = None
        best_sc = 0
        for s in scenarios:
            sn = norm(s.get("name", ""))
            sc = 100 if sn == tgt else (70 if (tgt in sn or sn in tgt) else token_overlap(tgt, sn) * 15)
            if sc > best_sc:
                best_sc = sc
                best_s = s
        if not best_s or best_sc < 15:
            return False, f"Сценарий «{target}» не найден.", 0
        if not cfg.get("yandexToken"):
            return False, "Не задан токен Яндекс (Алиса) на сервере Synology.", 0
        http_json(
            f"https://api.iot.yandex.net/v1.0/scenarios/{best_s['id']}/actions",
            method="POST",
            headers={"Authorization": f"Bearer {cfg['yandexToken']}"},
            body_obj={},
        )
        return True, f"Сценарий «{best_s['name']}» запущен", 1

    # 3. Match devices (prefer exact UID when provided by UniHome mobile app)
    if exact_d is not None:
        matched = [exact_d]
    else:
        cat_hint = detect_cat_hint(tgt)
        scored = []
        for d in pool:
            dn = norm(d.get("name", ""))
            dr = norm(d.get("room", ""))
            sc = 0
            if dn == tgt:
                sc += 120
            elif len(tgt) >= 3 and tgt in dn:
                sc += 75
            elif len(dn) >= 3 and dn in tgt:
                sc += 65
            if dr and (dr in tgt or tgt in dr):
                sc += 45
            if cat_hint and d.get("category") == cat_hint:
                sc += 40
            sc += token_overlap(tgt, dn) * 28 + token_overlap(tgt, dr) * 22
            if sc >= 40:
                scored.append((sc, d))

        if not scored:
            return False, f"Устройство или комната «{target}» не найдены на сервере Synology.", 0

        scored.sort(key=lambda x: x[0], reverse=True)
        top_sc = scored[0][0]
        matched = [d for sc, d in scored if sc >= top_sc - 15][:6]

    if act == "status":
        parts = []
        for d in matched:
            info = []
            if "isOn" in d and d["isOn"] is not None:
                info.append("включено" if d["isOn"] else "выключено")
            if d.get("temp") is not None:
                info.append(f"{d['temp']}°C")
            if d.get("humidity") is not None:
                info.append(f"влажность {d['humidity']}%")
            parts.append(f"{d['name']} ({d['room']}): {', '.join(info) or 'онлайн'}")
        return True, "; ".join(parts), len(matched)

    if act in ("turn_on", "on", "turn_off", "off"):
        turn_on = act in ("turn_on", "on")
        ok_names = []
        errs = []
        for d in matched:
            try:
                if d.get("yandexId") and cfg.get("yandexToken"):
                    yandex_action(cfg["yandexToken"], d["yandexId"], "devices.capabilities.on_off", "on", turn_on)
                    d["isOn"] = turn_on
                    ok_names.append(d["name"])
                elif d.get("tuyaId"):
                    codes = d.get("statusCodes") or []
                    code = next((c for c in ("switch_led", "switch_1", "switch", "Power") if c in codes), "switch_1")
                    tuya_command(cfg, d["tuyaId"], code, turn_on)
                    d["isOn"] = turn_on
                    ok_names.append(d["name"])
                else:
                    errs.append(f"{d['name']}: нет прямого ключа на Synology (используйте Яндекс или Tuya)")
            except Exception as e:
                errs.append(f"{d['name']}: {e}")
        if ok_names:
            return True, f"{'Включил' if turn_on else 'Выключил'}: {', '.join(ok_names)}", len(ok_names)
        return False, "; ".join(errs) or "Не удалось выполнить команду", 0

    if act in ("set_temperature", "temperature", "temp"):
        m_num = re.search(r"(-?\d+(?:[.,]\d+)?)", str(value or tgt))
        if not m_num:
            return False, "Не указана температура.", 0
        temp_val = int(round(float(m_num.group(1).replace(",", "."))))
        dev = next((d for d in matched if d.get("category") in ("Климат", "Бойлер")), matched[0])
        if dev.get("yandexId") and cfg.get("yandexToken"):
            yandex_action(cfg["yandexToken"], dev["yandexId"], "devices.capabilities.range", "temperature", temp_val)
            return True, f"{dev['name']}: установлено {temp_val}°C", 1
        return False, f"{dev['name']}: управление температурой пока только через Яндекс/Алису", 0

    if act in ("set_brightness", "brightness"):
        m_num = re.search(r"(\d+)", str(value or tgt))
        if not m_num:
            return False, "Не указана яркость.", 0
        bval = max(1, min(100, int(m_num.group(1))))
        dev = matched[0]
        if dev.get("yandexId") and cfg.get("yandexToken"):
            yandex_action(cfg["yandexToken"], dev["yandexId"], "devices.capabilities.range", "brightness", bval)
            return True, f"{dev['name']}: яркость {bval}%", 1
        return False, f"{dev['name']}: регулировка яркости не поддерживается", 0

    return False, f"Неизвестное действие: {action}", 0


# ---------------------------------------------------------------------------
# HTTP Server
# ---------------------------------------------------------------------------
HTML_PAGE = """<!DOCTYPE html>
<html lang="ru"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>UniHome Server (Synology)</title>
<style>
body{background:#0b1120;color:#f8fafc;font-family:system-ui,sans-serif;max-width:860px;margin:24px auto;padding:0 16px}
.card{background:#111827;border:1px solid #233047;border-radius:16px;padding:18px;margin-bottom:16px}
input,button{padding:9px 12px;border-radius:10px;border:1px solid #233047;background:#1f2937;color:#f8fafc}
button{background:#38bdf8;color:#04131e;font-weight:700;cursor:pointer}
button.sec{background:#1e293b;color:#e2e8f0;border:1px solid #334155}
.row{display:flex;gap:8px;flex-wrap:wrap;margin-top:8px;align-items:center}
.badge{display:inline-block;padding:3px 9px;border-radius:999px;font-size:12px;background:#1e293b;color:#93c5fd;margin-right:6px}
.ok{background:#064e3b;color:#6ee7b7}.warn{background:#7c2d12;color:#fdba74}
small{color:#94a3b8}
</style></head>
<body>
<h2>🏠 UniHome Server <small>(Synology 24/7)</small></h2>
<div class="card">
  <div class="row" style="margin-top:0">
    <input id="tok" type="password" placeholder="PIN / Токен моста (если задан)" style="flex:1">
    <button onclick="saveTok()">Сохранить PIN и обновить</button>
  </div>
  <div id="status" style="margin-top:12px">Загрузка статуса…</div>
</div>
<div class="card">
  <b>Быстрая проверка команды (как Gemini / Алиса)</b>
  <div class="row">
    <input id="cmdTarget" placeholder="Напр: ёлка на кухне" style="flex:1">
    <button onclick="runCmd('turn_on')">Включить</button>
    <button onclick="runCmd('turn_off')">Выключить</button>
    <button onclick="runCmd('status')" class="sec">Статус</button>
  </div>
  <pre id="cmdOut" style="margin-top:10px;color:#34d399;white-space:pre-wrap"></pre>
</div>
<div class="card">
  <b>Подключение токенов (Яндекс ИОТ / Новый PIN моста)</b>
  <div class="row">
    <input id="ytok" type="password" placeholder="OAuth токен Яндекс Умного дома (необязательно, можно через UniHome ☁ На Synology)" style="flex:1">
    <button onclick="saveCfg()" class="sec">Сохранить</button>
  </div>
  <div id="cfgOut" style="margin-top:8px;color:#93c5fd"></div>
</div>
<script>
const API = location.pathname.includes('/unihome') ? '/unihome/api/unihome' : '/api/unihome';
function getTok(){ return localStorage.getItem('unihome_bridge_token') || new URLSearchParams(location.search).get('token') || ''; }
function hdrs(extra){
  const h = Object.assign({}, extra || {});
  const t = getTok();
  if (t) h['X-UniHome-Token'] = t;
  return h;
}
function saveTok(){
  localStorage.setItem('unihome_bridge_token', document.getElementById('tok').value.trim());
  load();
}
async function load(){
  document.getElementById('tok').value = getTok();
  try {
    const rp = await fetch(API + '/ping', {headers: hdrs()});
    const p = await rp.json();
    if (!rp.ok || !p.ok) {
      document.getElementById('status').innerHTML = `<span class="badge warn">Нужен PIN/токен</span> ${p.error || rp.status}`;
      return;
    }
    const d = await (await fetch(API + '/devices', {headers: hdrs()})).json();
    const yBadge = p.hasYandexToken ? '<span class="badge ok">Яндекс ИОТ ✓</span>' : '<span class="badge warn">Яндекс ИОТ не настроен</span>';
    const tBadge = p.hasTuyaSession ? '<span class="badge ok">Tuya ✓</span>' : '<span class="badge warn">Tuya не настроена</span>';
    document.getElementById('status').innerHTML =
      `${yBadge}${tBadge}<span class="badge">v${p.version}</span><span class="badge">Устр: ${d.devicesCount}</span><span class="badge">Сцен: ${d.scenariosCount}</span><br><br>` +
      (d.devices||[]).slice(0,50).map(x=>`• <b>${x.name}</b> (${x.room||'—'}, ${x.home||'Дом'}) [${x.source}] ${x.isOn===true?'🟢':x.isOn===false?'⚪':''}`).join('<br>') || '<i>Список устройств пуст — нажмите «☁ На Synology» в приложении UniHome.</i>';
  } catch (e) {
    document.getElementById('status').innerHTML = `<span class="badge warn">Ошибка</span> ${e}`;
  }
}
async function runCmd(action){
  const target = document.getElementById('cmdTarget').value;
  const r = await (await fetch(API + '/command',{method:'POST',headers:hdrs({'Content-Type':'application/json'}),body:JSON.stringify({action,target})})).json();
  document.getElementById('cmdOut').textContent = JSON.stringify(r, null, 2);
}
async function saveCfg(){
  const y = document.getElementById('ytok').value.trim();
  const payload = {};
  if (y) payload.yandexToken = y;
  const r = await (await fetch(API + '/sync-config',{method:'POST',headers:hdrs({'Content-Type':'application/json'}),body:JSON.stringify(payload)})).json();
  document.getElementById('cfgOut').textContent = r.message || r.error || JSON.stringify(r);
  load();
}
load();
</script></body></html>"""


def _norm_path(raw_path: str) -> str:
    path = urllib.parse.urlparse(raw_path).path
    if path == "/unihome":
        return "/"
    if path.startswith("/unihome/"):
        return "/" + path[len("/unihome/"):]
    return path or "/"


class BridgeHandler(BaseHTTPRequestHandler):
    def log_message(self, format, *args):
        pass

    def _send_json(self, code, obj):
        raw = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(raw)))
        self.send_header("Access-Control-Allow-Origin", "*")
        self.end_headers()
        self.wfile.write(raw)

    def _check_auth(self):
        cfg = load_config()
        req_tok = (cfg.get("bridgeToken") or "").strip()
        if not req_tok:
            return True
        qs = urllib.parse.parse_qs(urllib.parse.urlparse(self.path).query)
        qtok = (qs.get("token", [""])[0] or "").strip()
        got = (self.headers.get("X-UniHome-Token") or qtok or "").strip()
        if got != req_tok:
            self._send_json(401, {"ok": False, "error": "Неверный токен моста Synology"})
            return False
        return True

    def do_OPTIONS(self):
        self.send_response(204)
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Access-Control-Allow-Headers", "*")
        self.send_header("Access-Control-Allow-Methods", "GET,POST,OPTIONS")
        self.end_headers()

    def do_GET(self):
        path = _norm_path(self.path)
        if path in ("/", "/index.html"):
            raw = HTML_PAGE.encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(raw)))
            self.end_headers()
            self.wfile.write(raw)
            return
        if not self._check_auth():
            return
        if path == "/api/unihome/ping":
            cfg = load_config()
            devs, scens = refresh_snapshot(force=False)
            self._send_json(200, {
                "ok": True,
                "app": "UniHome-Synology",
                "version": APP_VERSION,
                "devicesCount": len(devs),
                "scenariosCount": len(scens),
                "hasYandexToken": bool((cfg.get("yandexToken") or "").strip()),
                "hasTuyaSession": bool(
                    (cfg.get("tuyaSession") or {}).get("accessToken")
                    or (cfg.get("tuyaSession") or {}).get("access_token")
                ),
            })
            return
        if path == "/api/unihome/devices":
            devs, scens = refresh_snapshot(force=True)
            self._send_json(200, {
                "ok": True,
                "devicesCount": len(devs),
                "scenariosCount": len(scens),
                "devices": devs,
                "scenarios": scens,
            })
            return
        if path == "/api/unihome/pull-config":
            cfg = load_config()
            devs, scens = refresh_snapshot(force=False)
            self._send_json(200, {
                "ok": True,
                "yandexToken": (cfg.get("yandexToken") or "").strip(),
                "tuyaSession": cfg.get("tuyaSession"),
                "devicesCount": len(devs),
                "scenariosCount": len(scens),
            })
            return
        self._send_json(404, {"ok": False, "error": "Not found"})

    def do_POST(self):
        if not self._check_auth():
            return
        path = _norm_path(self.path)
        length = int(self.headers.get("Content-Length") or "0")
        body_raw = self.rfile.read(length).decode("utf-8", errors="replace") if length > 0 else "{}"
        body = json.loads(body_raw) if body_raw.strip() else {}

        if path == "/api/unihome/sync-config":
            cfg = load_config()
            if body.get("yandexToken"):
                cfg["yandexToken"] = body["yandexToken"].strip()
            if body.get("tuyaSession"):
                cfg["tuyaSession"] = body["tuyaSession"]
            if "bridgeToken" in body:
                cfg["bridgeToken"] = (body.get("bridgeToken") or "").strip()
            if body.get("cachedDevices"):
                cfg["cachedDevices"] = body["cachedDevices"]
            if body.get("cachedScenarios"):
                cfg["cachedScenarios"] = body["cachedScenarios"]
            save_config(cfg)
            devs, scens = refresh_snapshot(force=True)
            self._send_json(200, {
                "ok": True,
                "message": f"Синхронизировано с Synology: {len(devs)} устр., {len(scens)} сцен.",
                "devicesCount": len(devs),
                "scenariosCount": len(scens),
            })
            return

        if path == "/api/unihome/command":
            try:
                ok, msg, cnt = execute_command(
                    action=body.get("action", "status"),
                    target=body.get("target", ""),
                    value=body.get("value"),
                    home_hint=body.get("home"),
                    uid=body.get("uid"),
                    channel_code=body.get("channelCode"),
                )
                self._send_json(200, {"ok": ok, "message": msg, "matchedCount": cnt})
            except Exception as e:
                self._send_json(200, {"ok": False, "message": f"Ошибка выполнения: {e}", "matchedCount": 0})
            return

        self._send_json(404, {"ok": False, "error": "Not found"})


if __name__ == "__main__":
    print(f"UniHome Synology Bridge listening on 0.0.0.0:{PORT} (cryptography={HAS_CRYPTO})")
    ThreadingHTTPServer(("0.0.0.0", PORT), BridgeHandler).serve_forever()
