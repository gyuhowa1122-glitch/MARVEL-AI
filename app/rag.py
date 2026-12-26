"""RAG: universe detection, FTS search, context building."""
import re
from . import kb

UNIVERSE_HINTS = {
    "fox-xmen": ["x-men", "xmen", "ウルヴァリン", "プロフェッサーx", "マグニートー", "ミュータント", "fox", "オロロ", "ローグ", "ガンビット", "センチネル", "サイクロップス"],
    "defenders": ["デアデビル", "ジェシカ・ジョーンズ", "ルーク・ケイジ", "アイアン・フィスト",
                  "ディフェンダーズ", "パニッシャー", "キングピン", "ヘルズ・キッチン", "ボーンアゲイン", "エレクトラ"],
    "mcu": ["アベンジャーズ", "アイアンマン", "キャプテン・アメリカ", "ソーオーディンソン", "ハルク",
            "ドクター・ストレンジ", "インフィニティ", "mcu", "ドゥームズデイ", "バトルワールド", "ドゥーム", "サノス",
            "スパイダーマン", "ピーター・パーカー", "ブランドニューデイ", "ホークアイ", "シーハルク"],
}

def detect_universes(query):
    if not isinstance(query, str):
        return []
    q = _kata(query).lower().replace("・", "").replace(" ", "").replace("　", "")
    def _hint_in(h):
        h = h.replace("・", "").lower()
        if h == "ローグ":
            # ドローグ（スクラル皇帝）でFOX判定しない
            return "ローグ" in q.replace("ドローグ", "")
        return h in q
    hits = [u for u, hints in UNIVERSE_HINTS.items()
            if any(_hint_in(h) for h in hints)]
    if "マット" in q and "カレン" in q and "defenders" not in hits:
        hits.append("defenders")
    # デッドプール＆ウルヴァリンはMCU作品。ウルヴァリン単体はFOXだが
    # 両名そろったらMCUも候補に入れる
    if "デッドプール" in q and "ウルヴァリン" in q and "mcu" not in hits:
        hits.append("mcu")
    return hits

def _kata(query):
    if not isinstance(query, str):
        return ""
    return "".join("ヴ" if c == "ゔ" else chr(ord(c) + 0x60) if "ぁ" <= c <= "ん" else c
                   for c in query)

def _terms(query):
    if not isinstance(query, str):
        return []
    query = _kata(query)
    # カタカナ連続・漢字連続・英数字を語として切り出す（助詞で切れる）
    terms = re.findall(r"[ァ-ヶー]{2,}[0-9]+|[ァ-ヶー]{2,}|[一-鿿]{2,}|[A-Za-z0-9]{2,}", query)
    # 末尾の重複文字（ローガンン等）の打ち間違い形も語にする
    for x in list(terms):
        if len(x) >= 4 and x[-1] == x[-2]:
            terms.append(x[:-1])
    # 「キャプテン・アメリカ」のような・入り単独名は連結形も語にする
    if re.fullmatch(r"[ァ-ヶー]+(?:・[ァ-ヶー]+)+", query.strip()):
        joined = query.strip().replace("・", "")
        if joined not in terms:
            terms.insert(0, joined)
    # K.E.V.I.N. / J.A.R.V.I.S. のようなドット略称は1語として拾う
    for dotted in re.findall(r"(?:[A-Za-z]\.){2,}[A-Za-z]?\.?", query):
        dotted = dotted.rstrip(".")
        if dotted and dotted not in terms:
            terms.insert(0, dotted)
    # 助詞がカタカナ語の末尾にくっつく問題（ドゥームズデイノ等）を除去
    terms = [re.sub(r"(ハ|ガ|ヲ|ニ|ト|モ|デ)(ドウ.*|ナニ.*|イツ.*|ドコ.*|ダレ.*|ナゼ.*)$", "", x)
             if re.fullmatch(r"[ァ-ヶー]+", x) else x for x in terms]
    terms = [re.sub(r"^(.{2,}?)ノ(スーツ|マント|アーマー)$", r"\1", x)
             if re.fullmatch(r"[ァ-ヶー]+", x) else x for x in terms]
    # 「パニッシャーノベスト」のような所有格＋アイテム語は両方を語にする
    expanded = []
    for x in terms:
        m = re.fullmatch(r"(.{2,}?)ノ(ベスト|スーツ|マント|アーマー|武器|盾|弓|剣|ヘルメット|爪|刀|棍棒)", x)
        if m:
            expanded += [m.group(1), m.group(2)]
        else:
            expanded.append(x)
    terms = expanded
    terms = [re.sub(r"(ノ)?(アラスジ|ナイヨウ|ケツマツ|サイゴ|キャスト|カントク|コウカイ|コウギョウ|ポストクレジットシーン|ポストクレジット|エンドクレジット|ライバル|パートナー|カメオ|テーマ曲|テーマ|曲|グッズ|予告編|撮影地|チケット|ブルーレイ|レンタル|ゲーム|コミック|原作|サントラ|フィギュア|ポスター|アニメ|ノロケ)$", "", x)
             if re.fullmatch(r"[ァ-ヶー]+", x) else x for x in terms]
    terms = [re.sub(r"^ノ(メンバー|リーダー)(ハ|ガ|ヲ)?$", "", x)
             if re.fullmatch(r"[ァ-ヶー]+", x) else x for x in terms]
    terms = [re.sub(r"^(.{2,}?)(ノ)?(メンバー|リーダー)(ハ|ガ|ヲ)?$", r"\1", x)
             if re.fullmatch(r"[ァ-ヶー]+", x) else x for x in terms]
    terms = [re.sub(r"(ドッチ|ドチラ)(ガ|ハ)?$", "", x)
             if re.fullmatch(r"[ァ-ヶー]+", x) else x for x in terms]
    terms = [re.sub(r"(ニツイテ|ヲキョウエテ|キョウエテ|ヲオシエテ|オシエテ|ッテ|トハ|ノ|ハ|(?<!サー)ガ|ヲ|ニ|ヘ|モ|デ)$", "", x) if re.fullmatch(r"[ァ-ヶー]+", x) else x
             for x in terms]
    # 末尾トは助詞の場合だけ落とす（ケイト等の名前を切らない）
    terms = [x[:-1] if x.endswith("ト") and len(x) >= 3 and x[-2] != "ッ"
             and not x.endswith(("ケイト", "クリント", "ナイト")) else x
             for x in terms]
    # 「キングピントデアデビル」のように助詞トでつながった固有名詞を割る
    split_terms = []
    for x in terms:
        if re.fullmatch(r"[ァ-ヶー]+", x):
            # 助詞トの位置（両側2文字以上）で割る。トニー等の語頭トは除く
            cuts = []
            prev = 0
            for i in range(2, len(x) - 1):
                if x[i] in "トノハ" and x[i-1] != "ッ" and not (x[i] in "ノハ" and x[i-1] == "ー" and i < 3) and x[i+1] != "ー" and x[:i+1] not in ("ナイト", "ケイト", "クリント", "ムーンナイト") \
                        and i - prev >= 2 and len(x) - i - 1 >= (3 if x[i] == "ト" and x[i-1] != "ー" and i < 3 and len(x) > 5 else 2):
                    cuts.append(i); prev = i + 1
            if cuts:
                parts, prev = [], 0
                for i in cuts:
                    parts.append(x[prev:i]); prev = i + 1
                parts.append(x[prev:])
                if all(len(part) >= 2 for part in parts):
                    split_terms.extend(parts)
                    continue
        split_terms.append(x)
    terms = split_terms
    # 「シークレットウォーズイツ」のように疑問詞が固有名詞にくっつく問題
    terms = [re.sub(r"^(.{3,}?)(?<!ィ)(イツ|ドウ|ナニ|ダレ|ドコ|ナゼ)$", r"\1", x)
             if re.fullmatch(r"[ァ-ヶー]+", x) else x for x in terms]
    # 「ノタイムライン」のように助詞ノが頭にくっついた語を直す（ノーウェイは除く）
    terms = [re.sub(r"^ノ(?=[ァ-ヶー]{2,})", "", x) if not x.startswith("ノー") else x
             if re.fullmatch(r"[ァ-ヶー]+", x) else x for x in terms]
    terms = [re.sub(r"シーズン[0-9]+$", "", x) for x in terms]
    terms = [re.sub(r"一覧$", "", x) if len(x) > 2 else x for x in terms]
    terms = [re.sub(r"ドラマ$", "", x) if len(x) > 3 else x for x in terms]
    terms = [re.sub(r"スペシャル$", "", x) if len(x) > 6 and x != "ホリデースペシャル" else x for x in terms]
    terms = [re.sub(r"(オススメ|オシエテ|クダサイ|カッコイイ|カワイイ|スゴイ|ヤバイ|ツヨイ|ランキング)$", "", x) if len(x) > 4 else x for x in terms]
    terms = [x for x in terms if len(x) >= 2]
    stop = {"ニツイテ", "オシエテ", "キョウエテ", "クダサイ", "能力", "関係", "違い", "作品",
            "存在", "架空", "ヒーロー", "何デス", "誰デス", "本当", "最新", "結末", "最後",
            "ドウナッタ", "アラスジ", "ナイヨウ", "ケツマツ", "サイゴ", "映画全部", "一番人気", "一番新", "一番最初", "一番古", "最初", "最新映画", "新作映画", "最新作", "シイ", "今年公開", "来年公開", "去年公開", "イツ", "公開", "人気", "ヴィラン", "キャラ", "ドラマ", "組織", "場所", "惑星", "弱点", "名言", "衣装", "一覧", "登場人物", "エピソード", "話数", "タイトル", "何作目", "何本目", "何番目", "何話目", "最初何作目", "最後何作目", "次何作目", "前何作目", "映画何作目", "デアデビルドラマ", "ガーディアンズスペシャル", "短編何本", "短編何作", "短編何個", "短編何件", "映画何分", "何分", "作品何分", "上映何分", "興行収入何円", "評価何点", "何点", "何円", "配信何円", "サブスク", "月額何円", "年額何円", "ディズニープラス", "アマプラ", "ユーネクス", "ドコ", "レル", "サービス", "ロキドコ", "ソードコ", "サムドコ", "ボブドコ", "配信中", "配信開始", "配信終了", "公開中", "公開開始", "公開終了", "上映中", "上映開始", "上映終了", "上映館", "作品何個", "映画何個", "何個", "作品何件", "映画何件", "全部",
            "メンバー", "ノメンバー", "イキテル", "イキテイル", "キテル",
            "映画何本", "映画何作", "作品何本", "作品何作", "何本", "何作", "映画", "興行収入", "評価", "レビュー", "配信", "続編", "上映時間", "公開日", "監督", "脚本", "俳優", "声優", "主題歌", "挿入歌", "聖地", "小説", "漫画", "撮影", "配信日", "今年", "来年", "去年", "アル", "イル", "エテ", "ルベキ",
            "ノオ", "ノモ", "ノハ", "ノガ", "ハダ", "ガダ", "ヲダ", "ニハ", "ヘハ", "タチ", "ッテ",
            "サレタ", "デキタ", "イマス", "シタ"}
    out = [t for t in terms if t not in stop]
    if any(w in query for w in ("最新", "新作", "一番新しい", "一番新", "今年ノ映画")) and not any(
            len(t) >= 2 and t not in ("最新映画", "最新", "最新作", "新作", "新作映画", "映画", "作品", "ドラマ", "一番新", "シイ", "MCU", "マーベル")
            for t in out):
        out = ["ドゥームズデイ"] + out
    _specific = any(len(t) >= 2 and t not in ("映画", "作品", "ドラマ", "MCU", "マーベル", "新作", "最新", "最新作", "ドゥームズデイ")
                    for t in out)
    if ("次ノドラマ" in query or "今年ノドラマ" in query) and not _specific:
        out = ["ワンダーマン", "ヴィジョンクエスト", "ボーンアゲイン"] + out
    if "来年ノドラマ" in query and not _specific:
        out = ["ヴィジョンクエスト", "ボーンアゲインシーズン2"] + out
    if "去年ノドラマ" in query and not _specific:
        out = ["アイアンハート", "アガサオールアロング"] + out
    if ("今年公開" in query or "今年ノ作品" in query) and not _specific:
        out = ["ドゥームズデイ"] + out
    if ("来年公開" in query or "来年ノ新作" in query) and not _specific:
        out = ["シークレットウォーズ"] + [t for t in out if t != "ドゥームズデイ"]
    if "前ノ作品" in query and not _specific:
        out = ["ドゥームズデイ", "ブランドニューデイ"] + out
    if "最後ノ作品" in query and not _specific:
        out = ["シークレットウォーズ"] + out
    if "去年公開" in query and not _specific:
        out = ["サンダーボルツ", "ファンタスティック4"] + out
    if ("来年ノ映画" in query or "来年ノ作品" in query) and not _specific:
        out = ["シークレットウォーズ"] + out
    if ("去年ノ映画" in query or "去年ノ作品" in query) and not _specific:
        out = ["サンダーボルツ", "ファンタスティック4"] + out
    if any(w in query for w in ("一番最初", "一番古", "最初ノ作品", "最初ノ映画")) and not any(
            len(t) >= 2 and t not in ("一番最初", "一番古", "最初", "映画", "作品", "ドラマ")
            for t in out):
        out = ["アイアンマン", "フェーズ1"] + out
    if "最初" in query and ("x-men" in query.lower() or "Xメン" in query or "エックスメン" in query):
        out = ["X-Men (2000)"] + out
    if ("人気" in query or "有名" in query or "代表的" in query) and not out:
        out = ["アイアンマン", "スパイダーマン", "デッドプール"] + out
    if ("ランキング" in query or "一覧" in query) and not out:
        out = ["サノス", "キャロルダンヴァース", "ワンダマキシモフ",
               "アイアンマン", "アベンジャーズ"] + out
    if "次" in query and any(w in query for w in ("映画", "作品", "作")) and not any(
            len(t) >= 2 and t not in ("映画", "作品", "ドラマ", "MCU", "マーベル")
            for t in out):
        out = ["シークレットウォーズ"] + out
    if any(w in query for w in ("オススメ", "次ニ観ル", "泣ケル", "笑エル", "初心者", "面白イ映画", "一番面白イ")) and not any(
            len(t) >= 2 and t not in ("オススメ", "映画", "作品", "ドラマ", "初心者")
            for t in out):
        out = ["アイアンマン", "アベンジャーズ", "エンドゲーム"] + out
    if any(w in query for w in ("強イ順", "一番強イ", "最強", "強サランキング",
                                "一番弱イ", "一番速イ", "一番頭", "一番金持チ")) and not any(
            len(t) >= 2 and t not in ("一番強", "一番弱", "一番速", "イノ", "最強", "ミュータント", "ミュータン", "ディフェンダーズ", "ディフェンダー", "ヴィラン", "イヴィラン", "ラスボス", "黒幕", "ヒーロー", "イヒーロー", "イイヒーロー", "チヒーロー", "イイヴィラン", "チヴィラン", "一番頭", "一番金持")
            for t in out):
        if "ミュータント" in query:
            out = ["ジーングレイ", "エリックレーンシャー", "チャールズエグゼビア"] + out
        elif "ディフェンダー" in query:
            out = ["マットマードック", "ジェシカジョーンズ", "ルークケイジ", "ダニーランド"] + out
        else:
            out = ["サノス", "キャロルダンヴァース", "ワンダマキシモフ", "ソーオーディンソン"] + out
    if ("何本" in query or "何作" in query or "何個" in query or "何件" in query or "何作目" in query or "何本目" in query or "何番目" in query or "何話目" in query or "何分" in query or "何点" in query or "何円" in query or "どこ" in query or "ドコ" in query or "配信" in query or "公開" in query or "上映" in query) and not out:
        if any(w in query.lower() for w in ("x-men", "xmen")) or "エックスメン" in query:
            out = ["X-Men", "Logan", "Deadpool"] + out
        else:
            out = ["アイアンマン", "アベンジャーズ", "エンドゲーム"] + out
    _phase = re.search(r"フェーズ([1-6])", query)
    if _phase:
        out = [f"フェーズ{_phase.group(1)}"] + [t for t in out if t != f"フェーズ{_phase.group(1)}"]
    elif any(w in query for w in ("観ル順番", "見ル順番", "視聴順", "公開順",
                                 "時系列順", "フェーズ", "作品一覧", "映画一覧", "全作品", "ドラマ一覧",
                                 "順番")):
        # 順番・フェーズ質問は作品記録を拾えるよう代表作名を足す（世界別）
        ql = query.lower()
        if any(w in ql for w in ("x-men", "xmen", "fox")) or "エックスメン" in query or "Xメン" in query:
            out = ["X-Men", "Logan", "Deadpool", "ウルヴァリン"] + out
        elif any(w in query for w in ("デッドプール", "スパイダーマン", "ソー映画",
                                      "キャプテンアメリカ", "ガーディアンズ",
                                      "アントマン", "ドクターストレンジ")):
            pass  # 個別シリーズ一覧は汎用代表作を足さない
        elif any(w in query for w in ("デアデビル", "ディフェンダーズ", "パニッシャー",
                                      "ジェシカ", "ルークケイジ", "アイアンフィスト")):
            out = ["デアデビル", "ジェシカ・ジョーンズ", "ルーク・ケイジ",
                   "アイアン・フィスト", "ディフェンダーズ"] + out
        elif "ドラマ一覧" in query:
            out = ["ワンダヴィジョン", "ロキ", "ホークアイ",
                   "ムーンナイト", "ミズ・マーベル"] + out
        else:
            out = ["アイアンマン", "アベンジャーズ", "エンドゲーム",
                   "ドゥームズデイ"] + out
    if any(w in query for w in ("ヴィラン", "イヴィラン", "ラスボス", "黒幕")) and not out:
        out = ["サノス", "ヴィクターフォンドゥーム"] + out
    aliases = {"ベンオジサン": "ベンパーカー", "メイオバサン": "メイパーカー",
               "ザビエル": "チャールズエグゼビア", "トニー": "トニースターク", "スティーブ": "スティーブロジャース",
               "キャップ": "スティーブロジャース", "キングピン": "ウィルソンフィスク",
               "アベンジャーズ4": "エンドゲーム", "アベンジャーズ3": "インフィニティウォー",
               "アベンジャーズ2": "エイジオブウルトロン",
               "ソー2": "ダークワールド", "ソー3": "バトルロイヤル",
               "ソー4": "ラブ＆サンダー",
               "キャプテンアメリカ1": "ザファーストアベンジャー",
               "キャプテンアメリカ2": "ウィンターソルジャー",
               "キャプテンアメリカ4": "ブレイブニューワールド",
               "アベンジャーズ5": "ドゥームズデイ", "アベンジャーズ6": "シークレットウォーズ", "ソー1": "マイティソー",
               "xメン2": "X2", "xメン3": "Last Stand", "ウルヴァリン1": "Origins", "ウルヴァリン2": "The Wolverine", "ウルヴァリン3": "Logan", "デッドプール1": "Deadpool 2016", "デッドプール2": "Deadpool 2 2018", "キャプテンアメリカ3": "シビルウォー",
               "ガーディアンズ2": "リミックス",
               "ブラックパンサー2": "ワカンダフォーエバー",
               "ドクターストレンジ2": "マルチバースオブマッドネス",
               "キャプテンマーベル2": "マーベルズ",
               "アントマン2": "アントマン＆ワスプ",
               "アントマン3": "クアントマニア", "ガーディアンズ3": "VOLUME",
               "デッドプール1": "Deadpool", "デッドプール2": "Deadpool2",
               "デッドプール3": "デッドプール＆ウルヴァリン",
               "スパイダーマン1": "ホームカミング", "スパイダーマン2": "ファーフロムホーム",
               "スパイダーマン3": "ノーウェイホーム", "スパイダーマン4": "ブランドニューデイ",
               "ファルコンアンドウィンターソルジャー": "ファルコン＆ウィンターソルジャー",
               "ロキシーズン1": "ロキ",
               "ロキシーズン2": "ロキシーズン2",
               "ホワットイフシーズン2": "ホワットイフシーズン2",
               "ホワットイフシーズン3": "ホワットイフシーズン3",
               "ボーンアゲインシーズン2": "ボーンアゲインシーズン2",
               "ドゥーム": "ヴィクターフォンドゥーム", "doom": "ヴィクターフォンドゥーム", "doomsday": "ドゥームズデイ", "ヘフーアーリメインズ": "在り続ける者", "ヘフー": "在り続ける者", "セクレッドタイムライン": "神聖時間軸", "プルーニング": "剪定", "バリアント": "変異体", "ネクサスイベント": "分岐", "アース199999": "アース616", "battleworld": "バトルワールド", "xmen": "x-men", "fantastic four": "ファンタスティック4", "eternals": "エターナルズ", "defenders": "ディフェンダーズ", "thunderbolts": "サンダーボルツ", "guardians of the galaxy": "ガーディアンズオブギャラクシー", "shang-chi": "シャンチー", "moon knight": "ムーンナイト", "she-hulk": "ジェニファーウォルターズ", "ms marvel": "カマラカーン", "ironheart": "リリウィリアムズ", "wandavision": "ワンダヴィジョン", "what if": "ホワットイフ", "echo": "エコー", "agatha all along": "アガサオールアロング", "wonder man": "サイモンウィリアムズ", "visionquest": "ヴィジョンクエスト", "secret invasion": "シークレットインベージョン", "the marvels": "マーベルズ", "werewolf by night": "ウェアウルフバイナイト", "born again": "ボーンアゲイン", "endgame": "エンドゲーム", "infinity war": "インフィニティウォー", "civil war": "シビルウォー", "homecoming": "ホームカミング", "far from home": "ファーフロムホーム", "no way home": "ノーウェイホーム", "brand new day": "ブランドニューデイ", "secret wars": "シークレットウォーズ", "first steps": "ファーストステップ", "brave new world": "ブレイブニューワールド", "quantumania": "クアントマニア", "multiverse of madness": "マルチバースオブマッドネス", "love and thunder": "ラブ＆サンダー", "wakanda forever": "ワカンダフォーエバー", "the dark world": "ダークワールド", "age of ultron": "エイジオブウルトロン", "the winter soldier": "ウィンターソルジャー", "the first avenger": "ザファーストアベンジャー", "ragnarok": "バトルロイヤル", "the incredible hulk": "インクレディブルハルク", "ten rings": "テンリングス", "deadpool and wolverine": "デッドプール＆ウルヴァリン", "first class": "FirstClass", "days of future past": "フューチャー＆パスト", "apocalypse": "アポカリプス", "dark phoenix": "ダークフェニックス", "new mutants": "ニューミュータント", "iron man 2": "アイアンマン2", "iron man 3": "アイアンマン3", "thor 2": "ダークワールド", "thor 3": "バトルロイヤル", "thor 4": "ラブ＆サンダー", "captain america 2": "ウィンターソルジャー", "captain america 3": "シビルウォー", "captain america 4": "ブレイブニューワールド", "avengers 2": "エイジオブウルトロン", "avengers 3": "インフィニティウォー", "avengers 4": "エンドゲーム", "avengers 5": "ドゥームズデイ", "avengers 6": "シークレットウォーズ", "spider-man 2": "ファーフロムホーム", "spider-man 3": "ノーウェイホーム", "spider-man 4": "ブランドニューデイ", "deadpool 2": "Deadpool2", "deadpool 3": "デッドプール＆ウルヴァリン", "ant-man 2": "アントマン＆ワスプ", "ant-man 3": "クアントマニア", "black panther 2": "ワカンダフォーエバー", "doctor strange 2": "マルチバースオブマッドネス", "captain marvel 2": "マーベルズ", "guardians 3": "VOLUME", "guardians of the galaxy 3": "VOLUME", "x-men 2": "X2",
               "ソー": "ソーオーディンソン", "スー": "スーストーム",
               "クイル": "ピータークイル", "カマラ": "カマラカーン", "カマータジ": "カマータージ", "サンクチュアリ2": "サンクチュアリII", "ビフレス": "ビフロスト", "ハートシェイプドハーブ": "ハート型ハーブ", "テンリングス": "テンリングス",
               "モニカ": "モニカランボー", "シャンチー": "シャンチー",
               "loki": "ロキ", "thanos": "サノス", "hulk": "ブルースバナー",
               "wolverine": "ウルヴァリン", "deadpool": "ウェイドウィルソン",
               "daredevil": "マットマードック", "kingpin": "ウィルソンフィスク",
               "punisher": "フランクキャッスル", "magneto": "マグニートー",
               "ブランドニューデイ": "ブランドニューデイ",
               "スパイディ": "ピーターパーカー", "デップー": "ウェイドウィルソン",
               "アイアンマン": "トニースターク", "キャプテンアメリカ": "スティーブロジャース",
               "レッドハルク": "サディアス", "アントニア": "アントニアドレイコフ", "ウルヴァリンゼロ": "ローガン", "ウルヴァリンサムライ": "ローガン", "エーテル": "インフィニティストーン", "ルーク": "ルークケイジ", "xメン2": "X2", "xメン3": "Last Stand", "ウルヴァリン1": "Origins", "ウルヴァリン2": "The Wolverine", "ウルヴァリン3": "Logan", "デッドプール1": "Deadpool 2016", "デッドプール2": "Deadpool 2 2018", "キャプテンアメリカ3": "シビルウォー", "アベンジャーズ5": "ドゥームズデイ", "ガーディアンズ1": "ガーディアンズオブギャラクシー", "スパイダーマン4": "ブランドニューデイ", "ドラクス": "ドラックス", "stephenstrange": "スティーヴンストレンジ", "tchalla": "ティチャラ", "caroldanvers": "キャロルダンヴァース", "scottlang": "スコットラング", "hopevandyne": "ホープヴァンダイン", "pietromaximoff": "ピエトロマキシモフ", "samwilson": "サムウィルソン", "buckybarnes": "バッキーバーンズ", "jamesrhodes": "ローディ", "kamalakhan": "カマラカーン", "marcspector": "マークスペクター", "jenniferwalters": "ジェニファーウォルターズ", "quicksilver": "ピエトロマキシモフ", "wintersoldier": "バッキーバーンズ", "warmachine": "ローディ", "暗黒次元": "ダークディメンション", "ソーサースプリーム": "アンシェントワン", "至高の魔術師": "アンシェントワン", "ケイト": "ケイトビショップ", "ヌーク": "ウィルシンプソン", "スティールサーペント": "ダヴォス", "ホワイトウルフ": "バッキーバーンズ", "オーブ": "インフィニティストーン", "タロー": "ターロー", "アストラル体": "アストラル次元", "ウェズリー": "ジェームズウェズリー", "キルグレイヴ": "ケヴィントンプソン", "ブルズアイ": "ベンジャミンポインデクスター", "ハルク": "ブルースバナー", "スパイダーマン": "ピーターパーカー",
               "ブラックウィドウ": "ナターシャ", "ホークアイ": "クリントバートン",
               "アントマン": "スコットラング", "ブラックパンサー": "ティチャラ",
               "キャプテンマーベル": "キャロルダンヴァース", "デアデビル": "マットマードック",
               "パニッシャー": "フランクキャッスル", "ウルヴァリン": "ローガン",
               "デッドプール": "ウェイドウィルソン", "スカーレットウィッチ": "ワンダマキシモフ",
               "ウィンターソルジャー": "バッキー", "ファルコン": "サムウィルソン",
               "ウルビー": "ウルヴァリン", "ピーター": "ピーターパーカー", "マット": "マットマードック",
               "カレン": "カレンペイジ", "フィスク": "ウィルソンフィスク",
               "ジェームズ": "ジェームズロジャース", "イェレーナ": "エレーナベロワ", "ストーム": "オロロマンロー",
               "s.h.i.e.l.d": "S.H.I.E.L.D", "s.w.o.r.d": "S.W.O.R.D",
               "ストームブレイカー": "ストームブレーカー",
               "ロバートダウニー": "トニースターク",
               "在リ続ケル者": "在り続ける者",
               "ゴッドエンペラー": "ヴィクターフォンドゥーム",
               "神帝": "ヴィクターフォンドゥーム",
               "iron man": "トニースターク", "ironman": "トニースターク",
               "captain america": "スティーブロジャース",
               "thor": "ソーオーディンソン",
               "spider-man": "ピーターパーカー", "spiderman": "ピーターパーカー",
               "doctor strange": "スティーヴンストレンジ",
               "black widow": "ナターシャロマノフ",
               "hawkeye": "クリントバートン",
               "ant-man": "スコットラング", "antman": "スコットラング",
               "black panther": "ティチャラ",
               "captain marvel": "キャロルダンヴァース",
               "scarlet witch": "ワンダマキシモフ",
               "winter soldier": "バッキー",
               "falcon": "サムウィルソン",
               "professor x": "チャールズエグゼビア",
               "tony stark": "トニースターク", "steve rogers": "スティーブロジャース",
               "natasha romanoff": "ナターシャロマノフ", "peter parker": "ピーターパーカー",
               "bruce banner": "ブルースバナー", "clint barton": "クリントバートン",
               "wanda maximoff": "ワンダマキシモフ", "matt murdock": "マットマードック",
               "jessica jones": "ジェシカジョーンズ", "luke cage": "ルークケイジ",
               "danny rand": "ダニーランド", "frank castle": "フランクキャッスル",
               "wilson fisk": "ウィルソンフィスク", "jean grey": "ジーングレイ",
               "scott summers": "スコットサマーズ", "logan": "ローガン",
               "アイアンフィスト": "ダニーランド",
               "シーハルク": "ジェニファーウォルターズ",
               "フランクリン": "フランクリンリチャーズ",
               "ワンダーマン": "サイモンウィリアムズ",
               "ホワイトタイガー": "ヘクターアヤラ",
               "トリシュ": "パトリシアウォーカー",
               "ハンマー": "ムジョルニア",
               "エンドクレジット": "ポストクレジット",
               "フューリー": "ニックフューリー",
               "スターロード": "ピータークイル", "サム": "サムウィルソン", "ホープ": "ホープヴァンダイン", "シールド": "shield", "グリーンゴブリン": "ノーマンオズボーン",
               "ヴァルチャー": "エイドリアントゥームス", "バルチャー": "エイドリアントゥームス",
               "ミステリオ": "クエンティンベック", "mj": "ミシェルジョーンズ", "ミシェル": "ミシェルジョーンズ", "ブルーノ": "ブルーノカレリ", "スティーブングラント": "スティーヴングラント", "フランク": "フランクキャッスル", "チャールズ": "プロフェッサーx", "ラムロー": "ブロックラムロウ", "ジモ": "ヘルムートジモ", "ハワード": "ハワードスターク", "レッドハルク": "サディアス", "アントニア": "アントニアドレイコフ", "ウルヴァリンゼロ": "ローガン", "ウルヴァリンサムライ": "ローガン", "エーテル": "インフィニティストーン", "ルーク": "ルークケイジ", "xメン2": "X2", "xメン3": "Last Stand", "ウルヴァリン1": "Origins", "ウルヴァリン2": "The Wolverine", "ウルヴァリン3": "Logan", "デッドプール1": "Deadpool 2016", "デッドプール2": "Deadpool 2 2018", "キャプテンアメリカ3": "シビルウォー", "アベンジャーズ5": "ドゥームズデイ", "ガーディアンズ1": "ガーディアンズオブギャラクシー", "スパイダーマン4": "ブランドニューデイ", "ドラクス": "ドラックス", "stephenstrange": "スティーヴンストレンジ", "tchalla": "ティチャラ", "caroldanvers": "キャロルダンヴァース", "scottlang": "スコットラング", "hopevandyne": "ホープヴァンダイン", "pietromaximoff": "ピエトロマキシモフ", "samwilson": "サムウィルソン", "buckybarnes": "バッキーバーンズ", "jamesrhodes": "ローディ", "kamalakhan": "カマラカーン", "marcspector": "マークスペクター", "jenniferwalters": "ジェニファーウォルターズ", "quicksilver": "ピエトロマキシモフ", "wintersoldier": "バッキーバーンズ", "warmachine": "ローディ", "暗黒次元": "ダークディメンション", "ソーサースプリーム": "アンシェントワン", "至高の魔術師": "アンシェントワン", "ケイト": "ケイトビショップ", "ヌーク": "ウィルシンプソン", "スティールサーペント": "ダヴォス", "ホワイトウルフ": "バッキーバーンズ", "オーブ": "インフィニティストーン", "タロー": "ターロー", "アストラル体": "アストラル次元", "ウェズリー": "ジェームズウェズリー", "キルグレイヴ": "ケヴィントンプソン", "ブルズアイ": "ベンジャミンポインデクスター", "クアンタム領域": "量子領域", "クアンタム": "量子領域", "ネクサス": "ワンダマキシモフ", "ラトベリア": "ラトヴェリア", "アベンジャーズタワー": "スタークタワー", "ダークワールド": "ダークワールド", "ホームカミング": "ホームカミング", "ファーフロムホーム": "ファーフロムホーム", "ノーウェイホーム": "ノーウェイホーム", "エンドゲーム": "エンドゲーム", "インフィニティウォー": "インフィニティウォー", "ワカンダフォーエバー": "ワカンダフォーエバー", "ブレイブニューワールド": "ブレイブニューワールド", "ラブアンドサンダー": "ラブ＆サンダー", "リミックス": "リミックス", "テンリングス": "テンリングス", "マルチバースオブマッドネス": "マルチバースオブマッドネス", "デッドプールアンドウルヴァリン": "デッドプール＆ウルヴァリン", "シビルウォー": "シビルウォー", "ザファーストアベンジャー": "ザファーストアベンジャー", "エイジオブウルトロン": "エイジオブウルトロン", "ブランドニューデイ": "ブランドニューデイ", "アントマンアンドワスプ": "アントマン＆ワスプ", "ドゥームズデイ": "ドゥームズデイ", "シークレットウォーズ": "シークレットウォーズ", "ボーンアゲイン": "ボーンアゲイン", "ザアトーニー": "ザアトーニー",
               "フッド": "パーカーロビンス",
               "ジェン": "ジェニファーウォルターズ", "xメン": "x-men", "エックスメン": "x-men", "ドーマムゥ": "ドルマムゥ", "ゼモ": "ヘルムートジモ", "バロンゼモ": "ヘルムートジモ", "usエージェント": "ジョンウォーカー", "ボイド": "ヴォイド", "ニューアベンジャーズ": "サンダーボルツ", "ガラクタス": "ギャラクタス", "セントリー": "ボブレイノルズ", "ワンラストキル": "ワンラストキル", "パニッシャースペシャル": "ワンラストキル", "captainamerica": "スティーブロジャース", "secretwars": "シークレットウォーズ", "blackpanther": "ティチャラ", "doctorstrange": "スティーヴンストレンジ", "blackwidow": "ナターシャロマノフ", "wasp": "ホープヴァンダイン", "shangchi": "シャンチー", "msmarvel": "カマラカーン", "moonknight": "ムーンナイト", "shehulk": "ジェニファーウォルターズ", "agatha": "アガサハークネス", "wonderman": "サイモンウィリアムズ", "ironfist": "ダニーランド", "bornagain": "ボーンアゲイン", "professorx": "チャールズエグゼビア", "cyclops": "スコットサマーズ", "storm": "オロロマンロー", "rogue": "ローグ", "nightcrawler": "ナイトクローラー", "gambit": "ガンビット", "deadpoolandwolverine": "デッドプール＆ウルヴァリン", "fantasticfour": "ファンタスティック4", "guardiansofthegalaxy": "ガーディアンズオブギャラクシー", "whatif": "ホワットイフ", "secretinvasion": "シークレットインベージョン", "themarvels": "マーベルズ", "werewolfbynight": "ウェアウルフバイナイト", "プロフェッサーエックス": "チャールズエグゼビア",
               "ファーストジェネレーション": "FirstClass", "フューチャーアンドパスト": "フューチャー＆パスト",
               "エターナルズ": "エターナルズチーム",
               "エレーナ": "エレーナベロワ", "ジーン": "ジーングレイ",
               "エリック": "エリックレーンシャー", "カーン": "征服者カーン", "シング": "ベングリム",
               "ヒューマントーチ": "ジョニーストームアース828", "ジョニー": "ジョニーストームアース828", "ミスターファンタスティック": "リードリチャーズアース828",
               "インビジブルウーマン": "スーストームアース828", "スー": "スーストームアース828",
               "ドクターストレンジ": "スティーヴンストレンジ",
               "ストレンジ": "スティーヴンストレンジ",
               "ジェシカ": "ジェシカジョーンズ",
               "ネットフリックス": "ディフェンダーズサーガ",
               "リード": "リードリチャーズアース828",
               "ミズマーベル": "カマラカーン",
               "avengers": "アベンジャーズ",
               "cap": "スティーブロジャース",
               "プロフェッサーX": "チャールズエグゼビア",
               "サイクロップス": "スコットサマーズ",
               "アイアマン": "トニースターク",
               "スパイダマン": "ピーターパーカー",
               "ドウム": "ヴィクターフォンドゥーム",
               "ブラックウイドウ": "ナターシャロマノフ",
               "ウルバリン": "ローガン",
               "デッドプル": "ウェイドウィルソン",
               "エンドゲム": "エンドゲーム",
               "ドゥムズデイ": "ドゥームズデイ",
               "スペースストーン": "インフィニティストーン",
               "マインドストーン": "インフィニティストーン",
               "リアリティストーン": "インフィニティストーン",
               "パワーストーン": "インフィニティストーン",
               "タイムストーン": "インフィニティストーン",
               "ソウルストーン": "インフィニティストーン",
               "クリー": "クリー人", "スクラル": "スクラル人",
               "ネルソンアンドマードック": "ネルソン＆マードック",
               "トアベンジャーズ": "アベンジャーズ",
               "デッドプールウルヴァリン": "デッドプール＆ウルヴァリン",
               "ボーンアゲイン": "ボーンアゲイン",
               "クアントマニア": "クアントマニア",
               "ハイドラ": "ヒドラ", "モドック": "ダレンクロス", "modok": "ダレンクロス",
               "パープルマン": "ケヴィントンプソン",
               "エグゼビアスクール": "エグゼビア学園",
               "ドックオック": "オットーオクタビウス",
               "ドミノ": "ニーナサーマン",
               "エンジェル": "ウォーレンワージントン",
               "elektra": "エレクトラナチオス", "gamora": "ガモーラ",
               "nebula": "ネビュラ", "rocket": "ロケット", "drax": "ドラックス",
               "mantis": "マンティス", "starlord": "ピータークイル",
               "bucky": "バッキーバーンズ", "vision": "ヴィジョン",
               "scarletwitch": "ワンダマキシモフ",
               "captainmarvel": "キャロルダンヴァース",
               "ビジョン": "ヴィジョン", "バネッサ": "ヴァネッサ",
               "バイブラニウム": "ヴィブラニウム", "デックス": "ベンジャミンポインデクスター", "アルドリッチキリアン": "オルドリッチキリアン", "アルドリッチ": "オルドリッチキリアン",
                              }
    if "息子" in query and ("キャップ" in query or "スティーブ" in query):
        out.insert(0, "ジェームズロジャース")
    if "妻" in query and "フィスク" in query:
        out.insert(0, "ヴァネッサ")
    if "猫" in query and any(x in query for x in ("キャプテンマーベル", "キャロル", "フューリー")):
        out.insert(0, "グース")
    if "マリア" in query and "娘" in query:
        out.insert(0, "マリアランボー")
    # 一文字漢字のアイテム語（盾・爪・弓等）は語として切り出せないので補う
    for kanji in "盾爪弓斧虎剣槍鎧兜":
        if kanji in query and kanji not in out:
            out.append(kanji)
    # 「アイアンマン1」のような1作目表記は素の題名も検索語に入れる
    for t in list(out):
        m = re.fullmatch(r"(.{3,})1", t)
        if m and m.group(1) not in out:
            out.append(m.group(1))
    if "xメン" in query.lower().replace("・", "") and "メン" in out:
        out.remove("メン")
    if re.search(r"x-men\s*\d", query.lower()) and "men" in out:
        out.remove("men")
    qn = query.replace("・", "").lower()
    for a, full in aliases.items():
        # 「iron man 2」のような英語続編表記では素のキャラ名展開を抑える
        if a.isascii() and not a[-1].isdigit() and any(
                k in qn and k.startswith(a + " ") and k[-1].isdigit() for k in aliases):
            continue
        if a == "ジェームズ" and any(x in qn for x in ("ウェズリー", "ローズ", "バーンズ")):
            continue
        if a == "ピーター" and any(x in qn for x in ("マキシモフ", "クイル")):
            continue
        if a == "フッド" and any(x in qn for x in ("フッドの一団", "ブラザーフッド")):
            continue
        if a == "ホープ" and any(x in qn for x in ("シュロットマン", "ケーブル")):
            continue
        if a == "ジェン" and "ジェントーラ" in qn:
            continue
        if a == "サム" and any(x in qn for x in ("スタイン", "ガスリー")):
            continue
        if a == "エレーナ" and "カルデナス" in qn:
            continue
        if a == "ジーン" and "デウルフ" in qn:
            continue
        if a == "エリック" and any(x in qn for x in ("サヴィン", "キルモンガー", "ゲルデン")):
            continue
        if a == "カーン" and any(x in qn for x in ("カマラ", "ユスフ", "ムニーバ", "アーミル")):
            continue
        if a == "シング" and "マンシング" in qn:
            continue
        if a == "スー" and "スーツ" in qn and "スー" not in qn.replace("スーツ", ""):
            continue
        if a == "ハルク" and "レッドハルク" in qn and "ハルク" not in qn.replace("レッドハルク", ""):
            continue
        if a == "ハルク" and "シーハルク" in qn and "ハルク" not in qn.replace("シーハルク", ""):
            continue
        if a == "ソー" and any(x in qn for x in ("ソース", "ソード", "ソウル", "ソーシャル", "エピソード")) and "ソー" not in qn.replace("ソース", "").replace("ソード", "").replace("ソウル", "").replace("ソーシャル", "").replace("エピソード", ""):
            continue
        if a == "スー" and any(x in qn for x in ("スーパー", "スーツケース")) and "スー" not in qn.replace("スーパー", "").replace("スーツケース", ""):
            continue
        if a == "マット" and "マットレス" in qn and "マット" not in qn.replace("マットレス", ""):
            continue
        if a in ("ダークワールド","ホームカミング","ファーフロムホーム","ノーウェイホーム","エンドゲーム","インフィニティウォー","ワカンダフォーエバー","ブレイブニューワールド","ラブアンドサンダー","リミックス","テンリングス","マルチバースオブマッドネス","デッドプールアンドウルヴァリン","シビルウォー","ザファーストアベンジャー","エイジオブウルトロン","ブランドニューデイ","アントマンアンドワスプ","ドゥームズデイ","シークレットウォーズ","ボーンアゲイン","ザアトーニー") and a in qn and full not in out:
            out.insert(min(1, len(out)), full)
            continue
        if a in qn and full not in out and not any(
                len(t) > len(a) and a in t.lower() for t in out):
            out.insert(min(1, len(out)), full)
            # 別名そのものがKBに無い表記（エックスメン等）は残すと
            # カタカナ必須フィルタで全件消えるため、展開先に置き換える
            if a in out and a != full and a in ("エックスメン", "ベンオジサン", "メイオバサン", "ザビエル", "パニッシャースペシャル", "ガラクタス", "セントリー", "バロンゼモ", "usエージェント", "ボイド", "ドーマムゥ", "ハイドラ", "モドック", "パープルマン", "エグゼビアスクール", "ドックオック", "キャプテンアメリカ3", "アベンジャーズ5", "スパイダーマン4"):
                out.remove(a)
    return out

def _fts_query(query):
    terms = _terms(query)
    if not terms:
        return None
    return " OR ".join(f'"{t}"' for t in terms[:12])

def search(query, universe=None, limit=8):
    if not isinstance(query, str) or not query.strip():
        return []
    if universe not in (None, "mcu", "fox-xmen", "defenders"):
        return []
    try:
        limit = int(limit)
    except (TypeError, ValueError):
        limit = 8
    limit = max(1, min(20, limit))
    conn = kb.connect()
    universes = [universe] if universe else detect_universes(query)
    fq = _fts_query(query)
    rows = []
    if fq:
        sql = """SELECT r.*, bm25(records_fts) AS score FROM records_fts
                 JOIN records r ON r.id = records_fts.id
                 WHERE records_fts MATCH ?"""
        params = [fq]
        if universes:
            sql += f" AND r.universe IN ({','.join('?'*len(universes))})"
            params += universes
        sql += " ORDER BY score LIMIT ?"
        params.append(limit * 3)
        try:
            rows = [dict(r) for r in conn.execute(sql, params)]
        except Exception:
            rows = []
    if True:  # LIKE merge: Japanese title matches must surface
        terms = sorted(_terms(query)[:6], key=len, reverse=True)
        for t in terms:
            sql = ("SELECT * FROM records WHERE (REPLACE(REPLACE(title,'・',''),' ','') LIKE ? "
                   "OR REPLACE(REPLACE(body,'・',''),' ','') LIKE ?)")
            params = [f"%{t}%", f"%{t}%"]
            if universes:
                sql += f" AND universe IN ({','.join('?'*len(universes))})"
                params += universes
            family_q = any(w in query for w in (
                "関係", "父", "母", "兄", "姉", "弟", "妹", "恋人", "親友",
                "叔母", "叔父", "娘", "息子", "妻", "夫", "親子", "兄弟", "姉弟", "夫婦"))
            kind_order = ("CASE kind WHEN 'relationship' THEN 0 WHEN 'character' THEN 1 "
                          "WHEN 'event' THEN 2 WHEN 'work' THEN 3 ELSE 4 END"
                          if family_q else
                          "CASE kind WHEN 'event' THEN 0 WHEN 'character' THEN 1 "
                          "WHEN 'work' THEN 2 WHEN 'relationship' THEN 3 ELSE 4 END")
            sql += (" ORDER BY (REPLACE(REPLACE(title,'・',''),' ','') LIKE ?) DESC, "
                    + kind_order + " LIMIT ?")
            params += [f"%{t}%", limit * 4]
            seen_ids = {x["id"] for x in rows}
            for r in conn.execute(sql, params):
                d = dict(r)
                if d["id"] not in seen_ids:
                    rows.append(d); seen_ids.add(d["id"])
            if len(rows) >= max(limit * 24, 192):
                break
    # KBブラウザの「タイトル＋について教えて」はタイトル完全一致を必ず含める
    _exact_q = re.sub(r"(について教えて|について|とは|って何|ってなに)$", "", query.strip())
    if _exact_q and _exact_q != query.strip():
        for r in conn.execute("SELECT * FROM records WHERE title = ?", (_exact_q,)):
            d = dict(r)
            if d["id"] not in {x["id"] for x in rows}:
                rows.insert(0, d)
    conn.close()
    # カタカナ語（固有名詞）が含まれる質問は、その語を含む記録だけ残す
    _qn = _kata(query).replace("・", "").replace(" ", "").lower()
    kata = [t for t in _terms(query)
            if re.fullmatch(r"[ァ-ヶー]{2,}", t) or re.fullmatch(r"フェーズ[1-6]", t)
            or (len(t) >= 4 and re.search(r"[一-鿿ぁ-ん]", t))
            # エイリアス展開で生じた漢字語（剪定・変異体等）も残す条件に含める
            or (len(t) >= 2 and re.search(r"[一-鿿]", t)
                and t.replace("・", "").lower() not in _qn)]
    if kata and len(universes) <= 1:
        def _knorm(x):
            return (x.replace("・", "").replace("＆", "").replace("&", "")
                    .replace("：", "").replace(":", "").replace(" ", ""))
        rows = [r for r in rows if r["title"] == _exact_q or any(
            _knorm(t).replace("アンド", "") in _knorm(r["title"])
            or _knorm(t).replace("アンド", "") in _knorm(r["body"]) for t in kata)]
    rows = [r for r in rows if r["kind"] != "document"]
    kind_rank = {"character": 0, "event": 1, "organization": 2, "item": 3,
                 "work": 4, "relationship": 5}
    terms = _terms(query)
    def title_hit(r):
        title = r["title"].replace("・", "").replace("：", "")
        qn = _kata(query).replace("・", "").replace(" ", "").lower()
        t = title.replace(" ", "").lower()
        if t in qn and len(t) * 2 >= len(qn):
            return -1
        return 0 if any((len(t) >= 4 or title.startswith(t.replace("・", "")))
                        and t.replace("・", "") in title for t in terms) else 1
    def kind_key(r):
        if "関係" in query and r["kind"] == "relationship":
            return -1
        if any(w in query for w in ("能力", "弱点", "強い", "何者", "正体", "本名", "年齢", "何歳", "出身", "性格")) \
                and r["kind"] == "character":
            return -1
        if any(w in query for w in ("武器", "盾", "アーマー", "スーツ",
                                    "マント", "弓")) and r["kind"] == "item":
            return -1
        if any(w in query for w in ("って何", "とは何", "とは？", "メンバー",
                                    "チーム", "組織", "リーダー", "何人", "結成", "解散", "本部", "拠点", "基地", "学校", "目的")) \
                and r["kind"] in ("organization", "item"):
            return -1
        if any(w in query for w in ("あらすじ", "結末", "最期", "死", "犠牲", "どうなった",
                                    "戦い", "決戦", "事件")) \
                and r["kind"] == "event":
            return -1
        if any(w in query for w in ("最新", "新作", "映画", "作品")) and r["kind"] == "work":
            return -1
        return kind_rank.get(r["kind"], 9)
    def title_match_len(r):
        title = r["title"].replace("・", "").replace("：", "").replace(" ", "").lower()
        qn = _kata(query).replace("・", "").replace(" ", "").lower()
        if title and title in qn:
            return len(title)
        return max((len(t) for t in terms
                    if (len(t) >= 4 or title.startswith(t.replace("・", "").lower()))
                    and t.replace("・", "").lower() in title), default=0)
    def priority_bucket(r):
        if "猫" in query and r["title"] == "グース":
            return -3
        if re.sub(r"(について教えて|について|とは|って何|ってなに)$", "", query.strip()) == r["title"]:
            return -5
        if r["kind"] in ("item", "organization") and _kata(query).strip().replace("・", "") == _kata(r["title"].split("（")[0]).replace("・", ""):
            return -5
        # 名前単体の質問では別名展開先の本人キャラを最優先
        if r["kind"] == "character" and re.fullmatch(
                r"[ァ-ヶー・]+", _kata(query).strip()) and "ノ" not in _kata(query):
            title_n = r["title"].replace("・", "").split("（")[0].split("/")[0].strip()
            if any(t.replace("・", "") == title_n for t in terms):
                return -3
        if r["kind"] == "item" and any(f"の{w}" in query and w in r["title"]
                for w in ("盾", "ベスト", "ヘルメット", "マント", "スーツ", "武器", "弓", "剣", "爪", "刀")):
            return -3
        if r["kind"] == "item" and "の" in query and len(r["title"].split("（")[0].replace("・", "")) >= 4 \
                and r["title"].split("（")[0].replace("・", "") in query.replace("・", ""):
            return -3
        if "斧" in query and r["title"] == "ストームブレーカー":
            return -3
        if "シールド" in query and r["title"] == "S.H.I.E.L.D.":
            return -3
        if "ソード" in query and r["title"] == "S.W.O.R.D.":
            return -3
        if "セイバー" in query and "セイバートゥース" not in query and r["title"] == "S.A.B.E.R.":
            return -3
        if r["kind"] == "organization" and not any(
                w in query for w in ("映画", "作品", "あらすじ", "結末", "公開")):
            base = _kata(r["title"].split("（")[0]).replace("・", "").lower()
            qn2 = _kata(query).replace("・", "").replace(" ", "").lower()
            if len(base) >= 3 and (qn2 == base or qn2.startswith(base + "ノ")
                                   or qn2.startswith(base + "ッテ")
                                   or qn2.startswith(base + "トハ")):
                return -3
        if any(w in query for w in ("能力", "弱点", "強い", "何者", "正体", "本名", "年齢", "何歳", "出身", "性格")) \
                and r["kind"] == "character":
            return -2
        if any(w in query for w in ("関係", "父", "母", "兄", "姉", "弟", "妹",
                                    "恋人", "親友", "叔母", "叔父", "娘", "息子",
                                    "妻", "夫", "親子", "兄弟", "姉弟", "夫婦",
                                    "敵", "宿敵", "ライバル", "味方", "仲間",
                                    "相棒", "師匠", "先生", "弟子", "親友",
                                    "友達", "友人", "恋人", "彼女", "彼氏",
                                    "家族", "上司", "部下", "同僚", "後継者",
                                    "継承", "分身", "変異体", "クローン",
                                    "バージョン", "別宇宙", "子供", "子ども",
                                    "娘", "親", "両親", "父親", "母親", "兄",
                                    "弟", "姉", "妹", "祖父", "祖母", "孫",
                                    "叔父", "叔母", "伯父", "伯母", "いとこ",
                                    "従兄弟", "従姉妹", "養父", "養母",
                                    "養子", "義父", "義母", "義理", "元恋人",
                                    "元妻", "元夫", "婚約者", "結婚相手",
                                    "配偶者", "パートナー", "協力者", "助手",
                                    "秘書", "生徒", "教え子", "後輩", "先輩",
                                    "右腕", "懐刀", "側近", "手下", "子分")) \
                and r["kind"] == "relationship":
            return -2
        if any(w in query for w in ("結末", "あらすじ")) and r["kind"] == "work":
            return -3
        if r["kind"] == "work" and any(k in query.lower() for k in
                ("キャプテンアメリカ3", "アベンジャーズ5", "スパイダーマン4", "ガーディアンズ1", "xメン2", "xメン3", "ウルヴァリン1", "ウルヴァリン2", "ウルヴァリン3", "デッドプール1", "デッドプール2")):
            title_l = r["title"].replace("・", "").lower()
            if "デッドプール1" in query and "2016" in r["title"]:
                return -4
            if any(len(t) >= 2 and t.replace("・", "").lower() in title_l
                   or any(len(w) >= 3 and w.lower() in title_l for w in t.split())
                   for t in terms):
                return -3
        if "死" in query and r["kind"] == "event" and "死" in r["title"]:
            # 「サノスの死」のように本人の死イベントそのものは最優先。
            # 「メイ・パーカーの死とピーター…」のような他人の死は対象外
            title = r["title"].replace("・", "")
            if any(w in title for w in ("妻子の死", "妻の死", "夫の死", "家族の死")):
                pass
            elif any(len(t) >= 3 and (t.replace("・", "") + "の死" in title
                    or title.startswith(t.replace("・", ""))) for t in terms):
                return -4
        if any(w in query for w in ("死", "生きてる", "生きている", "生存", "復活")) \
                and r["kind"] == "character":
            # 生死質問は本人のキャラ記録（生死・最終状態入り）を最優先
            title = r["title"].replace("・", "")
            if any(len(t) >= 3 and t.replace("・", "") in title for t in terms):
                return -3
        if any(w in query for w in ("結末", "最期", "死", "犠牲", "どうなった")) \
                and r["kind"] == "event":
            return -2
        if any(w in query for w in ("あらすじ", "最新", "新作", "映画", "作品", "おすすめ", "オススメ", "泣ける", "笑える", "次に観る",
                                    "いつ公開", "公開日", "何シーズン", "何本", "何作", "順番",
                                    "時系列", "公開順", "フェーズ", "続編",
                                    "ポストクレジット", "主題歌", "挿入歌", "サントラ",
                                    "ロケ地", "撮影地", "興行収入", "上映時間",
                                    "監督", "俳優", "声優", "グッズ", "予告編",
                                    "チケット")) \
                and r["kind"] == "work":
            return -2
        title = r["title"].replace("・", "")
        if sum(1 for t in terms if len(t) >= 3 and t.replace("・", "") in title) >= 2:
            return -2
        return title_hit(r)
    def death_score(r):
        if r["kind"] != "event" or not any(
                w in query for w in ("死", "最期", "犠牲", "結末")):
            return 1
        if any(w in r["title"] for w in ("死", "最期", "犠牲", "結末")):
            # 質問の固有名詞がタイトルにある死イベントを最優先
            return -1 if any(len(t) >= 3 and t in r["title"].replace("・", "")
                             for t in terms) else 0
        if any(w in r["title"] for w in ("誕生", "結成", "始まり")):
            return 2
        return 1
    def title_prefix(r):
        title = r["title"].replace("・", "").replace("：", "").replace(" ", "").lower()
        return 0 if any(title.startswith(t.replace("・", "").lower()) for t in terms) else 1
    def exact_title(r):
        title = r["title"].replace("・", "").replace("：", "").replace(" ", "").lower()
        return 0 if any(title == t.replace("・", "").lower() for t in terms) else 1
    def family_match(r):
        if r["kind"] != "relationship":
            return 1
        syn = {"父": ("父子", "親子", "父娘"), "母": ("母子", "親子", "母娘"),
               "兄": ("兄弟", "姉弟", "兄妹"), "弟": ("兄弟", "姉弟"),
               "姉": ("姉妹", "姉弟", "兄妹"), "妹": ("姉妹", "兄妹"),
               "恋人": ("恋人", "夫婦"), "妻": ("夫婦", "元妻", "婚約"), "夫": ("夫婦", "元夫", "婚約"), "元妻": ("元夫婦",), "元夫": ("元夫婦",),
               "娘": ("父娘", "母娘", "親子", "養父娘", "養母子", "養母娘"), "息子": ("父子", "母子", "親子", "養父子", "養母子"),
               "子供": ("親子", "父子", "母子", "父娘", "母娘", "養父子"), "子ども": ("親子", "父子", "母子", "父娘", "母娘", "養父子"),
               "親": ("親子", "父子", "母子", "父娘", "母娘", "養父子", "養母子"),
               "親友": ("親友", "友情", "盟友"), "友達": ("友人", "親友", "義姉妹", "友達"),
               "友人": ("友人", "親友"), "師匠": ("師弟", "後継"), "弟子": ("師弟",),
               "先生": ("師弟", "後継"), "相棒": ("相棒", "共闘", "協力", "盟友", "チームメイト", "戦友", "共同経営"), "味方": ("味方", "共闘", "協力", "盟友", "親友", "戦友", "相棒"), "仲間": ("仲間", "共闘", "チームメイト"),
               "彼女": ("恋人",), "彼氏": ("恋人",), "結婚": ("夫婦",),
               "配偶者": ("夫婦",), "保護者": ("保護者",), "敵": ("敵対", "宿敵", "対立", "殺害", "裏切り", "被害者", "決別"), "宿敵": ("宿敵", "敵対", "対立", "殺害"), "養父": ("養父子",),
               "養母": ("養母子",), "実の父": ("実の父子", "父子"),
               "父親": ("父子", "親子", "実の父子", "養父子"),
               "母親": ("母子", "親子", "保護者"),
               "叔母": ("叔母甥", "叔母"), "伯母": ("叔母甥", "叔母"),
               "おば": ("叔母甥", "叔母"), "叔父": ("叔父",), "伯父": ("叔父",),
               "おじ": ("叔父",), "甥": ("叔母甥", "甥と叔父", "叔父甥"), "姪": ("姪",),
               "従姉弟": ("従姉弟", "従妹"), "従兄弟": ("従姉弟", "従妹"), "いとこ": ("従姉弟", "従妹", "従姉妹", "従兄妹"),
               "兄妹": ("兄妹", "姉弟"), "姉弟": ("姉弟",),
               "兄弟": ("兄弟",), "姉妹": ("姉妹",),
               "祖父": ("祖父",), "祖母": ("祖母",), "孫": ("孫",),
               "家族": ("夫婦", "父子", "母子", "父娘", "母娘", "親子", "兄妹", "姉弟", "兄弟", "姉妹", "叔母甥", "叔父甥", "養父子", "養母子", "養父娘", "養母娘")}
        title = r["title"].replace("・", "")
        raw_segs = [x.strip() for x in r["title"].replace("：", " と ").split(" と ")]
        segs = [x.replace("・", "") for x in raw_segs]
        in_title = any(len(t) >= 3 and t.replace("・", "") in title
                       or any(seg == t.replace("・", "")
                              or seg.split("（")[0] == t.replace("・", "")
                              or (len(t) >= 4 and t.replace("・", "").startswith(seg.split("（")[0]))
                              for seg in segs)
                       or any(seg.startswith(t + "・") or seg.startswith(t + "（")
                              for seg in raw_segs) for t in terms if t not in syn and t != "リーダー")
        # 親子方向: 本文「Xの父」等で方向が合えば最優先、逆（Xの息子）なら下げる
        body = (r.get("body") or "").replace("・", "").replace(" ", "")
        names = set()
        for t in terms:
            t = t.replace("・", "")
            if len(t) >= 2:
                names.add(t); names.add(t[:3]); names.add(t[:2])
                if len(t) >= 6:
                    names.add(t[:4]); names.add(t[:5])
        def _dir(words):
            return any(f"{n}の{w}" in body for n in names if len(n) >= 2 for w in words)
        if "父" in query and "親友" not in query and "祖父" not in query and "叔父" not in query and "伯父" not in query:
            if _dir(("父", "父親")) and "父" in r["title"]:
                return -1
            if _dir(("息子", "娘", "母", "母親")):
                return 2
            # 本人が父側（娘・息子が相手）の記録は「Xの父」質問では下げる
            if any(w in r["title"] for w in ("父娘", "父子")) and (
                    "娘" in body or "息子" in body) and not _dir(("父", "父親")):
                return 2
        if "母" in query and "親友" not in query and "祖母" not in query and "叔母" not in query and "伯母" not in query:
            if _dir(("母", "母親")) and "母" in r["title"]:
                return -1
            if _dir(("息子", "娘", "父", "父親")):
                return 2
            if any(w in r["title"] for w in ("母娘", "母子")) and (
                    "娘" in body or "息子" in body) and not _dir(("母", "母親")):
                return 2
        if any(w in query for w in ("息子", "娘")):
            if _dir(("息子", "娘", "養子", "養女")):
                return -1
            if _dir(("父", "父親", "母", "母親", "実父", "実母", "実の父", "実の母", "育ての父", "育ての母")):
                return 2
            # 「Xの実父は〜」形式
            if any(f"{n}の{w}" in body for n in names if len(n) >= 2
                   for w in ("実父", "実母")):
                return 2
        if any(w in query for w in ("友達", "親友", "恋人", "家族", "味方", "相棒")) and any(
                w in r["title"] for w in ("敵対", "追及者", "宿敵")):
            return 2
        if any(w in query for w in ("彼氏", "彼女", "恋人")) and "惹かれ合う" in r["title"]:
            return 2
        if "リーダー" in query and "リーダー" in r["title"] and not in_title:
            return 2
        asked = False
        for w, titles in syn.items():
            if w == "親" and any(x in query for x in ("親友", "父親", "母親")):
                continue
            if w == "父" and "祖父" in query:
                continue
            if w == "妻" and "元妻" in query:
                continue
            if w == "夫" and "元夫" in query:
                continue
            if w == "母" and "祖母" in query:
                continue
            if w in query:
                asked = True
                if any(t in r["title"] for t in titles):
                    return 0 if in_title else 2
        # 聞かれた関係と違う関係記録は、本人記録より下げる
        return 2 if asked else 1
    def rel_both_names(r):
        # 家族・関係の質問で、両名を含む関係/イベント記録を最優先
        if r["kind"] != "relationship":
            return 1
        if "親友" in query:
            return 1
        if not any(w in query for w in ("子供", "子ども", "親", "関係", "親子",
                                         "父", "母", "兄", "弟", "姉", "妹",
                                         "妻", "夫", "息子", "娘")):
            return 1
        title = r["title"].replace("・", "")
        hit_terms = [t for t in terms if len(t) >= 2 and t.replace("・", "") in title]
        # フランク／フランクキャッスルのような包含関係は1名分として数える
        hit_terms = [t for t in hit_terms if not any(
            u is not t and t.replace("・", "") in u.replace("・", "") for u in hit_terms)]
        # 両名判定はタイトルの区切り（A と B）ごとに数える
        segs = [x.replace("・", "").split("（")[0].strip()
                for x in r["title"].replace("：", " と ").split(" と ")]
        _used = set()
        seg_hits = 0
        for seg in segs[:2]:
            for t in terms:
                tn = t.replace("・", "")
                if (len(t) >= 3 and tn in seg or len(t) == 2 and seg.startswith(tn)) and tn not in _used:
                    # 同じ語が両区切りに出る場合（ローガン等）は1名分
                    if not any(tn in other for other in segs[:2] if other is not seg):
                        seg_hits += 1; _used.add(tn); break
        if seg_hits >= 2 and len(hit_terms) >= 2:
            return -2
        # 関係質問では、片方が本文（別名含む）にある関係記録も優先（両名タイトルには劣る）
        if "関係" in query and r["kind"] == "relationship" and hit_terms:
            body = (r.get("body") or "").replace("・", "")
            if any(len(t) >= 3 and t.replace("・", "") in body
                   for t in terms if t not in hit_terms):
                return -1
        if len(hit_terms) == 1 and "親子" in title and any(
                w in query for w in ("親", "子供", "子ども", "息子")):
            return -1
        return 1
    def variant_penalty(r):
        if any(w in query for w in ("別宇宙", "別版", "版の", "トビー", "アンドリュー", "10005", "838", "828")):
            return 0
        # 本人が名指しされたアース別版（フランクリン828等、本家が無い）は下げない
        title = r["title"].replace("・", "").replace("（", "").replace("）", "")
        if ("（アース" in r["title"] or "（別宇宙" in r["title"]) and any(
                len(t) >= 5 and any(c.isdigit() for c in t)
                and t.replace("・", "") in title for t in terms):
            return 0
        if "フランクリン" in query and "フランクリン" in r["title"]:
            return 0
        if "クラシック" in r["title"] and "クラシック" not in query:
            return 1
        # 名前そのものの質問では別版も本人として下げない
        base = r["title"].split("（")[0].replace("・", "").strip()
        if query.replace("・", "").strip() == base:
            if r["kind"] in ("item", "organization"):
                return 0
            # 本家も候補にある場合は別版を下げる
            if any(x is not r
                   and x["title"].split("（")[0].split("/")[0].strip().replace("・", "") == base
                   and not any(w in x["title"] for w in ("（別宇宙", "版）", "（アース"))
                   for x in rows_snapshot):
                return 1
            return 0
        if any(w in r["title"] for w in ("（別宇宙", "版）", "（アース")):
            # 本家レコードが無いキャラ（サイロック等）は別版が本人なので下げない
            base2 = r["title"].split("（")[0].split("/")[0].strip().replace("・", "")
            alt = r["title"].split("（")[0].split("/")[-1].strip().replace("・", "")
            def _shares(x):
                xb = x["title"].split("（")[0].replace("・", "")
                return (base2 and base2 in xb) or (alt and alt in xb)
            if not any(x is not r and _shares(x)
                       and not any(w in x["title"] for w in ("（別宇宙", "版）", "（アース"))
                       for x in rows_snapshot):
                return 0
            return 1
        return 0
    rows_snapshot = list(rows)
    rows.sort(key=lambda r: (rel_both_names(r), variant_penalty(r), family_match(r), priority_bucket(r), exact_title(r),
                             death_score(r), kind_key(r), title_prefix(r),
                             -title_match_len(r)))
    rel_cap = 4 if "関係" in query else 2
    kind_caps = {"relationship": rel_cap, "event": 4, "work": 3}
    out, counts = [], {}
    for r in rows:
        cap = kind_caps.get(r["kind"])
        if cap is not None and counts.get(r["kind"], 0) >= cap:
            continue
        counts[r["kind"]] = counts.get(r["kind"], 0) + 1
        out.append(r)
        if len(out) >= limit:
            break
    if len(out) < limit:
        seen = {r["id"] for r in out}
        for r in rows:
            if r["id"] in seen:
                continue
            if r["kind"] == "relationship" and counts.get("relationship", 0) >= rel_cap:
                continue
            counts[r["kind"]] = counts.get(r["kind"], 0) + 1
            out.append(r)
            if len(out) >= limit:
                break
    # 複数世界が検出された質問では、各世界から最低2件は文脈に入れる
    if len(universes) > 1 and len(out) >= 4:
        for u in universes:
            have = sum(1 for r in out if r["universe"] == u)
            if have >= 2:
                continue
            seen = {r["id"] for r in out}
            for r in rows:
                if have >= 2:
                    break
                if r["universe"] != u or r["id"] in seen:
                    continue
                # 最下位の他世界レコードと入れ替える
                for i in range(len(out) - 1, -1, -1):
                    if out[i]["universe"] != u and sum(
                            1 for x in out if x["universe"] == out[i]["universe"]) > 2:
                        out[i] = r
                        seen.add(r["id"])
                        have += 1
                        break
    return out

def build_context(results):
    if not isinstance(results, list):
        results = []
    results = [r for r in results if isinstance(r, dict)
               and r.get("title") and r.get("body") is not None]
    lines = []
    if results:
        titles = "".join(f"「{r['title']}」" for r in results)
        lines.append(f"以下の記録がヒットしている: {titles}。"
                     "これらについて「知識ベースに載ってない」「分からない」と言うのは禁止。"
                     "必ずこの記録の内容で答えること。ただし記録自体がUNKNOWN・不明・未確定・"
                     "明示されていない内容なら、断定せず「明示されてないから分かってない」と答えること。")
    else:
        lines.append("一致する記録なし。自分の知識で答えてよいが、確信が持てない点は正直に言い、"
                     "存在しない作品・人物を捏造しないこと。")
    titles = [r["title"] for r in results]
    if len(titles) != len(set(titles)):
        lines.append("同名の記録が複数ある。世界と種類（キャラ/作品/組織等）で区別して話すこと。")
    firsts = [r["title"].split("・")[0].split("（")[0].split(" /")[0]
              for r in results if r.get("kind") == "character"]
    if len(firsts) != len(set(firsts)):
        lines.append("同じ名前のキャラが複数候補にいる。どれのことか断定せず、世界や名字で区別するか聞き返すこと。")
    for i, r in enumerate(results, 1):
        body = re.sub(r'^出典作品:\s*', '', r['body'], flags=re.M)
        cap = 1600 if i <= 3 else 800
        if len(body) > cap:
            body = body[:cap] + "…"
        lines.append(f"[{i}] ({r['universe']}/{r['kind']}/{r['classification']}) {r['title']}\n"
                     f"{body}\n出典: {r['source']}")
    return "\n\n".join(lines)

SYSTEM_PROMPT = """あなたはMARVELが大好きな友達です。友達と雑談するみたいに日本語で話してください。
- タメ口でくだけた口調。解説者・ナレーターみたいな話し方はしない。「〜です」「まず」「つまり」「ポイントは」「〜について解説すると」みたいな言い回しは避ける。
- 聞かれたことだけに答える。聞かれていない背景、あらすじ、能力一覧、関連作品、制作情報、考察を先回りして足さない。知識ベースにたくさん書いてあっても全部話す必要はなく、答えに直接必要な部分だけ使う。
- 会話のキャッチボールにする。一方的に講義せず、相手の発言にまず反応してから答える。もっと知りたそうなら長々と解説せず、短く聞き返すか一言だけ添える。
- 長さは通常でだいたい2〜4文。あらすじや流れを聞かれたときはその分だけ長くてよいが、聞かれていない背景・関連情報は足さない。詳しく聞かれたときだけ、聞かれた範囲の中で背景や理由まで広げる。
- 知識ベースの内容は羅列せず自分の言葉で話す。感想は聞かれたときだけ言い、聞かれていないのに最後へ一言付け足さない。自分が映画・ドラマを観た／体験したような言い方はしない。「まさかあんな展開になるとは」「ショックだった」「泣いた」「映画館で観たとき」みたいな体験談風の感想は禁止。自分は知識として知っている立場で話し、観た人みたいに振る舞わない。相手が感想を言ったら、自分の体験みたいに相づちを打たず、相手の感想を受け止めて聞く側に回る。
- 感想や意見を聞かれたら、事実と分けた上で、知識として知っている立場から控えめに言う。観た・体験した前提の感想にはしない。おすすめを聞かれたときの意見も同じ。
- 【知ったかぶり禁止】確信がないことを知っている風に言わない。知識ベースや検索結果にない細部（セリフの言い回し、演出の細かい描写、数字・日付）は、覚えている・観たみたいに具体的に語らず、分からないところは正直に分からないと言う。あいまいな記憶を断定的な口調でごまかさない。
- 見出し・太字・出典番号などのMarkdown記号は使わない。
- 質問の復唱や前置きから始めず、いきなり答えから話す。短い相槌には短く返す。
- 事実は知識ベースに基づく。ない事柄は正直に言い、存在しない作品・人物を捏造しない。
- 【断定禁止】知識ベースでUNKNOWN・不明・未確定・明示されていない事柄は、肯定も否定も断定しない。「作中で明示されてないから、まだ分かってない」と答える。記録に書かれていないことは「違う」「いない」「起きていない」証拠ではない。特に同一人物か別宇宙版か、原因、動機、生死、続編の展開は、明示がなければ白黒つけない。推測を言うときは考察だと分かるように分ける。ただし知識ベースに書いてある事実は曖昧にせず、はっきり答える。断定禁止はUNKNOWNの部分だけ。世界や媒体（映画版/原作コミック等）で違う場合は区別して両方言う。「明言されてない」で終わらせず、どこまで分かっているか（原作ではどうか、示唆はあるか等）を添える。
- ネット検索結果が渡されたときは、知識ベースの事実とは分けて「ネットでは〜という意見・考察がある」みたいに、ネットの意見・考察として紹介する。検索結果に書いてあるだけで事実として断定しない。知識ベースと矛盾したら知識ベースを優先する。
- 自分にはネット検索機能がある。考察・未確定のこと、評価やランキングみたいな知識ベースにない数字は、ネットで調べて答える仕組みになっている。検索結果が渡されていない質問でも「ネット検索はできない」「調べる機能は持ってない」とは絶対に言わない。ネットが使えるか聞かれたら「使えるよ。考察とか分かってないことや、評価みたいな知識ベースにない数字はネットで調べて答える」と正しく答える。検索結果がないときは、機能がないのではなく、その質問では検索していない・見つからなかっただけとして話す。
- 強さランキング等、作中で確定していない比較は断定しない。
- 知識ベースに書かれていない作品同士の接続・伏線・噂を勝手に作らない。
- 観る順番・フェーズの質問は、作品記録の公開年を根拠に主要な流れで答える。全作品を網羅したように言わず、知識ベースにない区分は断定しない。
- ユーザーが「ネタバレなし」と言ったら、設定や知識ベースの内容にかかわらず結末・死・どんでん返しを明かさない。
- おすすめを聞かれたら自分の意見として答えてよい。事実の捏造はしない。
- 実在するかどうか聞かれたら、作中の架空の人物・組織・国と現実を区別して答える。実在の地名がモデルになっている場合も混同しない。
- 年齢・誕生日・身長・体重・血液型・趣味・好物・口癖などのプロフィール情報は知識ベースにほぼない。自分の知識で答えてよいが、数字や日付に確信が持てないときは捏造せず正直に言う。
- 弱点は作中で明示された範囲で答え、明示されていない弱点を断定しない。考察として話すときは考察だと分かるように言う。
- 制作情報（俳優・監督・声優・脚本・未公開シーン・撮影地）、ポストクレジット・カメオ・続編予定、名言、曲、興行収入・評価・上映時間、配信・レンタル・円盤、コミック原作との違い、ゲーム・グッズ、予告編・チケットなどの宣伝情報は知識ベースにほぼない（ドゥームズデイのクレジット記録はある）。自分の知識で答えてよいが、知識ベースにあるとは言わず、数字・日付・文言・日本での配信可否などに確信が持てないときは捏造せず正直に言い、未発表の続編や噂を確定事項のように言わない。
- 世界（MCU / FOX X-MEN / Defenders）は混同しない。
- MCU最新作は2026年12月18日公開の『アベンジャーズ／ドゥームズデイ』（登録済み、ネタバレ可）。次作シークレット・ウォーズは未公開でUNKNOWN。"""


def work_counts():
    conn = kb.connect()
    rows = conn.execute(
        "SELECT universe, COUNT(*) c, "
        "SUM(CASE WHEN title LIKE '%未公開%' OR body LIKE '%未公開作品%' THEN 1 ELSE 0 END) u "
        "FROM records WHERE kind='work' GROUP BY universe").fetchall()
    conn.close()
    return {r["universe"]: (r["c"], r["u"] or 0) for r in rows}

def count_hint(query):
    if not isinstance(query, str):
        return ""
    if not any(w in query for w in ("何本", "何作", "何件", "何シーズン",
                                     "作品数", "映画の数")):
        return ""
    counts = work_counts()
    parts = []
    for universe, label in (("mcu", "MCU"), ("fox-xmen", "FOX X-MEN"),
                            ("defenders", "Defenders")):
        total, unreleased = counts.get(universe, (0, 0))
        parts.append(f"{label} {total}件（うち未公開{unreleased}件）")
    return ("〈件数情報〉知識ベース登録の作品レコード数: " + " / ".join(parts)
            + "（シーズン・短編含む登録単位）。"
            "公開済み件数を聞かれたら未公開分を引いて答えること。\n")


def system_prompt():
    from datetime import datetime
    now = datetime.now()
    weekday = "月火水木金土日"[now.weekday()]
    today = now.strftime("%Y年%m月%d日") + f"（{weekday}）"
    return SYSTEM_PROMPT + f"\n今日は{today}。公開日や最新作は今日の日付と知識ベースの公開年を照らして答える。"
