"""Knowledge base loading, validation, and SQLite FTS indexing."""
import json, sqlite3, hashlib
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
KB_DIR = ROOT / "knowledge"
DB_PATH = ROOT / "data.db"
UNIVERSES = ("mcu", "fox-xmen", "defenders")
CLASSES = ("FACT", "EXTERNAL", "INFERENCE", "THEORY", "UNKNOWN")

SCHEMA = """
CREATE TABLE IF NOT EXISTS records(
  id TEXT PRIMARY KEY, universe TEXT NOT NULL, kind TEXT NOT NULL,
  title TEXT, body TEXT, classification TEXT, source TEXT,
  confidence REAL, updated_at TEXT, raw TEXT);
CREATE VIRTUAL TABLE IF NOT EXISTS records_fts USING fts5(
  id UNINDEXED, title, body, tokenize='unicode61');
CREATE TABLE IF NOT EXISTS chats(
  id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT, created_at TEXT);
CREATE TABLE IF NOT EXISTS messages(
  id INTEGER PRIMARY KEY AUTOINCREMENT, chat_id INTEGER, role TEXT,
  content TEXT, sources TEXT, created_at TEXT);
"""

SKIP_BODY_KEYS = {"classification", "source", "source_url", "confidence",
                  "updated_at", "from_id", "to_id", "from", "to",
                  "relation_type", "type", "universe",
                  "source_type", "note", "url", "kind"}
LABELS = {"content": "", "summary": "", "description": "", "related_works": "関連作品: ",
          "related_characters": "関連キャラ: ", "abilities": "能力: ",
          "aliases": "別名: ", "affiliations": "所属: ",
          "first_appearance": "初登場: ", "appearances": "登場作品: ",
          "origin": "出自: ", "equipment": "装備: ", "personality": "人物像: ",
          "motivation": "動機: ", "place": "場所: ", "in_universe_time": "作中時間: ",
          "cause": "原因: ", "result": "結果: ", "year": "公開年: ",
          "medium": "形式: ", "status": "状態: ", "notes": "備考: ",
          "organizations": "所属: ", "organization": "所属: ",
          "limitations": "限界・弱点: ", "timeline": "タイムライン: "}

def _confidence(v):
    if isinstance(v, bool):
        return 0.8
    if isinstance(v, (int, float)):
        f = float(v)
        if f != f or f in (float("inf"), float("-inf")):
            return 0.8
        return max(0.0, min(1.0, f))
    return {"high": 0.9, "medium": 0.7, "low": 0.4}.get(str(v).strip().lower(), 0.8)

def _resolve(text, names):
    if not isinstance(text, str):
        text = str(text or "")
    if not isinstance(names, dict):
        return text
    for rid, name in names.items():
        if rid in text:
            text = text.replace(rid, name)
    return text

def _records_from(obj, universe, kind, names=None):
    names = names if isinstance(names, dict) else {}
    if kind not in ("character", "organization", "item", "event",
                    "relationship", "work", "document"):
        kind = "document"
    if universe not in UNIVERSES:
        universe = "mcu"
    if isinstance(obj, list):
        items = obj
    elif isinstance(obj, dict):
        items = obj.get("records", obj.get(kind, []))
    else:
        items = []
    if isinstance(items, dict):
        items = list(items.values())
    if not isinstance(items, list):
        items = []
    out = []
    for it in items:
        if not isinstance(it, dict):
            continue
        rid = str(it.get("id") or hashlib.sha1(json.dumps(it, ensure_ascii=False, sort_keys=True).encode()).hexdigest()[:12])
        title = it.get("name") or it.get("title")
        if not title:
            # name/titleが無い記録はIDをタイトルにせず、本文の冒頭から作る
            head = str(it.get("content") or "").split("。")[0].split("（")[0].strip()
            title = head[:40] if head else rid
        if kind == "relationship":
            a = names.get(it.get("from_id"), it.get("from") or it.get("from_id") or "")
            b = names.get(it.get("to_id"), it.get("to") or it.get("to_id") or "")
            rel = it.get("relation_type") or it.get("type") or ""
            if a and b:
                title = f"{a} と {b}" + (f"：{rel}" if rel else "")
        body_parts = []
        content_text = str(it.get("content") or "")
        for k, v in it.items():
            if k in ("id", "name", "title") or k in SKIP_BODY_KEYS:
                continue
            # contentに既に書かれている項目の重複、自己参照だけの関連キャラ、
            # appearancesと同一の関連作品は、AIへ渡す本文から除く
            if k != "content" and isinstance(v, str) and len(v) >= 4 and v in content_text:
                continue
            if k == "abilities" and isinstance(v, str) and v.strip() in ("なし", "無し", "none"):
                continue
            if k == "related_characters" and isinstance(v, list) and \
                    [str(x) for x in v] == [rid]:
                continue
            if k == "related_works" and v == it.get("appearances"):
                continue
            if k == "related_works" and isinstance(v, list) and \
                    [str(x) for x in v] == [str(title)]:
                continue
            if k == "related_characters" and isinstance(v, list) and v and all(
                    names.get(str(x), str(x)) in str(title) for x in v):
                continue
            if k == "content" and isinstance(v, str) and \
                    _resolve(v.strip(), names) == str(title).strip():
                continue
            label = LABELS.get(k, f"{k}: ")
            if isinstance(v, (str, int, float)):
                if str(v):
                    body_parts.append(_resolve(f"{label}{v}", names))
            elif isinstance(v, list):
                vals = [names.get(str(x), str(x)) for x in v if not isinstance(x, dict)]
                if vals:
                    body_parts.append(_resolve(label + "、".join(vals), names))
        rec_kind = it.get("kind") if it.get("kind") in (
            "character", "organization", "item", "event",
            "relationship", "work", "document") else kind
        out.append({
            "id": rid, "universe": it.get("universe", universe), "kind": rec_kind,
            "title": str(title), "body": "\n".join(dict.fromkeys(body_parts)),
            "classification": it.get("classification", "FACT"),
            "source": it.get("source") if isinstance(it.get("source"), str) else json.dumps(it.get("source", ""), ensure_ascii=False),
            "confidence": _confidence(it.get("confidence", 0.8)),
            "updated_at": it.get("updated_at", "2026-12-17"),
            "raw": json.dumps(it, ensure_ascii=False)})
    return out

def load_records():
    records, errors = [], []
    names = {}
    for sub in ("entities/characters","entities/organizations","entities/items","events"):
     char_dir = KB_DIR / sub
     if char_dir.exists():
        for f in sorted(char_dir.glob("*.json")):
            try:
                obj = json.loads(f.read_text(encoding="utf-8"))
                items = obj if isinstance(obj, list) else obj.get("records", []) if isinstance(obj, dict) else []
                if isinstance(items, dict):
                    items = list(items.values())
                for it in items if isinstance(items, list) else []:
                    if isinstance(it, dict) and it.get("id") and (it.get("name") or it.get("title")):
                        names[str(it["id"])] = str(it.get("name") or it.get("title"))
            except Exception:
                pass
    patterns = [("entities/characters", "character"), ("entities/organizations", "organization"),
                ("entities/items", "item"), ("events", "event"), ("relationships", "relationship"),
                ("sources", "work")]
    for sub, kind in patterns:
        d = KB_DIR / sub
        if not d.exists():
            continue
        for f in sorted(d.glob("*.json")):
            universe = f.stem
            try:
                obj = json.loads(f.read_text(encoding="utf-8"))
            except Exception as e:
                errors.append(f"{f}: {e}")
                continue
            records.extend(_records_from(obj, universe, kind, names))
    # Markdown works docs as searchable records
    works = KB_DIR / "works"
    if works.exists():
        for md in sorted(works.rglob("*.md")):
            universe = md.parent.name
            if universe not in UNIVERSES:
                continue
            try:
                text = md.read_text(encoding="utf-8")
            except Exception as e:
                errors.append(f"{md}: {e}")
                continue
            records.append({"id": f"{universe}-doc-{md.stem}", "universe": universe,
                            "kind": "document", "title": f"{universe}/{md.stem}",
                            "body": text[:8000], "classification": "FACT",
                            "source": str(md.relative_to(ROOT)), "confidence": 0.8,
                            "updated_at": "2026-12-17", "raw": "{}"})
    return records, errors

def validate(records):
    issues, seen = [], {}
    if not isinstance(records, list):
        return ["records is not a list"]
    for r in records:
        if not isinstance(r, dict) or not r.get("id"):
            issues.append("invalid record")
            continue
        if r["id"] in seen:
            issues.append(f"duplicate id: {r['id']}")
        seen[r["id"]] = r
        if r["classification"] not in CLASSES:
            issues.append(f"{r['id']}: invalid classification {r['classification']}")
        if r["universe"] not in UNIVERSES:
            issues.append(f"{r['id']}: unknown universe {r['universe']}")
        if r["kind"] not in ("character", "organization", "item", "event",
                             "relationship", "work", "document"):
            issues.append(f"{r['id']}: unknown kind {r['kind']}")
        try:
            conf = float(r.get("confidence", 0.8))
        except (TypeError, ValueError):
            conf = -1
        if not (0.0 <= conf <= 1.0):
            issues.append(f"{r['id']}: confidence out of range {r.get('confidence')}")
        if not str(r.get("title") or "").strip():
            issues.append(f"{r['id']}: empty title")
        if r["kind"] != "document" and not str(r.get("body") or "").strip():
            issues.append(f"{r['id']}: empty body")
        if r["kind"] != "document" and not str(r.get("source") or "").strip():
            issues.append(f"{r['id']}: empty source")
    return issues

def _connect_raw():
    conn = sqlite3.connect(DB_PATH, timeout=10)
    conn.execute("PRAGMA journal_mode=WAL")
    conn.execute("PRAGMA busy_timeout=10000")
    return conn

def build_db():
    records, errors = load_records()
    issues = validate(records) + errors
    # 読み込みエラーや0件で既存DBを消さない（破損時にKBが空になる防止）
    if errors or not records:
        try:
            conn = _connect_raw()
            conn.executescript(SCHEMA)
            n = conn.execute("SELECT COUNT(*) FROM records").fetchone()[0]
            conn.close()
        except Exception:
            n = 0
        if n:
            return {"records": n, "issues": issues, "kept_existing": True}
    # 重複IDはFTSに二重登録しない（最後の1件だけ残す）
    deduped = {}
    for r in records:
        deduped[r["id"]] = r
    records = list(deduped.values())
    conn = _connect_raw()
    try:
        conn.executescript(SCHEMA)
        with conn:
            conn.execute("DELETE FROM records"); conn.execute("DELETE FROM records_fts")
            for r in records:
                conn.execute("INSERT OR REPLACE INTO records VALUES (?,?,?,?,?,?,?,?,?,?)",
                             (r["id"], r["universe"], r["kind"], r["title"], r["body"],
                              r["classification"], r["source"], r["confidence"], r["updated_at"], r["raw"]))
                conn.execute("INSERT INTO records_fts VALUES (?,?,?)", (r["id"], r["title"], r["body"]))
    finally:
        conn.close()
    return {"records": len(records), "issues": issues}

def connect():
    conn = _connect_raw()
    conn.row_factory = sqlite3.Row
    conn.executescript(SCHEMA)
    return conn

if __name__ == "__main__":
    print(json.dumps(build_db(), ensure_ascii=False, indent=2))
