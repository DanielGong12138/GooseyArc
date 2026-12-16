# Offline translation assets

The dual candidate also requires the [MIT six-dot model assets](https://github.com/WvdL12/MultilabelBrailleOCR/tree/ac4141943cf026c3cba247ec40cf653e349cb995). Put model_weights.pt from Saved models/base_ml_model_v2 in the same external source directory. See braille-origin.json for the exact URLs and hashes.

The dual candidate uses the MIT release of [facebook/m2m100_418M](https://huggingface.co/facebook/m2m100_418M/tree/55c2e61bbf05dfb8d7abccdc3fae6fc8512fd636). See model-origin.json for every pinned input URL and SHA-256. Obtain pytorch_model.bin, sentencepiece.bpe.model, special_tokens_map.json and vocab.json from that revision in a separate directory. The source archive supplies the conversion and inference code. Binary assets are external build inputs. Retain all three generated files outside the checkout. The optional runtime download does not replace the pinned inputs for rebuilding.

Use Python 3.8+, NumPy (tested with 1.24.4 for conversion) and an empty asset directory outside the checkout. Example from the repository root with PowerShell.

```powershell
$source = 'E:/translation/source'
$env:GOOSEYARC_TRANSLATION_DIR = 'E:/translation/assets'
$target = Join-Path $env:GOOSEYARC_TRANSLATION_DIR translation
New-Item -ItemType Directory -Force $target
python -IB tools/translation/export_m2m100.py "$source/pytorch_model.bin" "$target/weights.gam"
python -IB tools/translation/verify_export.py "$source/pytorch_model.bin" "$target/weights.gam"
python -IB tools/translation/export_vocab.py $source "$target/bpe.gam"
python -IB tools/translation/export_braille.py "$source/model_weights.pt" "$target/braille.gam"
python -IB tools/translation/verify_assets.py $env:GOOSEYARC_TRANSLATION_DIR
```

Use the same environment for Gradle and both independent builds. A debug build without this variable omits the pack. All three generated files must pass input verification before packaging. The tokenizer uses Unicode NFKC and BPE scores with vocabulary IDs. Normalization may differ from nmt_nfkc for rare characters. Chinese output targets simplified Chinese. The separate manual tool can fall back to Android's on-device translation provider.

### On-demand packaging

Keep the verified weights.gam as a separate delivery asset with the accompanying MIT notice in `licenses/MIT-M2M100.txt`. The configured runtime URL is `translationModelUrl` in `release-config/channels.properties`. Keep it paired with the exact digest verified by `verify_assets.py`. The base package contains bpe.gam, braille.gam and weights.sha256. The latter contains the 64 lowercase hexadecimal digits of the SHA-256 of weights.gam followed by a single LF byte. Both MIT notices remain in the package. The APK and AAB SBOMs list the external weights as optional and label their delivery as on-demand. Their checksum file is required.

Verify local inputs and the actual base package contents with the following command.

```powershell
python -IB tools/translation/verify_assets.py $env:GOOSEYARC_TRANSLATION_DIR --archive $apk --archive $aab --require-on-demand
```

For historical packages containing all three models, omit the final flag. Archives from different delivery modes cannot be paired. Reported resource lengths are uncompressed bytes. These checks do not establish store download sizes, network availability or publishing approval.

Weights are quantized row-wise. No pickle objects or remote model code are executed. Inspect changed files against the pinned SHA-256 list before considering any model update. License metadata belongs to the upstream model repository. The accompanying MIT text and attribution are taken from [fairseq](https://github.com/facebookresearch/fairseq/blob/main/LICENSE). The model repository does not carry a separate LICENSE file. Re-check provenance, notices and commercial redistribution rights before any replacement.

### Optional English to simplified Chinese experiment

For local debug builds, keep `GOOSEYARC_TRANSLATION_DIR` configured as above. The app still requires the verified M2M100 pack to be ready on the device and uses it for unsupported inputs and other languages.

Place the six pinned inputs from [opus-origin.json](opus-origin.json) in a separate source directory outside the checkout. Use a fresh output directory. Run from the repository root in PowerShell.

```powershell
$opusSource = 'E:/translation/opus-source'
$env:GOOSEYARC_EN_ZH_DIR = 'E:/translation/opus-debug'
New-Item -ItemType Directory -Path $env:GOOSEYARC_EN_ZH_DIR
python -IB tools/translation/export_opus.py "$opusSource/pytorch_model.bin" "$env:GOOSEYARC_EN_ZH_DIR/weights-opus.gam"
python -IB tools/translation/export_tokens.py $opusSource "$env:GOOSEYARC_EN_ZH_DIR/tokens.gam"
.\gradlew.bat :app:prepareEnglishTranslationDebug
```

Gradle checks both hashes and stages the two files under `translation/en-zh/` for debug builds only. No automatic download or production inclusion occurs. Unset `GOOSEYARC_EN_ZH_DIR` to disable the experiment.

The [Helsinki-NLP model card](https://huggingface.co/Helsinki-NLP/opus-mt-en-zh/blob/408d9bc410a388e1d9aef112a2daba955b945255/README.md) declares [Apache 2.0](../../licenses/Apache-2.0.txt). The [original eng-zho archive](https://object.pouta.csc.fi/Tatoeba-MT-models/eng-zho/opus-2020-07-17.zip) linked by the card contains a [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) LICENSE. The manifest records both sources separately. Redistribution review is incomplete.

### Optional local pack for development and testing

Run `python -IB tools/translation/build_english_pack.py EXPORT_DIR OUTPUT_DIR` on those two verified exports. Keep both output files together. The unchanged GooseyArc-en-zh.zip contains the two uncompressed data files, an Apache 2.0 licence and a notice identifying both changes. GooseyArc-en-zh-ATTRIBUTION.txt carries the [bilingual attribution](../../feature/game/src/main/res/raw/opus_en_zh_attribution.txt) also shown alongside those original notices in the app. The builder checks both digests and refuses to overwrite either file. Import only the ZIP and do not recompress it.

Install the multilingual pack first. From the in-game assistance page open the offline language packs dialog and import the ZIP directly. No network requests are made for the add-on. A private copy is accepted only after its length and SHA-256 match the version pinned in the client. The client reads fixed ranges without unpacking ZIP paths. The file and the main pack have separate removal controls.

The add-on is for English to Simplified Chinese. Android 10 or newer can also render its output in Traditional Chinese using system conversion. The main model remains available for unsupported input, missing vocabulary and other languages. Availability of the English module does not establish translation quality or latency for a particular text or device. This procedure does not publish or activate a download endpoint.
