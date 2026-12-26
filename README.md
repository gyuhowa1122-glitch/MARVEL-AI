# MARVEL-AI

知識ベースと根拠表示を備えたMarvel作品向けAIチャット。Web版とAndroid版。

## 注意

本プロジェクトは非公式のファンプロジェクトです。Marvelおよび関連する名称・作品・商標の権利は各権利者に帰属します。

## ライセンス

MIT License。詳細は [LICENSE](LICENSE) を参照してください。

---

# MARVEL AI — Marvel Knowledge Chat

MCU / FOX版X-MEN / Defenders Saga に特化した、知識ベース＋RAG型AIチャット。

## 起動
```bash
cd marvel-ai
python3 -m app.server
# http://127.0.0.1:8765（HOST / PORT 環境変数で変更可能）
```
依存パッケージなし（Python 3.10+ 標準ライブラリのみ）。

## AIモデル接続（任意）
未設定時は知識ベース抽出回答（根拠のある記録のみ提示）。
```bash
GROQ_API_KEY=... python3 -m app.server            # Groq
OPENROUTER_API_KEY=... python3 -m app.server      # OpenRouter
GEMINI_API_KEY=... python3 -m app.server          # Gemini
OPENAI_API_KEY=... python3 -m app.server          # OpenAI互換
```
複数キーを設定すると Groq → OpenRouter → Gemini → OpenAI互換 の順に
プロバイダ間フォールバックする。thinking level は `THINKING_LEVEL`
（low/medium/high、既定 high）で指定。モデルは `GROQ_MODEL` /
`OPENROUTER_MODEL` / `GEMINI_MODEL` / `OPENAI_MODEL` で上書き可能。
キーは環境変数のみで管理し、コードに埋め込まない。

Android版は `android/build.sh` でビルド（設定画面でプロバイダ・モデル・
thinking level を変更可能、失敗時はキー設定済みの他プロバイダへ自動切替）。

## 構成
- `knowledge/` 知識ベース正本（Markdown + JSON、世界観別）
- `app/kb.py` 読込・検証・SQLite FTS5索引
- `app/rag.py` 世界観判定・あいまい検索・別名展開・コンテキスト構築
- `app/providers.py` AIプロバイダ抽象化
- `app/server.py` API + SSEストリーミング + UI配信
- `tests/` テスト99件（`python3 -m unittest discover -s tests -q`）

## 情報分類
FACT / EXTERNAL / INFERENCE / THEORY / UNKNOWN を全レコードに付与。
知識ベースにない情報は、AI設定時はその旨を明示して答え、未設定時は
知識ベースにないと正直に答える。存在しない作品・人物は捏造しない。
デアデビル：ボーン・アゲインはDefenders枠で扱う。

## Android版の主な機能
- 知識ベース1161件（同梱）（MCU 669 / FOX X-MEN 203 / Defenders 289、ドゥームズデイ登録済み）
- プロバイダ間フォールバック（Groq / OpenRouter / Gemini）、thinking level設定
- ストリーミング回答、再生成、コピー、読み上げ、音声入力
- チャット履歴・ピン留め・検索・共有、自動メモリ、KBブラウザ
- バックアップ書き出し／取り込み（JSON）
- 生成後のIME言語リセット（英語キーボード固定対策）
- ダークモード、KBブラウザの組織／アイテムフィルター、記録の長押し詳細
- バックアップのファイル保存／ファイル取り込み、音声入力の自動送信、読み上げ速度
- 生成中止ボタン、経過秒表示、件数質問へのコード集計注入
- 複数APIキー登録・優先順位、メモリ要約圧縮、考察・未確定・評価系だけのネット検索＋ソースタブ
- 回答のプロバイダ／日時表示、フォールバック通知、思考中KBヒット確認
- 設定の入力保護、検索の世界判定誤爆対策、Web版のMarkdown除去・エラー処理
- 作品件数の未公開分離（MCU73件中未公開1件 / FOX13件 / Defenders15件）
- 検索候補の多様性確保（イベント／作品上限）、死亡・結末質問の順位調整
- 検索の関係優先拡張、破損データ・null入力・ストリーム資源の保護
