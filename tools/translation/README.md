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
