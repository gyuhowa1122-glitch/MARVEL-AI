"""ネット検索（考察・未確定・KBにない質問のときだけ）。

キー不要の経路を複数使う: DuckDuckGo Lite（非公式・bot判定で失敗しうる）、
Marginalia公式API（publicキー・共有レート制限）、Wikipedia公式API（安定）。
検索ワードはAIに考えさせる（質問＋KBヒット名から1〜2個、検索時のみ追加1回）。
AI生成に失敗したらキーワード抽出方式にフォールバックする。質問文そのままは
検索しない。メモリ・履歴は入れない。結果は関連性フィルタを通し、無関係な
結果は捨てる（ソース表示もプロンプト投入もしない）。経路の優先順位は
DuckDuckGo Lite > Marginalia > Wikipedia（Wikipediaは考察に弱いので最後、
タイトルにキーワードを含むものだけ）。失敗時は空を返し従来通りの回答になる。
"""
import html as html_mod
import json
import os
import re
import urllib.parse
import urllib.request

# 検索するのは「分かっていないこと」と「考察系」だけ。通常の事実質問では
# 絶対に検索しないため、トリガーは明示的な語だけに絞る（意見/テーマ/意図/
# 変異体/年老いた等の日常語は入れない。UNKNOWN記録がヒットに混ざっただけでも
# 検索しない）。
THEORY_WORDS = ("考察", "深読み", "伏線", "予想して", "噂", "リーク",
                "都市伝説", "裏設定", "ネットでは", "ネットの意見",
                "どう思う", "どうなると思う", "今後の展開", "予想は",
                "一番強い", "最強", "どっちが強い", "どちらが強い", "強さランキング")
# ユーザーが明示的にネットで調べろと言ったら必ず検索する（表記ゆれ含む）
EXPLICIT_SEARCH_WORDS = ("調べて", "しらべて", "調べろ", "しらべろ",
                         "調べてほしい", "しらべてほしい", "検索して",
                         "検索しろ", "ググって", "ぐぐって",
                         "ネットで調べ", "ネットでしらべ", "ネット検索")
# 評価・ランキング等、KBにない数字系は聞かれたら検索対象
EXTERNAL_NUMBER_WORDS = ("評価", "ランキング", "興行収入", "レビュー",
                         "スコア", "満足度", "ロッテントマト", "ろってんとまと", "rotten tomatoes", "imdb",
                         "声優", "俳優", "キャスト", "監督は誰", "脚本",
                         "配信されて", "配信日", "レンタル", "上映時間",
                         "何分", "チケット", "円盤", "ブルーレイ", "グッズ",
                         "予告編", "主題歌", "どこで観れる", "続編はいつ",
                         "身長", "体重", "何歳", "年齢", "誕生日", "血液型", "趣味", "好物", "口癖",
                         "続編の公開", "発売日", "撮影地", "名言", "カメオ",
                         "ロケ地", "サントラ", "挿入歌", "制作費", "観客動員", "動員数", "吹替", "字幕版", "imax", "パンフレット", "ノベライズ", "フィギュア", "ポスター", "聖地巡礼", "前売り", "上映館")
UNCONFIRMED_WORDS = ("同一人物", "同じ人物なの", "本人なの", "別人なの",
                     "明言され", "明示され", "確定してる", "確定してない",
                     "分かってない", "わかってない", "正体は誰")


def effective_query(query, prev_user_text=""):
    """「調べて」単独の追従指示は、直前の質問を検索対象として引き継ぐ。

    これがないと「エイジ・オブ・ウルトロンの評価」→「調べて」で
    作品名も「評価」も消え、評価経路が発動せず結果ゼロになる。
    検索はプロバイダ/キーのfallbackとは独立に、ここで決めた対象で実行する。
    """
    if not isinstance(query, str) or not query.strip():
        return query
    q = query.strip()
    prev = prev_user_text.strip() if isinstance(prev_user_text, str) else ""
    if prev and len(q) <= 14 and any(w in q for w in EXPLICIT_SEARCH_WORDS) \
            and not any(w in q for w in EXTERNAL_NUMBER_WORDS):
        return prev + " " + q
    return query


def needs_web_search(query, results):
    """KBで分かることは検索しない。考察・未確定の明示・KBにないときだけ。

    - 考察系/未確定を明示した質問だけ検索する
    - UNKNOWN記録がヒットに混ざっただけでは検索しない（最上位ヒットが
      UNKNOWNのときだけ、その質問自体が未確定事項とみなす）
    - KBヒットなしは、短い相槌でない実質的な質問のときだけ検索する
    """
    if not isinstance(query, str) or not query.strip():
        return False
    if os.environ.get("WEB_SEARCH", "1") == "0":
        return False
    # 否定・作中時間の言い回しはトリガーにしない（「調べてない」「何分後」等）
    negated = ("調べてない", "しらべてない", "調べなくて", "しらべなくて",
               "検索しないで", "評価しないで", "考察しないで",
               "調べないで", "しらべないで", "ネットで調べない", "KBだけで", "知識ベースだけで",
               "評価はしないで", "考察はいらない", "身長は聞いてない", "体重は聞いてない", "年齢は聞いてない",
               "何分後", "何分前", "何分間")
    q = query
    for w in negated:
        q = q.replace(w, "")
    if q != query:
        query = q
        if not query.strip():
            return False
    if any(w in query.lower() for w in THEORY_WORDS + UNCONFIRMED_WORDS
               + EXPLICIT_SEARCH_WORDS + EXTERNAL_NUMBER_WORDS):
        return True
    if re.search(r"シーズン[0-9]+.*(ある|いつ|予定|やる|制作)", query):
        return True
    if not results:
        return len(query.strip()) >= 6
    top = results[0]
    return isinstance(top, dict) and top.get("classification") == "UNKNOWN"


def _strip_html(h):
    if not isinstance(h, str):
        return ""
    t = re.sub(r"<[^>]+>", " ", h)
    return re.sub(r"\s+", " ", html_mod.unescape(t)).strip()


def _http_text(url, post_body=None, ua="MARVEL-AI/6.97 (personal app)"):
    req = urllib.request.Request(url, data=post_body, headers={
        "User-Agent": ua, "Accept-Language": "ja,en;q=0.8",
        **({"Content-Type": "application/x-www-form-urlencoded"} if post_body else {}),
    })
    with urllib.request.urlopen(req, timeout=8) as resp:
        if resp.status >= 400:
            raise OSError(f"HTTP {resp.status}")
        return resp.read(600_000).decode("utf-8", "replace")


def parse_ddg_lite(page):
    """DuckDuckGo Lite HTML -> [(title, snippet, url)]"""
    if not isinstance(page, str):
        return []
    link_re = re.compile(
        r"(?s)<a[^>]+class=['\"][^'\"]*result-link[^'\"]*['\"][^>]*href=['\"]([^'\"]+)['\"][^>]*>(.*?)</a>")
    snip_re = re.compile(
        r"(?s)<td[^>]+class=['\"][^'\"]*result-snippet[^'\"]*['\"][^>]*>(.*?)</td>")
    links = list(link_re.finditer(page))
    out = []
    for i, lm in enumerate(links):
        url, title = lm.group(1), _strip_html(lm.group(2))
        if not title:
            continue
        seg_end = links[i + 1].start() if i + 1 < len(links) else len(page)
        sm = snip_re.search(page, lm.end(), seg_end)
        snippet = _strip_html(sm.group(1)) if sm else ""
        url = url.replace("&amp;", "&")
        m = re.search(r"uddg=([^&]+)", url)
        if m:
            url = urllib.parse.unquote(m.group(1))
        out.append((title, snippet, url))
    return out


_STOP = {"マーベル", "marvel", "考察", "ネタバレ", "明言", "正体", "予想",
         "伏線", "深読み", "噂", "リーク", "どう思う", "調べて", "しらべて",
         "ネット", "評価", "ランキング"}


def extract_keywords(query, results):
    """質問とKBヒット名から検索キーワードを抽出する（AI生成失敗時の予備）。"""
    q = query if isinstance(query, str) else ""
    kws = []

    def add(w):
        w = (w or "").strip(" ・/／:：()（）「」『』")
        if len(w) >= 3 and w.lower() not in _STOP and w not in kws:
            kws.append(w)

    for w in re.findall(r"[『「]([^』」]{3,30})[』」]", q):
        add(w)
    for w in re.findall(r"[ァ-ヶー][ァ-ヶー・]{2,}", q):
        add(w.strip("・"))
    for r in (results or [])[:6]:
        if not isinstance(r, dict) or r.get("kind") not in ("character", "work"):
            continue
        for part in re.split(r"[／/:：]", str(r.get("title", ""))):
            part = re.sub(r"（[^）]*）", "", part).strip()
            if part and (part in q or len(kws) < 3):
                add(part)
        if len(kws) >= 4:
            break
    return kws[:4]


def build_query(query, results):
    q = query if isinstance(query, str) else ""
    suffix = "考察"
    for w in ("評価", "ランキング", "声優", "興行収入", "売上", "レビュー"):
        if w in q:
            suffix = w
            break
    kws = extract_keywords(query, results)
    if kws:
        return " ".join(kws + [suffix])
    return (q.strip()[:40] + " " + suffix).strip()


def ai_query_prompt(query, results):
    names = []
    for r in (results or [])[:5]:
        if isinstance(r, dict) and r.get("title"):
            names.append(str(r["title"])[:40])
    return ("MARVEL作品についてネットで調べるための検索ワードを考えて（考察・未確定事項や、評価・ランキング等の数字）。\n"
            f"質問: {(query or '').strip()[:200]}\n"
            f"関連する名前: {' / '.join(names)}\n"
            "検索エンジンで関連記事が見つかる短いキーワード列を1〜2行だけ出力して。"
            "各行はスペース区切りで3〜5語、キャラ名・作品名と、質問に応じた語（考察・ネタバレ・評価・ランキング等）を含める。質問が「ネットでしらべて」等の短い指示だけなら、関連する名前から調べる対象を推測する。"
            "説明・番号・引用符はなし。質問文をそのまま書かない。")


def parse_ai_queries(text):
    out = []
    if not isinstance(text, str) or text.startswith("AI接続エラー"):
        return out
    for line in text.splitlines():
        line = re.sub(r"^\s*(?:[-*・]|\d+[.)、])\s*", "", line).strip(" 「」『』\"'")
        if 3 <= len(line) <= 60 and "。" not in line and "http" not in line \
                and line not in out:
            out.append(line)
        if len(out) >= 2:
            break
    return out


def _norm(t):
    return re.sub(r"[・\s／/:：・\-]", "", str(t or "")).lower()


def query_keywords(search_query):
    kws = []
    for tok in re.split(r"[\s　]+", search_query or ""):
        tok = tok.strip()
        if len(tok) >= 3 and tok.lower() not in _STOP and tok not in kws:
            kws.append(tok)
    return kws


def is_relevant(title, snippet, keywords, question="", title_only=False):
    """無関係な結果（声優ページ等）を落とす関連性フィルタ。"""
    if not keywords:
        return False
    if any(w in str(title) for w in ("声優", "俳優")) and \
            not any(w in (question or "") for w in ("声優", "俳優", "吹き替え", "キャスト")):
        return False
    nt, ns = _norm(title), _norm(snippet)
    title_hits = [k for k in keywords if _norm(k) in nt]
    if title_only:
        return bool(title_hits)
    if title_hits:
        return True
    snip_hits = [k for k in keywords if _norm(k) in ns]
    return len(snip_hits) >= 2 or any(len(k) >= 6 for k in snip_hits)



def rating_site(query):
    """評価サイト名の表記ゆれ（ひらがな含む）を正規名に寄せる。"""
    q = (query or "").lower()
    if any(w in q for w in ("ろってんとまと", "ロッテントマト", "ロッテン・トマト", "rotten tomatoes", "rottentomatoes")):
        return "Rotten Tomatoes"
    if any(w in q for w in ("imdb", "あいえむでぃーびー")):
        return "IMDb"
    if any(w in q for w in ("metacritic", "メタクリティック", "めたくりてぃっく")):
        return "Metacritic"
    return ""


def _work_titles(query, results):
    titles = []
    for r in (results or [])[:8]:
        if isinstance(r, dict) and r.get("kind") == "work" and r.get("title"):
            t = re.sub(r"（[^）]*）", "", str(r["title"])).strip()
            if t and t not in titles:
                titles.append(t)
    # 質問にそのまま含まれる作品名・短い作品名を優先（続編を誤って拾わない）
    titles.sort(key=lambda t: (0 if t.replace("／", "") in (query or "").replace("／", "")
                               or t.split("／")[-1] in (query or "") else 1, len(t)))
    if not titles:
        kws = [k for k in extract_keywords(query, results)
               if k not in ("ろってんとまと", "ロッテントマト")]
        if kws:
            titles.append(" ".join(kws[:2]))
    return titles[:2]


def deterministic_queries(query, results):
    """評価系はAI生成クエリ任せにせず、作品名+サイト名の確実なクエリを足す。"""
    site = rating_site(query)
    if not site and not any(w in (query or "") for w in ("評価", "スコア", "レビュー", "満足度")):
        return []
    out = []
    for t in _work_titles(query, results):
        q = (t.replace("／", " ") + " " + (site or "評価")).strip()
        if q not in out:
            out.append(q)
    return out


def _wiki_json(lang, params):
    url = f"https://{lang}.wikipedia.org/w/api.php?" + urllib.parse.urlencode(params)
    return json.loads(_http_text(url))


def _snippet_around(text, terms):
    if not text:
        return ""
    for term in terms:
        i = text.lower().find(term.lower())
        if i >= 0:
            seg = re.sub(r"\s+", " ", text[max(0, i - 60):i + 320]).strip()
            if "%" in seg or "/10" in seg or "/100" in seg:
                return seg
    return ""


def wikipedia_rating_items(query, results):
    """Wikipedia作品記事（ja→en言語間リンク）の本文から評価スコア箇所を取る。

    DDG Liteはbot判定、Marginaliaは400で落ちることがあるため、評価系では
    公式APIで確実に取れるこの経路を先に使う。スコア箇所が見つかった
    ときだけ返す（無関係な記事は返さない）。
    """
    site = rating_site(query)
    if not site and not any(w in (query or "") for w in ("評価", "スコア", "レビュー")):
        return []
    terms = [site] if site else ["Rotten Tomatoes", "Metacritic", "IMDb", "ロッテントマト"]
    items = []
    for title in _work_titles(query, results):
        try:
            data = _wiki_json("ja", {"action": "query", "list": "search",
                                     "format": "json", "srlimit": "5",
                                     "srsearch": title.replace("／", " ")})
            pages = [r.get("title", "") for r in
                     data.get("query", {}).get("search", []) if isinstance(r, dict)]
            parts = [_norm(x) for x in re.split(r"[／/\s]+", title) if len(x) >= 3]
            cands = [t for t in pages
                     if parts and all(x in _norm(t) for x in parts[-1:])]
            # 映画記事・完全一致・短いタイトル優先（キャラ記事や続編を拾わない）
            cands.sort(key=lambda t: (0 if "映画" in t else 1,
                                      0 if _norm(t) == _norm(title) else 1, len(t)))
            snip, page, url = "", "", ""
            for cand in cands[:3]:
                data = _wiki_json("ja", {"action": "query", "prop": "extracts|langlinks",
                                         "explaintext": "1", "lllang": "en",
                                         "format": "json", "titles": cand})
                pg = next(iter(data.get("query", {}).get("pages", {}).values()), {})
                snip = _snippet_around(pg.get("extract", ""), terms + ["ロッテントマト"])
                page = cand
                url = "https://ja.wikipedia.org/wiki/" + urllib.parse.quote(cand.replace(" ", "_"))
                en_title = ""
                for ll in pg.get("langlinks", []) or []:
                    if ll.get("lang") == "en":
                        en_title = ll.get("*", "")
                if en_title:
                    data = _wiki_json("en", {"action": "query", "prop": "extracts",
                                             "explaintext": "1", "format": "json",
                                             "titles": en_title})
                    epg = next(iter(data.get("query", {}).get("pages", {}).values()), {})
                    esnip = _snippet_around(epg.get("extract", ""), terms)
                    if esnip:
                        snip, page = esnip, en_title
                        url = "https://en.wikipedia.org/wiki/" + urllib.parse.quote(en_title.replace(" ", "_"))
                if snip:
                    break
            if snip:
                items.append((page, snip, url))
                break
        except Exception:
            continue
    return items


def search_web_items(query, results=None, ai_queries=None):
    """関連性フィルタを通った検索結果を [(title, snippet, url)] で返す。"""
    if not isinstance(query, str) or not query.strip():
        return []
    queries = [q for q in (ai_queries or []) if isinstance(q, str) and q.strip()][:2]
    for dq in deterministic_queries(query, results):
        if dq not in queries:
            queries.append(dq)
    if not queries:
        queries = [build_query(query, results)]
    found, seen = [], set()
    for title, snippet, url in wikipedia_rating_items(query, results):
        if url not in seen:
            seen.add(url)
            found.append((title, snippet, url))

    def add(items, keywords, title_only=False):
        for title, snippet, url in items:
            if title and url not in seen and len(found) < 6 and \
                    is_relevant(title, snippet, keywords, query, title_only):
                seen.add(url)
                found.append((title, snippet, url))

    for q in queries:
        if len(found) >= 2:
            break
        keywords = query_keywords(q) or extract_keywords(query, results)
        try:
            page = _http_text(
                "https://lite.duckduckgo.com/lite/",
                urllib.parse.urlencode({"q": q}).encode(),
                "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 "
                "(KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36")
            add(parse_ddg_lite(page), keywords)
        except Exception:
            pass
        if len(found) < 3:
            try:
                data = json.loads(_http_text(
                    "https://api2.marginalia-search.com/search?query="
                    + urllib.parse.quote(q) + "&count=5"))
                add([(_strip_html(r.get("title", "")),
                      _strip_html(r.get("description") or r.get("snippet") or ""),
                      r.get("url", ""))
                     for r in data.get("results", []) if isinstance(r, dict)],
                    keywords)
            except Exception:
                pass
        if not found:
            # Wikipediaは考察に弱く無関係結果が多いので最後の手段。
            # タイトルにキーワードを含むものだけ採用する。
            try:
                data = json.loads(_http_text(
                    "https://ja.wikipedia.org/w/api.php?action=query&list=search"
                    "&format=json&srlimit=5&srsearch=" + urllib.parse.quote(q)))
                add([(r.get("title", ""), _strip_html(r.get("snippet", "")),
                      "https://ja.wikipedia.org/wiki/"
                      + urllib.parse.quote(r.get("title", "").replace(" ", "_")))
                     for r in data.get("query", {}).get("search", [])
                     if isinstance(r, dict) and r.get("title")],
                    keywords, title_only=True)
            except Exception:
                pass
    return found


def format_found(found):
    lines = []
    for i, (title, snippet, url) in enumerate(found, 1):
        lines.append(f"[{i}] {title}")
        if snippet:
            lines.append(snippet[:300] + ("…" if len(snippet) > 300 else ""))
        if url:
            lines.append(url)
        lines.append("")
    return "\n".join(lines)


def search_web(query, results=None, ai_queries=None):
    return format_found(search_web_items(query, results, ai_queries))


def web_context(query, results, query_gen=None):
    return web_context_with_sources(query, results, query_gen)[0]


def web_context_with_sources(query, results, query_gen=None):
    """(プロンプト用ブロック, [{title,snippet,url}]) を返す。"""
    """検索が必要なときだけ検索し、プロンプト用ブロックを返す。

    query_gen: 質問とKBヒットから検索ワードをAI生成する関数（任意）。
    失敗したらキーワード抽出方式にフォールバックする。
    """
    if not needs_web_search(query, results):
        return "", []
    ai_queries = []
    if query_gen is not None:
        try:
            ai_queries = parse_ai_queries(query_gen(ai_query_prompt(query, results)))
        except Exception:
            ai_queries = []
    found = search_web_items(query, results, ai_queries)
    if not found:
        return ("〈ネット検索〉検索したが、関連する情報は見つからなかった。"
                "「検索したけど結果が取れなかった」と正直に伝え、数字を捏造しないこと。"
                "未確定な事柄は断定せず「明示されてないから分かってない」と答えること。\n", [])
    sources = [{"title": t, "snippet": sn[:300], "url": u}
               for t, sn, u in found if isinstance(u, str) and u.startswith(("http://", "https://"))]
    return ("〈ネット検索結果〉以下はネットの検索スニペットで、知識ベースの事実ではない。"
            "答えるときは知識ベースの事実と分けて、「ネットでは〜という意見・考察がある」"
            "みたいにネットの意見・考察として紹介すること。検索結果に書いてあるだけで"
            "事実として断定しない。知識ベースと矛盾したら知識ベースを優先する。"
            "出典URLは本文に出さない（回答の下のソース表示で見られる）。"
            "【数値必須】検索結果に評価の数値（%・/10・/100等）が含まれていたら、"
            "その数値を必ず答えに含めること。数値があるのに「出てこなかった」"
            "「分からない」と言うのは禁止。\n"
            + format_found(found) + "〈ネット検索結果終わり〉\n", sources)
