"""AI provider abstraction. Keys come from environment only.

Thinking level: THINKING_LEVEL env (low/medium/high, default high).
Fallback: every provider whose key is set is tried in order
(Groq -> OpenRouter -> Gemini -> OpenAI-compat -> extractive)."""
import json
import os
import urllib.error
import urllib.parse
import urllib.request

def _thinking_level():
    level = os.environ.get("THINKING_LEVEL", "high").strip().lower()
    return level if level in ("low", "medium", "high") else "high"

def _env(name, default=""):
    return (os.environ.get(name, default) or "").strip()

def _clean_history(history):
    if not isinstance(history, list):
        return []
    return [h for h in history if isinstance(h, dict)
            and isinstance(h.get("content"), str)]

class ExtractiveProvider:
    """No-API-key fallback: answers strictly from retrieved records."""
    name = "extractive"
    def stream(self, system, history, question, context, results):
        if not isinstance(results, list):
            results = []
        results = [r for r in results if isinstance(r, dict)
                   and r.get("title") and isinstance(r.get("body"), str)]
        if not results:
            yield "それは知識ベースにないな。AIプロバイダを設定してくれたら、そっちでも調べられるよ。"
            return
        parts = []
        for r in results[:5]:
            parts.append(f"{r['title']}\n{r['body'].strip()[:900]}")
        if len(results) > 5:
            parts.append(f"ほか{len(results) - 5}件の記録もあるよ。")
        parts.append("AIプロバイダを設定すると、雑談みたいに答えられるようになる。")
        yield "\n\n―\n\n".join(parts)

class GeminiProvider:
    name = "gemini"
    def __init__(self, key, model):
        self.key = key if isinstance(key, str) else ""
        self.model = model if isinstance(model, str) and model.strip() else "gemini-3.5-flash-lite"
    def stream(self, system, history, question, context, results):
        history = _clean_history(history)
        system = system if isinstance(system, str) else ""
        question = question if isinstance(question, str) else ""
        context = context if isinstance(context, str) else ""
        hist_items = history[:-1] if history and history[-1].get("role") == "user" \
            and history[-1].get("content") == question else history
        hist = "\n".join(
            f"{'相手' if h.get('role') == 'user' else '自分'}: {h.get('content', '')[:900]}"
            for h in hist_items[-6:])
        prompt = (f"{system}\n\n## 知識ベース\n{context}\n\n"
                  + (f"## これまでの会話\n{hist}\n\n" if hist else "")
                  + f"## 質問\n{question}")
        model = self.model.strip()
        if model.startswith("models/"):
            model = model[7:]
        url = ("https://generativelanguage.googleapis.com/v1beta/models/"
               + urllib.parse.quote(model, safe="") + ":streamGenerateContent?alt=sse")
        level = _thinking_level()
        budget = {"low": 1024, "medium": 8192}.get(level, 24576)
        tcfg = ({"thinkingBudget": budget} if "2.5" in model
                else {"thinkingLevel": level})
        payloads = [
            {"contents": [{"parts": [{"text": prompt}]}],
             "generationConfig": {"thinkingConfig": tcfg}},
            {"contents": [{"parts": [{"text": prompt}]}]},
        ]
        for attempt, payload in enumerate(payloads):
            body = json.dumps(payload).encode()
            req = urllib.request.Request(url, data=body, headers={
                "Content-Type": "application/json", "x-goog-api-key": self.key})
            try:
                resp_ctx = urllib.request.urlopen(req, timeout=120)
                break
            except urllib.error.HTTPError as e:
                if e.code == 400 and attempt == 0:
                    continue
                raise
        with resp_ctx as resp:
            for line in resp:
                line = line.decode("utf-8", "ignore").strip()
                if line.startswith("data:"):
                    try:
                        data = json.loads(line[5:])
                        if data.get("error"):
                            err = data["error"]
                            raise RuntimeError(err.get("message", str(err))
                                               if isinstance(err, dict) else str(err))
                        block = (data.get("promptFeedback") or {}).get("blockReason")
                        if block:
                            raise RuntimeError(f"安全フィルタでブロック: {block}")
                        for cand in data.get("candidates", []):
                            for part in cand.get("content", {}).get("parts", []):
                                if part.get("thought"):
                                    continue
                                if part.get("text"):
                                    yield part["text"]
                            fr = cand.get("finishReason")
                            if fr == "MAX_TOKENS":
                                yield "\n（長さ制限で途中で切れたかも）"
                            elif fr in ("SAFETY", "RECITATION"):
                                yield "\n（安全フィルタで途中で止まったかも）"
                    except json.JSONDecodeError:
                        continue

class OpenAICompatProvider:
    def __init__(self, key, model, base, name="openai-compat"):
        self.key = key if isinstance(key, str) else ""
        self.model = model if isinstance(model, str) else ""
        self.base = base.rstrip("/") if isinstance(base, str) else ""
        self.name = name if isinstance(name, str) and name else "openai-compat"
    def stream(self, system, history, question, context, results):
        history = _clean_history(history)
        system = system if isinstance(system, str) else ""
        question = question if isinstance(question, str) else ""
        context = context if isinstance(context, str) else ""
        messages = [{"role": "system", "content": system}]
        hist = history[:-1] if history and history[-1].get("role") == "user" \
            and history[-1].get("content") == question else history
        messages += [{"role": h["role"], "content": h["content"][:2000]}
                     for h in hist[-10:] if h.get("role") in ("user", "assistant")]
        messages.append({"role": "user", "content": f"## 知識ベース\n{context}\n\n## 質問\n{question}"})
        level = _thinking_level()
        payload = {"model": self.model, "messages": messages, "stream": True}
        if self.name == "openrouter":
            payload["reasoning"] = {"effort": level}
        elif self.name == "groq":
            payload["reasoning_effort"] = level
        plain = {k: v for k, v in payload.items()
                 if k not in ("reasoning", "reasoning_effort")}
        payloads = [payload] if plain == payload else [payload, plain]
        for attempt, pl in enumerate(payloads):
            body = json.dumps(pl).encode()
            req = urllib.request.Request(f"{self.base}/chat/completions", data=body, headers={
                "Content-Type": "application/json", "Authorization": f"Bearer {self.key}"})
            try:
                resp_ctx = urllib.request.urlopen(req, timeout=120)
                break
            except urllib.error.HTTPError as e:
                if e.code == 400 and attempt == 0 and len(payloads) > 1:
                    continue
                raise
        with resp_ctx as resp:
            for line in resp:
                line = line.decode("utf-8", "ignore").strip()
                if line.startswith("data:") and line != "data: [DONE]":
                    try:
                        data = json.loads(line[5:])
                    except json.JSONDecodeError:
                        continue
                    if isinstance(data, dict) and data.get("error"):
                        err = data["error"]
                        raise RuntimeError(err.get("message", str(err))
                                           if isinstance(err, dict) else str(err))
                    try:
                        choices = data.get("choices") or []
                        if not choices:
                            continue
                        delta_obj = choices[0].get("delta") or {}
                        delta = delta_obj.get("content")
                        if isinstance(delta, list):
                            delta = "".join(part.get("text", "") for part in delta
                                            if isinstance(part, dict))
                        if delta:
                            yield delta
                        finish = choices[0].get("finish_reason")
                        if finish == "length":
                            yield "\n（長さ制限で途中で切れたかも）"
                        elif finish in ("content_filter", "safety"):
                            yield "\n（安全フィルタで途中で止まったかも）"
                    except (KeyError, IndexError, AttributeError, TypeError):
                        continue

class FallbackProvider:
    """Try each provider; buffer the first chunk so a failure before any
    output cleanly falls through to the next provider."""
    name = "fallback"
    def __init__(self, providers):
        self.providers = providers if isinstance(providers, list) else []
    def stream(self, system, history, question, context, results):
        errors = []
        for prov in self.providers:
            yielded = False
            try:
                it = prov.stream(system, history, question, context, results)
                first = None
                for chunk in it:
                    if chunk:
                        first = chunk
                        break
                if first is None:
                    errors.append(f"{prov.name}: empty")
                    continue
                yielded = True
                yield first
                yield from it
                return
            except urllib.error.HTTPError as e:
                if yielded:
                    raise
                try:
                    detail = e.read().decode("utf-8", "ignore")[:300]
                except Exception:
                    detail = ""
                errors.append(f"{prov.name}: HTTP {e.code} {detail}".strip())
            except Exception as e:  # noqa: BLE001 - fall through to next provider
                if yielded:
                    raise
                errors.append(f"{prov.name}: {e}")
        raise RuntimeError("AI接続エラー: " + " / ".join(errors))

def get_providers():
    providers = []
    if _env("GROQ_API_KEY"):
        providers.append(OpenAICompatProvider(
            _env("GROQ_API_KEY"),
            _env("GROQ_MODEL", "openai/gpt-oss-120b"),
            "https://api.groq.com/openai/v1", name="groq"))
    if _env("OPENROUTER_API_KEY"):
        providers.append(OpenAICompatProvider(
            _env("OPENROUTER_API_KEY"),
            _env("OPENROUTER_MODEL", "openrouter/free"),
            "https://openrouter.ai/api/v1", name="openrouter"))
    if _env("GEMINI_API_KEY"):
        providers.append(GeminiProvider(_env("GEMINI_API_KEY"),
                              _env("GEMINI_MODEL", "gemini-3.5-flash-lite")))
    if _env("OPENAI_API_KEY"):
        providers.append(OpenAICompatProvider(_env("OPENAI_API_KEY"),
                                    _env("OPENAI_MODEL", "gpt-4o-mini"),
                                    _env("OPENAI_BASE_URL", "https://api.openai.com/v1")))
    return providers

def get_provider():
    providers = get_providers()
    if not providers:
        return ExtractiveProvider()
    if len(providers) == 1:
        return providers[0]
    return FallbackProvider(providers)
