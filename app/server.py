"""MARVEL AI HTTP server: API + static UI + SSE streaming."""
import json, os, threading
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from . import kb, rag, websearch
from .providers import get_provider, get_providers

STATIC = Path(__file__).parent / "static"
MAX_MSG = 4000
_chat_locks = {}
_chat_locks_guard = threading.Lock()
def _chat_lock(cid):
    with _chat_locks_guard:
        return _chat_locks.setdefault(cid, threading.Lock())

def now():
    return datetime.now(timezone.utc).isoformat()

class Handler(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def _json(self, obj, code=200):
        body = json.dumps(obj, ensure_ascii=False).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("X-Content-Type-Options", "nosniff")
        self.end_headers(); self.wfile.write(body)

    def _body(self):
        try:
            n = int(self.headers.get("Content-Length", 0))
        except (TypeError, ValueError):
            raise ValueError("invalid content length")
        if n < 0 or n > 100_000:
            raise ValueError("payload too large")
        data = json.loads(self.rfile.read(n) or b"{}")
        if not isinstance(data, dict):
            raise ValueError("json object required")
        return data

    def do_GET(self):
        path = self.path.split("?")[0]
        if path == "/api/health":
            return self._json({"ok": True, "provider": get_provider().name,
                               "providers": [p.name for p in get_providers()]})
        if path == "/api/stats":
            conn = kb.connect()
            rows = conn.execute("SELECT universe, kind, COUNT(*) c FROM records "
                        "WHERE kind != 'document' GROUP BY universe, kind").fetchall()
            conn.close()
            return self._json({"stats": [dict(r) for r in rows]})
        if path == "/api/chats":
            conn = kb.connect()
            rows = conn.execute("SELECT * FROM chats ORDER BY id DESC").fetchall()
            conn.close()
            return self._json({"chats": [dict(r) for r in rows]})
        if path.startswith("/api/chats/") and path.endswith("/messages"):
            try:
                cid = int(path.split("/")[3])
            except ValueError:
                return self._json({"error": "invalid chat id"}, 400)
            conn = kb.connect()
            if not conn.execute("SELECT 1 FROM chats WHERE id=?", (cid,)).fetchone():
                conn.close(); return self._json({"error": "chat not found"}, 404)
            rows = conn.execute("SELECT * FROM messages WHERE chat_id=? ORDER BY id", (cid,)).fetchall()
            conn.close()
            return self._json({"messages": [dict(r) for r in rows]})
        # static
        name = "index.html" if path == "/" else path.lstrip("/")
        f = (STATIC / name).resolve()
        if STATIC.resolve() in f.parents and f.is_file():
            ctype = {"html": "text/html", "css": "text/css", "js": "text/javascript"}.get(f.suffix[1:], "text/plain")
            body = f.read_bytes()
            self.send_response(200)
            self.send_header("Content-Type", f"{ctype}; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("X-Content-Type-Options", "nosniff")
            self.send_header("Cache-Control", "no-cache")
            self.end_headers(); self.wfile.write(body)
            return
        self._json({"error": "not found"}, 404)

    def do_DELETE(self):
        path = self.path.split("?")[0]
        if path.startswith("/api/chats/"):
            try:
                cid = int(path.split("/")[3])
            except (ValueError, IndexError):
                return self._json({"error": "invalid chat id"}, 400)
            lock = _chat_lock(cid)
            if not lock.acquire(blocking=False):
                return self._json({"error": "このチャットは生成中です"}, 409)
            try:
                conn = kb.connect()
                if not conn.execute("SELECT 1 FROM chats WHERE id=?", (cid,)).fetchone():
                    conn.close(); return self._json({"error": "chat not found"}, 404)
                conn.execute("DELETE FROM messages WHERE chat_id=?", (cid,))
                conn.execute("DELETE FROM chats WHERE id=?", (cid,))
                conn.commit(); conn.close()
                return self._json({"ok": True})
            finally:
                lock.release()
        self._json({"error": "not found"}, 404)

    def do_POST(self):
        try:
            data = self._body()
        except Exception as e:
            return self._json({"error": str(e)}, 400)
        if self.path == "/api/search":
            raw_q = data.get("query", "")
            q = raw_q[:MAX_MSG] if isinstance(raw_q, str) else ""
            if not q.strip():
                return self._json({"error": "query required"}, 400)
            universe = data.get("universe")
            if universe not in (None, "mcu", "fox-xmen", "defenders"):
                return self._json({"error": "invalid universe"}, 400)
            results = rag.search(q, universe)
            return self._json({"results": [
                {**{k: r[k] for k in ("id", "universe", "kind", "title",
                                      "classification", "source")},
                 "body": (r.get("body") or "")[:1200]} for r in results]})
        if self.path == "/api/chats":
            conn = kb.connect()
            raw_title = data.get("title", "新しいチャット")
            title = raw_title.strip()[:80] if isinstance(raw_title, str) and raw_title.strip() else "新しいチャット"
            cur = conn.execute("INSERT INTO chats(title, created_at) VALUES (?,?)",
                               (title, now()))
            conn.commit(); cid = cur.lastrowid; conn.close()
            return self._json({"id": cid})
        if self.path in ("/api/chat", "/api/chat/regenerate"):
            cid = data.get("chat_id")
            # 新規チャットは先にIDを確定させてからロックする。
            # 生成中に削除・二重送信が割り込んで孤児メッセージが残るのを防ぐ。
            if self.path == "/api/chat" and cid is None:
                raw_message = data.get("message", "")
                message = raw_message[:MAX_MSG].strip() if isinstance(raw_message, str) else ""
                if message:
                    conn = kb.connect()
                    cur = conn.execute("INSERT INTO chats(title, created_at) VALUES (?,?)",
                                       (message[:40], now()))
                    conn.commit(); cid = cur.lastrowid; conn.close()
                    data["chat_id"] = cid
            lock = _chat_lock(cid) if isinstance(cid, int) and not isinstance(cid, bool) else threading.Lock()
            if not lock.acquire(blocking=False):
                return self._json({"error": "このチャットは生成中です"}, 409)
            try:
                return self._chat(data, regenerate=self.path.endswith("regenerate"))
            finally:
                lock.release()
        self._json({"error": "not found"}, 404)

    def _chat(self, data, regenerate=False):
        replace_id = None
        conn = kb.connect()
        chat_id = data.get("chat_id")
        if chat_id is not None and (isinstance(chat_id, bool)
                or not isinstance(chat_id, int) or chat_id <= 0):
            conn.close(); return self._json({"error": "invalid chat id"}, 400)
        if regenerate:
            if not chat_id or not conn.execute(
                    "SELECT 1 FROM chats WHERE id=?", (chat_id,)).fetchone():
                conn.close(); return self._json({"error": "chat not found"}, 404)
            row = conn.execute("SELECT content FROM messages WHERE chat_id=? AND role='user' ORDER BY id DESC",
                               (chat_id,)).fetchone()
            if not row:
                conn.close(); return self._json({"error": "no user message"}, 400)
            message = row["content"]
            last_user = conn.execute(
                "SELECT MAX(id) AS mid FROM messages WHERE chat_id=? AND role='user'",
                (chat_id,)).fetchone()
            old = conn.execute(
                "SELECT MAX(id) AS mid FROM messages WHERE chat_id=? AND role='assistant' AND id>?",
                (chat_id, last_user["mid"] if last_user and last_user["mid"] else 0)).fetchone()
            replace_id = old["mid"] if old else None
        else:
            raw_message = data.get("message", "")
            message = raw_message[:MAX_MSG].strip() if isinstance(raw_message, str) else ""
            if not message:
                conn.close(); return self._json({"error": "message required"}, 400)
            if chat_id and not conn.execute(
                    "SELECT 1 FROM chats WHERE id=?", (chat_id,)).fetchone():
                conn.close(); return self._json({"error": "chat not found"}, 404)
            if not chat_id:
                cur = conn.execute("INSERT INTO chats(title, created_at) VALUES (?,?)", (message[:40], now()))
                chat_id = cur.lastrowid
            conn.execute("INSERT INTO messages(chat_id, role, content, sources, created_at) VALUES (?,?,?,?,?)",
                         (chat_id, "user", message, "[]", now()))
            conn.commit()
        history = [{"role": r["role"], "content": r["content"]} for r in
                   conn.execute("SELECT id, role, content FROM messages WHERE chat_id=? ORDER BY id", (chat_id,))
                   if r["id"] != replace_id][-30:]
        conn.close()

        search_q = message
        follow_up = any(w in message for w in ("それ", "その後", "彼の", "彼女の", "あれ", "もっと詳しく"))
        prev_user = [h["content"] for h in history[:-1] if h["role"] == "user"] if len(history) >= 2 else []
        if follow_up and prev_user:
            search_q = prev_user[-1] + " " + message
        results = rag.search(search_q)
        if not results and prev_user and len(message) <= 20:
            results = rag.search(prev_user[-1] + " " + message)
        context = rag.count_hint(message) + rag.build_context(results)
        sources = [{k: r[k] for k in ("id", "universe", "kind", "title", "classification", "source")}
                   for r in results]
        provider = get_provider()

        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream; charset=utf-8")
        self.send_header("Cache-Control", "no-cache")
        self.end_headers()
        client_gone = []
        def send(event, obj):
            try:
                self.wfile.write(f"event: {event}\ndata: {json.dumps(obj, ensure_ascii=False)}\n\n".encode())
                self.wfile.flush()
            except (BrokenPipeError, ConnectionResetError):
                client_gone.append(True)
                raise
        try:
            send("meta", {"chat_id": chat_id, "provider": provider.name, "sources": sources})
        except (BrokenPipeError, ConnectionResetError):
            return
        web_sources = []
        # 「調べて」単独は直前の質問を検索対象に引き継ぐ（provider fallbackと独立）
        web_q = websearch.effective_query(message, prev_user[-1] if prev_user else "")
        if web_q != message:
            results = rag.search(web_q) or results
        if websearch.needs_web_search(web_q, results):
            try:
                send("status", {"text": "検索中…"})
                def _gen(prompt, _p=provider):
                    if _p.name == "extractive":
                        return ""
                    return "".join(_p.stream("", [], prompt, "", []))
                web_ctx, web_sources = websearch.web_context_with_sources(web_q, results, _gen)
                context += web_ctx
                if web_sources:
                    send("web_sources", {"sources": web_sources})
            except (BrokenPipeError, ConnectionResetError):
                return
        answer = ""
        denial_words = ("載ってない", "載っていません", "情報がありません",
                        "情報を持っていません", "登録されていません",
                        "知識ベースでは確認できません", "データがありません",
                        "記録がありません")
        try:
            for chunk in provider.stream(rag.system_prompt(), history, message, context, results):
                if not isinstance(chunk, str) or not chunk:
                    continue
                answer += chunk
                send("token", {"text": chunk})
            if results and any(w in answer for w in denial_words) and not any(
                    w in answer for w in ("明示されてない", "明示されていない",
                                          "分かってない", "UNKNOWN", "未確定")):
                retry_ctx = context + "\n〈注意〉知識ベースに該当記録がある。「載ってない」と言わず、記録の内容で答えること。ただしUNKNOWNと書かれた事柄は断定しないこと。\n"
                answer2 = ""
                try:
                    for chunk in provider.stream(rag.system_prompt(), history, message, retry_ctx, results):
                        if isinstance(chunk, str) and chunk:
                            answer2 += chunk
                except Exception:
                    answer2 = ""  # リトライ失敗時は元の回答を保持
                if answer2.strip():
                    send("reset", {})
                    send("token", {"text": answer2})
                    answer = answer2
        except (BrokenPipeError, ConnectionResetError):
            return
        except Exception as e:
            try:
                send("error", {"error": f"AIプロバイダエラー: {e}"})
            except (BrokenPipeError, ConnectionResetError):
                return
            if answer.strip():
                answer = answer + "\n（途中でエラーになったため、ここまでの回答）"
        if answer.strip() and not client_gone and not answer.startswith("AI接続エラー"):
            conn = kb.connect()
            if replace_id:
                conn.execute("DELETE FROM messages WHERE id=?", (replace_id,))
            conn.execute("INSERT INTO messages(chat_id, role, content, sources, created_at) VALUES (?,?,?,?,?)",
                         (chat_id, "assistant", answer, json.dumps(web_sources if web_sources else sources, ensure_ascii=False), now()))
            conn.commit(); conn.close()
        try:
            send("done", {"chat_id": chat_id})
        except (BrokenPipeError, ConnectionResetError):
            pass

def main():
    print(kb.build_db())
    try:
        port = int(os.environ.get("PORT", "8765"))
    except (TypeError, ValueError):
        port = 8765
    if not (1 <= port <= 65535):
        port = 8765
    host = (os.environ.get("HOST", "127.0.0.1") or "127.0.0.1").strip() or "127.0.0.1"
    print(f"MARVEL AI: http://{host}:{port}  provider={get_provider().name}")
    ThreadingHTTPServer((host, port), Handler).serve_forever()

if __name__ == "__main__":
    main()
