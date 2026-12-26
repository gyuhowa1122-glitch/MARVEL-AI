import unittest
import sys, unittest
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
from app import kb, rag, providers, websearch

class TestKB(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.result = kb.build_db()

    def test_records_exist(self):
        self.assertGreater(self.result["records"], 50)

    def test_no_duplicate_ids(self):
        dups = [i for i in self.result["issues"] if "duplicate" in i]
        self.assertEqual(dups, [])

    def test_universes_present(self):
        conn = kb.connect()
        rows = {r[0] for r in conn.execute("SELECT DISTINCT universe FROM records")}
        conn.close()
        self.assertTrue({"mcu", "fox-xmen", "defenders"} <= rows)

    def test_search_finds_character(self):
        results = rag.search("ウルヴァリン")
        self.assertTrue(results)
        self.assertTrue(all(r["universe"] == "fox-xmen" for r in results))

    def test_universe_separation(self):
        results = rag.search("デアデビル キングピン")
        self.assertTrue(results)
        self.assertTrue(all(r["universe"] == "defenders" for r in results))

    def test_unknown_returns_empty_or_no_fabrication(self):
        results = rag.search("存在しない架空のヒーロー ズグズグ星人")
        # 検索結果があっても出典必須。空なら抽出型は不明と答える設計
        for r in results:
            self.assertTrue(r["source"] is not None)

    def test_classifications_valid(self):
        conn = kb.connect()
        rows = {r[0] for r in conn.execute("SELECT DISTINCT classification FROM records")}
        conn.close()
        self.assertTrue(rows <= set(kb.CLASSES))

    def test_relationship_titles_are_names(self):
        conn = kb.connect()
        rows = conn.execute("SELECT id,title,body FROM records WHERE kind='relationship'").fetchall()
        conn.close()
        self.assertTrue(rows)
        for r in rows:
            self.assertNotEqual(r["title"], r["id"])
            self.assertNotIn("from_id:", r["body"])

if __name__ == "__main__":
    unittest.main(verbosity=2)


class TestDoomsday(unittest.TestCase):
    def test_doomsday_records(self):
        records, errors = kb.load_records()
        self.assertEqual(errors, [])
        titles = [r["title"] for r in records]
        self.assertTrue(any("ドゥームズデイ" in x for x in titles))
        self.assertTrue(any("バトルワールド" in x for x in titles))
        self.assertTrue(any("ジェームズ・ロジャース" in x for x in titles))
    def test_no_empty_body(self):
        records, _ = kb.load_records()
        self.assertTrue(all(r["body"].strip() for r in records if r["kind"] != "document"))

    def test_no_raw_id_in_title_or_body(self):
        import re
        records, _ = kb.load_records()
        pat = re.compile(r"\b(mcu|def|fox)-[a-z]+-[a-z0-9-]+\b")
        bad = [r["id"] for r in records if r["kind"] != "document"
               and (pat.search(r["title"]) or pat.search(r["body"]))]
        self.assertEqual(bad, [])
    def test_classifications_valid(self):
        records, _ = kb.load_records()
        self.assertTrue(all(r["classification"] in kb.CLASSES for r in records))
    def test_sources_present(self):
        records, _ = kb.load_records()
        self.assertTrue(all(r["source"].strip() for r in records if r["kind"] != "document"))
    def test_universes_valid(self):
        records, _ = kb.load_records()
        self.assertTrue(all(r["universe"] in {"mcu", "fox-xmen", "defenders"} for r in records))
    def test_doomsday_work_record(self):
        records, _ = kb.load_records()
        works = [r for r in records if r["kind"] == "work" and "ドゥームズデイ" in r["title"]]
        self.assertTrue(works)


class _Fake:
    def __init__(self, name, chunks=None, fail=False):
        self.name, self.chunks, self.fail = name, chunks or [], fail
    def stream(self, *a):
        if self.fail:
            raise RuntimeError("boom")
        yield from self.chunks

class TestFallback(unittest.TestCase):
    def test_falls_through_to_next_provider(self):
        fb = providers.FallbackProvider([_Fake("a", fail=True), _Fake("b", ["ok"])])
        self.assertEqual(list(fb.stream("", [], "q", "", [])), ["ok"])
    def test_empty_response_falls_through(self):
        fb = providers.FallbackProvider([_Fake("a", []), _Fake("b", ["ok2"])])
        self.assertEqual(list(fb.stream("", [], "q", "", [])), ["ok2"])
    def test_all_fail_reports_errors(self):
        fb = providers.FallbackProvider([_Fake("a", fail=True)])
        with self.assertRaises(RuntimeError) as cm:
            list(fb.stream("", [], "q", "", []))
        self.assertIn("a: boom", str(cm.exception))

    def test_brand_new_day_no_dot_search(self):
        results = rag.search("ブランドニューデイのあらすじ")
        self.assertTrue(any("ブランド" in r["title"] for r in results))
    def test_particle_search(self):
        results = rag.search("ソーはどうなった")
        self.assertTrue(any("ソー" in r["title"] for r in results))
    def test_alias_search(self):
        results = rag.search("トニーについて")
        self.assertTrue(any("スターク" in r["title"] for r in results))
    def test_hiragana_search(self):
        results = rag.search("どぅーむずでい")
        self.assertTrue(any("ドゥームズデイ" in r["title"] for r in results))
    def test_english_alias_search(self):
        results = rag.search("lokiについて")
        self.assertTrue(any("ロキ" in r["title"] for r in results))
    def test_born_again_universe(self):
        self.assertIn("defenders", rag.detect_universes("ボーンアゲインのあらすじ"))
    def test_relationship_cap(self):
        results = rag.search("トニースターク")
        rel = [r for r in results if r["kind"] == "relationship"]
        self.assertLessEqual(len(rel), 2)
    def test_get_providers_no_keys(self):
        import os
        from unittest.mock import patch
        with patch.dict(os.environ, {}, clear=True):
            self.assertEqual(providers.get_providers(), [])
            self.assertEqual(providers.get_provider().name, "extractive")
    def test_latest_work_first(self):
        results = rag.search("最新作を教えて")
        self.assertTrue(results and results[0]["kind"] == "work")
    def test_no_documents_in_search(self):
        results = rag.search("シークレットウォーズは公開された？")
        self.assertTrue(all(r["kind"] != "document" for r in results))
    def test_season_work_title_match(self):
        results = rag.search("ロキ シーズン2")
        self.assertTrue(any(r["title"] == "ロキ シーズン2" for r in results[:3]))
    def test_confidence_normalized(self):
        from app import kb as kbmod
        self.assertEqual(kbmod._confidence("high"), 0.9)
        self.assertEqual(kbmod._confidence(0.95), 0.95)
    def test_validate_clean(self):
        from app import kb as kbmod
        records, errors = kbmod.load_records()
        self.assertEqual(errors, [])
        self.assertEqual(kbmod.validate(records), [])
    def test_nickname_search(self):
        results = rag.search("デップーについて")
        self.assertTrue(any("ウェイド" in r["title"] or "デッドプール" in r["title"]
                            for r in results))
    def test_search_regression_queries(self):
        cases = {
            "ドゥームズデイの結末": "ドゥームズデイ",
            "ブランドニューデイのあらすじ": "ブランド",
            "ボーンアゲインのあらすじ": "ボーン・アゲイン",
            "バトルワールドって何": "バトルワールド",
            "キングピンとデアデビルの関係": "フィスク",
        }
        for q, expect in cases.items():
            with self.subTest(q=q):
                results = rag.search(q)
                self.assertTrue(any(expect in r["title"] for r in results[:4]),
                                f"{q}: {[r['title'] for r in results[:4]]}")


class TestProviderRobustness(unittest.TestCase):
    def test_thinking_level_validation(self):
        import os
        from unittest.mock import patch
        with patch.dict(os.environ, {"THINKING_LEVEL": "bogus"}, clear=True):
            self.assertEqual(providers._thinking_level(), "high")
        with patch.dict(os.environ, {"THINKING_LEVEL": " Low "}, clear=True):
            self.assertEqual(providers._thinking_level(), "low")
    def test_env_values_stripped(self):
        import os
        from unittest.mock import patch
        with patch.dict(os.environ, {"GROQ_API_KEY": "  key  ", "GROQ_MODEL": "  m  "}, clear=True):
            ps = providers.get_providers()
            self.assertEqual(len(ps), 1)
            self.assertEqual(ps[0].key, "key")
            self.assertEqual(ps[0].model, "m")


class TestRagKbRobustness(unittest.TestCase):
    def test_universe_hint_no_false_positive(self):
        self.assertEqual(rag.detect_universes("エピソードについて"), [])
        self.assertNotIn("fox-xmen", rag.detect_universes("スー・ストームの能力"))
    def test_search_invalid_universe_and_limit(self):
        self.assertEqual(rag.search("トニー", universe="bogus"), [])
        self.assertLessEqual(len(rag.search("トニー", limit=1000)), 20)
    def test_confidence_clamped(self):
        self.assertEqual(kb._confidence(2), 1.0)
        self.assertEqual(kb._confidence(-1), 0.0)
        self.assertEqual(kb._confidence(True), 0.8)
        self.assertEqual(kb._confidence(float("nan")), 0.8)


class TestSearchProbes(unittest.TestCase):
    def test_born_again_dot_universe(self):
        self.assertIn("defenders", rag.detect_universes("ボーン・アゲインは何シーズン？"))
        results = rag.search("ボーン・アゲインは何シーズン？")
        self.assertTrue(results and results[0]["universe"] == "defenders")
    def test_matt_karen_relationship(self):
        results = rag.search("マットとカレンの関係")
        self.assertTrue(any("カレン" in r["title"] for r in results[:4]))
    def test_cap_son(self):
        results = rag.search("キャップの息子")
        self.assertTrue(any("ジェームズ" in r["title"] for r in results[:4]))
    def test_storm_ability_fox(self):
        results = rag.search("ストームの能力は？")
        self.assertTrue(any("オロロ" in r["title"] for r in results[:4]))
    def test_ironman_end_event(self):
        results = rag.search("アイアンマンの最期")
        self.assertTrue(results and results[0]["kind"] in ("event", "character"))

    def test_death_event_ranking(self):
        results = rag.search("ロキは死んだの？")
        self.assertTrue(results and "死" in results[0]["title"])
        results = rag.search("アイアンマンの最期")
        self.assertTrue(results and "誕生" not in results[0]["title"])
    def test_main_wanda_first(self):
        results = rag.search("ワンダは生きてる？")
        self.assertTrue(results and results[0]["title"].startswith("ワンダ"))
    def test_fisk_wife(self):
        results = rag.search("フィスクの妻は？")
        self.assertTrue(any("ヴァネッサ" in r["title"] for r in results[:3]))

    def test_non_work_source_notes_not_counted_as_works(self):
        records, _ = kb.load_records()
        works = [r for r in records if r["kind"] == "work"]
        self.assertEqual(len([r for r in works if r["universe"] == "fox-xmen"]), 13)
        self.assertFalse(any("カーンの今後" == r["title"] for r in works))
        self.assertFalse(any("公式タイムライン" in r["title"] for r in works))

    def test_work_counts_unreleased(self):
        counts = rag.work_counts()
        self.assertEqual(counts["fox-xmen"], (13, 0))
        self.assertEqual(counts["mcu"][1], 1)
        self.assertIn("未公開1件", rag.count_hint("MCU映画は何本？"))
        self.assertEqual(rag.count_hint("トニーは生きてる？"), "")

    def test_release_date_work_first(self):
        results = rag.search("ドゥームズデイはいつ公開？")
        self.assertTrue(results and results[0]["kind"] == "work")
    def test_kang_future_not_unrelated_death(self):
        results = rag.search("カーンはどうなった？")
        self.assertTrue(results and "カーン" in results[0]["title"])
    def test_what_is_org_item(self):
        self.assertTrue(rag.search("TVAって何？")[0]["kind"] in ("organization", "event"))
        self.assertEqual(rag.search("ムジョルニアって何？")[0]["kind"], "item")
    def test_season_count_hint(self):
        self.assertIn("件数情報", rag.count_hint("Defendersは何シーズン？"))

    def test_main_tony_first(self):
        results = rag.search("トニー")
        self.assertTrue(results and results[0]["title"] == "トニー・スターク")

    def test_duplicate_title_context_hint(self):
        results = rag.search("ウィルソン・フィスク")
        ctx = rag.build_context(results)
        if len([r["title"] for r in results]) != len({r["title"] for r in results}):
            self.assertIn("同名の記録", ctx)

    def test_context_hit_titles_and_date_prompt(self):
        results = rag.search("ブランドニューデイのあらすじ")
        ctx = rag.build_context(results)
        self.assertIn("ヒットしている", ctx)
        self.assertIn("今日は", rag.system_prompt())
        prompt = rag.system_prompt()
        self.assertIn("聞かれたことだけに答える", prompt)
        self.assertIn("先回りして足さない", prompt)
        self.assertIn("解説者", prompt)
        self.assertIn("捏造しない", prompt)
        self.assertIn("断定禁止", prompt)
        self.assertIn("明示されてないから、まだ分かってない", prompt)
        self.assertIn("ネットでは〜という意見・考察がある", prompt)
        self.assertIn("体験談風の感想は禁止", prompt)
        self.assertIn("まさかあんな展開になるとは", prompt)
        self.assertIn("知ったかぶり禁止", prompt)
        self.assertIn("感想は聞かれたときだけ", prompt)
        self.assertIn("一致する記録なし", rag.build_context([]))

    def test_steve_identity_unknown_in_kb(self):
        results = rag.search("エンドゲームの年老いたスティーブってドゥームズデイを経験したスティーブなの？")
        bodies = " ".join(r["body"] for r in results)
        self.assertIn("同一人物かは作中で明示されておらずUNKNOWN", bodies)

    def test_web_search_only_for_unknown_or_theory(self):
        fact = [{"title": "トニー・スターク", "classification": "FACT"}]
        unknown_low = fact + [{"title": "x", "classification": "UNKNOWN"}]
        # 通常の事実質問は検索しない（UNKNOWNが下位ヒットに混ざっても）
        for q in ("トニーの能力は？", "ミスティークの能力は？",
                  "ナイトクローラーとミスティークの親子関係は？",
                  "ドゥームズデイのあらすじ", "ソーはどうなった",
                  "変異体って何？", "この作品のテーマは？",
                  "年老いたスティーブは誰？", "短い"):
            self.assertFalse(websearch.needs_web_search(q, unknown_low), q)
        self.assertFalse(websearch.needs_web_search("何か", []))
        # 考察・未確定の明示、KBにない実質的な質問、最上位UNKNOWNは検索する
        self.assertTrue(websearch.needs_web_search("トニーの考察を聞かせて", fact))
        self.assertTrue(websearch.needs_web_search("伏線を深読みして", fact))
        self.assertTrue(websearch.needs_web_search(
            "年老いたスティーブとドゥームズデイのスティーブは同一人物なの？", fact))
        self.assertTrue(websearch.needs_web_search("明言されてるの？", fact))
        self.assertTrue(websearch.needs_web_search("知識ベースにない作品の話", []))
        self.assertTrue(websearch.needs_web_search(
            "これは？", [{"title": "x", "classification": "UNKNOWN"}] + fact))
        self.assertEqual(websearch.web_context("トニーの能力は？", unknown_low), "")
        # 明示的な検索指示（表記ゆれ）と評価等の数字系は必ず検索する
        for q in ("ネットでしらべて", "ネットで調べて", "しらべて",
                  "検索して", "ググって",
                  "アベンジャーズドゥームズデイの評価教えて",
                  "MCU映画のランキングは？", "興行収入はいくら？"):
            self.assertTrue(websearch.needs_web_search(q, fact), q)
        # 機能の有無を聞かれただけでは検索しない（プロンプトで正しく答える）
        self.assertFalse(websearch.needs_web_search("ネット使えるの？", fact))
        prompt = rag.system_prompt()
        self.assertIn("自分にはネット検索機能がある", prompt)
        self.assertIn("「ネット検索はできない」", prompt)
        java = (Path(__file__).resolve().parent.parent
                / "android/src/jp/muse/marvelai/MainActivity.java").read_text(encoding="utf-8")
        self.assertIn('"しらべて"', java)
        self.assertIn("自分にはネット検索機能がある", java)
        self.assertIn("tv.setAutoLinkMask(0)", java)

    def test_nightcrawler_mystique_distinction_in_kb(self):
        results = rag.search("ナイトクローラーとミスティークの親子関係は？")
        bodies = " ".join(r["body"] for r in results)
        self.assertIn("原作コミックではミスティークとアザゼルの息子", bodies)
        self.assertIn("FOX映画本編では親子関係は明言されておらず", bodies)
        prompt = rag.system_prompt()
        self.assertIn("書いてある事実は曖昧にせず", prompt)
        self.assertIn("「明言されてない」で終わらせず", prompt)
        java = (Path(__file__).resolve().parent.parent
                / "android/src/jp/muse/marvelai/MainActivity.java").read_text(encoding="utf-8")
        seg = java[java.index("boolean needsWebSearch"):java.index("String stripHtml")]
        self.assertIn('"考察"', seg)
        for broad in ('"意見"', '"テーマ"', '"変異体"', '"年老いた"', '"経験した"'):
            self.assertNotIn(broad, seg)
        self.assertIn('hits.get(0)', seg)

    def test_web_query_keywords_and_relevance(self):
        hits = [{"title": "レイヴン・ダークホルム / ミスティーク", "kind": "character",
                 "classification": "FACT"},
                {"title": "アベンジャーズ／ドゥームズデイ", "kind": "work",
                 "classification": "FACT"}]
        q = websearch.build_query("考察して", hits)
        self.assertIn("ミスティーク", q)
        self.assertIn("考察", q)
        self.assertNotIn("考察して", q)
        kws = websearch.query_keywords("ミスティーク ドゥームズデイ 復活 考察")
        # スクショの無関係ソース（声優Wikipedia）は落とす
        self.assertFalse(websearch.is_relevant(
            "田中理恵 (声優)", "Marvel's Wolverine（ジーン）", kws, "考察して"))
        self.assertFalse(websearch.is_relevant(
            "中村悠一", "エアガンをぶっぱなしてた", kws, "考察して"))
        self.assertFalse(websearch.is_relevant(
            "田中理恵 (声優)", "ミスティーク ドゥームズデイ", kws, "考察して"))
        # 関連する考察記事は通す。Wikipediaはタイトル一致のみ
        self.assertTrue(websearch.is_relevant(
            "ミスティークはなぜドゥームズデイに？考察", "復活の理由", kws, "考察して"))
        self.assertFalse(websearch.is_relevant(
            "声優一覧", "ミスティーク ドゥームズデイ", kws, "考察して", title_only=True))
        self.assertTrue(websearch.is_relevant(
            "ミスティーク", "変身能力", kws, "考察して", title_only=True))

    def test_ai_generated_search_queries(self):
        hits = [{"title": "ミスティーク", "kind": "character", "classification": "FACT"}]
        prompt = websearch.ai_query_prompt("考察して", hits)
        self.assertIn("ミスティーク", prompt)
        self.assertIn("検索ワード", prompt)
        self.assertEqual(
            websearch.parse_ai_queries("1. ミスティーク ドゥームズデイ 復活 考察\n"
                                       "- ダークフェニックス ミスティーク 生存 ネタバレ\n"
                                       "説明文です。これは長すぎる文章で検索ワードではありません。"),
            ["ミスティーク ドゥームズデイ 復活 考察",
             "ダークフェニックス ミスティーク 生存 ネタバレ"])
        self.assertEqual(websearch.parse_ai_queries(""), [])
        self.assertEqual(websearch.parse_ai_queries(None), [])

    def test_parse_ddg_lite(self):
        page = ("<a class='result-link' href='//duckduckgo.com/l/?uddg="
                "https%3A%2F%2Fexample.com%2Fa&amp;rut=x'>タイトル<b>1</b></a>"
                "<td class='result-snippet'>説明 &amp; テキスト</td>")
        out = websearch.parse_ddg_lite(page)
        self.assertEqual(out, [("タイトル 1", "説明 & テキスト", "https://example.com/a")])
        self.assertEqual(websearch.parse_ddg_lite("<html>anomaly</html>"), [])

    def test_android_source_tab_only_for_web_answers(self):
        java = (Path(__file__).resolve().parent.parent
                / "android/src/jp/muse/marvelai/MainActivity.java").read_text(encoding="utf-8")
        # 小さな折りたたみソースタブ、タップでブラウザ、履歴保存
        self.assertIn("▸ ソース（", java)
        self.assertIn("addSourceView(tv, answerSourcesRef[0])", java)
        self.assertIn('addSourceView(b, m.optJSONArray("sources"))', java)
        self.assertIn("Intent.ACTION_VIEW", java)
        self.assertIn("sanitizeSources", java)
        # 検索ワードはAI生成＋関連性フィルタ、Wikipediaはタイトル一致のみ
        self.assertIn("aiWebQueries", java)
        self.assertIn("relevantWebResult", java)
        self.assertIn("buildWebQuery", java)
        # ソースが無ければ表示しない
        self.assertIn("if(sources.length() == 0 || messages == null) return null;", java)

    def test_fallback_skips_empty_chunks(self):
        fb = providers.FallbackProvider([_Fake("a", ["", ""]), _Fake("b", ["", "ok3"])])
        self.assertEqual(list(fb.stream("", [], "q", "", [])), ["ok3"])

    def test_sequel_number_search(self):
        results = rag.search("アイアンマン2のあらすじ")
        self.assertTrue(results and results[0]["title"] == "アイアンマン2")
        results = rag.search("アイアンマン3のあらすじ")
        self.assertTrue(results and results[0]["title"] == "アイアンマン3")

    def test_sequel_alias_search(self):
        cases = {
            "アベンジャーズ2のあらすじ": "ウルトロン",
            "ソー3のあらすじ": "バトルロイヤル",
            "キャプテンアメリカ2のあらすじ": "ウィンター・ソルジャー",
            "ロキシーズン2の結末": "ロキ シーズン2",
            "デアデビルシーズン3のあらすじ": "デアデビル シーズン3",
        }
        for q, expect in cases.items():
            with self.subTest(q=q):
                results = rag.search(q)
                self.assertTrue(any(expect in r["title"] for r in results[:4]),
                                f"{q}: {[r['title'] for r in results[:4]]}")

    def test_more_sequel_aliases(self):
        cases = {
            "ソー4のあらすじ": "ラブ＆サンダー",
            "ガーディアンズ3のあらすじ": "VOLUME 3",
            "デッドプール2のあらすじ": "Deadpool 2",
        }
        for q, expect in cases.items():
            with self.subTest(q=q):
                results = rag.search(q)
                self.assertTrue(results and expect in results[0]["title"])

    def test_series_alias_search(self):
        results = rag.search("ファルコンアンドウィンターソルジャーの結末")
        self.assertTrue(results and "ファルコン＆ウィンター・ソルジャー" in results[0]["title"])
        results = rag.search("ロキシーズン1の結末")
        self.assertTrue(any(r["title"] == "ロキ" for r in results[:4]))

    def test_latest_and_next_work_search(self):
        results = rag.search("最新作は何？")
        self.assertTrue(results and "ドゥームズデイ" in results[0]["title"])
        results = rag.search("次の映画は何？")
        self.assertTrue(results and "シークレット・ウォーズ" in results[0]["title"])

    def test_family_relationship_search(self):
        results = rag.search("ヘラはソーの何？")
        self.assertTrue(any("ヘラ" in r["title"] for r in results[:4]),
                        [r["title"] for r in results[:4]])
        results = rag.search("ソーの姉は誰？")
        self.assertTrue(any(r["kind"] == "relationship" and "ヘラ" in r["title"]
                            for r in results[:4]),
                        [r["title"] for r in results[:4]])

    def test_organization_member_search(self):
        results = rag.search("X-MENのメンバーは？")
        self.assertTrue(any(r["kind"] == "organization" and "X-MEN" in r["title"]
                            for r in results[:4]),
                        [r["title"] for r in results[:4]])
        results = rag.search("S.H.I.E.L.D.って何？")
        self.assertTrue(results, "S.H.I.E.L.D. search empty")
        results = rag.search("ストームブレイカーって何？")
        self.assertTrue(results and "ストームブレーカー" in results[0]["title"])

    def test_sword_and_member_priority(self):
        results = rag.search("S.W.O.R.D.って何？")
        self.assertTrue(results and "S.W.O.R.D" in results[0]["title"])
        results = rag.search("ガーディアンズのメンバーは？")
        self.assertTrue(results and results[0]["kind"] == "organization")

    def test_actor_alias_search(self):
        results = rag.search("ロバートダウニーJrって誰？")
        self.assertTrue(any("トニー・スターク" in r["title"] for r in results[:4]),
                        [r["title"] for r in results[:4]])

    def test_ability_and_recommendation_search(self):
        results = rag.search("キャプテンマーベルの能力は？")
        self.assertTrue(results and results[0]["kind"] == "character",
                        [(r["kind"], r["title"]) for r in results[:3]])
        results = rag.search("おすすめの作品は？")
        self.assertTrue(results, "recommendation search empty")

    def test_alive_and_villain_search(self):
        results = rag.search("ロキは生きてる？")
        self.assertTrue(results, "alive search empty")
        results = rag.search("一番強いヴィランは誰？")
        self.assertTrue(results, "villain search empty")

    def test_real_name_search(self):
        results = rag.search("アイアンマンの本名は？")
        self.assertTrue(results and results[0]["kind"] == "character",
                        [(r["kind"], r["title"]) for r in results[:3]])

    def test_he_who_remains_search(self):
        results = rag.search("在り続ける者って誰？")
        self.assertTrue(results and "在り続ける者" in results[0]["title"],
                        [r["title"] for r in results[:3]])

    def test_god_emperor_search(self):
        results = rag.search("ゴッドエンペラーって何？")
        self.assertTrue(results and "ドゥーム" in results[0]["title"],
                        [r["title"] for r in results[:3]])

    def test_english_alias_search(self):
        cases = {
            "Iron Manって誰？": "トニー・スターク",
            "Spider-Manって誰？": "ピーター・パーカー",
            "Black Widowって誰？": "ナターシャ",
            "Professor Xって誰？": "チャールズ・エグゼビア",
        }
        for q, expect in cases.items():
            with self.subTest(q=q):
                results = rag.search(q)
                self.assertTrue(any(expect in r["title"] for r in results[:4]),
                                [r["title"] for r in results[:4]])

    def test_typo_alias_search(self):
        cases = {
            "アイアマンって誰？": "トニー・スターク",
            "スパイダマンって誰？": "ピーター・パーカー",
            "ドゥムズデイのあらすじ": "ドゥームズデイ",
        }
        for q, expect in cases.items():
            with self.subTest(q=q):
                results = rag.search(q)
                self.assertTrue(any(expect in r["title"] for r in results[:4]),
                                [r["title"] for r in results[:4]])

    def test_stone_alias_search(self):
        for q in ("マインドストーンって何？", "ソウルストーンって何？"):
            with self.subTest(q=q):
                results = rag.search(q)
                self.assertTrue(any("インフィニティ・ストーン" in r["title"]
                                    for r in results[:4]),
                                [r["title"] for r in results[:4]])

    def test_race_alias_search(self):
        results = rag.search("クリーって何？")
        self.assertTrue(results and results[0]["universe"] == "mcu",
                        [(r["universe"], r["title"]) for r in results[:3]])

    def test_yaminote_member_search(self):
        results = rag.search("ヤミノテのメンバーは？")
        self.assertTrue(results and "ヤミノテ" in results[0]["title"],
                        [r["title"] for r in results[:3]])

    def test_leader_search(self):
        for q in ("X-MENのリーダーは誰？", "ヤミノテのリーダーは誰？"):
            with self.subTest(q=q):
                results = rag.search(q)
                self.assertTrue(results, q)

    def test_nelson_murdock_search(self):
        results = rag.search("ネルソンアンドマードックって何？")
        self.assertTrue(results and "ネルソン＆マードック" in results[0]["title"],
                        [r["title"] for r in results[:3]])

    def test_versus_search(self):
        results = rag.search("トニーとスティーブどっちが強い？")
        titles = [r["title"] for r in results[:6]]
        self.assertTrue(any("トニー・スターク" in t for t in titles), titles)
        self.assertTrue(any("スティーブ・ロジャース" in t for t in titles), titles)

    def test_xmen_avengers_versus_search(self):
        results = rag.search("X-MENとアベンジャーズどっちが強い？")
        self.assertTrue(results, "versus search empty")

    def test_mixed_universe_search(self):
        results = rag.search("アベンジャーズとX-MENどっちが強い？")
        universes = {r["universe"] for r in results}
        self.assertIn("mcu", universes)
        self.assertIn("fox-xmen", universes)

    def test_kingpin_thanos_mixed_search(self):
        results = rag.search("キングピンとサノスどっちが強い？")
        universes = {r["universe"] for r in results}
        self.assertIn("defenders", universes)
        self.assertIn("mcu", universes)

    def test_magneto_doom_versus_search(self):
        results = rag.search("マグニートーとドゥームどっちが強い？")
        titles = [r["title"] for r in results]
        self.assertTrue(any("マグニートー" in t for t in titles), titles)
        self.assertTrue(any("ドゥーム" in t for t in titles), titles)

    def test_thor_loki_versus_search(self):
        results = rag.search("ソーとロキどっちが強い？")
        titles = [r["title"] for r in results]
        self.assertTrue(any("ソー・オーディンソン" in t for t in titles), titles)
        self.assertTrue(any("ロキ・ラウフェイソン" in t for t in titles), titles)

    def test_xmen_formation_search(self):
        results = rag.search("X-MENはいつ結成された？")
        self.assertTrue(results and "X-MEN" in results[0]["title"],
                        [r["title"] for r in results[:3]])

class TestLoop20261219Batch1(unittest.TestCase):
    def test_watch_order_search(self):
        for q in ("観る順番", "フェーズ5"):
            with self.subTest(q=q):
                results = rag.search(q)
                self.assertTrue(results, q)
                self.assertTrue(any(r["kind"] == "work" for r in results),
                                [r["title"] for r in results])

    def test_nightcrawler_parentage_top(self):
        for q in ("ミスティークの子供は誰", "ナイトクローラーの親は誰"):
            with self.subTest(q=q):
                results = rag.search(q)
                self.assertTrue(results and "ナイトクローラー" in results[0]["title"]
                                and "ミスティーク" in results[0]["title"],
                                [r["title"] for r in results[:3]])

    def test_external_info_web_trigger(self):
        from app.websearch import needs_web_search
        for q in ("声優は誰", "俳優は誰", "配信されてる？"):
            with self.subTest(q=q):
                self.assertTrue(needs_web_search(q, rag.search(q)), q)
        # 通常の事実質問では検索しない
        self.assertFalse(needs_web_search("アイアンマンの能力", rag.search("アイアンマンの能力")))

class TestLoop20261219Batch4(unittest.TestCase):
    def test_joined_title_search(self):
        cases = {
            "デッドプールウルヴァリン": "デッドプール＆ウルヴァリン",
            "ボーンアゲインシーズン1": "ボーン・アゲイン",
            "クアントマニア": "クアントマニア",
            "ワカンダフォーエバー": "ワカンダ・フォーエバー",
        }
        for q, expect in cases.items():
            with self.subTest(q=q):
                results = rag.search(q)
                self.assertTrue(results and expect in results[0]["title"],
                                [r["title"] for r in results[:3]])

    def test_xmen_count_search(self):
        for q in ("X-MEN映画何本", "X-MENの映画は何本ある？"):
            with self.subTest(q=q):
                results = rag.search(q)
                self.assertTrue(results and results[0]["kind"] == "work"
                                and results[0]["universe"] == "fox-xmen",
                                [(r["title"], r["kind"]) for r in results[:3]])

class TestLoop20261219LaterBatches(unittest.TestCase):
    def test_english_name_search(self):
        for q, expect in (("Tony Stark", "トニー・スターク"),
                          ("Matt Murdock", "マット・マードック"),
                          ("Jessica Jones", "ジェシカ・ジョーンズ")):
            with self.subTest(q=q):
                results = rag.search(q)
                self.assertTrue(results and expect in results[0]["title"],
                                [r["title"] for r in results[:3]])

    def test_alias_and_new_records(self):
        for q, expect in (("スコーピオン", "マック・ガーガン"),
                          ("モードック", "ダレン・クロス"),
                          ("メフィストは誰", "メフィスト"),
                          ("DODCって何", "DODC"),
                          ("サノスは死んだ？", "サノスの死"),
                          ("エセックス社って何", "エセックス社"),
                          ("キャプテン・アメリカの盾", "盾"),
                          ("レッドルームって何", "レッドルーム")):
            with self.subTest(q=q):
                results = rag.search(q)
                self.assertTrue(results and expect in results[0]["title"],
                                [r["title"] for r in results[:3]])

    def test_recommendation_and_strong(self):
        results = rag.search("おすすめ教えて")
        self.assertTrue(results and results[0]["kind"] == "work",
                        [(r["title"], r["kind"]) for r in results[:3]])
        results = rag.search("強い順に教えて")
        self.assertTrue(results and results[0]["kind"] == "character",
                        [(r["title"], r["kind"]) for r in results[:3]])
        # 教えての誤抽出ノイズが出ない
        self.assertEqual(rag.search("あらすじ教えて"), [])

class TestLoop20261219FinalBatches(unittest.TestCase):
    def test_web_trigger_additions(self):
        from app.websearch import needs_web_search
        for q in ("スティーブはどうなると思う？", "グッズはある？",
                  "予告編は公開された？", "主題歌は誰", "続編はいつ公開？"):
            with self.subTest(q=q):
                self.assertTrue(needs_web_search(q, rag.search(q)), q)
        self.assertFalse(needs_web_search("トニーの能力は？",
                                          rag.search("トニーの能力は？")))

    def test_variant_penalty_and_kanji_items(self):
        results = rag.search("スパイダーマンの身長は")
        self.assertTrue(results and results[0]["title"] == "ピーター・パーカー",
                        [r["title"] for r in results[:3]])
        for q, expect in (("虎のお守り", "虎のお守り"),
                          ("盾は誰のもの", "キャプテン・アメリカの盾")):
            with self.subTest(q=q):
                results = rag.search(q)
                self.assertTrue(results and expect in results[0]["title"],
                                [r["title"] for r in results[:3]])

class TestRelationRankingV72(unittest.TestCase):
    def top(self, q):
        r = rag.search(q)
        return r[0]["title"] if r else ""
    def test_matt_best_friend(self):
        self.assertIn("フォギー", self.top("マットの親友は誰"))
    def test_steve_best_friend(self):
        self.assertIn("バッキー", self.top("スティーブの親友"))
    def test_luke_wife(self):
        self.assertIn("リーヴァ", self.top("ルークの妻"))
    def test_loki_father(self):
        t = self.top("ロキの父親")
        self.assertTrue("ラウフェイ" in t or "オーディン" in t)
    def test_carol_best_friend(self):
        self.assertIn("マリア・ランボー", self.top("キャプテン・マーベルの親友"))
    def test_laura_mother_context(self):
        r = rag.search("ローラの母親は誰")
        self.assertTrue(any("ガブリエラ" in x["title"] for x in r[:3]))

class TestSearchBugsV73(unittest.TestCase):
    def top(self, q):
        r = rag.search(q)
        return r[0]["title"] if r else ""
    def test_daredevil_enemy(self):
        self.assertIn("フィスク", self.top("デアデビルの敵"))
    def test_next_mcu_movie(self):
        r = rag.search("次のMCU映画")
        self.assertTrue(any("シークレット・ウォーズ" in x["title"] for x in r[:3]))
    def test_phase6(self):
        self.assertIn("フェーズ6", self.top("フェーズ6"))
    def test_phase4(self):
        self.assertIn("フェーズ4", self.top("フェーズ4の作品"))
    def test_phase_records_exist(self):
        records, _ = kb.load_records()
        self.assertEqual(sum(1 for r in records if r["id"].startswith("mcu-src-phase-")), 6)

class TestWebBugsV75(unittest.TestCase):
    def test_parse_ai_queries_rejects_error_text(self):
        self.assertEqual(websearch.parse_ai_queries("AI接続エラー: groq: HTTP 429"), [])
    def test_fallback_all_fail_raises_not_yields(self):
        fb = providers.FallbackProvider([_Fake("a", fail=True), _Fake("b", [])])
        with self.assertRaises(RuntimeError):
            list(fb.stream("", [], "q", "", []))

class TestRelRankV713(unittest.TestCase):
    def test_cap_best_friend(self):
        self.assertIn("バッキー", rag.search("キャプテンアメリカの親友")[0]["title"])
    def test_antman_daughter(self):
        self.assertIn("キャシー", rag.search("アントマンの娘")[0]["title"])

class TestCountQueryV714(unittest.TestCase):
    def test_thor_count(self):
        titles = [x["title"] for x in rag.search("ソーは何作")[:3]]
        self.assertTrue(any("ソー" in t for t in titles))
        self.assertNotIn("アベンジャーズ", titles[0])

class TestFatherMotherV718(unittest.TestCase):
    def test_matt_father(self):
        self.assertIn("ジャック", rag.search("マットの父親")[0]["title"])
    def test_matt_mother(self):
        self.assertIn("マギー", rag.search("マットの母親")[0]["title"])

class TestNightLoopBatch34(unittest.TestCase):
    def test_negated_web_triggers(self):
        from app.websearch import needs_web_search
        fact = [{"classification": "FACT", "title": "x", "body": "y"}]
        for q in ("まだ調べてないけどトニーの能力は", "評価しないで教えて",
                  "爆発の何分後の話？", "考察しないで事実だけ"):
            with self.subTest(q=q):
                self.assertFalse(needs_web_search(q, fact), q)
        # 本物のトリガーは維持
        self.assertTrue(needs_web_search("ネットで調べて", fact))
        self.assertTrue(needs_web_search("上映時間は何分？", fact))

class TestNightLoopBatch36(unittest.TestCase):
    def test_aunt_and_daughter_ranking(self):
        cases = {"スパイダーマンの叔母": "メイ・パーカー",
                 "マグニートーの娘": "ニーナ"}
        for q, expect in cases.items():
            with self.subTest(q=q):
                results = rag.search(q)
                self.assertTrue(results and expect in results[0]["title"],
                                [r["title"] for r in results[:3]])

class TestNightLoopBatch37(unittest.TestCase):
    def test_watch_order_and_family(self):
        self.assertTrue(rag.search("X-MENの順番"))
        cases = {"パニッシャーの家族": "キャッスル",
                 "アイアンフィストの師匠": "レイ・カン"}
        for q, expect in cases.items():
            with self.subTest(q=q):
                results = rag.search(q)
                self.assertTrue(results and expect in results[0]["title"],
                                [r["title"] for r in results[:3]])

class TestNightLoopBatch39(unittest.TestCase):
    def test_death_query_character_first(self):
        cases = {"ワンダは死んだの": "ワンダ・マキシモフ",
                 "ナターシャの死": "ナターシャ・ロマノフ",
                 "ミスティークは死んだ": "ミスティーク"}
        for q, expect in cases.items():
            with self.subTest(q=q):
                results = rag.search(q)
                self.assertTrue(results and expect in results[0]["title"],
                                [r["title"] for r in results[:3]])

class TestNightLoopBatch40(unittest.TestCase):
    def test_alias_coverage(self):
        cases = {"avengersのメンバー": "アベンジャーズ",
                 "シーハルクの本名": "ジェニファー・ウォルターズ",
                 "ミズマーベルの本名": "カマラ・カーン"}
        for q, expect in cases.items():
            with self.subTest(q=q):
                results = rag.search(q)
                self.assertTrue(results and expect in results[0]["title"],
                                [r["title"] for r in results[:3]])

class TestNightLoopBatch41(unittest.TestCase):
    def test_kb_reference_integrity(self):
        import glob as _glob
        import json as _json
        root = Path(__file__).resolve().parent.parent / "knowledge"
        ents, ids = set(), []
        for f in _glob.glob(str(root / "entities/**/*.json"), recursive=True):
            for r in _json.load(open(f)):
                ents.add(r["id"]); ids.append(r["id"])
        for f in _glob.glob(str(root / "**/*.json"), recursive=True):
            for r in _json.load(open(f)):
                if "entities" not in f:
                    ids.append(r["id"])
                for c in r.get("related_characters") or []:
                    self.assertIn(c, ents, f"{r['id']} -> {c}")
                for k in ("from_id", "to_id"):
                    if r.get(k):
                        self.assertIn(r[k], ents, f"{r['id']}.{k}")
        self.assertEqual(len(ids), len(set(ids)), "duplicate ids")
        import re as _re
        raw_id = _re.compile(r"\b(mcu|fox|def)-(char|rel|event|src|org|item)-[a-z0-9-]+\b")
        for f in _glob.glob(str(root / "**/*.json"), recursive=True):
            for r in _json.load(open(f)):
                content = r.get("content") or ""
                self.assertIsNone(raw_id.search(content), r["id"])
                for w in ("TODO", "TBD", "（なし）", "別担当"):
                    self.assertNotIn(w, content, r["id"])

class TestNightLoopBatch44(unittest.TestCase):
    def test_named_variant_not_penalized(self):
        cases = {"フランクリンの能力": "フランクリン・リチャーズ",
                 "ワンダーマンの正体": "サイモン・ウィリアムズ",
                 "リードの能力": "リード・リチャーズ"}
        for q, expect in cases.items():
            with self.subTest(q=q):
                results = rag.search(q)
                self.assertTrue(results and expect in results[0]["title"],
                                [r["title"] for r in results[:3]])

class TestNightLoopBatch47(unittest.TestCase):
    def test_empty_search_queries(self):
        for q in ("一番新しいMCU映画", "MCU映画全部で何本", "一番人気のキャラ"):
            with self.subTest(q=q):
                self.assertTrue(rag.search(q), q)


class TestNightLoopBatch229(unittest.TestCase):
    def test_suffix_search_not_empty(self):
        for q in ("ブラックパンサーのロケ地", "デッドプール2の主題歌",
                  "アイアンマンのサントラ", "ソーの挿入歌"):
            with self.subTest(q=q):
                self.assertTrue(rag.search(q), q)
        results = rag.search("ブラックパンサーのロケ地")
        self.assertTrue(any("ブラック" in r["title"] or "ティ・チャラ" in r["title"]
                            for r in results[:3]))


class TestNightLoopBatch230(unittest.TestCase):
    def test_external_trigger_words(self):
        from app import websearch
        fact = [{"title": "x", "classification": "FACT"}]
        for q in ("ブラックパンサーのロケ地は", "アイアンマンのサントラは",
                  "制作費はいくら", "吹替は誰", "IMAXで観れる"):
            with self.subTest(q=q):
                self.assertTrue(websearch.needs_web_search(q, fact))
        self.assertFalse(websearch.needs_web_search("トニーの能力は？", fact))

class TestNightLoopBatch231(unittest.TestCase):
    def test_wanda_parents(self):
        for q, expect in (("ワンダの父", "オレグ"), ("ワンダの母", "イリーナ")):
            with self.subTest(q=q):
                results = rag.search(q)
                self.assertTrue(results and expect in results[0]["title"],
                                [r["title"] for r in results[:3]])

class TestNightLoopBatch232(unittest.TestCase):
    def test_alias_spellings(self):
        cases = {"ハイドラ": "ヒドラ", "モドック": "ダレン",
                 "パープルマン": "ケヴィン", "ドミノ": "ニーナ"}
        for q, expect in cases.items():
            with self.subTest(q=q):
                results = rag.search(q)
                self.assertTrue(results and expect in results[0]["title"],
                                [r["title"] for r in results[:3]])

class TestNightLoopBatch233(unittest.TestCase):
    def test_barton_kids(self):
        for q in ("クーパーバートン", "ナサニエルバートン"):
            with self.subTest(q=q):
                results = rag.search(q)
                self.assertTrue(results and "バートン" in results[0]["title"])

class TestNightLoopBatch234(unittest.TestCase):
    def test_place_records(self):
        for q in ("ターロー", "ヴォーミア", "ビフロスト"):
            with self.subTest(q=q):
                results = rag.search(q)
                self.assertTrue(results and q[:3] in results[0]["title"].replace("・", ""))

class TestNightLoopBatch235(unittest.TestCase):
    def test_org_and_char_additions(self):
        for q, expect in (("エイム", "A.I.M"), ("ヘラクレス", "ヘラクレス"),
                          ("ストレンジの妹", "ドナ")):
            with self.subTest(q=q):
                results = rag.search(q)
                self.assertTrue(results and expect in results[0]["title"])

class TestNightLoopBatch236(unittest.TestCase):
    def test_fox_additions(self):
        for q, expect in (("ローガンの父親", "トーマス"), ("抑制首輪", "首輪")):
            with self.subTest(q=q):
                results = rag.search(q)
                self.assertTrue(results and expect in results[0]["title"])

class TestNightLoopBatch237(unittest.TestCase):
    def test_defenders_additions(self):
        for q, expect in (("クレアの母親", "ソレダード"),
                          ("パニッシャーのベスト", "ベスト"),
                          ("カレンの弟", "ケヴィン")):
            with self.subTest(q=q):
                results = rag.search(q)
                self.assertTrue(results and expect in results[0]["title"],
                                [r["title"] for r in results[:3]])

class TestNightLoopBatch238(unittest.TestCase):
    def test_wilson_nephews(self):
        results = rag.search("サムの甥")
        self.assertTrue(results and "甥" in results[0]["title"],
                        [r["title"] for r in results[:3]])

class TestNightLoopBatch239(unittest.TestCase):
    def test_family_relations_added(self):
        for q, expect in (("真理子の祖父", "一郎"), ("ジェシカの弟", "フィリップ"),
                          ("ルークの父", "ジェームズ")):
            with self.subTest(q=q):
                results = rag.search(q)
                self.assertTrue(results and expect in results[0]["title"],
                                [r["title"] for r in results[:3]])

class TestNightLoopBatch240(unittest.TestCase):
    def test_suit_items(self):
        for q in ("マーク3", "マーク85", "レッドウィング"):
            with self.subTest(q=q):
                results = rag.search(q)
                self.assertTrue(results and q in results[0]["title"])

class TestNightLoopBatch241(unittest.TestCase):
    def test_hope_universe_guard(self):
        results = rag.search("ケーブルとホープの関係")
        self.assertTrue(results and "ケーブル" in results[0]["title"]
                        and "ホープ" in results[0]["title"])

class TestNightLoopBatch242(unittest.TestCase):
    def test_goose_cat(self):
        results = rag.search("キャプテンマーベルの猫")
        self.assertTrue(results and "グース" in results[0]["title"])

class TestNightLoopBatch243(unittest.TestCase):
    def test_wolverine_daughter(self):
        results = rag.search("ウルヴァリンの娘")
        self.assertTrue(results and "ローラ" in results[0]["title"],
                        [r["title"] for r in results[:3]])

class TestNightLoopBatch244(unittest.TestCase):
    def test_winter_soldier_identity(self):
        results = rag.search("ウィンターソルジャーの正体")
        self.assertTrue(results and "バッキー" in results[0]["title"])

class TestNightLoopBatch245(unittest.TestCase):
    def test_english_concat_aliases(self):
        for q, expect in (("elektra", "エレクトラ"), ("gamora", "ガモーラ"),
                          ("starlord", "クイル"), ("vision", "ヴィジョン")):
            with self.subTest(q=q):
                results = rag.search(q)
                self.assertTrue(results and expect in results[0]["title"])

class TestNightLoopBatch246(unittest.TestCase):
    def test_everett_ross(self):
        results = rag.search("エヴァレットロス")
        self.assertTrue(results and "ロス" in results[0]["title"])

class TestNightLoopBatch247(unittest.TestCase):
    def test_va_spelling_variants(self):
        for q, expect in (("ビジョン", "ヴィジョン"), ("バイブラニウム", "ヴィブラニウム")):
            with self.subTest(q=q):
                results = rag.search(q)
                self.assertTrue(results and expect in results[0]["title"])

class TestNightLoopBatch248(unittest.TestCase):
    def test_iron_spider(self):
        results = rag.search("アイアンスパイダー")
        self.assertTrue(results and "スパイダー" in results[0]["title"])

class TestNightLoopBatch249(unittest.TestCase):
    def test_madripoor(self):
        results = rag.search("マドリプール")
        self.assertTrue(results and "マドリプール" in results[0]["title"])

class TestNightLoopBatch250(unittest.TestCase):
    def test_shield_sword_orgs(self):
        for q, expect in (("シールド", "S.H.I.E.L.D"), ("ソード", "S.W.O.R.D")):
            with self.subTest(q=q):
                results = rag.search(q)
                self.assertTrue(results and expect in results[0]["title"])

class TestNightLoopBatch251(unittest.TestCase):
    def test_hela_father(self):
        results = rag.search("ヘラの父")
        self.assertTrue(results and "ヘラ" in results[0]["title"]
                        and "オーディン" in results[0]["title"])

class TestNightLoopBatch252(unittest.TestCase):
    def test_ex_wife(self):
        results = rag.search("スコットの元妻")
        self.assertTrue(results and "マギー" in results[0]["title"],
                        [r["title"] for r in results[:3]])

class TestNightLoopBatch253(unittest.TestCase):
    def test_cousin_and_maria(self):
        for q, expect in (("マリアの娘", "モニカ"), ("ブルースのいとこ", "ジェニファー")):
            with self.subTest(q=q):
                results = rag.search(q)
                self.assertTrue(results and expect in results[0]["title"],
                                [r["title"] for r in results[:3]])

class TestNightLoopBatch254(unittest.TestCase):
    def test_peggy_husband(self):
        results = rag.search("ペギーの夫")
        self.assertTrue(results and "スティーブ" in results[0]["title"],
                        [r["title"] for r in results[:3]])

class TestNightLoopBatch255(unittest.TestCase):
    def test_fisk_mother_and_dex(self):
        for q, expect in (("フィスクの母", "マーレーン"), ("デックス", "ポインデクスター")):
            with self.subTest(q=q):
                results = rag.search(q)
                self.assertTrue(results and expect in results[0]["title"],
                                [r["title"] for r in results[:3]])

class TestNightLoopBatch256(unittest.TestCase):
    def test_jean_husband_not_mcu_variant(self):
        results = rag.search("ジーンの夫")
        self.assertTrue(results and "MCU版" not in results[0]["title"],
                        [r["title"] for r in results[:3]])

class TestNightLoopBatch257(unittest.TestCase):
    def test_spouse_lover_synonym(self):
        results = rag.search("ジーンの夫")
        self.assertTrue(results and "スコット" in results[0]["title"])

class TestNightLoopBatch258(unittest.TestCase):
    def test_killian_spelling(self):
        results = rag.search("アルドリッチキリアン")
        self.assertTrue(results and "キリアン" in results[0]["title"])

class TestNightLoopBatch259(unittest.TestCase):
    def test_kaecilius(self):
        results = rag.search("カエシリウス")
        self.assertTrue(results and "ケイシリアス" in results[0]["title"])

class TestNightLoopBatch260(unittest.TestCase):
    def test_michelle(self):
        results = rag.search("ミシェル")
        self.assertTrue(results and "ジョーンズ" in results[0]["title"])

class TestNightLoopBatch261(unittest.TestCase):
    def test_tony_daughter(self):
        results = rag.search("トニーの娘")
        self.assertTrue(results and "モーガン" in results[0]["title"],
                        [r["title"] for r in results[:3]])

class TestNightLoopBatch262(unittest.TestCase):
    def test_gamora_relation_type(self):
        results = rag.search("サノスの娘")
        self.assertTrue(results and "娘" in results[0]["title"])

class TestNightLoopBatch263(unittest.TestCase):
    def test_love_relation_type(self):
        results = rag.search("ゴアの娘")
        self.assertTrue(results and "ラヴ" in results[0]["title"])

class TestNightLoopBatch264(unittest.TestCase):
    def test_ramonda_spelling(self):
        results = rag.search("ラモンダ")
        self.assertTrue(results and "ラムンダ" in results[0]["title"])

class TestNightLoopBatch265(unittest.TestCase):
    def test_ying_li_spelling(self):
        results = rag.search("インリー")
        self.assertTrue(results and "リー" in results[0]["title"])

class TestNightLoopBatch266(unittest.TestCase):
    def test_bruno(self):
        results = rag.search("ブルーノ")
        self.assertTrue(results and "カレリ" in results[0]["title"])

class TestNightLoopBatch267(unittest.TestCase):
    def test_steven_grant_spelling(self):
        results = rag.search("スティーブングラント")
        self.assertTrue(results and "グラント" in results[0]["title"])

class TestNightLoopBatch268(unittest.TestCase):
    def test_frank(self):
        results = rag.search("フランク")
        self.assertTrue(results and results[0]["title"] == "フランク・キャッスル",
                        [r["title"] for r in results[:3]])

class TestNightLoopBatch269(unittest.TestCase):
    def test_charles_not_variant(self):
        results = rag.search("チャールズ")
        self.assertTrue(results and "アース" not in results[0]["title"],
                        [r["title"] for r in results[:3]])

class TestNightLoopBatch270(unittest.TestCase):
    def test_yukio_deadpool(self):
        results = rag.search("ユキオ")
        self.assertTrue(results and "ユキオ" in results[0]["title"])

class TestNightLoopBatch271(unittest.TestCase):
    def test_rumlow_zemo(self):
        for q, expect in (("ラムロー", "ラムロウ"), ("ジモ", "ジモ")):
            with self.subTest(q=q):
                results = rag.search(q)
                self.assertTrue(results and expect in results[0]["title"])

class TestNightLoopBatch272(unittest.TestCase):
    def test_howard(self):
        results = rag.search("ハワード")
        self.assertTrue(results and "スターク" in results[0]["title"])

class TestNightLoopBatch273(unittest.TestCase):
    def test_sue(self):
        results = rag.search("スー")
        self.assertTrue(results and "スー・ストーム" in results[0]["title"])

class TestNightLoopBatch274(unittest.TestCase):
    def test_red_hulk(self):
        results = rag.search("レッドハルク")
        self.assertTrue(results and "ロス" in results[0]["title"])

class TestNightLoopBatch275(unittest.TestCase):
    def test_antonia(self):
        results = rag.search("アントニア")
        self.assertTrue(results and "ドレイコフ" in results[0]["title"])

class TestNightLoopBatch276(unittest.TestCase):
    def test_wolverine_solo_titles(self):
        for q in ("ウルヴァリンゼロ", "ウルヴァリンサムライ"):
            with self.subTest(q=q):
                self.assertTrue(rag.search(q))

class TestNightLoopBatch277(unittest.TestCase):
    def test_logan_not_variant(self):
        results = rag.search("ローガン")
        self.assertTrue(results and "別宇宙" not in results[0]["title"])

class TestNightLoopBatch278(unittest.TestCase):
    def test_strength_ranking_web_trigger(self):
        from app import websearch
        self.assertTrue(websearch.needs_web_search(
            "ソーとハルクどっちが強い", rag.search("ソーとハルクどっちが強い")))
        self.assertFalse(websearch.needs_web_search(
            "トニーの父は誰", rag.search("トニーの父は誰")))

class TestNightLoopBatch279(unittest.TestCase):
    def test_magneto_helmet(self):
        results = rag.search("マグニートーのヘルメット")
        self.assertTrue(results and "ヘルメット" in results[0]["title"])

class TestNightLoopBatch280(unittest.TestCase):
    def test_aether(self):
        results = rag.search("エーテル")
        self.assertTrue(results and "ストーン" in results[0]["title"])

class TestNightLoopBatch281(unittest.TestCase):
    def test_nine_realms(self):
        results = rag.search("九界")
        self.assertTrue(results and "九界" in results[0]["title"])

class TestNightLoopBatch282(unittest.TestCase):
    def test_matt_friend(self):
        results = rag.search("マットの友達")
        self.assertTrue(results and "フォギー" in results[0]["title"])

class TestNightLoopBatch283(unittest.TestCase):
    def test_peter_family(self):
        results = rag.search("ピーターの家族")
        self.assertTrue(results and "パーカー" in results[0]["title"],
                        [r["title"] for r in results[:3]])

class TestNightLoopBatch284(unittest.TestCase):
    def test_bruce_natasha(self):
        results = rag.search("ハルクとナターシャの関係")
        self.assertTrue(any("ナターシャ" in r["title"] for r in results[:3]))

class TestNightLoopBatch285(unittest.TestCase):
    def test_luke_first_appearance(self):
        results = rag.search("ルークの初登場")
        self.assertTrue(results and "ケイジ" in results[0]["title"])

class TestNightLoopBatch286(unittest.TestCase):
    def test_saber_not_sabretooth(self):
        self.assertEqual(rag.search("セイバー")[0]["title"], "S.A.B.E.R.")
        self.assertIn("セイバートゥース", rag.search("セイバートゥース")[0]["title"])

class TestNightLoopBatch287(unittest.TestCase):
    def test_psylocke_first_appearance(self):
        self.assertIn("サイロック", rag.search("サイロックの初登場")[0]["title"])

class TestNightLoopBatch288(unittest.TestCase):
    def test_defenders_aliases(self):
        self.assertIn("ジェームズ", rag.search("ウェズリーの初登場")[0]["title"])
        self.assertIn("ケヴィン", rag.search("キルグレイヴ")[0]["title"])
        self.assertIn("ポインデクスター", rag.search("ブルズアイ")[0]["title"])

class TestNightLoopBatch289(unittest.TestCase):
    def test_numbered_sequel_titles(self):
        self.assertIn("シビル", rag.search("キャプテンアメリカ3")[0]["title"])
        self.assertIn("ドゥームズデイ", rag.search("アベンジャーズ5")[0]["title"])
        self.assertIn("ブランド", rag.search("スパイダーマン4")[0]["title"])
        self.assertEqual(rag.search("ガーディアンズ1")[0]["title"], "ガーディアンズ・オブ・ギャラクシー")

class TestNightLoopBatch290(unittest.TestCase):
    def test_fox_numbered_titles(self):
        self.assertIn("X2", rag.search("Xメン2")[0]["title"])
        self.assertIn("Last Stand", rag.search("Xメン3")[0]["title"])
        self.assertIn("The Wolverine", rag.search("ウルヴァリン2")[0]["title"])
        self.assertIn("Logan", rag.search("ウルヴァリン3")[0]["title"])
        self.assertEqual(rag.search("デッドプール1")[0]["title"], "Deadpool (2016)")
        self.assertEqual(rag.search("デッドプール2")[0]["title"], "Deadpool 2 (2018)")

class TestNightLoopBatch291(unittest.TestCase):
    def test_thor_wife_not_soren(self):
        self.assertNotIn("ソーレン", rag.search("ソーの妻")[0]["title"])
        self.assertIn("ソーレン", rag.search("タロスの妻")[0]["title"])
        self.assertIn("リード", rag.search("スーの夫")[0]["title"])

class TestNightLoopBatch292(unittest.TestCase):
    def test_father_direction(self):
        self.assertNotIn("ライラ", rag.search("クリントの父")[0]["title"])
        self.assertNotIn("キャシー", rag.search("スコットの父")[0]["title"])
        self.assertNotIn("ジュニア", rag.search("フランクの父")[0]["title"])
        self.assertIn("ハワード", rag.search("トニーの父")[0]["title"])

class TestNightLoopBatch293(unittest.TestCase):
    def test_son_direction(self):
        self.assertNotIn("トーマス", rag.search("ローガンの息子")[0]["title"])
        self.assertIn("ローラ", rag.search("ローガンの娘")[0]["title"])

class TestNightLoopBatch294(unittest.TestCase):
    def test_possessive_items(self):
        self.assertIn("盾", rag.search("キャプテンアメリカの盾")[0]["title"])
        self.assertIn("ストームブレーカー", rag.search("ソーの斧")[0]["title"])

class TestNightLoopBatch295(unittest.TestCase):
    def test_death_question_other_person(self):
        self.assertIn("ピーター・パーカー", rag.search("ピーターは死んだ")[0]["title"])
        self.assertNotIn("妻子", rag.search("ドゥームは死んだ")[0]["title"])
        self.assertIn("トニーの死", rag.search("トニーは死んだ")[0]["title"])

class TestNightLoopBatch296(unittest.TestCase):
    def test_ally_not_enemy(self):
        self.assertNotIn("敵対", rag.search("ワンダの味方")[0]["title"])
        self.assertNotIn("追及者", rag.search("スパイダーマンの味方")[0]["title"])

class TestNightLoopBatch297(unittest.TestCase):
    def test_dimensions(self):
        self.assertIn("ミラー", rag.search("ミラーディメンション")[0]["title"])
        self.assertIn("ダーク", rag.search("ダークディメンション")[0]["title"])
        self.assertIn("アストラル", rag.search("アストラル体")[0]["title"])

class TestNightLoopBatch298(unittest.TestCase):
    def test_ta_lo_alias(self):
        self.assertIn("ター・ロー", rag.search("タロー")[0]["title"])

class TestNightLoopBatch299(unittest.TestCase):
    def test_jean_boyfriend(self):
        self.assertIn("スコット", rag.search("ジーンの彼氏")[0]["title"])

class TestNightLoopBatch300(unittest.TestCase):
    def test_alias_variants(self):
        self.assertIn("シンプソン", rag.search("ヌーク")[0]["title"])
        self.assertIn("ダヴォス", rag.search("スティールサーペント")[0]["title"])
        self.assertIn("バッキー", rag.search("ホワイトウルフ")[0]["title"])
        self.assertIn("インフィニティ", rag.search("オーブ")[0]["title"])

class TestNightLoopBatch301(unittest.TestCase):
    def test_android_relation_resort_words(self):
        src = open("android/src/jp/muse/marvelai/MainActivity.java", encoding="utf-8").read()
        for w in ("父", "母", "兄", "姉", "弟", "妹", "子供", "家族"):
            self.assertIn(f'rawQ.contains("{w}")', src)

class TestNightLoopBatch302(unittest.TestCase):
    def test_dotted_name(self):
        self.assertIn("スティーブ", rag.search("キャプテン・アメリカ")[0]["title"])
        self.assertIn("ベン・グリム", rag.search("ベン・グリム")[0]["title"])

class TestNightLoopBatch303(unittest.TestCase):
    def test_kate_yelena_relation(self):
        self.assertIn("エレーナ", rag.search("ケイトとエレーナの関係")[0]["title"])
        self.assertIn("養父娘", rag.search("マヤの養父")[0]["title"])

class TestNightLoopBatch304(unittest.TestCase):
    def test_kb_browser_exact_title(self):
        for q in ("X-MENについて教えて", "バルチャーとの対決について教えて",
                  "ター・ローについて教えて"):
            self.assertTrue(rag.search(q), q)
            self.assertEqual(rag.search(q)[0]["title"], q.replace("について教えて", ""))

class TestNightLoopBatch305(unittest.TestCase):
    def test_both_names_relation(self):
        self.assertIn("ペギー・カーター：", rag.search("スティーブとペギーの関係")[0]["title"])
        self.assertIn("ジーン", rag.search("ウルヴァリンとジーンの関係")[0]["title"])
        self.assertIn("クリント", rag.search("ケイトとクリントの関係")[0]["title"])
        self.assertNotIn("クラシック", rag.search("ロキとシルヴィの関係")[0]["title"])

class TestNightLoopBatch306(unittest.TestCase):
    def test_mark50_and_aliases(self):
        self.assertIn("マーク50", rag.search("マーク50")[0]["title"])
        self.assertIn("ダーク", rag.search("暗黒次元とは")[0]["title"])
        self.assertIn("アンシェント", rag.search("ソーサースプリームとは")[0]["title"])

class TestNightLoopBatch307(unittest.TestCase):
    def test_english_concat_aliases(self):
        self.assertIn("ピエトロ", rag.search("quicksilver")[0]["title"])
        self.assertIn("バッキー", rag.search("wintersoldier")[0]["title"])
        self.assertIn("ローディ", rag.search("warmachine")[0]["title"])

class TestNightLoopBatch308(unittest.TestCase):
    def test_english_fullname_aliases(self):
        self.assertIn("ストレンジ", rag.search("stephenstrange")[0]["title"])
        self.assertIn("ティ・チャラ", rag.search("tchalla")[0]["title"])
        self.assertIn("サム", rag.search("samwilson")[0]["title"])

class TestNightLoopBatch309(unittest.TestCase):
    def test_drax_hiragana(self):
        self.assertIn("ドラックス", rag.search("どらくす")[0]["title"])

class TestNightLoopBatch310(unittest.TestCase):
    def test_trailing_duplicate_typo(self):
        self.assertIn("ローガン", rag.search("ローガンン")[0]["title"])
        self.assertIn("サノス", rag.search("サノスス")[0]["title"])

class TestNightLoopBatch311(unittest.TestCase):
    def test_recommendation_suffix(self):
        self.assertTrue(rag.search("デアデビルおすすめ"))
        self.assertTrue(rag.search("ウルヴァリンおすすめ"))

class TestNightLoopBatch312(unittest.TestCase):
    def test_alive_question(self):
        self.assertIn("ロキ", rag.search("ロキは生きてる")[0]["title"])

class TestNightLoopBatch313(unittest.TestCase):
    def test_work_villain(self):
        self.assertIn("エンドゲーム", rag.search("エンドゲームのヴィラン")[0]["title"])
        self.assertIn("ホームカミング", rag.search("ホームカミングのヴィラン")[0]["title"])

class TestNightLoopBatch314(unittest.TestCase):
    def test_adjective_suffix(self):
        self.assertIn("トニー", rag.search("トニーかっこいい")[0]["title"])
        self.assertIn("ワンダ", rag.search("ワンダかわいい")[0]["title"])

class TestNightLoopBatch315(unittest.TestCase):
    def test_popularity_specific(self):
        self.assertIn("ブルース", rag.search("ブルース人気")[0]["title"])

class TestNightLoopBatch316(unittest.TestCase):
    def test_ranking_specific(self):
        self.assertIn("トニー", rag.search("トニーランキング")[0]["title"])

class TestNightLoopBatch317(unittest.TestCase):
    def test_strongest_specific(self):
        self.assertIn("トニー", rag.search("トニー一番強い")[0]["title"])
        self.assertIn("ジーン", rag.search("ミュータントで一番強いのは")[0]["title"])

class TestNightLoopBatch318(unittest.TestCase):
    def test_strongest_short_name(self):
        self.assertIn("ソー", rag.search("ソー最強")[0]["title"])

class TestNightLoopBatch319(unittest.TestCase):
    def test_first_specific(self):
        self.assertNotEqual("アイアンマン", rag.search("ソーの一番最初の映画")[0]["title"])
        self.assertTrue(rag.search("Xメンの一番最初の映画"))
        self.assertEqual("アイアンマン", rag.search("一番最初の映画は")[0]["title"])

class TestNightLoopBatch320(unittest.TestCase):
    def test_recommend_specific(self):
        self.assertIn("X-Men", rag.search("Xメンおすすめ")[0]["title"])
        self.assertTrue(rag.search("おすすめの映画"))

class TestNightLoopBatch321(unittest.TestCase):
    def test_latest_next_specific(self):
        self.assertIn("X-Men", rag.search("Xメンの最新映画")[0]["title"])
        self.assertIn("ドゥームズデイ", rag.search("最新の映画")[0]["title"])
        self.assertTrue(rag.search("来年のソー映画"))

class TestNightLoopBatch322(unittest.TestCase):
    def test_year_drama_specific(self):
        self.assertIn("ロキ", rag.search("ロキの来年のドラマ")[0]["title"])
        self.assertTrue(rag.search("来年のドラマ"))

class TestNightLoopBatch323(unittest.TestCase):
    def test_concept_records(self):
        self.assertEqual("量子領域", rag.search("量子領域")[0]["title"])
        self.assertEqual("神聖時間軸", rag.search("神聖時間軸")[0]["title"])
        self.assertTrue(rag.search("アベンジャーズイニシアティブ"))

class TestNightLoopBatch324(unittest.TestCase):
    def test_place_records(self):
        self.assertEqual("ウェストビュー", rag.search("ウェストビュー")[0]["title"])
        self.assertEqual("コンタークシア", rag.search("コンタークシア")[0]["title"])

class TestNightLoopBatch325(unittest.TestCase):
    def test_earth_records(self):
        self.assertEqual("アース838", rag.search("アース838")[0]["title"])
        self.assertEqual("フラーケン", rag.search("フラーケン")[0]["title"])

class TestNightLoopBatch326(unittest.TestCase):
    def test_defenders_places(self):
        self.assertEqual("メトロゼネラル病院", rag.search("メトロゼネラル病院")[0]["title"])
        self.assertEqual("シャオラオ", rag.search("シャオラオ")[0]["title"])

class TestNightLoopBatch327(unittest.TestCase):
    def test_fox_places(self):
        self.assertEqual("アルカリ湖", rag.search("アルカリ湖")[0]["title"])
        self.assertTrue(rag.search("タイムスライド"))

class TestNightLoopBatch328(unittest.TestCase):
    def test_loki_items(self):
        self.assertEqual("テンパッド", rag.search("テンパッド")[0]["title"])
        self.assertIn("セプター", rag.search("セプター")[0]["title"])

class TestNightLoopBatch329(unittest.TestCase):
    def test_echo_fisk(self):
        self.assertIn("フィスク", rag.search("エコーのフィスクは？")[0]["title"])

class TestNightLoopBatch330(unittest.TestCase):
    def test_matt_mcu_frame(self):
        titles=[x["title"] for x in rag.search("シーハルクのマットは？")]
        self.assertTrue(any("マット・マードック" in t for t in titles))

class TestNightLoopBatch331(unittest.TestCase):
    def test_mcu_work_universe_hint(self):
        self.assertIn("mcu", rag.detect_universes("ブランドニューデイのパニッシャーは？"))
        self.assertIn("mcu", rag.detect_universes("ホークアイのキングピンは？"))

class TestNightLoopBatch332(unittest.TestCase):
    def test_season_existence_web(self):
        from app import websearch
        self.assertTrue(websearch.needs_web_search("デアデビルシーズン4はある？", rag.search("デアデビルシーズン4はある？")))

class TestNightLoopBatch333(unittest.TestCase):
    def test_deadpool_corps(self):
        self.assertEqual("キッドプール", rag.search("キッドプール")[0]["title"])
        self.assertEqual("アンカー・ビーイング", rag.search("アンカービーイング")[0]["title"])

class TestNightLoopBatch334(unittest.TestCase):
    def test_ambiguous_first_name_warning(self):
        self.assertIn("同じ名前のキャラ", rag.build_context(rag.search("スコット")))

class TestNightLoopBatch335(unittest.TestCase):
    def test_first_xmen(self):
        self.assertEqual("X-Men (2000)", rag.search("最初のXメン映画は？")[0]["title"])

class TestNightLoopBatch336(unittest.TestCase):
    def test_kamar_taj(self):
        self.assertEqual("カマー・タージ", rag.search("カマータジ")[0]["title"])
        self.assertEqual("サンクトゥム", rag.search("サンクトゥム")[0]["title"])

class TestNightLoopBatch337(unittest.TestCase):
    def test_kandahar(self):
        self.assertEqual("カンダハール", rag.search("カンダハール")[0]["title"])

class TestNightLoopBatch338(unittest.TestCase):
    def test_rand_midtown(self):
        self.assertEqual("ランド・エンタープライズ", rag.search("ランドエンタープライズ")[0]["title"])
        self.assertEqual("ミッドタウン高校", rag.search("ミッドタウン高校")[0]["title"])

class TestNightLoopBatch339(unittest.TestCase):
    def test_ships(self):
        self.assertEqual("コモドール", rag.search("コモドール")[0]["title"])
        self.assertEqual("ダーク・アスター", rag.search("ダークアスター")[0]["title"])

class TestNightLoopBatch340(unittest.TestCase):
    def test_sanctuary2(self):
        self.assertEqual("サンクチュアリII", rag.search("サンクチュアリ2")[0]["title"])

class TestNightLoopBatch341(unittest.TestCase):
    def test_bifrost_tenrings(self):
        self.assertEqual("ビフロスト", rag.search("ビフレスト")[0]["title"])
        self.assertEqual("テン・リングス", rag.search("テンリングス")[0]["title"])

class TestNightLoopBatch342(unittest.TestCase):
    def test_heart_herb_alias(self):
        self.assertEqual("ハート型ハーブ", rag.search("ハートシェイプドハーブ")[0]["title"])

class TestNightLoopBatch343(unittest.TestCase):
    def test_web_shooter_cloak(self):
        self.assertEqual("ウェブ・シューター", rag.search("ウェブシューター")[0]["title"])
        self.assertEqual("浮遊マント", rag.search("浮遊マント")[0]["title"])

class TestNightLoopBatch344(unittest.TestCase):
    def test_possessive_item_title(self):
        self.assertIn("アーク・リアクター", rag.search("アイアンマンのアークリアクター")[0]["title"])

class TestNightLoopBatch345(unittest.TestCase):
    def test_aunt_sister_direction(self):
        self.assertIn("メイ・パーカー", rag.search("ピーターの叔母")[0]["title"])
        self.assertIn("パトリシア", rag.search("ジェシカの妹")[0]["title"])

class TestNightLoopBatch346(unittest.TestCase):
    def test_son_direction_loki(self):
        self.assertNotIn("ラウフェイ：実の父子", rag.search("ロキの息子")[0]["title"])

class TestNightLoopBatch347(unittest.TestCase):
    def test_thor_best_friend(self):
        self.assertNotIn("コーグ", rag.search("ソーの親友")[0]["title"])
        self.assertIn("フォギー", rag.search("マットの親友")[0]["title"])

class TestNightLoopBatch348(unittest.TestCase):
    def test_leader_search(self):
        self.assertNotIn("カーリ", rag.search("ファンタスティック4リーダー")[0]["title"])

class TestNightLoopBatch349(unittest.TestCase):
    def test_release_year_words(self):
        self.assertTrue(rag.search("来年公開"))
        self.assertTrue(rag.search("今年公開"))

class TestNightLoopBatch350(unittest.TestCase):
    def test_year_works(self):
        self.assertTrue(rag.search("去年公開"))
        self.assertIn("シークレット", rag.search("来年の新作")[0]["title"])

class TestNightLoopBatch351(unittest.TestCase):
    def test_prev_last_work(self):
        self.assertTrue(rag.search("前の作品"))
        self.assertTrue(rag.search("最後の作品"))

class TestNightLoopBatch352(unittest.TestCase):
    def test_work_count(self):
        self.assertTrue(rag.search("作品何本"))

class TestNightLoopBatch353(unittest.TestCase):
    def test_next_movie_when(self):
        self.assertIn("シークレット", rag.search("次の映画いつ")[0]["title"])

class TestNightLoopBatch354(unittest.TestCase):
    def test_franklin_reed_relation(self):
        self.assertTrue(rag.search("フランクリンとリードの関係"))
        self.assertIn("父子", rag.search("フランクリンとリードの関係")[0]["title"])

class TestNightLoopBatch355(unittest.TestCase):
    def test_sam_aj_relation(self):
        self.assertTrue(rag.search("サムとAJの関係"))

class TestNightLoopBatch356(unittest.TestCase):
    def test_peter_mj_relation(self):
        self.assertIn("ピーター・パーカー と ミシェル", rag.search("ピーターとMJの関係")[0]["title"])

class TestNightLoopBatch357(unittest.TestCase):
    def test_strongest_hero(self):
        self.assertTrue(rag.search("一番強いヒーロー"))

class TestNightLoopBatch358(unittest.TestCase):
    def test_smartest_richest_hero(self):
        self.assertTrue(rag.search("一番頭いいヒーロー"))
        self.assertTrue(rag.search("一番金持ちヒーロー"))

class TestNightLoopBatch359(unittest.TestCase):
    def test_smartest_richest_villain(self):
        self.assertTrue(rag.search("一番頭いいヴィラン"))
        self.assertTrue(rag.search("一番金持ちヴィラン"))

class TestNightLoopBatch360(unittest.TestCase):
    def test_ranking_misfires(self):
        self.assertEqual(rag.search("人気ランキング")[0]["title"], "アイアンマン")
        self.assertNotEqual(rag.search("ヴィランランキング")[0]["title"], "メアリー・マクフェラン")

class TestNightLoopBatch361(unittest.TestCase):
    def test_ranking_misfires2(self):
        self.assertNotEqual(rag.search("キャラランキング")[0]["title"], "ユニオン・アライドの不正発覚")
        self.assertNotEqual(rag.search("ドラマランキング")[0]["title"], "征服者カーン")

class TestNightLoopBatch362(unittest.TestCase):
    def test_work_count(self):
        self.assertTrue(rag.search("作品何個"))

class TestNightLoopBatch363(unittest.TestCase):
    def test_movie_count(self):
        self.assertTrue(rag.search("映画何個"))

class TestNightLoopBatch364(unittest.TestCase):
    def test_count_queries(self):
        for q in ["ドラマ何個", "作品何件", "映画何件"]:
            self.assertTrue(rag.search(q), q)

class TestNightLoopBatch365(unittest.TestCase):
    def test_list_queries(self):
        for q in ["組織一覧", "場所一覧", "惑星一覧"]:
            self.assertTrue(rag.search(q), q)

class TestNightLoopBatch366(unittest.TestCase):
    def test_list_queries2(self):
        for q in ["能力一覧", "弱点一覧", "名言一覧", "衣装一覧"]:
            self.assertTrue(rag.search(q), q)

class TestNightLoopBatch367(unittest.TestCase):
    def test_cast_list(self):
        self.assertTrue(rag.search("キャスト一覧"))
        self.assertTrue(rag.search("登場人物一覧"))

class TestNightLoopBatch368(unittest.TestCase):
    def test_episode_list(self):
        for q in ["エピソード一覧", "話数一覧", "タイトル一覧"]:
            self.assertTrue(rag.search(q), q)

class TestNightLoopBatch369(unittest.TestCase):
    def test_saga_search(self):
        self.assertIn("サーガ", rag.search("サーガ")[0]["title"])

class TestNightLoopBatch370(unittest.TestCase):
    def test_ordinal_queries(self):
        for q in ["何作目", "何本目", "何番目", "何話目"]:
            self.assertTrue(rag.search(q), q)

class TestNightLoopBatch371(unittest.TestCase):
    def test_ordinal_queries2(self):
        for q in ["最初何作目", "最後何作目", "次何作目", "前何作目"]:
            self.assertTrue(rag.search(q), q)

class TestNightLoopBatch372(unittest.TestCase):
    def test_ordinal_queries3(self):
        self.assertTrue(rag.search("Xメン映画何作目"))
        self.assertTrue(rag.search("デアデビルドラマ何作目"))

class TestNightLoopBatch373(unittest.TestCase):
    def test_drama_ordinal(self):
        for q in ["ロキドラマ何作目", "ワンダドラマ何作目", "ジェシカドラマ何作目", "ルークドラマ何作目"]:
            self.assertTrue(rag.search(q), q)

class TestNightLoopBatch374(unittest.TestCase):
    def test_guardians_special(self):
        self.assertTrue(rag.search("ガーディアンズスペシャル何作目"))

class TestNightLoopBatch375(unittest.TestCase):
    def test_special_suffix(self):
        self.assertTrue(rag.search("ウェアウルフスペシャル"))
        self.assertTrue(rag.search("マーベルスペシャル"))

class TestNightLoopBatch376(unittest.TestCase):
    def test_short_count(self):
        self.assertTrue(rag.search("短編何本"))

class TestNightLoopBatch377(unittest.TestCase):
    def test_short_count2(self):
        for q in ["短編何作", "短編何個", "短編何件"]:
            self.assertTrue(rag.search(q), q)

class TestNightLoopBatch378(unittest.TestCase):
    def test_runtime_queries(self):
        for q in ["映画何分", "ドラマ何分", "作品何分", "上映何分"]:
            self.assertTrue(rag.search(q), q)

class TestNightLoopBatch379(unittest.TestCase):
    def test_score_queries(self):
        for q in ["興行収入何円", "評価何点", "レビュー何点"]:
            self.assertTrue(rag.search(q), q)

class TestNightLoopBatch380(unittest.TestCase):
    def test_price_queries(self):
        for q in ["チケット何円", "ブルーレイ何円", "レンタル何円", "グッズ何円"]:
            self.assertTrue(rag.search(q), q)

class TestNightLoopBatch381(unittest.TestCase):
    def test_subscription_price(self):
        for q in ["配信何円", "サブスク何円", "月額何円", "年額何円"]:
            self.assertTrue(rag.search(q), q)

class TestNightLoopBatch382(unittest.TestCase):
    def test_streaming_price(self):
        for q in ["ディズニープラス何円", "アマプラ何円", "ユーネクスト何円"]:
            self.assertTrue(rag.search(q), q)

class TestNightLoopBatch383(unittest.TestCase):
    def test_where_to_watch(self):
        for q in ["配信どこ", "配信サービス", "どこで観れる", "どこで見れる"]:
            self.assertTrue(rag.search(q), q)
        self.assertNotEqual(rag.search("配信どこ")[0]["title"], "メリーナ・ヴォストコフ")

class TestNightLoopBatch384(unittest.TestCase):
    def test_loki_where(self):
        self.assertTrue(rag.search("ロキどこで観れる"))

class TestNightLoopBatch385(unittest.TestCase):
    def test_thor_where(self):
        self.assertTrue(rag.search("ソーどこで観れる"))

class TestNightLoopBatch386(unittest.TestCase):
    def test_where_short_names(self):
        self.assertTrue(rag.search("サムどこで観れる"))
        self.assertTrue(rag.search("ボブどこで観れる"))

class TestNightLoopBatch387(unittest.TestCase):
    def test_streaming_status(self):
        for q in ["配信中", "配信開始", "配信終了"]:
            self.assertTrue(rag.search(q), q)

class TestNightLoopBatch388(unittest.TestCase):
    def test_release_status(self):
        for q in ["公開中", "公開開始", "公開終了", "上映中"]:
            self.assertTrue(rag.search(q), q)

class TestNightLoopBatch389(unittest.TestCase):
    def test_screening_status(self):
        for q in ["上映開始", "上映終了", "上映館"]:
            self.assertTrue(rag.search(q), q)


class TestWebSearchRatingFix(unittest.TestCase):
    def test_hiragana_rotten_trigger_and_site(self):
        fact = [{"title": "アベンジャーズ／エンドゲーム", "kind": "work",
                 "classification": "FACT"}]
        q = "エンドゲームのろってんとまと評価"
        self.assertTrue(websearch.needs_web_search(q, fact))
        self.assertEqual(websearch.rating_site(q), "Rotten Tomatoes")
        self.assertEqual(websearch.deterministic_queries(q, fact),
                         ["アベンジャーズ エンドゲーム Rotten Tomatoes"])

    def test_snippet_around_score(self):
        text = "foo Rotten Tomatoes reported an approval rating of 94%, average 8.2/10 bar"
        snip = websearch._snippet_around(text, ["Rotten Tomatoes"])
        self.assertIn("94%", snip)
        self.assertEqual(websearch._snippet_around("Rotten Tomatoes is a site",
                                                   ["Rotten Tomatoes"]), "")

    def test_status_wording(self):
        import pathlib
        java = pathlib.Path("android/src/jp/muse/marvelai/MainActivity.java").read_text()
        self.assertIn('"検索中…"', java)
        self.assertIn('bubble("考え中…", false)', java)
        self.assertNotIn("タップで中止", java)
        self.assertNotIn("ネットで調べてる", java)
        server = pathlib.Path("app/server.py").read_text()
        self.assertIn('"検索中…"', server)


class TestSettingsEdit(unittest.TestCase):
    def test_key_and_model_editable(self):
        import pathlib
        java = pathlib.Path("android/src/jp/muse/marvelai/MainActivity.java").read_text()
        self.assertIn("boolean editApiKey(", java)
        self.assertIn("を編集", java)
        self.assertIn("EditText[] modelEts", java)
        self.assertIn("プロバイダごとにいつでも編集可", java)
        self.assertIn("既定モデル", java)
        # モデル保存は選択中プロバイダだけでなく全プロバイダ分
        self.assertIn('for(int mi = 1; mi <= 3; mi++) saveEd.putString("model_" + mi', java)


class TestSettingsUiPerKeyModel(unittest.TestCase):
    def _java(self):
        import pathlib
        return pathlib.Path("android/src/jp/muse/marvelai/MainActivity.java").read_text()

    def test_no_pencil_edit_button_in_key_rows(self):
        java = self._java()
        settings = java[java.index("void showApiKeyDialog()"):]
        settings = settings[:settings.index("String lengthInstruction()")]
        self.assertNotIn("✎", settings)
        self.assertIn("showKeyEditSheet(idx, entry, rebuildKeys[0])", settings)
        self.assertIn('chev.setText("›")', settings)

    def test_per_key_model_storage_and_resolution(self):
        java = self._java()
        self.assertIn('o.optString("model")', java)  # 旧JSONはモデル未設定で移行
        self.assertIn('.put("model", e.model', java)
        self.assertIn("String resolveModel(ApiKeyEntry e)", java)
        self.assertIn("boolean editApiKey(int idx, int provider, String oldKey, String newKey, String newModel)", java)
        # fallback時はそのキーのモデルで呼ぶ
        self.assertIn("callAi(prompt, entry.provider, entry.key, entry.model)", java)
        self.assertIn("callAiStream(prompt, entry.provider, entry.key, entry.model,", java)
        self.assertIn("このキーのモデル", java)
        self.assertIn("既定モデル", java)

    def test_settings_ui_structure(self):
        java = self._java()
        self.assertIn("TextView sectionHeader(", java)
        self.assertIn("LinearLayout cardBox()", java)
        self.assertIn("row.setMinimumHeight(dp(64))", java)
        self.assertIn("save.setMinHeight(dp(56))", java)


class TestOpenRouterFallbackVisibility(unittest.TestCase):
    def _java(self):
        import pathlib
        return pathlib.Path("android/src/jp/muse/marvelai/MainActivity.java").read_text()

    def test_http_status_in_error(self):
        java = self._java()
        self.assertIn("String httpErrorText(int code, String raw)", java)
        self.assertIn('"HTTP " + code', java)
        self.assertIn("httpErrorText(lastHttpCode, raw)", java)

    def test_openrouter_headers_and_reasoning_retry(self):
        java = self._java()
        self.assertIn('"X-Title", "MARVEL AI"', java)
        self.assertIn('"HTTP-Referer"', java)
        # 無料ルーター先がreasoning非対応で汎用400でも、パラメータ無しで再試行
        self.assertIn('entry.provider == 2 && em.contains("http 400")', java)

    def test_per_key_connection_test_report(self):
        java = self._java()
        self.assertIn("キーごとに個別テスト", java)
        self.assertIn("settingsTestResult", java)
        self.assertIn("lastAttemptErrors", java)


class TestSettingsCrashAndRateError(unittest.TestCase):
    def _java(self):
        import pathlib
        return pathlib.Path("android/src/jp/muse/marvelai/MainActivity.java").read_text()

    def test_style_settings_input_not_recursive(self):
        # v7.392.0: styleSettingsInput が自分自身を呼び無限再帰→設定画面クラッシュ
        java = self._java()
        body = java[java.index("void styleSettingsInput(EditText et){"):]
        body = body[:body.index("\n}\n")]
        self.assertNotIn("styleSettingsInput(et)", body)
        self.assertIn("et.setBackground(round(BUBBLE, 16))", body)

    def test_friendly_error_rate_not_substring(self):
        # "rate"部分一致は generated 等にも当たり、無関係なエラーが利用制限表示になる
        java = self._java()
        body = java[java.index("String friendlyError(String em){"):]
        body = body[:body.index("\n}\n")]
        self.assertNotIn('contains("rate")', body)
        self.assertIn('contains("rate limit")', body)
        self.assertIn('contains("429")', body)


class TestWebSearchFollowUpContext(unittest.TestCase):
    def test_effective_query_carries_prev_question(self):
        # 「評価」→「調べて」で作品名・評価が消えて結果ゼロになっていた
        self.assertEqual(
            websearch.effective_query("調べて", "エイジ・オブ・ウルトロンの評価"),
            "エイジ・オブ・ウルトロンの評価 調べて")
        self.assertEqual(websearch.effective_query("調べて", ""), "調べて")
        self.assertEqual(
            websearch.effective_query("エンドゲームの評価を調べて", "前の質問"),
            "エンドゲームの評価を調べて")

    def test_numeric_must_use_and_honest_failure_prompt(self):
        import pathlib
        ws = pathlib.Path("app/websearch.py").read_text()
        self.assertIn("数値必須", ws)
        self.assertIn("検索したけど結果が取れなかった", ws)
        java = pathlib.Path(
            "android/src/jp/muse/marvelai/MainActivity.java").read_text()
        self.assertIn("effectiveWebQuery", java)
        self.assertIn("needsWebSearch(webQ, hits)", java)
        self.assertIn("webSearchResults(webQ, hits)", java)
        self.assertIn("数値必須", java)
        self.assertIn("ネット検索したけど結果が取れなかった", java)
